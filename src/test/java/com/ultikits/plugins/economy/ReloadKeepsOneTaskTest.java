package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.InterestService;
import com.ultikits.plugins.economy.service.LeaderboardService;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.time.TestTime;
import fixture.economy.vault.VaultPresenceFixture;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

import java.io.File;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.enabled", value = "true"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.interval", value = "1"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "interest.rate", value = "0.03"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "bank.max-balance", value = "-1"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "leaderboard.update-interval", value = "1")
})
class ReloadKeepsOneTaskTest {
    @Autowired
    private UltiEconomy module;

    @Autowired
    private EconomyService economy;

    @Autowired
    private LeaderboardService leaderboard;

    @Test
    void reloadPreservesTheInterestPhaseAndDoesNotDuplicatePaymentsOrRestartTheLeaderboard(ServerMock server)
            throws Exception {
        var uuid = UUID.randomUUID();
        economy.getOrCreateAccount(uuid, "Seed");
        assertThat(economy.setBank(uuid, 1000)).isTrue();
        var clock = new TestTime(server);
        var interest = InterestService.class.getMethod("payInterestIfEnabled").getAnnotation(Scheduled.class);
        var update = LeaderboardService.class.getMethod("scheduleRefresh").getAnnotation(Scheduled.class);

        clock.advanceTicksFor(1, update);
        WorkerTicks.finish(server, () -> leaderboard.getPlayerRank(uuid) == 1);
        assertThat(leaderboard.getPlayerRank(uuid)).isEqualTo(1);
        var challenger = UUID.randomUUID();
        economy.getOrCreateAccount(challenger, "Challenger");
        assertThat(economy.setCash(challenger, 10000)).isTrue();

        clock.advanceTicksFor(2, interest);
        reload(server, 2);
        clock.advanceTicksFor(5, interest);
        reload(server, 2);
        assertThat(leaderboard.getPlayerRank(challenger)).isEqualTo(-1);
        clock.advanceTicksFor(9, update);
        assertThat(leaderboard.getPlayerRank(challenger)).isEqualTo(-1);
        clock.advanceTicksFor(2, update);
        WorkerTicks.finish(server, () -> leaderboard.getPlayerRank(challenger) == 1);
        assertThat(leaderboard.getPlayerRank(challenger)).isEqualTo(1);
        clock.advanceTicksFor(16, interest);
        assertThat(economy.getBank(uuid)).isEqualTo(1000);
        clock.advanceTicksFor(1, interest);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) == 1030);
        assertThat(economy.getBank(uuid)).isEqualTo(1030);

        clock.advanceTicksFor(3, interest);
        reload(server, 1);
        clock.advanceTicksFor(14, interest);
        assertThat(economy.getBank(uuid)).isEqualTo(1030);
        clock.advanceTicksFor(1, interest);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) == 1060.9);
        assertThat(economy.getBank(uuid)).isEqualTo(1060.9);

        assertThat(economy.setBank(uuid, 10000)).isTrue();
        verifyInterestSwitch(server, uuid, clock, interest);
        var accounts = module.getDataOperator(PlayerAccountEntity.class);
        UltiEconomy.getPluginManager().unregister(module);
        clock.advanceTicksFor(20, interest);
        assertThat(accounts.query().where("uuid").eq(uuid.toString()).first().getBank()).isEqualTo(10609);
    }

    private void reload(ServerMock server, int interval) throws Exception {
        var config = new File(module.getResourceFolderPath(), "config/config.yml");
        var document = YamlConfiguration.loadConfiguration(config);
        document.set("interest.interval", interval);
        document.save(config);
        assertThat(server.dispatchCommand(server.getConsoleSender(), "ul reload UltiTools-Economy")).isTrue();
        assertThat(module.getConfig(EconomyConfig.class).getInterestInterval()).isEqualTo(interval);
    }

    private void verifyInterestSwitch(ServerMock server, UUID uuid, TestTime clock, Scheduled interest) throws Exception {
        clock.advanceTicksFor(18, interest);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) == 10300);
        assertThat(economy.getBank(uuid)).isEqualTo(10300);
        reloadInterestSwitch(server, false);
        clock.advanceTicksFor(18, interest);
        assertThat(economy.getBank(uuid)).isEqualTo(10300);
        reloadInterestSwitch(server, true);
        clock.advanceTicksFor(19, interest);
        assertThat(economy.getBank(uuid)).isEqualTo(10300);
        clock.advanceTicksFor(1, interest);
        WorkerTicks.finish(server, () -> economy.getBank(uuid) == 10609);
        assertThat(economy.getBank(uuid)).isEqualTo(10609);
    }

    private void reloadInterestSwitch(ServerMock server, boolean enabled) throws Exception {
        var config = new File(module.getResourceFolderPath(), "config/config.yml");
        var document = YamlConfiguration.loadConfiguration(config);
        document.set("interest.enabled", enabled);
        document.save(config);
        assertThat(server.dispatchCommand(server.getConsoleSender(), "ul reload UltiTools-Economy")).isTrue();
        assertThat(module.getConfig(EconomyConfig.class).isInterestEnabled()).isEqualTo(enabled);
    }
}
