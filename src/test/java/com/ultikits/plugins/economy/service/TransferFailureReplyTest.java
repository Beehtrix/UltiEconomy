package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.commands.PayCommand;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.i18n.CatalogueText;
import com.ultikits.plugins.economy.testsupport.LedgerOverride;
import com.ultikits.ultitools.abstracts.data.BaseDataEntity;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.exceptions.DataAccessException;
import com.ultikits.ultitools.exceptions.ErrorCode;
import com.ultikits.ultitools.interfaces.impl.data.json.SimpleJsonDataOperator;
import com.ultikits.ultitools.interfaces.impl.logger.PluginLogger;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.beans.BeanOverrides;
import com.ultikits.ultitools.testkit.beans.ConfigureTestBeans;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.text.MessageAssertions;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import fixture.economy.vault.VaultPresenceFixture;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockbukkit.mockbukkit.ServerMock;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** #45: command feedback after a real framework transaction rolled back, with no refund writes. */
@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = {
        @ConfigOverride(module = UltiEconomy.class, entity = EconomyConfig.class, key = "tax.enabled", value = "false"),
        @ConfigOverride(module = UltiEconomy.class, file = "config/currencies.yml", key = "currencies",
                value = "{coins: {display-name: Coins, primary: true}, gems: {display-name: Gems, symbol: G}}")
})
class TransferFailureReplyTest {
    @Autowired private UltiEconomy module;
    @Autowired private EconomyService ledger;
    @Autowired private PayCommand command;
    @TempDir Path directory;

    @ConfigureTestBeans
    static void installLedger(BeanOverrides beans) {
        LedgerOverride.install(beans);
    }

    @Test
    void receiptHasNoUnreachableRefundState() {
        assertThat(TransferReceipt.class.getDeclaredMethods()).extracting(java.lang.reflect.Method::getName)
                .doesNotContain("refundFailed", "isRefundFailed");
        assertThat(TransferReceipt.class.getDeclaredFields()).extracting(java.lang.reflect.Field::getName)
                .doesNotContain("refundFailed", "REFUND_FAILED");
    }

