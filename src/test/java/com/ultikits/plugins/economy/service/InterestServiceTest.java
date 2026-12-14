package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.plugins.economy.i18n.CatalogueText;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.testkit.text.MessageAssertions;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import net.kyori.adventure.text.Component;
import com.ultikits.ultitools.scheduling.Scheduler;
import com.ultikits.ultitools.scheduling.TaskContext;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.StringReader;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("InterestService")
@ExtendWith(MockitoExtension.class)
class InterestServiceTest extends com.ultikits.plugins.economy.testsupport.LiveEconomy {

    @Autowired private UltiEconomy module;
    @Mock private UltiToolsPlugin plugin;
    @Mock private EconomyService economyService;
    @Mock private DataOperator<PlayerAccountEntity> dataOperator;
    @Mock private DataOperator<CurrencyBalanceEntity> currencyDataOperator;

    private EconomyConfig config;
    private CurrencyManager currencyManager;
    private InterestService service;

    private final UUID playerOneId = UUID.randomUUID();
    private final UUID playerTwoId = UUID.randomUUID();

    private static final String CURRENCIES_YAML =
            "currencies:\n" +
            "  coins:\n" +
            "    display-name: 'Coins'\n" +
            "    symbol: '$'\n" +
            "    primary: true\n" +
            "    bank-enabled: true\n" +
            "  gems:\n" +
            "    display-name: 'Gems'\n" +
            "    symbol: 'G'\n" +
            "    primary: false\n" +
            "    bank-enabled: false\n" +
            "  silver:\n" +
            "    display-name: 'Silver'\n" +
            "    symbol: 'S'\n" +
            "    primary: false\n" +
            "    bank-enabled: true\n";

