package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.vault.VaultEconomyProvider;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.interfaces.Query;
import com.ultikits.ultitools.interfaces.impl.data.json.SimpleJsonDataOperator;
import com.ultikits.ultitools.text.Messages;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class VaultAccountCreationTest extends com.ultikits.plugins.economy.testsupport.LiveEconomy {
    @Test
    void jsonReportsOnlyOneCreator(@TempDir Path directory) throws Exception {
        var accounts = new SimpleJsonDataOperator<>(directory.toString(), PlayerAccountEntity.class);
        var plugin = mock(UltiEconomy.class);
        when(plugin.getConfig(EconomyConfig.class)).thenReturn(new EconomyConfig());
        when(plugin.getDataOperator(PlayerAccountEntity.class)).thenReturn(accounts);
        var service = spy(new EconomyServiceImpl(plugin, mock(Messages.class)));
        var uuid = UUID.randomUUID();
        var reads = new CountDownLatch(2);
        doAnswer(call -> {
            var row = call.callRealMethod();
            reads.countDown();
            // Let both empty snapshots overlap unless storage serializes the reads.
            reads.await(2, TimeUnit.SECONDS);
            return row;
        }).when(service).getAccount(uuid);

        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> service.createAccountIfAbsent(uuid, "First"));
            var second = pool.submit(() -> service.createAccountIfAbsent(uuid, "Second"));
            boolean created = first.get(10, TimeUnit.SECONDS);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(!created);
            assertThat(accounts.getAll()).singleElement().extracting(PlayerAccountEntity::getPlayerName)
                    .isEqualTo(created ? "First" : "Second");
        }
    }

    @Test
    void onlyTheCallerThatStoredTheRowReportsCreation() {
        var plugin = mock(UltiEconomy.class);
        var config = new EconomyConfig();
        var messages = mock(Messages.class);
        DataOperator<PlayerAccountEntity> accounts = mock(DataOperator.class);
        Query<PlayerAccountEntity> query = mock(Query.class, RETURNS_SELF);
        when(plugin.getConfig(EconomyConfig.class)).thenReturn(config);
        when(plugin.getDataOperator(PlayerAccountEntity.class)).thenReturn(accounts);
        when(accounts.query()).thenReturn(query);
        var provider = new VaultEconomyProvider(new EconomyServiceImpl(plugin, messages), config, messages);
        var player = mock(OfflinePlayer.class);
        var uuid = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn("Steve");

        var rows = new HashMap<String, PlayerAccountEntity>();
        doAnswer(call -> {
            PlayerAccountEntity row = call.getArgument(0);
            if (rows.putIfAbsent(row.getId(), row) != null) {
                throw new IllegalStateException("Duplicate key");
            }
            return null;
        }).when(accounts).insert(any());
        // Finish the other call after the first read took its empty snapshot.
        when(query.list()).thenAnswer(call -> {
            assertThat(provider.createPlayerAccount(player, "world")).isTrue();
            return List.of();
        }).thenAnswer(call -> List.copyOf(rows.values()));

        assertThat(provider.createPlayerAccount(player)).isFalse();
        assertThat(rows).containsOnlyKeys(PrimaryWalletMerge.createdAccountId(uuid.toString()));
        assertThat(provider.createPlayerAccount(player)).isFalse();
        assertThat(rows.values().iterator().next().getCash()).isEqualTo(config.getInitialCash());

        rows.clear();
        var failure = new IllegalStateException("Storage unavailable");
        doThrow(failure).when(accounts).insert(any());
        assertThatThrownBy(() -> provider.createPlayerAccount(player)).isSameAs(failure);
    }
}
