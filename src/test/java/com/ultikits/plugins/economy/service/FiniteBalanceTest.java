package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.plugins.economy.testsupport.InMemoryDataOperator;
import com.ultikits.plugins.economy.testsupport.LiveEconomy;
import com.ultikits.plugins.economy.vault.VaultEconomyProvider;
import com.ultikits.ultitools.interfaces.impl.data.sqlite.SQLiteDataOperator;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteDataSource;

import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FiniteBalanceTest extends LiveEconomy {
    private final UUID id = UUID.randomUUID();
    private final EconomyTestWorld world = EconomyTestWorld.relational();

    @TempDir Path directory;

    private SQLiteDataOperator<PlayerAccountEntity> accounts() {
        var source = new SQLiteDataSource();
        source.setUrl("jdbc:sqlite:" + directory.resolve("accounts.db"));
        return new SQLiteDataOperator<>(source, PlayerAccountEntity.class);
    }

    @Test
    void finiteCreditsCanReachTheLargestDoubleButCannotOverflow() {
        var rows = accounts();
        var service = EconomyFixtures.economy(world.plugin, rows, world.config, world.balances, world.currencies);
        service.getOrCreateAccount(id, "Player");
        assertThat(service.setCash(id, Double.MAX_VALUE / 2)).isTrue();
        assertThat(service.addCash(id, Double.MAX_VALUE / 2)).isTrue();
        assertThat(service.addCash(id, Double.MAX_VALUE)).isFalse();
        assertThat(service.getCash(id)).isEqualTo(Double.MAX_VALUE);
        assertThat(rows.getAll()).singleElement().satisfies(row ->
                assertThat(row.getCash()).isEqualTo(Double.MAX_VALUE));
    }

    @Test
    void vaultRejectsInfinityAndOverflow() {
        var rows = accounts();
        var service = EconomyFixtures.economy(world.plugin, rows, world.config, world.balances, world.currencies);
        service.getOrCreateAccount(id, "Player");
        assertThat(service.setCash(id, 1e308)).isTrue();
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(id);
        var vault = new VaultEconomyProvider(service, world.config, world.plugin);
        for (double amount : new double[]{Double.POSITIVE_INFINITY, 1e308}) {
            var response = vault.depositPlayer(player, amount);
            assertThat(response.transactionSuccess()).isFalse();
            assertThat(response.errorMessage).contains("Invalid amount");
            assertThat(response.balance).isEqualTo(1e308);
            assertThat(response.amount).isZero();
            assertThat(rows.getAll().getFirst().getCash()).isEqualTo(1e308);
        }
    }

    @Test
    void vaultRejectsNaNWithdrawal() {
        world.seedAccount(id, "Player", 1000, 0);
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(id);
        var vault = new VaultEconomyProvider(world.service, world.config, world.plugin);
        var response = vault.withdrawPlayer(player, Double.NaN);
        assertThat(response.transactionSuccess()).isFalse();
        assertThat(response.amount).isZero();
        assertThat(response.balance).isEqualTo(1000);
        assertThat(world.service.getCash(id)).isEqualTo(1000);
    }

    @Test
    void namedBankRejectsBothInvalidInputsAndOverflowWithoutDebitingCash() {
        world.seedBalance(id, "gems", 1e308, 1e308);
        assertThat(world.service.setCash(id, Double.NaN, "gems")).isFalse();
        assertThat(world.service.depositToBank(id, 1e308, "gems")).isFalse();
        assertThat(world.balances.getAll()).singleElement().satisfies(row -> {
            assertThat(row.getCash()).isEqualTo(1e308);
            assertThat(row.getBank()).isEqualTo(1e308);
        });
    }

    @Test
    void overflowingReceiverRollsBackTheDebit() {
        UUID receiver = UUID.randomUUID();
        world.seedAccount(id, "Sender", 1e308, 0);
        world.seedAccount(receiver, "Receiver", 1e308, 0);
        assertThat(world.service.transfer(id, receiver, 1e308)).isFalse();
        assertThat(world.service.getCash(id)).isEqualTo(1e308);
        assertThat(world.service.getCash(receiver)).isEqualTo(1e308);
    }

    @Test
    void invalidStartingCashStoresOnlyTheDefault() {
        world.config.setInitialCash(Double.NaN);
        world.service.getOrCreateAccount(id, "Player");
        assertThat(world.accounts.getAll()).singleElement().satisfies(row -> {
            assertThat(row.getCash()).isEqualTo(1000);
            assertThat(row.getBank()).isZero();
        });
    }

    @Test
    void nonFiniteStartingCashBypassingConfigValidationCannotCreateARow() {
        var config = mock(EconomyConfig.class);
        when(config.getInitialCash()).thenReturn(Double.NaN);
        var service = EconomyFixtures.economy(world.plugin, world.accounts, config, world.balances, world.currencies);

        assertThatThrownBy(() -> service.getOrCreateAccount(id, "Player"))
                .isInstanceOf(EconomyService.InvalidInitialCashException.class)
                .hasMessageContainingAll("initial-cash", "coins", "NaN");
        assertThat(world.accounts.getAll()).isEmpty();
    }

    @Test
    void interestCannotOverflow() {
        world.seedAccount(id, "Player", 0, Double.MAX_VALUE);
        world.config.setInterestRate(0.1);
        world.config.setMaxInterest(-1);
        EconomyFixtures.interest(world.plugin, world.service, world.config, world.accounts,
                world.balances, world.currencies).distributeInterest();
        assertThat(world.account(id).getBank()).isEqualTo(Double.MAX_VALUE);
    }

    @Test
    void treasuryRejectsInvalidInsertsAndUpdates() throws Exception {
        var rows = InMemoryDataOperator.relational("treasury", TreasuryEntity.class, world.crash);
        var tax = new TaxService(world.config, rows);
        assertThat(tax.depositToTreasury(Double.POSITIVE_INFINITY, "coins")).isFalse();
        assertThat(rows.getAll()).isEmpty();
        assertThat(tax.depositToTreasury(1e308, "coins")).isTrue();
        assertThat(tax.depositToTreasury(1e308, "coins")).isFalse();
        assertThat(tax.withdrawFromTreasury(Double.NaN, "coins")).isFalse();
        assertThat(tax.getTreasuryBalance("coins")).isEqualTo(1e308);
    }
}