    @BeforeEach
    void setUp() {
        config = new EconomyConfig();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(CURRENCIES_YAML));
        currencyManager = new CurrencyManager(yaml);
        CatalogueText.bind(plugin, "zh");
        lenient().when(currencyDataOperator.getAll()).thenReturn(Collections.emptyList());
        // A payment writes conditionally, DataOperator#updateIf (UltiKits/UltiEconomy#40, #41): true is "the
        // row still held what was read and was written". An unstubbed boolean on a mock is false, so every
        // success path needs this, and a case about a vanished row overrides it for that row.
        lenient().when(dataOperator.updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class))).thenReturn(true);
        lenient().when(currencyDataOperator.updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class))).thenReturn(true);
        service = EconomyFixtures.interest(plugin, economyService, config, dataOperator, currencyDataOperator, currencyManager);
    }

    @Nested
    @DisplayName("calculateInterest")
    class CalculateInterestTests {

        @Test
        @DisplayName("calculates interest correctly")
        void basicCalculation() throws Exception {
            config.setInterestRate(0.03);
            Method method = InterestService.class.getDeclaredMethod("calculateInterest", double.class);
            method.setAccessible(true);
            double interest = (double) method.invoke(service, 10000.0);
            assertThat(interest).isEqualTo(300.0);
        }

        @Test
        @DisplayName("caps at maxInterest")
        void cappedInterest() throws Exception {
            config.setInterestRate(0.1);
            config.setMaxInterest(500.0);
            Method method = InterestService.class.getDeclaredMethod("calculateInterest", double.class);
            method.setAccessible(true);
            double interest = (double) method.invoke(service, 10000.0);
            assertThat(interest).isEqualTo(500.0);
        }

        @Test
        @DisplayName("zero bank returns zero interest")
        void zeroBankBalance() throws Exception {
            Method method = InterestService.class.getDeclaredMethod("calculateInterest", double.class);
            method.setAccessible(true);
            double interest = (double) method.invoke(service, 0.0);
            assertThat(interest).isEqualTo(0.0);
        }

        @Test
        @DisplayName("negative bank returns zero interest")
        void negativeBankBalance() throws Exception {
            Method method = InterestService.class.getDeclaredMethod("calculateInterest", double.class);
            method.setAccessible(true);
            double interest = (double) method.invoke(service, -100.0);
            assertThat(interest).isEqualTo(0.0);
        }

        @Test
        @DisplayName("unlimited maxInterest when set to -1")
        void unlimitedMaxInterest() throws Exception {
            config.setInterestRate(0.5);
            config.setMaxInterest(-1);
            Method method = InterestService.class.getDeclaredMethod("calculateInterest", double.class);
            method.setAccessible(true);
            double interest = (double) method.invoke(service, 100000.0);
            assertThat(interest).isEqualTo(50000.0);
        }
    }

    @Nested
    @DisplayName("distributeInterest")
    class DistributeTests {

        @Test
        @DisplayName("distributes interest to accounts with positive bank")
        void distributesToPositiveBank() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                PlayerAccountEntity account1 = PlayerAccountEntity.builder()
                        .uuid(playerOneId.toString())
                        .playerName("Player1")
                        .cash(100.0)
                        .bank(10000.0)
                        .build();

                when(dataOperator.getAll()).thenReturn(Collections.singletonList(account1));

                service.distributeInterest();

                // 10000 * 0.03 = 300
                assertPrimaryBankWritten(playerOneId, 10300.0);
            }
        }

        @Test
        @DisplayName("skips accounts with zero bank balance")
        void skipsZeroBank() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                PlayerAccountEntity account = PlayerAccountEntity.builder()
                        .uuid(playerOneId.toString())
                        .playerName("Player1")
                        .cash(5000.0)
                        .bank(0.0)
                        .build();

                when(dataOperator.getAll()).thenReturn(Collections.singletonList(account));

                service.distributeInterest();

                verify(dataOperator, never()).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
            }
        }

        @Test
        @DisplayName("caps interest at maxInterest config value")
        void capsInterest() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                config.setMaxInterest(500.0);
                config.setInterestRate(0.1);

                PlayerAccountEntity account = PlayerAccountEntity.builder()
                        .uuid(playerOneId.toString())
                        .playerName("Rich")
                        .cash(0.0)
                        .bank(100000.0)
                        .build();

                when(dataOperator.getAll()).thenReturn(Collections.singletonList(account));

                service.distributeInterest();

                // 100000 * 0.1 = 10000, capped at 500
                assertPrimaryBankWritten(playerOneId, 100500.0);
            }
        }

        @Test
        @DisplayName("notifies online players about interest")
        void notifiesOnlinePlayers(ServerMock server) {
            var player = player(server, playerOneId);
            when(economyService.formatAmount(300.0)).thenReturn("$300.00");
            when(dataOperator.getAll()).thenReturn(List.of(account(playerOneId, 10000.0)));

            service.distributeInterest();

            interestMessage(player, "$300.00");
        }

        @Test
        @DisplayName("handles multiple accounts")
        void multipleAccounts() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                PlayerAccountEntity account1 = PlayerAccountEntity.builder()
                        .uuid(playerOneId.toString())
                        .playerName("Player1")
                        .cash(0.0)
                        .bank(5000.0)
                        .build();
                PlayerAccountEntity account2 = PlayerAccountEntity.builder()
                        .uuid(playerTwoId.toString())
                        .playerName("Player2")
                        .cash(0.0)
                        .bank(20000.0)
                        .build();

                when(dataOperator.getAll()).thenReturn(Arrays.asList(account1, account2));

                service.distributeInterest();

                // 5000 * 0.03 = 150, 20000 * 0.03 = 600
                assertPrimaryBankWritten(playerOneId, 5150.0);
                assertPrimaryBankWritten(playerTwoId, 20600.0);
            }
        }

        @Test
        @DisplayName("handles empty account list")
        void emptyAccounts() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                when(dataOperator.getAll()).thenReturn(Collections.emptyList());

                service.distributeInterest();

                verify(dataOperator, never()).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
            }
        }
    }

    @Nested
    @DisplayName("Currency interest distribution")
    class CurrencyInterestTests {

        @Test
        @DisplayName("distributes interest for bank-enabled non-primary currency balances")
        void distributesToBankEnabledCurrencies() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                when(dataOperator.getAll()).thenReturn(Collections.emptyList());

                CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                        .uuid(playerOneId.toString())
                        .currencyId("silver")
                        .cash(100.0)
                        .bank(5000.0)
                        .build();
                when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(balance));

                service.distributeInterest();

                // 5000 * 0.03 = 150
                assertCurrencyBankWritten(playerOneId, "silver", 5150.0);
            }
        }

        @Test
        @DisplayName("skips currencies where bank is not enabled")
        void skipsBankDisabledCurrencies() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                when(dataOperator.getAll()).thenReturn(Collections.emptyList());

                CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                        .uuid(playerOneId.toString())
                        .currencyId("gems")
                        .cash(100.0)
                        .bank(5000.0)
                        .build();
                when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(balance));

                service.distributeInterest();

                verify(currencyDataOperator, never()).updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class));
            }
        }

        @Test
        @DisplayName("caps currency interest at maxInterest")
        void capsCurrencyInterest() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                when(dataOperator.getAll()).thenReturn(Collections.emptyList());

                config.setMaxInterest(200.0);
                config.setInterestRate(0.1);

                CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                        .uuid(playerOneId.toString())
                        .currencyId("silver")
                        .cash(0.0)
                        .bank(50000.0)
                        .build();
                when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(balance));

                service.distributeInterest();

                // 50000 * 0.1 = 5000, capped at 200
                assertCurrencyBankWritten(playerOneId, "silver", 50200.0);
            }
        }

        @Test
        @DisplayName("notifies online player about currency interest")
        void notifiesCurrencyInterest(ServerMock server) {
            var player = player(server, playerOneId);
            when(dataOperator.getAll()).thenReturn(Collections.emptyList());
            when(economyService.formatAmount(150.0, "silver")).thenReturn("$150.00");
            when(currencyDataOperator.getAll()).thenReturn(List.of(balance(playerOneId, "silver", 5000.0)));

            service.distributeInterest();

            silverInterestMessage(player, "$150.00");
        }

        @Test
        @DisplayName("skips currency balances with zero bank")
        void skipsZeroBankCurrency() throws Exception {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                when(dataOperator.getAll()).thenReturn(Collections.emptyList());

                CurrencyBalanceEntity balance = CurrencyBalanceEntity.builder()
                        .uuid(playerOneId.toString())
                        .currencyId("silver")
                        .cash(500.0)
                        .bank(0.0)
                        .build();
                when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(balance));

                service.distributeInterest();

                verify(currencyDataOperator, never()).updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class));
            }
        }

        @Test
        @DisplayName("distributeInterest skips per-currency interest entirely when the module has no currency data operator")
        void skipsPerCurrencyWhenOperatorAbsent() throws Exception {
            InterestService noCurrencyOpService = EconomyFixtures.interest(
                    plugin, economyService, config, dataOperator, null, currencyManager);

            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

                PlayerAccountEntity account = PlayerAccountEntity.builder()
                        .uuid(playerOneId.toString())
                        .playerName("Player1")
                        .cash(0.0)
                        .bank(10000.0)
                        .build();
                when(dataOperator.getAll()).thenReturn(Collections.singletonList(account));

                noCurrencyOpService.distributeInterest();

                // Primary interest still runs, but the per-currency loop is never reached.
                assertPrimaryBankWritten(playerOneId, 10300.0);
                verifyNoInteractions(currencyDataOperator);
            }
        }
    }

    /**
     * Interest is paid on a schedule the framework runs (UltiKits/UltiEconomy#15). Before 6.3.0
     * nothing scheduled {@link InterestService#distributeInterest()}, so no interest was ever paid
     * on any server whatever {@code interest.enabled} said.
     *
     * <p>The period and the first delay are both {@code interest.interval} seconds, bound through
     * the framework's config-bound {@code @Scheduled} (UltiKits/UltiTools-Reborn#531), so the first
     * payment comes one full interval after load. {@code interest.enabled} is read at every run, so
     * a {@code /ul reload} that flips it takes effect at the next payment.
     */
    @Nested
    @DisplayName("Scheduled payment (UltiEconomy#15)")
    class ScheduleTests {

        private final PlayerAccountEntity saver = PlayerAccountEntity.builder()
                .uuid(playerOneId.toString()).playerName("Saver").cash(0.0).bank(10000.0).build();

        @Test
        @DisplayName("interest.interval defaults to 1800 seconds")
        void defaultInterestInterval() {
            assertThat(com.ultikits.plugins.economy.config.ConfigEntryAccess.get(config, "interest.interval"))
                    .isEqualTo(1800);
        }

        @Test
        @DisplayName("interest.enabled: true -- a scheduled run pays interest")
        void enabledRunPays() throws Exception {
            config.setInterestEnabled(true);
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(saver));
            var scheduler = mock(Scheduler.class);
            var worker = mock(TaskContext.class);
            var global = mock(TaskContext.class);
            when(plugin.getContext().getBean(Scheduler.class)).thenReturn(scheduler);
            when(scheduler.async()).thenReturn(worker);
            when(scheduler.global()).thenReturn(global);
            var recipient = mock(org.bukkit.entity.Player.class);
            when(recipient.getUniqueId()).thenReturn(playerOneId);
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(recipient));
                service.payInterestIfEnabled();
            }
            verify(dataOperator, never()).getAll();
            service.payInterestIfEnabled();
            var job = ArgumentCaptor.forClass(Runnable.class);
            verify(worker).execute(job.capture());
            config.setInterestEnabled(false);
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                job.getValue().run();
                assertPrimaryBankWritten(playerOneId, 10300.0);
                bukkit.verifyNoInteractions();
                verify(global).execute(job.capture());
                job.getValue().run();
                bukkit.verify(() -> Bukkit.getPlayer(playerOneId));
            }
        }

        @Test
        @DisplayName("interest.enabled: false -- a scheduled run reads no account and pays nothing")
        void disabledRunDoesNothing() throws Exception {
            config.setInterestEnabled(false);
            lenient().when(dataOperator.getAll()).thenReturn(Collections.singletonList(saver));
            service.payInterestIfEnabled();

            verify(dataOperator, never()).getAll();
            verify(currencyDataOperator, never()).getAll();
            verifyNoInteractions(economyService);
        }

        @Test
        @DisplayName("the service is not conditional on interest.enabled, so turning it on by reload has something to run")
        void serviceExistsWhateverTheSwitchSaysAtBoot() throws Exception {
            assertThat(InterestService.class.isAnnotationPresent(
                    com.ultikits.ultitools.annotations.ConditionalOnConfig.class)).isFalse();
        }

        @Test
        @DisplayName("interest.enabled is declared false: paying interest creates money, so it is an operator's choice")
        void switchIsDeclaredOff() throws Exception {
            assertThat(new EconomyConfig().isInterestEnabled()).isFalse();
        }
    }

    /**
     * How a payment writes (found reviewing UltiKits/UltiEconomy#15). A payment runs on the main
     * thread, so it must credit the rows it already read instead of looking each one up again; it
     * must respect the bank caps a deposit respects; and it must tell a player about interest
     * only when the credit was actually written.
     */
    @Nested
    @DisplayName("Payment writes (UltiEconomy#15)")
    class PaymentWriteTests {

        @Test
        @DisplayName("credits the rows getAll() returned: no per-account query, no EconomyService round trip")
        void creditsTheRowsItReadWithoutQueryingAgain() throws Exception {
            PlayerAccountEntity a = account(playerOneId, 1000.0);
            PlayerAccountEntity b = account(playerTwoId, 2000.0);
            CurrencyBalanceEntity coins = balance(playerOneId, "silver", 3000.0);
            when(dataOperator.getAll()).thenReturn(Arrays.asList(a, b));
            when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(coins));

            runPayment();

            verify(dataOperator, times(1)).getAll();
            verify(dataOperator, never()).query();
            verify(currencyDataOperator, times(1)).getAll();
            verify(currencyDataOperator, never()).query();
            verify(economyService, never()).addBank(any(), anyDouble());
            verify(economyService, never()).addBank(any(), anyDouble(), anyString());
            verify(dataOperator).updateIf(eq(a), any(WhereCondition[].class));
            verify(dataOperator).updateIf(eq(b), any(WhereCondition[].class));
            verify(currencyDataOperator).updateIf(eq(coins), any(WhereCondition[].class));
            assertThat(a.getBank()).isCloseTo(1030.0, within(1e-6));
            assertThat(b.getBank()).isCloseTo(2060.0, within(1e-6));
            assertThat(coins.getBank()).isCloseTo(3090.0, within(1e-6));
        }

        @Test
        @DisplayName("bank.max-balance: a balance at the cap gets nothing and no message; one 100 below it gets exactly 100")
        void primaryInterestStopsAtTheBankCap(ServerMock server) throws Exception {
            config.setMaxBankBalance(100000.0);
            PlayerAccountEntity atCap = account(playerOneId, 100000.0);
            PlayerAccountEntity nearCap = account(playerTwoId, 99900.0);
            when(dataOperator.getAll()).thenReturn(Arrays.asList(atCap, nearCap));
            var online = player(server, playerOneId);
            service.distributeInterest();

            verify(dataOperator, never()).updateIf(eq(atCap), any(WhereCondition[].class));
            assertThat(atCap.getBank()).isEqualTo(100000.0);
            assertThat(online.nextComponentMessage()).isNull();
            verify(dataOperator).updateIf(eq(nearCap), any(WhereCondition[].class));
            assertThat(nearCap.getBank()).isCloseTo(100000.0, within(1e-6));
        }

        @Test
        @DisplayName("a currency's max-bank-balance caps that currency's interest the same way")
        void currencyInterestStopsAtThatCurrencysCap() throws Exception {
            CurrencyManager capped = new CurrencyManager(YamlConfiguration.loadConfiguration(new StringReader(
                    "currencies:\n"
                            + "  coins:\n    display-name: 'Coins'\n    symbol: '$'\n    primary: true\n"
                            + "  silver:\n    display-name: 'Silver'\n    symbol: 'S'\n    primary: false\n"
                            + "    bank-enabled: true\n    max-bank-balance: 1000.0\n")));
            InterestService cappedService = EconomyFixtures.interest(
                    plugin, economyService, config, dataOperator, currencyDataOperator, capped);
            CurrencyBalanceEntity atCap = balance(playerOneId, "silver", 1000.0);
            CurrencyBalanceEntity nearCap = balance(playerTwoId, "silver", 990.0);
            when(dataOperator.getAll()).thenReturn(Collections.emptyList());
            when(currencyDataOperator.getAll()).thenReturn(Arrays.asList(atCap, nearCap));

            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                cappedService.distributeInterest();
            }

            verify(currencyDataOperator, never()).updateIf(eq(atCap), any(WhereCondition[].class));
            assertThat(atCap.getBank()).isEqualTo(1000.0);
            verify(currencyDataOperator).updateIf(eq(nearCap), any(WhereCondition[].class));
            assertThat(nearCap.getBank()).isCloseTo(1000.0, within(1e-6));
        }

        @Test
        @DisplayName("Control: bank.max-balance -1 (unlimited) does not cap interest")
        void unlimitedBankCapDoesNotCap() throws Exception {
            config.setMaxBankBalance(-1);
            PlayerAccountEntity rich = account(playerOneId, 100000.0);
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(rich));

            runPayment();

            assertThat(rich.getBank()).isCloseTo(103000.0, within(1e-6));
        }

        @Test
        @DisplayName("a failed write sends no 'interest received' message, and the next account is still paid")
        void failedWriteIsNotAnnounced(ServerMock server) throws Exception {
            PlayerAccountEntity failing = account(playerOneId, 10000.0);
            PlayerAccountEntity next = account(playerTwoId, 10000.0);
            when(dataOperator.getAll()).thenReturn(Arrays.asList(failing, next));
            doThrow(new IllegalStateException("write failed")).when(dataOperator).updateIf(eq(failing), any(WhereCondition[].class));
            com.ultikits.ultitools.interfaces.impl.logger.PluginLogger logger =
                    mock(com.ultikits.ultitools.interfaces.impl.logger.PluginLogger.class);
            lenient().when(plugin.getLogger()).thenReturn(logger);
            var failingOwner = player(server, playerOneId);
            var nextOwner = player(server, playerTwoId);
            when(economyService.formatAmount(300.0)).thenReturn("$300.00");

            service.distributeInterest();

            assertThat(failingOwner.nextComponentMessage()).isNull();
            interestMessage(nextOwner, "$300.00");
            // The operator reads the failure in the server's language (zh here).
            verify(logger).error(String.format(CatalogueText.text("zh", "economy.log.interest_write_failed"),
                    "write failed"));
            assertThat(next.getBank()).isCloseTo(10300.0, within(1e-6));
        }

        /**
         * UltiKits/UltiEconomy#40 (UltiKits/UltiTools-Reborn#558): a balance row another writer removed
         * between the read and the write matches no stored row. The framework then writes nothing and
         * refuses the conditional write and the re-read by id finds nothing; the payment must take the same path a failed write takes
         * -- the failure logged with a reason saying the stored row is gone, the old balance restored in
         * memory, no "interest received" message -- and carry on with the next row.
         */
        @Test
        @DisplayName("an account row whose stored copy is gone (0 rows written) is not credited, not announced, and logged (UltiEconomy#40)")
        void vanishedAccountRowIsAFailedWrite(ServerMock server) throws Exception {
            PlayerAccountEntity gone = account(playerOneId, 10000.0);
            PlayerAccountEntity next = account(playerTwoId, 10000.0);
            when(dataOperator.getAll()).thenReturn(Arrays.asList(gone, next));
            when(dataOperator.updateIf(eq(gone), any(WhereCondition[].class))).thenReturn(false);
            com.ultikits.ultitools.interfaces.impl.logger.PluginLogger logger =
                    mock(com.ultikits.ultitools.interfaces.impl.logger.PluginLogger.class);
            lenient().when(plugin.getLogger()).thenReturn(logger);
            var goneOwner = player(server, playerOneId);
            var nextOwner = player(server, playerTwoId);
            when(economyService.formatAmount(300.0)).thenReturn("$300.00");

            service.distributeInterest();

            assertThat(gone.getBank()).as("the vanished row keeps its old balance in memory").isEqualTo(10000.0);
            assertThat(goneOwner.nextComponentMessage()).isNull();
            verify(logger).error(rowGoneFailureLine());
            interestMessage(nextOwner, "$300.00");
            assertThat(next.getBank()).isCloseTo(10300.0, within(1e-6));
        }

        @Test
        @DisplayName("a currency balance row whose stored copy is gone (0 rows written) is not credited, not announced, and logged (UltiEconomy#40)")
        void vanishedCurrencyRowIsAFailedWrite(ServerMock server) throws Exception {
            CurrencyBalanceEntity gone = balance(playerOneId, "silver", 1000.0);
            CurrencyBalanceEntity next = balance(playerTwoId, "silver", 1000.0);
            when(dataOperator.getAll()).thenReturn(Collections.emptyList());
            when(currencyDataOperator.getAll()).thenReturn(Arrays.asList(gone, next));
            when(currencyDataOperator.updateIf(eq(gone), any(WhereCondition[].class))).thenReturn(false);
            com.ultikits.ultitools.interfaces.impl.logger.PluginLogger logger =
                    mock(com.ultikits.ultitools.interfaces.impl.logger.PluginLogger.class);
            lenient().when(plugin.getLogger()).thenReturn(logger);
            var goneOwner = player(server, playerOneId);
            var nextOwner = player(server, playerTwoId);
            when(economyService.formatAmount(30.0, "silver")).thenReturn("S30.00");

            service.distributeInterest();

            assertThat(gone.getBank()).as("the vanished row keeps its old balance in memory").isEqualTo(1000.0);
            assertThat(goneOwner.nextComponentMessage()).isNull();
            verify(logger).error(rowGoneFailureLine());
            silverInterestMessage(nextOwner, "S30.00");
            assertThat(next.getBank()).isCloseTo(1030.0, within(1e-6));
        }

        /** The failure line for a vanished row, in the server's language (zh here), with the reason filled in. */
        private String rowGoneFailureLine() {
            String line = CatalogueText.text("zh", "economy.log.interest_write_failed");
            String reason = CatalogueText.text("zh", "economy.log.interest_row_gone");
            return String.format(line, reason);
        }

        /**
         * A negative rate is outside 0 to 1, so the module uses the default instead (UltiKits/UltiEconomy#29,
         * {@code ConfigRangesFileTest} and {@code InterestSettingsRangeTest}); 0 is in range and pays nothing.
         */
        @Test
        @DisplayName("interest.rate 0 writes nothing and tells nobody")
        void nonPositiveRatePaysAndAnnouncesNothing(ServerMock server) throws Exception {
            PlayerAccountEntity saver = account(playerOneId, 10000.0);
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(saver));
            var owner = player(server, playerOneId);

            config.setInterestRate(0.0);
            service.distributeInterest();

            verify(dataOperator, never()).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
            assertThat(owner.nextComponentMessage()).isNull();
            assertThat(saver.getBank()).isEqualTo(10000.0);
        }

        /**
         * Interest is paid on one wallet only (UltiKits/UltiEconomy#25):
         * the primary currency is held twice -- the account row every bare command and Vault read
         * (`/bank`, `/money`, `/eco check <player>`, `/deposit <amount>`), and a per-currency row for
         * the primary id created on join. Interest is paid once, on the account row.
         */
        @Test
        @DisplayName("a player with bank money in both primary wallets gets one payment, from the account's bank balance")
        void primaryCurrencyIsPaidOnceFromTheAccount(ServerMock server) throws Exception {
            PlayerAccountEntity account = account(playerOneId, 10000.0);
            CurrencyBalanceEntity primaryRow = balance(playerOneId, "coins", 10000.0);
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(account));
            lenient().when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(primaryRow));
            var owner = player(server, playerOneId);
            when(economyService.formatAmount(300.0)).thenReturn("$300.00");

            service.distributeInterest();

            assertThat(account.getBank()).isCloseTo(10300.0, within(1e-6));
            verify(currencyDataOperator, never()).updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class));
            assertThat(primaryRow.getBank()).isEqualTo(10000.0);
            interestMessage(owner, "$300.00");
        }

        @Test
        @DisplayName("the per-payment cap binds at interest.max-interest for the primary currency, not twice that")
        void primaryCurrencyCapIsTheDeclaredOne() throws Exception {
            config.setInterestRate(0.03);
            config.setMaxInterest(10000.0);
            PlayerAccountEntity account = account(playerOneId, 1000000.0);
            CurrencyBalanceEntity primaryRow = balance(playerOneId, "coins", 1000000.0);
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(account));
            lenient().when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(primaryRow));

            runPayment();

            double credited = (account.getBank() - 1000000.0) + (primaryRow.getBank() - 1000000.0);
            assertThat(credited).isCloseTo(10000.0, within(1e-6));
        }

        private void runPayment() {
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(() -> Bukkit.getPlayer(any(UUID.class))).thenReturn(null);
                service.distributeInterest();
            }
        }
    }

    private PlayerMock player(ServerMock server, UUID uuid) {
        var player = new PlayerMock(server, uuid.toString().substring(0, 12), uuid);
        player.setLocale(Locale.SIMPLIFIED_CHINESE);
        server.addPlayer(player);
        while (player.nextComponentMessage() != null) {
        }
        return player;
    }

    private void interestMessage(PlayerMock player, String amount) {
        var messages = module.getContext().getBean(Messages.class);
        new MessageAssertions(messages).assertMessage(player, messages.key("economy.interest.received"),
                Arg.component("amount", Component.text(amount)));
        assertThat(player.nextComponentMessage()).isNull();
    }

    private void silverInterestMessage(PlayerMock player, String amount) {
        var messages = module.getContext().getBean(Messages.class);
        new MessageAssertions(messages).assertMessage(player, messages.key("economy.interest.received_currency"),
                Arg.component("currency", Component.text("Silver")), Arg.component("amount", Component.text(amount)));
        assertThat(player.nextComponentMessage()).isNull();
    }

    private static PlayerAccountEntity account(UUID uuid, double bank) {
        return PlayerAccountEntity.builder().uuid(uuid.toString()).playerName("P").cash(0.0).bank(bank).build();
    }

    private static CurrencyBalanceEntity balance(UUID uuid, String currencyId, double bank) {
        return CurrencyBalanceEntity.builder().uuid(uuid.toString()).currencyId(currencyId).cash(0.0).bank(bank).build();
    }

    /** The primary account of {@code uuid} was written exactly once, holding {@code expectedBank}. */
    private void assertPrimaryBankWritten(UUID uuid, double expectedBank) throws Exception {
        ArgumentCaptor<PlayerAccountEntity> written = ArgumentCaptor.forClass(PlayerAccountEntity.class);
        verify(dataOperator, atLeastOnce()).updateIf(written.capture(), any(WhereCondition[].class));
        long matching = written.getAllValues().stream().filter(e -> uuid.toString().equals(e.getUuid())).count();
        assertThat(matching).as("writes of %s's account", uuid).isEqualTo(1);
        PlayerAccountEntity entity = written.getAllValues().stream()
                .filter(e -> uuid.toString().equals(e.getUuid())).findFirst().get();
        assertThat(entity.getBank()).isCloseTo(expectedBank, within(1e-6));
    }

    /** The {@code currencyId} balance of {@code uuid} was written exactly once, holding {@code expectedBank}. */
    private void assertCurrencyBankWritten(UUID uuid, String currencyId, double expectedBank) throws Exception {
        ArgumentCaptor<CurrencyBalanceEntity> written = ArgumentCaptor.forClass(CurrencyBalanceEntity.class);
        verify(currencyDataOperator, atLeastOnce()).updateIf(written.capture(), any(WhereCondition[].class));
        List<CurrencyBalanceEntity> matching = new java.util.ArrayList<>();
        for (CurrencyBalanceEntity e : written.getAllValues()) {
            if (uuid.toString().equals(e.getUuid()) && currencyId.equals(e.getCurrencyId())) {
                matching.add(e);
            }
        }
        assertThat(matching).as("writes of %s's %s balance", uuid, currencyId).hasSize(1);
        assertThat(matching.get(0).getBank()).isCloseTo(expectedBank, within(1e-6));
    }

    @Nested
    @DisplayName("Invalid UUID handling")
    class InvalidUuidTests {

        // notifyPlayer(String, double) and notifyPlayer(String, double, String) are private and
        // called only after distributeInterest() has already parsed the same UUID string
        // successfully -- so the malformed-UUID
        // catch blocks inside them are unreachable through distributeInterest() itself. They are
        // invoked directly via reflection here, the same technique this file already uses for the
        // private calculateInterest(double).

        @Test
        @DisplayName("notifyPlayer swallows an invalid UUID instead of propagating the parse failure")
        void notifyPlayerSwallowsInvalidUuid() throws Exception {
            Method method = InterestService.class.getDeclaredMethod("notifyPlayer", String.class, double.class);
            method.setAccessible(true);

            assertThatCode(() -> method.invoke(service, "not-a-real-uuid", 100.0))
                    .doesNotThrowAnyException();
        }

        @Test
        @DisplayName("notifyPlayer with currencyId swallows an invalid UUID instead of propagating the parse failure")
        void notifyPlayerWithCurrencySwallowsInvalidUuid() throws Exception {
            Method method = InterestService.class.getDeclaredMethod(
                    "notifyPlayer", String.class, double.class, String.class);
            method.setAccessible(true);

            assertThatCode(() -> method.invoke(service, "also-not-a-real-uuid", 100.0, "coins"))
                    .doesNotThrowAnyException();
        }
    }
}
