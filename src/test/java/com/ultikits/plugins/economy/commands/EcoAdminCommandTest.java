package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.plugins.economy.i18n.CatalogueText;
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
                value = "{coins: {display-name: Coins, primary: true}, gems: {display-name: Gems, symbol: G, bank-enabled: true}}")
})
class EcoAdminCommandTest {
    @Autowired private UltiEconomy module;
    @Autowired private EcoAdminCommand admin;
    @Autowired private EconomyService economy;

    private PlayerMock sender;
    private PlayerMock target;
    private Messages messages;

    @BeforeEach
    void setUp(ServerMock server) {
        sender = server.addPlayer();
        target = server.addPlayer();
        sender.setOp(true);
        sender.setLocale(Locale.SIMPLIFIED_CHINESE);
        messages = module.getContext().getBean(Messages.class);
        assertThat(economy.setCash(target.getUniqueId(), 1000)).isTrue();
        assertThat(economy.setBank(target.getUniqueId(), 5000)).isTrue();
        assertThat(economy.setCash(target.getUniqueId(), 250, "gems")).isTrue();
        while (sender.nextComponentMessage() != null) {
        }
    }

    @ParameterizedTest
    @CsvSource({"give, 500, '', gave, '$500.00', 1500", "take, 300, '', took, '$300.00', 700",
            "set, 2000, '', set, '$2,000.00', 2000", "set, 0, '', set, '$0.00', 0",
            "give, 500, ' gems', gave, 'G500.00', 750", "take, 200, ' gems', took, 'G200.00', 50",
            "set, 1000, ' gems', set, 'G1,000.00', 1000"})
    void mutationsAffectOnlyTheSelectedWallet(String action, int amount, String suffix, String key,
                                              String formatted, double expected, ServerMock server) {
        dispatch(server, action + " " + target.getName() + " " + amount + suffix);

        reply("economy.admin." + key, name(), amount(formatted));
        assertCash(suffix.isEmpty() ? expected : 1000, suffix.isEmpty() ? 250 : expected);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void checkShowsAllBalancesInTheSelectedWallet(boolean primary, ServerMock server) {
        dispatch(server, "check " + target.getName() + (primary ? "" : " gems"));

        if (primary) {
            message("economy.admin.header", name());
        } else {
            message("economy.admin.header_currency", name(), Arg.string("currency", "gems"));
        }
        message("economy.admin.check_cash", name(), amount(primary ? "$1,000.00" : "G250.00"));
        message("economy.admin.check_bank", name(), amount(primary ? "$5,000.00" : "G0.00"));
        reply("economy.money.total", amount(primary ? "$6,000.00" : "G250.00"));
    }

    @ParameterizedTest
    @CsvSource({"give, abc, invalid_amount", "give, -1, invalid_amount", "set, -1, invalid_amount",
            "set, 100.000000000000001, invalid_amount", "take, 999999, insufficient_balance"})
    void refusesInvalidOrUnaffordableMutations(String action, String amount, String reason, ServerMock server) {
        dispatch(server, action + " " + target.getName() + " " + amount);

        reply("economy.error." + reason);
        assertCash(1000, 250);
    }

    @ParameterizedTest
    @ValueSource(strings = {"NaN", "1e309", "1e308"})
    void rejectsInvalidCredits(String amount, ServerMock server) {
        assertThat(economy.setCash(target.getUniqueId(), 1e308)).isTrue();
        dispatch(server, "give " + target.getName() + " " + amount);
        reply("economy.error.invalid_amount");
        assertCash(1e308, 250);
    }

    @Test
    void refusesAnUnknownPlayer(ServerMock server) {
        dispatch(server, "give NoSuchPlayer 100");
        reply("economy.error.player_not_found");
        assertCash(1000, 250);
    }

    @ParameterizedTest
    @ValueSource(strings = {"give", "set"})
    void aRefusedWriteDoesNotReportSuccess(String action, ServerMock server) {
        var storage = module.getDataOperator(PlayerAccountEntity.class);
        var account = economy.getAccount(target.getUniqueId());
        storage.delById(account.getId());

        dispatch(server, action + " " + target.getName() + " 100");

        reply("economy.error.operation_failed");
        assertThat(economy.getAccount(target.getUniqueId())).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"give", "take", "set", "check"})
    void unknownCurrencyOperationsDoNotMoveMoneyOrCreateWallets(String action, ServerMock server) {
        var storage = module.getDataOperator(CurrencyBalanceEntity.class);
        var count = storage.getAll().size();

        dispatch(server, action + " " + target.getName() + (action.equals("check") ? "" : " 200") + " bogus");

        reply("economy.error.currency_not_found");
        assertCash(1000, 250);
        assertThat(storage.getAll()).hasSize(count);
    }

    @Test
    void treasuryIsUsableEvenWhenTaxIsDisabled(ServerMock server) throws Exception {
        var storage = module.getDataOperator(TreasuryEntity.class);
        storage.insert(TreasuryEntity.builder().currencyId("coins").balance(750).build());
        storage.insert(TreasuryEntity.builder().currencyId("gems").balance(300).build());

        dispatch(server, "treasury");
        message("economy.treasury.balance", Arg.text("currency", Text.of(messages.key(EconomyConfig.CURRENCY_NAME_KEY))),
                amount("$750.00"));
        reply("economy.treasury.balance", Arg.component("currency", Component.text("Gems")), amount("G300.00"));

        dispatch(server, "treasury withdraw 999999");
        reply("economy.treasury.insufficient");
        dispatch(server, "treasury withdraw 500");
        reply("economy.treasury.withdrawn", amount("$500.00"));
        dispatch(server, "treasury withdraw 200 gems");
        reply("economy.treasury.withdrawn", amount("G200.00"));
        assertThat(storage.getAll()).extracting(TreasuryEntity::getBalance).containsExactlyInAnyOrder(250.0, 100.0);

        for (String code : new String[]{"en", "zh"}) {
            assertThat(CatalogueText.entries(code).keySet()).contains("economy.error.currency_not_found")
                    .doesNotContain("economy.error.tax_disabled");
        }
    }

    @Test
    void helpListsAllSixAdminOperations() {
        admin.handleHelp(sender);

        message("economy.help.header.admin");
        for (String usage : new String[]{"give <player> <amount> [currency]", "take <player> <amount> [currency]",
                "set <player> <amount> [currency]", "check <player> [currency]", "treasury",
                "treasury withdraw <amount> [currency]"}) {
            message("economy.help.command", Arg.string("command", "/eco " + usage));
        }
        assertThat(sender.nextComponentMessage()).isNull();
    }

    private void assertCash(double primary, double gems) {
        assertThat(economy.getCash(target.getUniqueId())).isEqualTo(primary);
        assertThat(economy.getCash(target.getUniqueId(), "gems")).isEqualTo(gems);
    }

    private void dispatch(ServerMock server, String arguments) {
        assertThat(server.dispatchCommand(sender, "eco " + arguments)).isTrue();
    }

    private void reply(String key, Arg... arguments) {
        message(key, arguments);
        assertThat(sender.nextComponentMessage()).isNull();
    }

    private void message(String key, Arg... arguments) {
        new MessageAssertions(messages).assertMessage(sender, messages.key(key), arguments);
    }

    private Arg name() {
        return Arg.string("player", target.getName());
    }

    private static Arg amount(String value) {
        return Arg.component("amount", Component.text(value));
    }
}
