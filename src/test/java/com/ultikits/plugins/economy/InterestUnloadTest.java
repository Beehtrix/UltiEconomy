package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.InterestService;
import com.ultikits.ultitools.context.SimpleContainer;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.scheduling.Scheduler;
import com.ultikits.ultitools.scheduling.TaskContext;
import com.ultikits.ultitools.text.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class InterestUnloadTest {
    @Test
    void unloadDuringScanStopsCredits() throws Exception {
        var module = mock(UltiEconomy.class, CALLS_REAL_METHODS);
        DataOperator<PlayerAccountEntity> accounts = mock(DataOperator.class);
        doReturn(accounts).when(module).getDataOperator(PlayerAccountEntity.class);
        doReturn(null).when(module).getDataOperator(com.ultikits.plugins.economy.entity.CurrencyBalanceEntity.class);
        var config = new EconomyConfig();
        config.setInterestEnabled(true);
        doReturn(config).when(module).getConfig(EconomyConfig.class);
        doReturn(null).when(module).getCurrencyManager();
        var interest = new InterestService(module, mock(EconomyService.class), mock(Messages.class));
        var scheduler = mock(Scheduler.class);
        var worker = mock(TaskContext.class);
        var global = mock(TaskContext.class);
        doReturn(mock(SimpleContainer.class)).when(module).getContext();
        when(module.getContext().getBean(Scheduler.class)).thenReturn(scheduler);
        when(scheduler.async()).thenReturn(worker);
        when(scheduler.global()).thenReturn(global);
        var id = UUID.randomUUID();
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player));
            interest.payInterestIfEnabled();
        }
        var job = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(job.capture());
        var scanning = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        when(accounts.getAll()).thenAnswer(call -> {
            scanning.countDown();
            assertThat(resume.await(5, TimeUnit.SECONDS)).isTrue();
            return List.of(PlayerAccountEntity.builder().uuid(id.toString()).bank(100).build());
        });
        when(accounts.updateIf(any(), any(WhereCondition[].class))).thenReturn(true);
        try (var workers = Executors.newSingleThreadExecutor()) {
            var payment = workers.submit(job.getValue());
            try {
                assertThat(scanning.await(5, TimeUnit.SECONDS)).isTrue();
                module.onUnregister();
            } finally {
                resume.countDown();
            }
            payment.get(5, TimeUnit.SECONDS);
            verifyNoInteractions(global);
            verify(accounts, never()).updateIf(any(), any(WhereCondition[].class));
        }
    }
}
