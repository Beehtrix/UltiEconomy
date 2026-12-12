package com.ultikits.plugins.economy.listener;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.vault.VaultEconomyProvider;
import com.ultikits.plugins.economy.service.EconomyTestWorld;
import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import fixture.economy.vault.VaultPresenceFixture;
import net.kyori.adventure.text.Component;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.player.PlayerJoinEvent;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = @ConfigOverride(
        module = UltiEconomy.class, file = "config/currencies.yml", key = "currencies",
        value = "{coins: {display-name: Coins, primary: true}, gems: {display-name: Gems, initial-cash: 5}}"))
class PlayerJoinListenerTest {
    @Autowired private UltiEconomy module;
    @Autowired private EconomyService economy;

    @Test
    void initialCashIsCreditedOnlyOncePerConfiguredWallet(ServerMock server) {
        var player = server.addPlayer();
        var uuid = player.getUniqueId();
        assertThat(economy.getAccount(uuid).getPlayerName()).isEqualTo(player.getName());
        assertThat(economy.getCash(uuid)).isEqualTo(1000);
        assertThat(economy.getCash(uuid, "gems")).isEqualTo(5);

        server.getPluginManager().callEvent(new PlayerJoinEvent(player, Component.empty()));

        assertThat(module.getDataOperator(PlayerAccountEntity.class).getAll().stream()
                .filter(row -> row.getUuid().equals(uuid.toString()))).singleElement().satisfies(row -> {
                    assertThat(row.getCash()).isEqualTo(1000);
                    assertThat(row.getBank()).isZero();
                });
        assertThat(module.getDataOperator(CurrencyBalanceEntity.class).getAll().stream()
                .filter(row -> row.getUuid().equals(uuid.toString()))).singleElement().satisfies(row -> {
                    assertThat(row.getCurrencyId()).isEqualTo("gems");
                    assertThat(row.getCash()).isEqualTo(5);
                });
        assertThat(economy.getCash(uuid, "coins")).isEqualTo(1000);
    }

    @Test
    void invalidStartingCashOnlyBlocksItsOwnWallet(ServerMock server) {
        var player = server.addPlayer();
        var world = EconomyTestWorld.relational();
        var yaml = new YamlConfiguration();
        yaml.set("currencies.coins.primary", true);
        yaml.set("currencies.gems.initial-cash", Double.NaN);
        yaml.set("currencies.tokens.initial-cash", 5.0);
        var currencies = new CurrencyManager(yaml);
        var service = EconomyFixtures.economy(world.plugin, world.accounts, world.config, world.balances, currencies);
        var listener = EconomyFixtures.join(service, currencies);

        listener.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));

        assertThat(service.hasAccount(player.getUniqueId())).isTrue();
        assertThat(service.hasBalance(player.getUniqueId(), "gems")).isFalse();
        assertThat(service.getCash(player.getUniqueId(), "tokens")).isEqualTo(5);
        verify(world.logger).error(contains("gems"));
    }

    @Test
    void invalidPrimaryStillAllowsNamedWallets(ServerMock server) {
        var player = server.addPlayer();
        var world = EconomyTestWorld.relational();
        world.config.setInitialCash(Double.NaN);
        var listener = EconomyFixtures.join(world.service, world.currencies);

        listener.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));

        assertThat(world.accounts.getAll()).isEmpty();
        assertThat(world.service.getCash(player.getUniqueId(), "gems")).isEqualTo(5);
        verify(world.logger).error(contains("coins"));
    }

    @Test
    void vaultRefusesInvalidStartingCash(ServerMock server) {
        var player = server.addPlayer();
        var world = EconomyTestWorld.relational();
        world.config.setInitialCash(Double.POSITIVE_INFINITY);
        var vault = new VaultEconomyProvider(world.service, world.config, world.plugin);

        assertThat(vault.createPlayerAccount(player)).isFalse();
        assertThat(world.accounts.getAll()).isEmpty();
    }

    @Test
    void absentCurrencyManagerStillCreatesOnlyThePrimaryAccount(ServerMock server) {
        var player = server.addPlayer();
        var world = EconomyTestWorld.relational();
        var legacyListener = EconomyFixtures.join(world.service, null);

        legacyListener.onPlayerJoin(new PlayerJoinEvent(player, Component.empty()));

        assertThat(world.account(player.getUniqueId()).getPlayerName()).isEqualTo(player.getName());
        assertThat(world.balances.getAll()).isEmpty();
    }
}
