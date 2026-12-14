package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.plugins.economy.testsupport.LiveEconomy;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.impl.data.sqlite.SQLiteDataOperator;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class SqliteJobsTest extends LiveEconomy {
    @Autowired private UltiEconomy module;

    @Test
    void depositCanFinishBetweenScanPages() throws Exception {
        var storage = module.getDataOperator(PlayerAccountEntity.class);
        var accounts = spy((SQLiteDataOperator<PlayerAccountEntity>) storage);
        var config = module.getConfig(EconomyConfig.class);
        var service = EconomyFixtures.economy(module, accounts, config, null, null);
        var board = EconomyFixtures.leaderboard(config, accounts, null, null);
        UUID depositor = UUID.randomUUID();
        service.getOrCreateAccount(depositor, "Depositor");
        storage.transaction(() -> {
            for (int i = 0; i < 400; i++) {
                storage.insert(PlayerAccountEntity.builder().uuid(UUID.randomUUID().toString())
                        .playerName("Saver" + i).bank(100).build());
            }
        });
        var firstPage = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        doAnswer(call -> {
            assertThat((int) call.getArgument(0)).isOne();
            assertThat((int) call.getArgument(1)).isBetween(1, 128);
            var rows = call.callRealMethod();
            firstPage.countDown();
            assertThat(resume.await(5, TimeUnit.SECONDS)).isTrue();
            return rows;
        }).when(accounts).page(anyInt(), anyInt(), any(WhereCondition[].class));

        try (var workers = Executors.newSingleThreadExecutor()) {
            var refresh = workers.submit(board::refreshAll);
            try {
                assertThat(firstPage.await(2, TimeUnit.SECONDS)).as("scan released a bounded SQLite page").isTrue();
                assertThat(service.depositToBank(depositor, 200)).isTrue();
            } finally {
                resume.countDown();
            }
            refresh.get(10, TimeUnit.SECONDS);
        }
        assertThat(board.getTopPlayers(1000)).extracting(LeaderboardService.LeaderboardEntry::getUuid)
                .containsExactlyInAnyOrderElementsOf(storage.getAll().stream().map(PlayerAccountEntity::getUuid).toList());
        var interest = EconomyFixtures.interest(module, service, config, accounts, null, null);
        interest.distributeInterest();
        verify(accounts, never()).getAll();
        assertThat(storage.getAll()).filteredOn(row -> row.getPlayerName().startsWith("Saver")
                && row.getPlayerName().length() > 5).hasSize(400)
                .allMatch(row -> row.getBank() == 103);
    }

    @Test
    void interestCannotWriteDuringTransfer() throws Exception {
        var accounts = spy((SQLiteDataOperator<PlayerAccountEntity>) module.getDataOperator(PlayerAccountEntity.class));
        var config = module.getConfig(EconomyConfig.class);
        var service = EconomyFixtures.economy(module, accounts, config, null, null);
        var interest = EconomyFixtures.interest(module, service, config, accounts, null, null);
        UUID sender = UUID.randomUUID(), receiver = UUID.randomUUID(), saver = UUID.randomUUID();
        service.getOrCreateAccount(sender, "Sender");
        service.getOrCreateAccount(receiver, "Receiver");
        service.getOrCreateAccount(saver, "Saver");
        assertThat(service.setBank(saver, 100)).isTrue();

        var scanned = new CountDownLatch(1);
        var writing = new CountDownLatch(1);
        doAnswer(call -> {
            var rows = call.callRealMethod();
            scanned.countDown();
            return rows;
        }).when(accounts).page(anyInt(), anyInt(), any(WhereCondition[].class));
        doAnswer(call -> {
            PlayerAccountEntity row = call.getArgument(0);
            if (row.getUuid().equals(saver.toString())) {
                writing.countDown();
            }
            return call.callRealMethod();
        }).when(accounts).updateIf(any(), any(WhereCondition[].class));
        try (var workers = Executors.newSingleThreadExecutor()) {
            doAnswer(call -> {
                Callable<?> transfer = call.getArgument(0);
                return module.getDataOperator(PlayerAccountEntity.class).transaction(() -> {
                    service.getAccount(sender);
                    workers.submit(interest::distributeInterest);
                    assertThat(scanned.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(writing.await(300, TimeUnit.MILLISECONDS))
                            .as("interest entered updateIf during a SQLite read transaction").isFalse();
                    return transfer.call();
                });
            }).when(accounts).transaction(any(Callable.class));
            assertThat(service.transfer(sender, receiver, 100)).isTrue();
        }
        assertThat(service.getBank(saver)).isEqualTo(103);
    }
}
