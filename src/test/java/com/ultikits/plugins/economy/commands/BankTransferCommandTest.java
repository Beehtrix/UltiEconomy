package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.text.MessageAssertions;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.text.Text;
import fixture.economy.vault.VaultPresenceFixture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class,
                key = "bank.max-balance", value = "10000"),
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class,
                key = "bank.min-deposit", value = "100"),
        @ConfigOverride(module = UltiEconomy.class, file = "config/currencies.yml", key = "currencies", value = """
                {coins: {display-name: Coins, symbol: '$', primary: true},
                 gems: {display-name: Gems, symbol: G, initial-cash: 0, bank-enabled: true,
                        min-deposit: 10, max-bank-balance: 1.7e+308}}
                """)
})
class BankTransferCommandTest {
    @Autowired
    private UltiEconomy module;
    @Autowired
    private EconomyService economy;
    @Autowired
    private DepositCommand deposit;
    @Autowired
    private WithdrawCommand withdraw;

    private PlayerMock player;
    private UUID wallet;

    @BeforeEach
    void setup(ServerMock server) {
        player = server.addPlayer();
        player.setOp(true);
        player.setLocale(Locale.SIMPLIFIED_CHINESE);
        wallet = player.getUniqueId();
        economy.getOrCreateAccount(wallet, player.getName());
        assertThat(economy.setCash(wallet, 750)).isTrue();
        assertThat(economy.setBank(wallet, 750)).isTrue();
        assertThat(economy.setCash(wallet, 750, "gems")).isTrue();
        assertThat(economy.setBank(wallet, 750, "gems")).isTrue();
        while (player.nextComponentMessage() != null) {
        }
    }

    @ParameterizedTest
    @CsvSource(value = {"deposit,, economy.deposit.success, $500.00, 250, 1250",
            "withdraw,, economy.withdraw.success, $500.00, 1250, 250",
            "deposit,gems, economy.deposit.success, G500.00, 250, 1250",
            "withdraw,gems, economy.withdraw.success, G500.00, 1250, 250"})
    void successfulTransferMovesExactlyTheRequestedAmount(String action, String currency, String reply,
                                                           String amount, double cash, double bank, ServerMock server) {
        send(server, action + " 500" + (currency == null ? "" : " " + currency));
        message(reply, Arg.component("amount", Component.text(amount)));
        balances(currency, cash, bank);
        balances(currency == null ? "gems" : null, 750, 750);
    }

    @ParameterizedTest
    @CsvSource({"abc, economy.error.invalid_amount", "0, economy.error.amount_not_positive",
            "100.000000000000001, economy.error.invalid_amount", "-10, economy.error.amount_not_positive"})
    void refusesInvalidAmountsInBothWallets(String amount, String reply, ServerMock server) {
        for (String command : new String[]{"deposit", "withdraw"}) {
            send(server, command + " " + amount);
            message(reply);
            send(server, command + " " + amount + " gems");
            message(reply);
        }
        balances(null, 750, 750);
        balances("gems", 750, 750);
    }

    @Test
    void minimumReplyGivesAnAcceptedCentAmount(ServerMock server) {
        module.getConfig(EconomyConfig.class).setMinDeposit(100.196);
        send(server, "deposit 100.19");
        message("economy.deposit.below_minimum", Arg.component("amount", Component.text("$100.20")));
        balances(null, 750, 750);
        send(server, "deposit 100.20");
        message("economy.deposit.success", Arg.component("amount", Component.text("$100.20")));
        balances(null, 649.80, 850.20);
    }

    @Test
    void rejectsBelowMinimumAndReportsConfiguredMinimum(ServerMock server) {
        send(server, "deposit 50");
        message("economy.deposit.below_minimum", Arg.component("amount", Component.text("$100.00")));
        balances(null, 750, 750);
    }

    @ParameterizedTest
    @ValueSource(strings = {"coins", "gems"})
    void overflowTakesPriorityOverBankCap(String currency, ServerMock server) {
        module.getConfig(EconomyConfig.class).setMaxBankBalance(1.7e308);
        assertThat(economy.setCash(wallet, 1e308, currency)).isTrue();
        assertThat(economy.setBank(wallet, 1e308, currency)).isTrue();
        send(server, "deposit 1e308" + (currency.equals("coins") ? "" : " gems"));
        message("economy.error.invalid_amount");
        balances(currency, 1e308, 1e308);
    }