    static Stream<Arguments> transferCases() {
        List<Arguments> cases = new ArrayList<>();
        for (String form : new String[]{"primary", "coins", "gems"}) {
            for (String language : new String[]{"en", "zh"}) {
                for (String outcome : new String[]{"success", "insufficient", "inexact", "throw", "after", "removed", "unreadable", "busy"}) {
                    cases.add(Arguments.of(form, language, outcome));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}/{1}: {2}")
    @MethodSource("transferCases")
    void rolledBackCreditReportsOperationFailedOrBusy(String form, String language, String outcome, ServerMock server) throws Exception {
        SimpleJsonDataOperator<PlayerAccountEntity> accounts = spy(new SimpleJsonDataOperator<>(
                directory.resolve("accounts").toString(), PlayerAccountEntity.class));
        SimpleJsonDataOperator<CurrencyBalanceEntity> balances = spy(new SimpleJsonDataOperator<>(
                directory.resolve("balances").toString(), CurrencyBalanceEntity.class));
        var faultFixture = mock(UltiEconomy.class);
        CatalogueText.bind(faultFixture, "en");
        when(faultFixture.getLogger()).thenReturn(mock(PluginLogger.class));
        var service = spy(EconomyFixtures.economy(faultFixture, accounts, module.getConfig(EconomyConfig.class),
                balances, module.getCurrencyManager()));
        LedgerOverride.use(ledger, service);
        var steve = server.addPlayer();
        var alex = server.addPlayer();
        steve.setLocale(Locale.forLanguageTag(language));
        alex.setLocale(Locale.forLanguageTag(language));
        while (steve.nextComponentMessage() != null) {
        }
        while (alex.nextComponentMessage() != null) {
        }
        var sender = steve.getUniqueId();
        var target = alex.getUniqueId();
        assertThat(service.setCash(sender, 1000)).isTrue();
        assertThat(service.setCash(target, 0)).isTrue();
        assertThat(service.setCash(sender, 1000, "gems")).isTrue();
        assertThat(service.setCash(target, 0, "gems")).isTrue();
        TransferReceipt[] observed = {null};
        doAnswer(call -> observed[0] = (TransferReceipt) call.callRealMethod())
                .when(service).transferWithReceipt(eq(sender), eq(target), anyDouble());
        doAnswer(call -> observed[0] = (TransferReceipt) call.callRealMethod())
                .when(service).transferWithReceipt(eq(sender), eq(target), anyDouble(), anyString());
        boolean named = "gems".equals(form);
        int[] senderWrites = {0};
        if (named) intercept(balances, service.getBalance(target, "gems").getId(), outcome, senderWrites);
        else intercept(accounts, service.getAccount(target).getId(), outcome, senderWrites);
        boolean inexact = "inexact".equals(outcome);
        double amount = inexact ? 1e-15 : "insufficient".equals(outcome) ? 1001 : 100;
        if ("primary".equals(form)) command.onPay(steve, alex.getName(), String.valueOf(amount));
        else command.onPayWithCurrency(steve, alex.getName(), String.valueOf(amount), form);
        boolean success = "success".equals(outcome);
        boolean creditFailed = !success && !inexact && !"insufficient".equals(outcome);
        String formatted = "primary".equals(form) ? service.formatAmount(100) : service.formatAmount(100, form);
        // Assert persisted rollback before checking feedback, so RED demonstrates a message defect, not failed atomicity.
        assertThat(named ? service.getCash(sender, "gems") : service.getCash(sender)).isEqualTo(success ? 900 : 1000);
        assertThat(named ? service.getCash(target, "gems") : service.getCash(target)).isEqualTo(success ? 100 : 0);
        assertThat(senderWrites[0]).isEqualTo(inexact || "insufficient".equals(outcome) ? 0 : 1);
        var messages = module.getContext().getBean(Messages.class);
        var reply = new MessageAssertions(messages);
        if (success) {
            var rendered = Arg.component("amount", Component.text(formatted));
            reply.assertMessage(steve, messages.key("economy.pay.sent"), rendered, Arg.string("player", alex.getName()));
            reply.assertMessage(alex, messages.key("economy.pay.received"), Arg.string("player", steve.getName()), rendered);
        } else {
            String key = inexact ? "economy.error.invalid_amount"
                    : "busy".equals(outcome) ? "economy.error.busy"
                    : creditFailed ? "economy.error.operation_failed" : "economy.error.insufficient_balance";
            reply.assertMessage(steve, messages.key(key));
        }
        assertThat(steve.nextComponentMessage()).isNull();
        assertThat(alex.nextComponentMessage()).isNull();

        // The receipt records the failed phase without changing the transaction's rollback or success amounts.
        TransferReceipt receipt = observed[0];
        assertThat(receipt).isNotNull();
        assertThat(receipt.isSuccess()).isEqualTo(success);
        assertThat(receipt.isInexact()).isEqualTo(inexact);
        assertThat(receipt.isCreditFailed()).isEqualTo(creditFailed);
        assertThat(receipt.getCredited()).isEqualTo(success ? 100 : 0);
        assertThat(receipt.getTax()).isZero();
    }

    private static <T extends BaseDataEntity<String>> void intercept(SimpleJsonDataOperator<T> operator,
            String receiverId, String outcome, int[] senderWrites) {
        doAnswer(call -> {
            T row = call.getArgument(0);
            if (!receiverId.equals(row.getId())) {
                senderWrites[0]++;
                return call.callRealMethod();
            }
            if ("success".equals(outcome) || "insufficient".equals(outcome)) return call.callRealMethod();
            if ("busy".equals(outcome)) return false; // Lose each conditional attempt, retaining a readable row.
            if ("removed".equals(outcome)) {
                operator.delById(row.getId());
                return false;
            }
            if ("unreadable".equals(outcome)) throw new DataAccessException(ErrorCode.DATA_ENTITY_INVALID,
                    "Failed to access entity fields", new IllegalAccessException("unreadable cash"));
            if ("after".equals(outcome)) call.callRealMethod();
            throw new IllegalStateException("credit failed " + outcome);
        }).when(operator).updateIf(any(), any(WhereCondition[].class));
    }
}
