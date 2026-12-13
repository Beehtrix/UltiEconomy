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

import static org.assertj.core.api.Assertions.assertThat;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "tax.enabled", value = "false"),
        @ConfigOverride(module = UltiEconomy.class, file = "config/currencies.yml", key = "currencies",
                value = "{coins: {display-name: Coins, primary: true}, gems: {display-name: Gems, symbol: G}}")
})
class PayCommandTest {
    @Autowired private UltiEconomy module;
    @Autowired private PayCommand command;
    @Autowired private EconomyService economy;

    private Messages messages;
    private PlayerMock sender;
    private PlayerMock target;

    @BeforeEach
    void setUp(ServerMock server) {
        messages = module.getContext().getBean(Messages.class);
        sender = server.addPlayer();
        target = server.addPlayer();
        sender.setLocale(Locale.SIMPLIFIED_CHINESE);
        sender.setOp(true);
        while (sender.nextComponentMessage() != null) {
        }
        while (target.nextComponentMessage() != null) {
        }
    }

    @ParameterizedTest
    @CsvSource({"9007199254740993,invalid_amount", "100.000000000000001,invalid_amount",
            "abc,invalid_amount", "0,amount_not_positive", "-50,amount_not_positive"})
    void bothFormsRefuseInvalidAmounts(String amount, String key, ServerMock server) {
        setUpBalances();
        for (String suffix : new String[]{"", " gems"}) {
            dispatch(server, target.getName() + " " + amount + suffix);
            assertReply("economy.error." + key);
            assertThat(target.nextComponentMessage()).isNull();
            assertBalancesUnchanged();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " gems"})
    void bothFormsRefuseAnOfflineRecipient(String currency, ServerMock server) {
        dispatch(server, "Nobody 100" + currency);
        assertReply("economy.error.player_not_found");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " gems"})
    void bothFormsDistinguishSelfPaymentFromInvalidAmount(String currency, ServerMock server) {
        dispatch(server, sender.getName() + " 100" + currency);
        assertReply("economy.pay.self");
    }

    @Test
    void anUnknownCurrencyIsRefusedWithoutMovingMoney(ServerMock server) {
        setUpBalances();
        var storage = module.getDataOperator(CurrencyBalanceEntity.class);
        var count = storage.getAll().size();

        dispatch(server, target.getName() + " 100 rubies");

        assertReply("economy.error.currency_not_found");
        assertThat(target.nextComponentMessage()).isNull();
        assertThat(storage.getAll()).hasSize(count);
        assertBalancesUnchanged();
    }

    private void setUpBalances() {
        assertThat(economy.setCash(sender.getUniqueId(), 1000)).isTrue();
        assertThat(economy.setCash(target.getUniqueId(), 0)).isTrue();
        assertThat(economy.setCash(sender.getUniqueId(), 1000, "gems")).isTrue();
        assertThat(economy.setCash(target.getUniqueId(), 0, "gems")).isTrue();
    }

    private void assertBalancesUnchanged() {
        assertThat(economy.getCash(sender.getUniqueId())).isEqualTo(1000);
        assertThat(economy.getCash(target.getUniqueId())).isZero();
        assertThat(economy.getCash(sender.getUniqueId(), "gems")).isEqualTo(1000);
        assertThat(economy.getCash(target.getUniqueId(), "gems")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"coins, 500, '', '$500.00'", "gems, 300, ' gems', 'G300.00'"})
    void bothFormsReportTheAmountTransferredWithoutTax(String currency, int amount, String suffix,
                                                       String formatted, ServerMock server) {
        assertThat(economy.setCash(sender.getUniqueId(), 1000, currency)).isTrue();
        assertThat(economy.setCash(target.getUniqueId(), 0, currency)).isTrue();

        dispatch(server, target.getName() + " " + amount + suffix);

        assertReply("economy.pay.sent", Arg.component("amount", Component.text(formatted)), Arg.string("player", target.getName()));
        new MessageAssertions(messages).assertMessage(target, messages.key("economy.pay.received"),
                Arg.string("player", sender.getName()), Arg.component("amount", Component.text(formatted)));
        assertThat(target.nextComponentMessage()).isNull();
        assertThat(economy.getCash(sender.getUniqueId(), currency)).isEqualTo(1000 - amount);
        assertThat(economy.getCash(target.getUniqueId(), currency)).isEqualTo(amount);
    }

    @ParameterizedTest
    @CsvSource({"coins, ''", "gems, ' gems'"})
    void bothFormsRefuseUnaffordableTransfers(String currency, String suffix, ServerMock server) {
        assertThat(economy.setCash(sender.getUniqueId(), 1000, currency)).isTrue();
        assertThat(economy.setCash(target.getUniqueId(), 0, currency)).isTrue();

        dispatch(server, target.getName() + " 999999" + suffix);

        assertReply("economy.error.insufficient_balance");
        assertThat(target.nextComponentMessage()).isNull();
        assertThat(economy.getCash(sender.getUniqueId(), currency)).isEqualTo(1000);
        assertThat(economy.getCash(target.getUniqueId(), currency)).isZero();
    }

    @Test
    void helpListsBothCommandForms() {
        command.handleHelp(sender);

        var assertion = new MessageAssertions(messages);
        assertion.assertMessage(sender, messages.key("economy.help.header.pay"));
        assertion.assertMessage(sender, messages.key("economy.help.usage"),
                Arg.string("command", "/pay <player> <amount>"),
                Arg.text("description", Text.of(messages.key("economy.help.pay"))));
        assertReply("economy.help.usage", Arg.string("command", "/pay <player> <amount> <currency>"),
                Arg.text("description", Text.of(messages.key("economy.help.pay_currency"))));
    }

    private void dispatch(ServerMock server, String arguments) {
        assertThat(server.dispatchCommand(sender, "pay " + arguments)).isTrue();
    }

    private void assertReply(String key, Arg... arguments) {
        new MessageAssertions(messages).assertMessage(sender, messages.key(key), arguments);
        assertThat(sender.nextComponentMessage()).isNull();
    }
}