    @ParameterizedTest
    @CsvSource({"deposit, coins, 1e20, 750", "deposit, gems, 1e20, 750",
            "deposit, coins, 750, 1e20", "deposit, gems, 750, 1e20",
            "withdraw, coins, 750, 1e20", "withdraw, gems, 750, 1e20",
            "withdraw, coins, 1e20, 750", "withdraw, gems, 1e20, 750",
            "deposit, coins, 1e18, 750", "withdraw, gems, 750, 1e18"})
    void rejectsRoundedBankMovement(String action, String currency, double cash, double bank, ServerMock server) {
        module.getConfig(EconomyConfig.class).setMaxBankBalance(1.7e308);
        assertThat(economy.setCash(wallet, cash, currency)).isTrue();
        assertThat(economy.setBank(wallet, bank, currency)).isTrue();
        send(server, action + " 101" + (currency.equals("coins") ? "" : " gems"));
        balances(currency, cash, bank);
        message("economy.error.invalid_amount");
    }

    @Test
    void reportsBankLimitForDecimalSumAboveCap(ServerMock server) {
        module.getConfig(EconomyConfig.class).setMaxBankBalance(1000);
        assertThat(economy.setCash(wallet, 500)).isTrue();
        assertThat(economy.setBank(wallet, 899.9300000000001)).isTrue();

        send(server, "deposit 100.07");

        balances(null, 500, 899.9300000000001);
        message("economy.deposit.bank_full");
    }

    @Test
    void refusesOverCapEvenWithEnoughCash(ServerMock server) {
        assertThat(economy.setCash(wallet, 5000)).isTrue();
        assertThat(economy.setBank(wallet, 8000)).isTrue();
        send(server, "deposit 5000");
        message("economy.deposit.bank_full");
        balances(null, 5000, 8000);
    }

    @ParameterizedTest
    @CsvSource({"deposit, economy.error.insufficient_balance", "withdraw, economy.error.insufficient_bank_balance"})
    void insufficientFundsLeaveBothWalletsAlone(String action, String reply, ServerMock server) {
        send(server, action + " 1000");
        message(reply);
        send(server, action + " 1000 gems");
        message(reply);
        balances(null, 750, 750);
        balances("gems", 750, 750);
    }

    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw"})
    void unknownCurrencyDoesNotCreateAnotherWallet(String action, ServerMock server) {
        var storage = module.getDataOperator(CurrencyBalanceEntity.class);
        var before = storage.getAll().size();
        send(server, action + " 100 rubies");
        message("economy.error.currency_not_found");
        assertThat(storage.getAll()).hasSize(before);
        balances(null, 750, 750);
        balances("gems", 750, 750);
    }

    @Test
    void handlersPassTheCanonicalIdToTheLedger() {
        deposit.onDepositCurrency(player, "100", " gems ");
        message("economy.deposit.success", Arg.component("amount", Component.text("G100.00")));
        balances("gems", 650, 850);
        withdraw.onWithdrawCurrency(player, "100", " gems ");
        message("economy.withdraw.success", Arg.component("amount", Component.text("G100.00")));
        balances("gems", 750, 750);
        balances(null, 750, 750);
    }

    @Test
    void helpExplainsBothFormsOfEachCommand() {
        deposit.handleHelp(player);
        help("deposit");
        withdraw.handleHelp(player);
        help("withdraw");
    }

    private void help(String action) {
        var messages = module.getContext().getBean(Messages.class);
        new MessageAssertions(messages).assertMessage(player, messages.key("economy.help.header." + action));
        new MessageAssertions(messages).assertMessage(player, messages.key("economy.help.usage"),
                Arg.string("command", "/" + action + " <amount>"),
                Arg.text("description", Text.of(messages.key("economy.help." + action))));
        message("economy.help.usage", Arg.string("command", "/" + action + " <amount> <currency>"),
                Arg.text("description", Text.of(messages.key("economy.help." + action + "_currency"))));
    }

    private void balances(String currency, double cash, double bank) {
        assertThat(currency == null ? economy.getCash(wallet) : economy.getCash(wallet, currency)).isEqualTo(cash);
        assertThat(currency == null ? economy.getBank(wallet) : economy.getBank(wallet, currency)).isEqualTo(bank);
    }

    private void send(ServerMock server, String command) {
        assertThat(server.dispatchCommand(player, command)).isTrue();
    }

    private void message(String key, Arg... arguments) {
        var messages = module.getContext().getBean(Messages.class);
        new MessageAssertions(messages).assertMessage(player, messages.key(key), arguments);
        assertThat(player.nextComponentMessage()).isNull();
    }
}
