package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.LeaderboardService;
import com.ultikits.plugins.economy.testsupport.LiveEconomy;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.testkit.time.TestTime;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.File;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class LeaderboardTimingTest extends LiveEconomy {
    @Autowired private UltiEconomy module;
    @Autowired private LeaderboardService board;
    @Autowired private EconomyService economy;

    @Test
    void initialAndNextRefreshStartOnServerAndPublishAfterDispatch(ServerMock server) throws Exception {
        var time = new TestTime(server);
        var schedule = LeaderboardService.class.getMethod("scheduleRefresh").getAnnotation(Scheduled.class);
        var first = UUID.randomUUID();
        economy.getOrCreateAccount(first, "First");
        var main = Thread.currentThread();
        var starts = new CopyOnWriteArrayList<Thread>();
        // The trigger reads the currency definitions once before submitting each rebuild.
        var field = LeaderboardService.class.getDeclaredField("currencyManager");
        field.setAccessible(true);
        var original = (CurrencyManager) field.get(board);
        var observed = mock(CurrencyManager.class, org.mockito.AdditionalAnswers.delegatesTo(original));
        doAnswer(call -> {
            starts.add(Thread.currentThread());
            return original.getAllCurrencies();
        }).when(observed).getAllCurrencies();
        try {
            field.set(board, observed);
            time.advanceTicksFor(1, schedule);
            assertThat(starts).containsExactly(main);
            assertThat(board.getPlayerRank(first)).isEqualTo(-1);
            WorkerTicks.finish(server, () -> board.getPlayerRank(first) == 1);

            var second = UUID.randomUUID();
            economy.getOrCreateAccount(second, "Second");
            assertThat(economy.setCash(second, 100000)).isTrue();
            time.advanceTicksFor(1197, schedule); // Tick 1200, including two ticks in finish.
            assertThat(starts).containsExactly(main);
            time.advanceTicksFor(1, schedule);
            assertThat(starts).containsExactly(main, main);
            assertThat(board.getPlayerRank(second)).isEqualTo(-1);
            WorkerTicks.finish(server, () -> board.getPlayerRank(second) == 1);
            assertThat(board.getPlayerRank(first)).isEqualTo(2);

            // Switch to 20 seconds, then lengthen the interval halfway through that cycle.
            reloadInterval(server, 20);
            time.advanceTicksFor(198, schedule);
            reloadInterval(server, 60);
            assertThat(economy.setCash(first, 200000)).isTrue();
            time.advanceTicksFor(999, schedule);
            assertThat(starts).containsExactly(main, main);
            time.advanceTicksFor(1, schedule);
            assertThat(starts).containsExactly(main, main, main);
            WorkerTicks.finish(server, () -> board.getPlayerRank(first) == 1);
        } finally {
            field.set(board, original);
        }
    }

    private void reloadInterval(ServerMock server, int seconds) throws Exception {
        var file = new File(module.getResourceFolderPath(), "config/config.yml");
        var config = YamlConfiguration.loadConfiguration(file);
        config.set("leaderboard.update-interval", seconds);
        config.save(file);
        assertThat(server.dispatchCommand(server.getConsoleSender(), "ul reload UltiTools-Economy")).isTrue();
    }
}
