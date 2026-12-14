package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.plugins.economy.vault.VaultEconomyProvider;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.exceptions.ErrorCode;
import com.ultikits.ultitools.exceptions.DataAccessException;
import com.ultikits.plugins.economy.i18n.CatalogueText;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.interfaces.Query;
import com.ultikits.ultitools.interfaces.impl.logger.PluginLogger;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.StringReader;
import java.math.BigDecimal;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("EconomyServiceImpl Tests")
class EconomyServiceImplTest extends com.ultikits.plugins.economy.testsupport.LiveEconomy {

    @Mock private UltiToolsPlugin plugin;
    @Mock private DataOperator<PlayerAccountEntity> dataOperator;
    @Mock private DataOperator<CurrencyBalanceEntity> currencyDataOperator;
    @Mock private Query<PlayerAccountEntity> query;
    @Mock private Query<CurrencyBalanceEntity> currencyQuery;

    private EconomyConfig config;
    private CurrencyManager currencyManager;
    private EconomyServiceImpl service;

    private static final UUID PLAYER_UUID = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
    private static final UUID OTHER_UUID = UUID.fromString("660e8400-e29b-41d4-a716-446655440001");

    private static final String CURRENCIES_YAML =
            "currencies:\n" +
            "  coins:\n" +
            "    display-name: 'Coins'\n" +
            "    symbol: '$'\n" +
            "    initial-cash: 1000.0\n" +
            "    bank-enabled: true\n" +
            "    min-deposit: 100.0\n" +
            "    max-bank-balance: -1\n" +
            "    primary: true\n" +
            "  gold:\n" +
            "    display-name: 'Gold'\n" +
            "    symbol: 'Au'\n" +
            "    initial-cash: 0.0\n" +
            "    bank-enabled: true\n" +
            "    min-deposit: 100.0\n" +
            "    max-bank-balance: -1\n" +
            "    primary: false\n" +
            "  gems:\n" +
            "    display-name: 'Gems'\n" +
            "    symbol: 'G'\n" +
            "    initial-cash: 0.0\n" +
            "    bank-enabled: false\n" +
            "    primary: false\n";

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(dataOperator.transaction(any(java.util.concurrent.Callable.class))).thenCallRealMethod();
        lenient().when(currencyDataOperator.transaction(any(java.util.concurrent.Callable.class))).thenCallRealMethod();
        config = new EconomyConfig();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(CURRENCIES_YAML));
        currencyManager = new CurrencyManager(yaml);
        // Console lines come from the module's catalogue; answer from the real zh one.
        CatalogueText.bind(plugin, "zh");
        service = EconomyFixtures.economy(plugin, dataOperator, config, currencyDataOperator, currencyManager);
        // Every balance write is a conditional write, DataOperator#updateIf (UltiKits/UltiEconomy#41, #42): true is
        // "the row still held what was read and was written"; an unstubbed boolean on a mock is false.
        lenient().when(dataOperator.updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class))).thenReturn(true);
        lenient().when(currencyDataOperator.updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class))).thenReturn(true);
    }

    private void mockQueryReturns(UUID uuid, PlayerAccountEntity account) {
        when(dataOperator.query()).thenReturn(query);
        when(query.where("uuid")).thenReturn(query);
        when(query.eq(uuid.toString())).thenReturn(query);
        List<PlayerAccountEntity> results = account != null
                ? Collections.singletonList(account)
                : Collections.emptyList();
        when(query.list()).thenReturn(results);
    }

    private void mockCurrencyQueryReturns(UUID uuid, String currencyId, CurrencyBalanceEntity balance) {
        when(currencyDataOperator.query()).thenReturn(currencyQuery);
        when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
        when(currencyQuery.eq(uuid.toString())).thenReturn(currencyQuery);
        when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
        when(currencyQuery.eq(currencyId)).thenReturn(currencyQuery);
        List<CurrencyBalanceEntity> results = balance != null
                ? Collections.singletonList(balance)
                : Collections.emptyList();
        when(currencyQuery.list()).thenReturn(results);
    }

    private PlayerAccountEntity makeAccount(UUID uuid, String name, double cash, double bank) {
        return PlayerAccountEntity.builder()
                .uuid(uuid.toString())
                .playerName(name)
                .cash(cash)
                .bank(bank)
                .build();
    }

    @Test
    void displayNeverPromisesUnavailableCash() {
        config.setCurrencySymbol("$");
        for (double cash : new double[]{0.30 - 0.10, 0.196}) {
            var account = makeAccount(PLAYER_UUID, "Steve", cash, 0);
            mockQueryReturns(PLAYER_UUID, account);
            assertThat(service.formatAmount(cash)).isEqualTo("$0.19");
            assertThat(service.formatAmount(cash, "gems")).isEqualTo("G0.19");
            assertThat(service.formatAmount(cash, "unknown")).isEqualTo("0.19");
            assertThat(service.takeCash(PLAYER_UUID, 0.20)).isFalse();
            assertThat(service.takeCash(PLAYER_UUID, 0.19)).isTrue();
            assertThat(account.getCash()).isEqualTo(cash - 0.19);
        }
        assertThat(service.formatAmount(0.29)).isEqualTo("$0.29");
    }

    @Test
    void vaultWithdrawalReturnsWrittenBalanceWithoutRereading() {
        assertVaultChange(false, 80);
    }

    @Test
    void vaultDepositReturnsWrittenBalanceWithoutRereading() {
        assertVaultChange(true, 120);
    }

    private void assertVaultChange(boolean deposit, double expected) {
        var account = makeAccount(PLAYER_UUID, "Steve", 100, 0);
        mockQueryReturns(PLAYER_UUID, account);
        when(query.list()).thenReturn(List.of(account)).thenThrow(
                new DataAccessException(ErrorCode.DATA_OPERATION_FAILED, "Read after write"));
        var player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(PLAYER_UUID);
        var vault = new VaultEconomyProvider(service, config, plugin);

        var result = deposit ? vault.depositPlayer(player, 20) : vault.withdrawPlayer(player, 20);

        assertThat(result.transactionSuccess()).isTrue();
        assertThat(result.balance).isEqualTo(expected);
        assertThat(account.getCash()).isEqualTo(expected);
        verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        verify(query).list();
    }

    @Nested
    @DisplayName("Account Operations")
    class AccountOps {

        @Test
        @DisplayName("getAccount returns existing account")
        void getAccountReturnsExisting() {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 500);
            mockQueryReturns(PLAYER_UUID, account);

            PlayerAccountEntity result = service.getAccount(PLAYER_UUID);
            assertThat(result).isNotNull();
            assertThat(result.getCash()).isEqualTo(1000.0);
        }

        @Test
        @DisplayName("getAccount returns null for non-existent")
        void getAccountReturnsNull() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.getAccount(PLAYER_UUID)).isNull();
        }

        @Test
        @DisplayName("hasAccount returns true when exists")
        void hasAccountTrue() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 0, 0));
            assertThat(service.hasAccount(PLAYER_UUID)).isTrue();
        }

        @Test
        @DisplayName("hasAccount returns false when not exists")
        void hasAccountFalse() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.hasAccount(PLAYER_UUID)).isFalse();
        }

        @Test
        @DisplayName("getOrCreateAccount creates new with initial cash")
        void getOrCreateCreatesNew() {
            mockQueryReturns(PLAYER_UUID, null);
            config.setInitialCash(500.0);

            PlayerAccountEntity result = service.getOrCreateAccount(PLAYER_UUID, "Steve");
            assertThat(result).isNotNull();
            assertThat(result.getCash()).isEqualTo(500.0);
            assertThat(result.getBank()).isEqualTo(0.0);
            verify(dataOperator).insert(any(PlayerAccountEntity.class));
        }

        @Test
        @DisplayName("getOrCreateAccount returns existing")
        void getOrCreateReturnsExisting() {
            PlayerAccountEntity existing = makeAccount(PLAYER_UUID, "Steve", 1000, 500);
            mockQueryReturns(PLAYER_UUID, existing);

            PlayerAccountEntity result = service.getOrCreateAccount(PLAYER_UUID, "Steve");
            assertThat(result.getCash()).isEqualTo(1000.0);
            verify(dataOperator, never()).insert(any());
        }
    }

    @Nested
    @DisplayName("Cash Operations")
    class CashOps {

        @Test
        @DisplayName("getCash returns balance")
        void getCash() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 750.5, 0));
            assertThat(service.getCash(PLAYER_UUID)).isEqualTo(750.5);
        }

        @Test
        @DisplayName("getCash returns 0 for non-existent")
        void getCashNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.getCash(PLAYER_UUID)).isEqualTo(0.0);
        }

        @Test
        @DisplayName("setCash updates balance")
        void setCash() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            mockQueryReturns(PLAYER_UUID, account);

            boolean result = service.setCash(PLAYER_UUID, 2000);
            assertThat(result).isTrue();
            assertThat(account.getCash()).isEqualTo(2000.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("setCash rejects negative")
        void setCashNegative() {
            assertThat(service.setCash(PLAYER_UUID, -100)).isFalse();
        }

        @Test
        @DisplayName("setCash fails for non-existent account")
        void setCashNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.setCash(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("addCash increases balance")
        void addCash() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.addCash(PLAYER_UUID, 500)).isTrue();
            assertThat(account.getCash()).isEqualTo(1500.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("addCash rejects zero or negative")
        void addCashInvalid() {
            assertThat(service.addCash(PLAYER_UUID, 0)).isFalse();
            assertThat(service.addCash(PLAYER_UUID, -10)).isFalse();
        }

        @Test
        @DisplayName("addCash fails for non-existent account")
        void addCashNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.addCash(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("takeCash decreases balance")
        void takeCash() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.takeCash(PLAYER_UUID, 300)).isTrue();
            assertThat(account.getCash()).isEqualTo(700.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeCash fails on insufficient funds")
        void takeCashInsufficient() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 100, 0));
            assertThat(service.takeCash(PLAYER_UUID, 500)).isFalse();
        }

        @Test
        @DisplayName("takeCash rejects zero or negative")
        void takeCashInvalid() {
            assertThat(service.takeCash(PLAYER_UUID, 0)).isFalse();
            assertThat(service.takeCash(PLAYER_UUID, -10)).isFalse();
        }
    }

    @Nested
    @DisplayName("Bank Operations")
    class BankOps {

        @Test
        @DisplayName("getBank returns balance")
        void getBank() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 0, 2500));
            assertThat(service.getBank(PLAYER_UUID)).isEqualTo(2500.0);
        }

        @Test
        @DisplayName("getBank returns 0 for non-existent")
        void getBankNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.getBank(PLAYER_UUID)).isEqualTo(0.0);
        }

        @Test
        @DisplayName("setBank updates balance")
        void setBank() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 0, 500);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.setBank(PLAYER_UUID, 1000)).isTrue();
            assertThat(account.getBank()).isEqualTo(1000.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("setBank rejects negative")
        void setBankNegative() {
            assertThat(service.setBank(PLAYER_UUID, -100)).isFalse();
        }

        @Test
        @DisplayName("addBank increases balance")
        void addBank() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 0, 500);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.addBank(PLAYER_UUID, 200)).isTrue();
            assertThat(account.getBank()).isEqualTo(700.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeBank decreases balance")
        void takeBank() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 0, 500);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.takeBank(PLAYER_UUID, 200)).isTrue();
            assertThat(account.getBank()).isEqualTo(300.0);
            verify(dataOperator).updateIf(eq(account), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeBank fails on insufficient funds")
        void takeBankInsufficient() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 0, 50));
            assertThat(service.takeBank(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("depositToBank moves cash to bank")
        void depositToBank() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 500);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.depositToBank(PLAYER_UUID, 300)).isTrue();
            assertThat(account.getCash()).isEqualTo(700.0);
            assertThat(account.getBank()).isEqualTo(800.0);
        }

        @Test
        @DisplayName("depositToBank fails on insufficient cash")
        void depositToBankInsufficient() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 50, 0));
            assertThat(service.depositToBank(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("depositToBank enforces minimum deposit")
        void depositToBankMinimum() {
            config.setMinDeposit(100.0);
            assertThat(service.depositToBank(PLAYER_UUID, 50)).isFalse();
        }

        @Test
        @DisplayName("depositToBank enforces max bank balance")
        void depositToBankMaxBalance() {
            config.setMaxBankBalance(1000.0);
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 5000, 900));
            assertThat(service.depositToBank(PLAYER_UUID, 200)).isFalse();
        }

        @Test
        @DisplayName("depositToBank allows unlimited when max is -1")
        void depositToBankUnlimited() throws Exception {
            config.setMaxBankBalance(-1);
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000000, 999999);
            mockQueryReturns(PLAYER_UUID, account);
            assertThat(service.depositToBank(PLAYER_UUID, 500)).isTrue();
        }

        @Test
        @DisplayName("withdrawFromBank moves bank to cash")
        void withdrawFromBank() throws Exception {
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 100, 500);
            mockQueryReturns(PLAYER_UUID, account);

            assertThat(service.withdrawFromBank(PLAYER_UUID, 200)).isTrue();
            assertThat(account.getCash()).isEqualTo(300.0);
            assertThat(account.getBank()).isEqualTo(300.0);
        }

        @Test
        @DisplayName("withdrawFromBank fails on insufficient bank")
        void withdrawInsufficient() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 0, 50));
            assertThat(service.withdrawFromBank(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("withdrawFromBank rejects zero or negative")
        void withdrawInvalid() {
            assertThat(service.withdrawFromBank(PLAYER_UUID, 0)).isFalse();
            assertThat(service.withdrawFromBank(PLAYER_UUID, -10)).isFalse();
        }

        @Test
        @DisplayName("setBank fails for non-existent account")
        void setBankNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.setBank(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("addBank rejects zero or negative")
        void addBankInvalid() {
            assertThat(service.addBank(PLAYER_UUID, 0)).isFalse();
            assertThat(service.addBank(PLAYER_UUID, -10)).isFalse();
        }

        @Test
        @DisplayName("addBank fails for non-existent account")
        void addBankNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.addBank(PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("takeBank rejects zero or negative")
        void takeBankInvalid() {
            assertThat(service.takeBank(PLAYER_UUID, 0)).isFalse();
            assertThat(service.takeBank(PLAYER_UUID, -10)).isFalse();
        }

        @Test
        @DisplayName("depositToBank rejects zero or negative")
        void depositToBankInvalid() {
            assertThat(service.depositToBank(PLAYER_UUID, 0)).isFalse();
            assertThat(service.depositToBank(PLAYER_UUID, -10)).isFalse();
        }
    }

    @Nested
    @DisplayName("Transfer Operations")
    class TransferOps {

        @Test
        @DisplayName("transfer moves cash between players")
        void transferSuccess() throws Exception {
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 200, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 300)).isTrue();
            assertThat(sender.getCash()).isEqualTo(700.0);
            assertThat(receiver.getCash()).isEqualTo(500.0);
        }

        @Test
        @DisplayName("transfer fails on insufficient funds")
        void transferInsufficient() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 100, 0));
            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 500)).isFalse();
        }

        @Test
        @DisplayName("transfer rejects zero or negative")
        void transferInvalid() {
            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 0)).isFalse();
            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, -50)).isFalse();
        }

        @Test
        @DisplayName("transfer rejects self-transfer")
        void transferSelf() {
            assertThat(service.transfer(PLAYER_UUID, PLAYER_UUID, 100)).isFalse();
        }

        @Test
        @DisplayName("transfer fails when receiver not found")
        void transferReceiverNotFound() {
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.emptyList());

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 300)).isFalse();
        }

        @Test
        @DisplayName("transfer applies transaction tax when TaxService present")
        void transferWithTax() throws Exception {
            TaxService taxService = mock(TaxService.class);
            when(taxService.calculateTransactionTax(BigDecimal.valueOf(100.0))).thenReturn(BigDecimal.valueOf(5));
            service.setTaxService(taxService);

            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 0, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 100);
            assertThat(result).isTrue();
            assertThat(sender.getCash()).isEqualTo(900.0);
            assertThat(receiver.getCash()).isEqualTo(95.0);
            verify(taxService).depositToTreasury(5.0, "coins");
        }

        @Test
        @DisplayName("transfer with currency applies transaction tax")
        void transferWithCurrencyTax() throws Exception {
            TaxService taxService = mock(TaxService.class);
            when(taxService.calculateTransactionTax(BigDecimal.valueOf(200.0))).thenReturn(BigDecimal.valueOf(10));
            service.setTaxService(taxService);

            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems");
            assertThat(result).isTrue();
            assertThat(sender.getCash()).isEqualTo(300.0);
            assertThat(receiver.getCash()).isEqualTo(290.0);
            verify(taxService).depositToTreasury(10.0, "gems");
        }

        @Test
        @DisplayName("transfer rolls back the sender's cash when persisting the sender's update fails")
        void transferRollsBackWhenSenderUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 200, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("sender persist failed"))).when(dataOperator).updateIf(eq(sender), any(WhereCondition[].class));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 300);

            assertThat(result).isFalse();
            assertThat(sender.getCash()).isEqualTo(1000.0);
            verify(dataOperator, never()).updateIf(eq(receiver), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("transfer rolls back both balances when persisting the receiver's update fails")
        void transferRollsBackWhenReceiverUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 200, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
            doReturn(true).when(dataOperator).updateIf(eq(sender), any(WhereCondition[].class));
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("receiver persist failed"))).when(dataOperator).updateIf(eq(receiver), any(WhereCondition[].class));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 300);

            assertThat(result).isFalse();
            // The transaction owns rollback; detached mock entities are not the stored state.
            verify(dataOperator, times(1)).updateIf(eq(sender), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("transfer still succeeds when the tax treasury deposit itself fails")
        void transferIgnoresTaxDepositFailure() throws Exception {
            TaxService taxService = mock(TaxService.class);
            when(taxService.calculateTransactionTax(BigDecimal.valueOf(100.0))).thenReturn(BigDecimal.valueOf(5));
            doThrow(new IllegalAccessException("treasury closed")).when(taxService).depositToTreasury(anyDouble(), anyString());
            service.setTaxService(taxService);

            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 0, 0);

            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 100);

            assertThat(result).isTrue();
            assertThat(sender.getCash()).isEqualTo(900.0);
            assertThat(receiver.getCash()).isEqualTo(95.0);
        }

        @Test
        @DisplayName("transfer with currencyId fails when receiver's currency balance is not found")
        void transferWithCurrencyReceiverNotFound() {
            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.emptyList());

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("transfer with currencyId rolls back the sender's balance when persisting the sender's update fails")
        void transferWithCurrencyRollsBackWhenSenderUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("sender persist failed"))).when(currencyDataOperator).updateIf(eq(sender), any(WhereCondition[].class));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems");

            assertThat(result).isFalse();
            assertThat(sender.getCash()).isEqualTo(500.0);
            verify(currencyDataOperator, never()).updateIf(eq(receiver), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("transfer with currencyId rolls back both balances when persisting the receiver's update fails")
        void transferWithCurrencyRollsBackWhenReceiverUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
            doReturn(true).when(currencyDataOperator).updateIf(eq(sender), any(WhereCondition[].class));
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("receiver persist failed"))).when(currencyDataOperator).updateIf(eq(receiver), any(WhereCondition[].class));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems");

            assertThat(result).isFalse();
            // No compensating write; AtomicTransferTest asserts real persisted rollback.
            verify(currencyDataOperator, times(1)).updateIf(eq(sender), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("transfer with currencyId still succeeds when the tax treasury deposit itself fails")
        void transferWithCurrencyIgnoresTaxDepositFailure() throws Exception {
            TaxService taxService = mock(TaxService.class);
            when(taxService.calculateTransactionTax(BigDecimal.valueOf(200.0))).thenReturn(BigDecimal.valueOf(10));
            doThrow(new IllegalAccessException("treasury closed")).when(taxService).depositToTreasury(anyDouble(), anyString());
            service.setTaxService(taxService);

            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems");

            assertThat(result).isTrue();
            assertThat(sender.getCash()).isEqualTo(300.0);
            assertThat(receiver.getCash()).isEqualTo(290.0);
        }
    }

    @Nested
    @DisplayName("Format Operations")
    class FormatOps {

        @Test
        @DisplayName("formatAmount uses currency symbol")
        void formatAmount() {
            config.setCurrencySymbol("$");
            assertThat(service.formatAmount(1234.56)).isEqualTo("$1,234.56");
        }

        @Test
        @DisplayName("formatAmount handles zero")
        void formatZero() {
            config.setCurrencySymbol("$");
            assertThat(service.formatAmount(0)).isEqualTo("$0.00");
        }

        @Test
        @DisplayName("formatAmount handles large numbers")
        void formatLarge() {
            config.setCurrencySymbol("$");
            assertThat(service.formatAmount(1000000.0)).isEqualTo("$1,000,000.00");
        }
    }

    @Nested
    @DisplayName("Total Wealth")
    class WealthOps {

        @Test
        @DisplayName("getTotalWealth sums cash and bank")
        void getTotalWealth() {
            mockQueryReturns(PLAYER_UUID, makeAccount(PLAYER_UUID, "Steve", 1000, 2000));
            assertThat(service.getTotalWealth(PLAYER_UUID)).isEqualTo(3000.0);
        }

        @Test
        @DisplayName("getTotalWealth returns 0 for non-existent")
        void getTotalWealthNonExistent() {
            mockQueryReturns(PLAYER_UUID, null);
            assertThat(service.getTotalWealth(PLAYER_UUID)).isEqualTo(0.0);
        }
    }

    @Nested
    @DisplayName("Update Failure Handling")
    class UpdateFailures {

        @Test
        @DisplayName("setCash returns false on update exception")
        void setCashUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            mockQueryReturns(PLAYER_UUID, account);
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("test"))).when(dataOperator).updateIf(any(), any(WhereCondition[].class));
            assertThat(service.setCash(PLAYER_UUID, 2000)).isFalse();
            // The operator reads this line in the server's language (zh here).
            verify(logger).error(String.format(zhText("economy.log.account_update_failed"), "test"));
        }
    }

    @Nested
    @DisplayName("Multi-Currency Operations")
    class MultiCurrencyOps {

        @Test
        @DisplayName("getCash with currencyId queries correct currency")
        void getCashWithCurrency() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString())
                    .currencyId("gems")
                    .cash(250.0)
                    .bank(0.0)
                    .build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);

            assertThat(service.getCash(PLAYER_UUID, "gems")).isEqualTo(250.0);
        }

        @Test
        @DisplayName("getCash returns 0 for non-existent balance")
        void getCashNonExistent() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);
            assertThat(service.getCash(PLAYER_UUID, "gems")).isEqualTo(0.0);
        }

        @Test
        @DisplayName("getBank with currencyId queries correct currency")
        void getBankWithCurrency() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString())
                    .currencyId("gold")
                    .cash(100.0)
                    .bank(500.0)
                    .build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.getBank(PLAYER_UUID, "gold")).isEqualTo(500.0);
        }

        @Test
        @DisplayName("transfer with currencyId moves correct currency")
        void transferWithCurrency() throws Exception {
            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();

            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));

            boolean result = service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems");
            assertThat(result).isTrue();
            assertThat(sender.getCash()).isEqualTo(300.0);
            assertThat(receiver.getCash()).isEqualTo(300.0);
        }

        @Test
        @DisplayName("getOrCreateBalance creates new balance for new currency")
        void getOrCreateNew() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);

            CurrencyBalanceEntity result = service.getOrCreateBalance(PLAYER_UUID, "Steve", "gems");
            assertThat(result).isNotNull();
            assertThat(result.getCurrencyId()).isEqualTo("gems");
            verify(currencyDataOperator).insert(any(CurrencyBalanceEntity.class));
        }

        @Test
        @DisplayName("getOrCreateBalance returns existing balance")
        void getOrCreateExisting() {
            CurrencyBalanceEntity existing = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(250.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", existing);

            CurrencyBalanceEntity result = service.getOrCreateBalance(PLAYER_UUID, "Steve", "gems");
            assertThat(result.getCash()).isEqualTo(250.0);
            verify(currencyDataOperator, never()).insert(any());
        }

        @Test
        @DisplayName("hasBalance checks existence for currency")
        void hasBalance() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").build());
            assertThat(service.hasBalance(PLAYER_UUID, "gems")).isTrue();
        }

        @Test
        @DisplayName("getTotalWealth with currencyId")
        void getTotalWealthCurrency() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(300.0).bank(700.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.getTotalWealth(PLAYER_UUID, "gold")).isEqualTo(1000.0);
        }

        @Test
        @DisplayName("formatAmount with currencyId uses currency symbol")
        void formatWithCurrency() {
            assertThat(service.formatAmount(1234.56, "gems")).isEqualTo("G1,234.56");
        }

        @Test
        @DisplayName("formatAmount with unknown currency falls back")
        void formatWithUnknown() {
            assertThat(service.formatAmount(100.0, "unknown")).isEqualTo("100.00");
        }

        @Test
        @DisplayName("getPrimaryCurrencyId returns primary")
        void getPrimaryId() {
            assertThat(service.getPrimaryCurrencyId()).isEqualTo("coins");
        }

        @Test
        @DisplayName("setCash with currencyId updates balance")
        void setCashWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);

            assertThat(service.setCash(PLAYER_UUID, 500.0, "gems")).isTrue();
            assertThat(balance.getCash()).isEqualTo(500.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("addCash with currencyId increases balance")
        void addCashWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);

            assertThat(service.addCash(PLAYER_UUID, 200.0, "gems")).isTrue();
            assertThat(balance.getCash()).isEqualTo(300.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeCash with currencyId decreases balance")
        void takeCashWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);

            assertThat(service.takeCash(PLAYER_UUID, 200.0, "gems")).isTrue();
            assertThat(balance.getCash()).isEqualTo(300.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeCash with currencyId fails on insufficient funds")
        void takeCashInsufficientCurrency() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(50.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);

            assertThat(service.takeCash(PLAYER_UUID, 200.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("depositToBank with currencyId")
        void depositToBankCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(1000.0).bank(500.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.depositToBank(PLAYER_UUID, 300.0, "gold")).isTrue();
            assertThat(balance.getCash()).isEqualTo(700.0);
            assertThat(balance.getBank()).isEqualTo(800.0);
        }

        @Test
        @DisplayName("withdrawFromBank with currencyId")
        void withdrawFromBankCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(500.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.withdrawFromBank(PLAYER_UUID, 200.0, "gold")).isTrue();
            assertThat(balance.getCash()).isEqualTo(300.0);
            assertThat(balance.getBank()).isEqualTo(300.0);
        }

        @Test
        @DisplayName("setBank with currencyId updates bank balance")
        void setBankWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(200.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.setBank(PLAYER_UUID, 800.0, "gold")).isTrue();
            assertThat(balance.getBank()).isEqualTo(800.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("addBank with currencyId increases bank balance")
        void addBankWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(300.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.addBank(PLAYER_UUID, 200.0, "gold")).isTrue();
            assertThat(balance.getBank()).isEqualTo(500.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeBank with currencyId decreases bank balance")
        void takeBankWithCurrency() throws Exception {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(500.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.takeBank(PLAYER_UUID, 200.0, "gold")).isTrue();
            assertThat(balance.getBank()).isEqualTo(300.0);
            verify(currencyDataOperator).updateIf(eq(balance), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("takeBank with currencyId fails on insufficient funds")
        void takeBankInsufficientCurrency() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(50.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.takeBank(PLAYER_UUID, 200.0, "gold")).isFalse();
        }

        @Test
        @DisplayName("depositToBank with currencyId fails on insufficient cash")
        void depositToBankCurrencyInsufficient() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(50.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.depositToBank(PLAYER_UUID, 200.0, "gold")).isFalse();
        }

        @Test
        @DisplayName("withdrawFromBank with currencyId fails on insufficient bank")
        void withdrawFromBankCurrencyInsufficient() {
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gold").cash(100.0).bank(50.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gold", balance);

            assertThat(service.withdrawFromBank(PLAYER_UUID, 200.0, "gold")).isFalse();
        }

        @Test
        @DisplayName("addCash for non-existent currency balance returns false")
        void addCashNonExistentCurrency() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);

            assertThat(service.addCash(PLAYER_UUID, 100.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("setCash for non-existent currency balance returns false")
        void setCashNonExistentCurrency() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);

            assertThat(service.setCash(PLAYER_UUID, 100.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("setCash with negative amount for currency returns false")
        void setCashNegativeCurrency() {
            assertThat(service.setCash(PLAYER_UUID, -50.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("transfer with currencyId fails on insufficient funds")
        void transferCurrencyInsufficient() {
            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(50.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", sender);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("transfer with currencyId rejects zero or negative")
        void transferCurrencyInvalid() {
            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 0, "gems")).isFalse();
            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, -50.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("transfer with currencyId rejects self-transfer")
        void transferCurrencySelf() {
            assertThat(service.transfer(PLAYER_UUID, PLAYER_UUID, 100.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("addCash with currencyId rejects zero or negative")
        void addCashCurrencyRejectsInvalid() {
            assertThat(service.addCash(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.addCash(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("takeCash with currencyId rejects zero or negative")
        void takeCashCurrencyRejectsInvalid() {
            assertThat(service.takeCash(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.takeCash(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("addBank with currencyId rejects zero or negative")
        void addBankCurrencyRejectsInvalid() {
            assertThat(service.addBank(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.addBank(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("addBank with currencyId fails for a non-existent currency balance")
        void addBankNonExistentCurrency() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);

            assertThat(service.addBank(PLAYER_UUID, 100.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("takeBank with currencyId rejects zero or negative")
        void takeBankCurrencyRejectsInvalid() {
            assertThat(service.takeBank(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.takeBank(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("setBank with currencyId rejects negative")
        void setBankCurrencyRejectsNegative() {
            assertThat(service.setBank(PLAYER_UUID, -50.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("setBank with currencyId fails for a non-existent currency balance")
        void setBankNonExistentCurrency() {
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);

            assertThat(service.setBank(PLAYER_UUID, 100.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("depositToBank with currencyId rejects zero or negative")
        void depositToBankCurrencyRejectsInvalid() {
            assertThat(service.depositToBank(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.depositToBank(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("withdrawFromBank with currencyId rejects zero or negative")
        void withdrawFromBankCurrencyRejectsInvalid() {
            assertThat(service.withdrawFromBank(PLAYER_UUID, 0, "gems")).isFalse();
            assertThat(service.withdrawFromBank(PLAYER_UUID, -10.0, "gems")).isFalse();
        }

        @Test
        @DisplayName("depositToBank with currencyId refuses a currency that has its bank disabled")
        void depositToBankCurrencyRejectsWhenBankDisabled() {
            // "gems" is defined with bank-enabled: false in CURRENCIES_YAML.
            boolean result = service.depositToBank(PLAYER_UUID, 50.0, "gems");

            assertThat(result).isFalse();
            verifyNoInteractions(currencyDataOperator);
        }

        @Test
        @DisplayName("depositToBank with currencyId refuses an amount below the currency's minimum deposit")
        void depositToBankCurrencyRejectsBelowMinDeposit() {
            // "gold" requires min-deposit: 100.0 in CURRENCIES_YAML.
            boolean result = service.depositToBank(PLAYER_UUID, 50.0, "gold");

            assertThat(result).isFalse();
            verifyNoInteractions(currencyDataOperator);
        }

        @Test
        @DisplayName("depositToBank with currencyId refuses a deposit that would exceed the currency's max bank balance")
        void depositToBankCurrencyRejectsAboveMaxBalance() {
            String cappedYaml =
                    "currencies:\n" +
                    "  coins:\n" +
                    "    primary: true\n" +
                    "  capped:\n" +
                    "    display-name: 'Capped'\n" +
                    "    symbol: 'C'\n" +
                    "    bank-enabled: true\n" +
                    "    min-deposit: 0.0\n" +
                    "    max-bank-balance: 1000.0\n" +
                    "    primary: false\n";
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(cappedYaml));
            CurrencyManager cappedManager = new CurrencyManager(yaml);
            EconomyServiceImpl cappedService =
                    EconomyFixtures.economy(plugin, dataOperator, config, currencyDataOperator, cappedManager);

            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("capped").cash(1000.0).bank(900.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "capped", balance);

            boolean result = cappedService.depositToBank(PLAYER_UUID, 200.0, "capped");

            assertThat(result).isFalse();
            assertThat(balance.getBank()).isEqualTo(900.0);
        }

        @Test
        @DisplayName("setCash with currencyId returns false when persisting the balance fails")
        void setCashCurrencyUpdateFails() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);

            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);
            doThrow(new DataAccessException(ErrorCode.DATA_ENTITY_INVALID, "Failed to access entity fields", new IllegalAccessException("test"))).when(currencyDataOperator).updateIf(any(), any(WhereCondition[].class));
            assertThat(service.setCash(PLAYER_UUID, 500.0, "gems")).isFalse();
            // The operator reads this line in the server's language (zh here).
            verify(logger).error(String.format(zhText("economy.log.balance_update_failed"), "test"));
        }

        /**
         * UltiKits/UltiEconomy#42 (row-count sweep, UltiKits/UltiTools-Reborn#558): a balance row another
         * writer removed between the read and the write matches no stored row; the conditional write
         * does not apply and the re-read finds nothing, and the change must fail exactly as a thrown write does.
         */
        @Test
        @DisplayName("setCash with currencyId returns false and logs when the stored balance row is gone (0 rows written) (UltiEconomy#42)")
        void setCashCurrencyRowGone() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);
            CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            mockCurrencyQueryReturns(PLAYER_UUID, "gems", balance);
            // The conditional write does not apply, and the re-read finds no row: it was removed.
            when(currencyQuery.list()).thenReturn(Collections.singletonList(balance), Collections.<CurrencyBalanceEntity>emptyList());
            when(currencyDataOperator.updateIf(eq(balance), any(WhereCondition[].class))).thenReturn(false);

            assertThat(service.setCash(PLAYER_UUID, 500.0, "gems")).isFalse();
            verify(logger).error(String.format(zhText("economy.log.balance_update_failed"), zhText("economy.log.row_gone")));
        }

        @Test
        @DisplayName("setCash returns false and logs when the stored account row is gone (0 rows written) (UltiEconomy#42)")
        void setCashAccountRowGone() throws Exception {
            PluginLogger logger = mock(PluginLogger.class);
            when(plugin.getLogger()).thenReturn(logger);
            PlayerAccountEntity account = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            mockQueryReturns(PLAYER_UUID, account);
            // The conditional write does not apply, and the re-read finds no row: it was removed.
            when(query.list()).thenReturn(Collections.singletonList(account), Collections.<PlayerAccountEntity>emptyList());
            when(dataOperator.updateIf(eq(account), any(WhereCondition[].class))).thenReturn(false);

            assertThat(service.setCash(PLAYER_UUID, 2000)).isFalse();
            verify(logger).error(String.format(zhText("economy.log.account_update_failed"), zhText("economy.log.row_gone")));
        }

        @Test
        @DisplayName("a transfer whose sender row is gone (0 rows written) is refused and credits nobody (UltiEconomy#42)")
        void transferSenderRowGone() throws Exception {
            when(plugin.getLogger()).thenReturn(mock(PluginLogger.class));
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 200, 0);
            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver))
                    .thenReturn(Collections.<PlayerAccountEntity>emptyList());
            when(dataOperator.updateIf(eq(sender), any(WhereCondition[].class))).thenReturn(false);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 300)).isFalse();
            assertThat(sender.getCash()).isEqualTo(1000.0);
            verify(dataOperator, never()).updateIf(eq(receiver), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("a transfer whose receiver row is gone (0 rows written) is refused and the sender's debit is written back (UltiEconomy#42)")
        void transferReceiverRowGone() throws Exception {
            when(plugin.getLogger()).thenReturn(mock(PluginLogger.class));
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 200, 0);
            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver))
                    .thenReturn(Collections.<PlayerAccountEntity>emptyList());
            when(dataOperator.updateIf(eq(receiver), any(WhereCondition[].class))).thenReturn(false);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 300)).isFalse();
            // The transaction owns rollback; detached mock entities are not the stored state.
            verify(dataOperator, times(1)).updateIf(eq(sender), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("getCurrencyManager exposes the manager the service was constructed with")
        void getCurrencyManagerReturnsConfiguredManager() {
            assertThat(service.getCurrencyManager()).isSameAs(currencyManager);
        }
    }

    /**
     * {@code tax.enabled} gates the transaction tax at both places a transfer applies it -- the
     * primary-currency and the per-currency {@code transfer} overloads (UltiKits/UltiEconomy#16).
     * These cases use a real {@link TaxService} over the same {@link EconomyConfig} the service
     * reads, so what is asserted is the money that actually moves, not a stubbed tax figure.
     */
    @Nested
    @DisplayName("Master tax switch at the transfer sites (UltiEconomy#16)")
    class TaxMasterSwitchAtTransferTests {

        @Mock private DataOperator<com.ultikits.plugins.economy.entity.TreasuryEntity> treasuryDataOperator;

        @BeforeEach
        void realTaxService() {
            config.setTransactionTaxEnabled(true);
            config.setTransactionTaxRate(0.05);
            lenient().when(treasuryDataOperator.query())
                    .thenReturn(new MockQuery<>(Collections.emptyList()));
            service.setTaxService(new TaxService(config, treasuryDataOperator));
        }

        @Test
        @DisplayName("tax.enabled: false -- the receiver gets the full amount and the treasury gets nothing")
        void masterOffTransfersUntaxed() throws Exception {
            config.setTaxEnabled(false);
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 0, 0);
            stubTwoAccounts(sender, receiver);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 100)).isTrue();

            assertThat(sender.getCash()).isEqualTo(900.0);
            assertThat(receiver.getCash()).isEqualTo(100.0);
            verify(treasuryDataOperator, never()).insert(any());
            verify(treasuryDataOperator, never()).updateIf(any(), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("tax.enabled: true -- the receiver gets the amount less 5% and the treasury gets the 5%")
        void masterOnTransfersTaxed() throws Exception {
            config.setTaxEnabled(true);
            PlayerAccountEntity sender = makeAccount(PLAYER_UUID, "Steve", 1000, 0);
            PlayerAccountEntity receiver = makeAccount(OTHER_UUID, "Alex", 0, 0);
            stubTwoAccounts(sender, receiver);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 100)).isTrue();

            assertThat(sender.getCash()).isEqualTo(900.0);
            assertThat(receiver.getCash()).isEqualTo(95.0);
            ArgumentCaptor<com.ultikits.plugins.economy.entity.TreasuryEntity> deposited =
                    ArgumentCaptor.forClass(com.ultikits.plugins.economy.entity.TreasuryEntity.class);
            verify(treasuryDataOperator).insert(deposited.capture());
            assertThat(deposited.getValue().getBalance()).isEqualTo(5.0);
        }

        @Test
        @DisplayName("tax.enabled: false -- a per-currency transfer is untaxed too")
        void masterOffTransfersCurrencyUntaxed() throws Exception {
            config.setTaxEnabled(false);
            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            stubTwoBalances(sender, receiver);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems")).isTrue();

            assertThat(sender.getCash()).isEqualTo(300.0);
            assertThat(receiver.getCash()).isEqualTo(300.0);
            verify(treasuryDataOperator, never()).insert(any());
            verify(treasuryDataOperator, never()).updateIf(any(), any(WhereCondition[].class));
        }

        @Test
        @DisplayName("tax.enabled: true -- a per-currency transfer is taxed at the same rate")
        void masterOnTransfersCurrencyTaxed() throws Exception {
            config.setTaxEnabled(true);
            CurrencyBalanceEntity sender = CurrencyBalanceEntity.builder()
                    .uuid(PLAYER_UUID.toString()).currencyId("gems").cash(500.0).bank(0.0).build();
            CurrencyBalanceEntity receiver = CurrencyBalanceEntity.builder()
                    .uuid(OTHER_UUID.toString()).currencyId("gems").cash(100.0).bank(0.0).build();
            stubTwoBalances(sender, receiver);

            assertThat(service.transfer(PLAYER_UUID, OTHER_UUID, 200.0, "gems")).isTrue();

            assertThat(sender.getCash()).isEqualTo(300.0);
            assertThat(receiver.getCash()).isEqualTo(290.0);
            verify(treasuryDataOperator).insert(any());
        }

        private void stubTwoAccounts(PlayerAccountEntity sender, PlayerAccountEntity receiver) {
            when(dataOperator.query()).thenReturn(query);
            when(query.where("uuid")).thenReturn(query);
            when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
            when(query.eq(OTHER_UUID.toString())).thenReturn(query);
            when(query.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
        }

        private void stubTwoBalances(CurrencyBalanceEntity sender, CurrencyBalanceEntity receiver) {
            when(currencyDataOperator.query()).thenReturn(currencyQuery);
            when(currencyQuery.where("uuid")).thenReturn(currencyQuery);
            when(currencyQuery.eq(PLAYER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.eq(OTHER_UUID.toString())).thenReturn(currencyQuery);
            when(currencyQuery.and("currency_id")).thenReturn(currencyQuery);
            when(currencyQuery.eq("gems")).thenReturn(currencyQuery);
            when(currencyQuery.list())
                    .thenReturn(Collections.singletonList(sender))
                    .thenReturn(Collections.singletonList(receiver));
        }
    }

    /** The zh text for {@code key}, or a marker naming the missing key. */
    private static String zhText(String key) {
        return CatalogueText.text("zh", key);
    }

    private <T extends com.ultikits.ultitools.abstracts.data.BaseDataEntity<String>>
    Map<String, T> enforcePrimaryKey(DataOperator<T> operator) {
        Map<String, T> rows = new HashMap<>();
        doAnswer(call -> {
            T row = call.getArgument(0);
            if (row.getId() == null) {
                row.setId(UUID.randomUUID().toString());
            }
            if (rows.putIfAbsent(row.getId(), row) != null) {
                throw new IllegalStateException("Duplicate key");
            }
            return null;
        }).when(operator).insert(any());
        return rows;
    }

    @Test
    void concurrentLegacyDuplicatesAreReportedWithoutCombiningCash() {
        PluginLogger logger = mock(PluginLogger.class);
        when(plugin.getLogger()).thenReturn(logger);
        var first = makeAccount(PLAYER_UUID, "First", 700, 0);
        var second = makeAccount(PLAYER_UUID, "Second", 1000, 0);
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        first.setId(firstId);
        second.setId(secondId);
        mockQueryReturns(PLAYER_UUID, first);
        when(query.list()).thenReturn(List.of(first, second));
        assertThat(service.getOrCreateAccount(PLAYER_UUID, "First")).isSameAs(first);
        assertThat(first.getCash()).isEqualTo(700);
        assertThat(second.getCash()).isEqualTo(1000);
        assertThat(first.getId()).isEqualTo(firstId);
        assertThat(second.getId()).isEqualTo(secondId);
        verify(logger).warn(contains(PLAYER_UUID.toString()));
        verify(dataOperator).query();
        verifyNoMoreInteractions(dataOperator);
    }

    @Test
    void concurrentAccountCreation() {
        mockQueryReturns(PLAYER_UUID, null);
        Map<String, PlayerAccountEntity> rows = enforcePrimaryKey(dataOperator);
        PlayerAccountEntity first = service.getOrCreateAccount(PLAYER_UUID, "First");
        first.setCash(700);
        when(query.list()).thenReturn(List.of(), List.of(first));
        assertThat(service.getOrCreateAccount(PLAYER_UUID, "Second")).isSameAs(first);
        assertThat(rows).hasSize(1);
    }

    @Test
    void concurrentCurrencyCreation() {
        mockCurrencyQueryReturns(PLAYER_UUID, "gold", null);
        enforcePrimaryKey(currencyDataOperator);
        CurrencyBalanceEntity first = service.getOrCreateBalance(PLAYER_UUID, "First", "gold");
        when(currencyQuery.list()).thenReturn(List.of(), List.of(first));
        assertThat(service.getOrCreateBalance(PLAYER_UUID, "Second", "gold")).isSameAs(first);
        mockCurrencyQueryReturns(PLAYER_UUID, "gems", null);
        assertThat(service.getOrCreateBalance(PLAYER_UUID, "First", "gems").getId())
                .isNotEqualTo(first.getId());
    }
}
