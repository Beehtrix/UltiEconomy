package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.scheduling.Scheduler;
import com.ultikits.ultitools.scheduling.TaskContext;
import org.mockito.ArgumentCaptor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.StringReader;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("LeaderboardService")
@ExtendWith(MockitoExtension.class)
class LeaderboardServiceTest {

    @Mock private DataOperator<PlayerAccountEntity> dataOperator;
    @Mock private DataOperator<CurrencyBalanceEntity> currencyDataOperator;

    private EconomyConfig config;
    private CurrencyManager currencyManager;
    private LeaderboardService service;

    private static final UUID UUID_RICH = UUID.fromString("550e8400-e29b-41d4-a716-446655440001");
    private static final UUID UUID_MIDDLE = UUID.fromString("550e8400-e29b-41d4-a716-446655440002");
    private static final UUID UUID_POOR = UUID.fromString("550e8400-e29b-41d4-a716-446655440003");

    private static final String CURRENCIES_YAML =
            "currencies:\n" +
            "  coins:\n" +
            "    display-name: 'Coins'\n" +
            "    symbol: '$'\n" +
            "    primary: true\n" +
            "  gems:\n" +
            "    display-name: 'Gems'\n" +
            "    symbol: 'G'\n" +
            "    primary: false\n";

    @BeforeEach
    void setUp() {
        config = new EconomyConfig();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(CURRENCIES_YAML));
        currencyManager = new CurrencyManager(yaml);
        service = EconomyFixtures.leaderboard(config, dataOperator, currencyDataOperator, currencyManager);
    }

    @Test
    void scheduledRefreshDefersScansAndSkipsOverlap() throws Exception {
        var plugin = mock(UltiEconomy.class);
        when(plugin.getContext()).thenReturn(mock(com.ultikits.ultitools.context.SimpleContainer.class));
        var worker = mock(TaskContext.class);
        when(plugin.getDataOperator(PlayerAccountEntity.class)).thenReturn(dataOperator);
        when(plugin.getDataOperator(CurrencyBalanceEntity.class)).thenReturn(currencyDataOperator);
        when(plugin.getCurrencyManager()).thenReturn(currencyManager);
        var scheduler = mock(Scheduler.class);
        when(plugin.getContext().getBean(Scheduler.class)).thenReturn(scheduler);
        when(scheduler.async()).thenReturn(worker);
        var board = new LeaderboardService(plugin);
        var trigger = Arrays.stream(LeaderboardService.class.getMethods())
                .filter(method -> method.isAnnotationPresent(Scheduled.class)).findFirst().orElseThrow();
        trigger.invoke(board);
        trigger.invoke(board);
        verifyNoInteractions(dataOperator, currencyDataOperator);
        var job = ArgumentCaptor.forClass(Runnable.class);
        verify(worker).execute(job.capture());
        job.getValue().run();
        verify(dataOperator).getAll();
        verify(currencyDataOperator).getAll();
    }

    @Test
    void nullCurrencyFallsBackBeforeAndAfterRefresh() {
        assertThat(service.getTopPlayers(10, null)).isEmpty();
        assertThat(service.getPlayerRank(UUID_RICH, null)).isEqualTo(-1);
        when(dataOperator.getAll()).thenReturn(List.of(PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).build()));
        service.refreshAll();
        assertThat(service.getTopPlayers(10, null)).isEqualTo(service.getTopPlayers(10));
        assertThat(service.getPlayerRank(UUID_RICH, null)).isOne();
    }

    @Test
    void failedSecondaryScanKeepsPreviousSnapshot() {
        var first = PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).build();
        when(dataOperator.getAll()).thenReturn(List.of(first), List.of());
        when(currencyDataOperator.getAll()).thenReturn(List.of()).thenThrow(new IllegalStateException());
        service.refreshAll();
        assertThatThrownBy(service::refreshAll).isInstanceOf(IllegalStateException.class);
        assertThat(service.getPlayerRank(UUID_RICH)).isOne();
        assertThat(service.getPlayerRank(UUID_RICH, "coins")).isOne();
    }

    @Nested
    @DisplayName("refreshLeaderboard")
    class RefreshTests {

        @Test
        @DisplayName("loads and sorts accounts by total wealth descending")
        void sortsDescending() {
            List<PlayerAccountEntity> accounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(100).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(10000).build(),
                    PlayerAccountEntity.builder().uuid(UUID_MIDDLE.toString()).playerName("Middle").cash(2000).bank(1000).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);

            service.refreshLeaderboard();

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(10);
            assertThat(top).hasSize(3);
            assertThat(top.get(0).getPlayerName()).isEqualTo("Rich");
            assertThat(top.get(0).getTotalWealth()).isEqualTo(15000.0);
            assertThat(top.get(1).getPlayerName()).isEqualTo("Middle");
            assertThat(top.get(1).getTotalWealth()).isEqualTo(3000.0);
            assertThat(top.get(2).getPlayerName()).isEqualTo("Poor");
            assertThat(top.get(2).getTotalWealth()).isEqualTo(100.0);
        }

        @Test
        @DisplayName("handles empty account list")
        void emptyAccounts() {
            when(dataOperator.getAll()).thenReturn(Collections.emptyList());

            service.refreshLeaderboard();

            assertThat(service.getTopPlayers(10)).isEmpty();
        }

        @Test
        @DisplayName("refresh replaces old data")
        void refreshReplacesOldData() {
            List<PlayerAccountEntity> initial = Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(1000).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(initial);
            service.refreshLeaderboard();
            assertThat(service.getTopPlayers(10)).hasSize(1);

            List<PlayerAccountEntity> updated = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(500).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(updated);
            service.refreshLeaderboard();

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(10);
            assertThat(top).hasSize(2);
            assertThat(top.get(0).getTotalWealth()).isEqualTo(5000.0);
        }
    }

    @Nested
    @DisplayName("getTopPlayers")
    class TopPlayersTests {

        @Test
        @DisplayName("limits results to requested count")
        void limitsCount() {
            List<PlayerAccountEntity> accounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_MIDDLE.toString()).playerName("Middle").cash(3000).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(1000).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);
            service.refreshLeaderboard();

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(2);
            assertThat(top).hasSize(2);
            assertThat(top.get(0).getPlayerName()).isEqualTo("Rich");
            assertThat(top.get(1).getPlayerName()).isEqualTo("Middle");
        }

        @Test
        @DisplayName("returns all when count exceeds list size")
        void countExceedsList() {
            List<PlayerAccountEntity> accounts = Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);
            service.refreshLeaderboard();

            assertThat(service.getTopPlayers(100)).hasSize(1);
        }

        @Test
        @DisplayName("returns empty list before any refresh")
        void beforeRefresh() {
            assertThat(service.getTopPlayers(10)).isEmpty();
        }
    }

    @Nested
    @DisplayName("getPlayerRank")
    class PlayerRankTests {

        @Test
        @DisplayName("returns correct 1-based rank")
        void correctRank() {
            List<PlayerAccountEntity> accounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(10000).build(),
                    PlayerAccountEntity.builder().uuid(UUID_MIDDLE.toString()).playerName("Middle").cash(2000).bank(1000).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(100).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);
            service.refreshLeaderboard();

            assertThat(service.getPlayerRank(UUID_RICH)).isEqualTo(1);
            assertThat(service.getPlayerRank(UUID_MIDDLE)).isEqualTo(2);
            assertThat(service.getPlayerRank(UUID_POOR)).isEqualTo(3);
        }

        @Test
        @DisplayName("returns -1 for unknown player")
        void unknownPlayer() {
            when(dataOperator.getAll()).thenReturn(Collections.emptyList());
            service.refreshLeaderboard();

            UUID unknown = UUID.fromString("999e8400-e29b-41d4-a716-446655440000");
            assertThat(service.getPlayerRank(unknown)).isEqualTo(-1);
        }

        @Test
        @DisplayName("returns -1 before any refresh")
        void beforeRefresh() {
            assertThat(service.getPlayerRank(UUID_RICH)).isEqualTo(-1);
        }
    }

    @Nested
    @DisplayName("Currency leaderboard")
    class CurrencyLeaderboardTests {

        @Test
        @DisplayName("refreshCurrencyLeaderboard builds sorted leaderboard for specific currency")
        void refreshesCurrencyLeaderboard() {
            List<PlayerAccountEntity> primaryAccounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(0).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(0).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(primaryAccounts);

            List<CurrencyBalanceEntity> balances = Arrays.asList(
                    CurrencyBalanceEntity.builder().uuid(UUID_POOR.toString()).currencyId("gems").cash(100).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(5000).bank(1000).build()
            );
            when(currencyDataOperator.getAll()).thenReturn(balances);

            service.refreshCurrencyLeaderboard("gems");

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(10, "gems");
            assertThat(top).hasSize(2);
            assertThat(top.get(0).getPlayerName()).isEqualTo("Rich");
            assertThat(top.get(0).getTotalWealth()).isEqualTo(6000.0);
            assertThat(top.get(1).getPlayerName()).isEqualTo("Poor");
            assertThat(top.get(1).getTotalWealth()).isEqualTo(100.0);
        }

        @Test
        @DisplayName("getPlayerRank returns currency-specific rank when data available")
        void currencySpecificRank() {
            List<PlayerAccountEntity> primaryAccounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(0).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_MIDDLE.toString()).playerName("Middle").cash(0).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(0).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(primaryAccounts);

            List<CurrencyBalanceEntity> balances = Arrays.asList(
                    CurrencyBalanceEntity.builder().uuid(UUID_POOR.toString()).currencyId("gems").cash(5000).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(100).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_MIDDLE.toString()).currencyId("gems").cash(3000).bank(0).build()
            );
            when(currencyDataOperator.getAll()).thenReturn(balances);

            service.refreshCurrencyLeaderboard("gems");

            // In gems: Poor=5000 (rank 1), Middle=3000 (rank 2), Rich=100 (rank 3)
            assertThat(service.getPlayerRank(UUID_POOR, "gems")).isEqualTo(1);
            assertThat(service.getPlayerRank(UUID_MIDDLE, "gems")).isEqualTo(2);
            assertThat(service.getPlayerRank(UUID_RICH, "gems")).isEqualTo(3);
        }

        @Test
        @DisplayName("filters balances by currency ID")
        void filtersByCurrency() {
            List<PlayerAccountEntity> primaryAccounts = Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(0).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(primaryAccounts);

            List<CurrencyBalanceEntity> balances = Arrays.asList(
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(5000).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("coins").cash(100).bank(0).build()
            );
            when(currencyDataOperator.getAll()).thenReturn(balances);

            service.refreshCurrencyLeaderboard("gems");

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(10, "gems");
            assertThat(top).hasSize(1);
            assertThat(top.get(0).getTotalWealth()).isEqualTo(5000.0);
        }

        @Test
        @DisplayName("falls back to primary when no currency data refreshed")
        void fallsBackToPrimary() {
            List<PlayerAccountEntity> accounts = Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);
            service.refreshLeaderboard();

            // Don't refresh currency leaderboard — should fall back to primary
            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(10, "gems");
            assertThat(top).hasSize(1);
            assertThat(top.get(0).getPlayerName()).isEqualTo("Rich");
        }

        @Test
        @DisplayName("getTopPlayers with currencyId limits results to the requested count")
        void currencyLimitsCount() {
            List<PlayerAccountEntity> primaryAccounts = Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(0).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_MIDDLE.toString()).playerName("Middle").cash(0).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(0).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(primaryAccounts);

            List<CurrencyBalanceEntity> balances = Arrays.asList(
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(5000).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_MIDDLE.toString()).currencyId("gems").cash(3000).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_POOR.toString()).currencyId("gems").cash(1000).bank(0).build()
            );
            when(currencyDataOperator.getAll()).thenReturn(balances);

            service.refreshCurrencyLeaderboard("gems");

            List<LeaderboardService.LeaderboardEntry> top = service.getTopPlayers(2, "gems");
            assertThat(top).hasSize(2);
            assertThat(top.get(0).getTotalWealth()).isEqualTo(5000.0);
            assertThat(top.get(1).getTotalWealth()).isEqualTo(3000.0);
        }

        @Test
        @DisplayName("getPlayerRank with currencyId falls back to the primary rank when no currency data refreshed")
        void currencyRankFallsBackToPrimary() {
            List<PlayerAccountEntity> accounts = Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(0).build()
            );
            when(dataOperator.getAll()).thenReturn(accounts);
            service.refreshLeaderboard();

            // Don't refresh the currency leaderboard — should fall back to the primary rank.
            assertThat(service.getPlayerRank(UUID_RICH, "gems")).isEqualTo(1);
        }

        @Test
        @DisplayName("refreshCurrencyLeaderboard does nothing when the module has no currency data operator")
        void refreshDoesNothingWithoutCurrencyOperator() {
            LeaderboardService noCurrencyOpService =
                    EconomyFixtures.leaderboard(config, dataOperator, null, currencyManager);

            noCurrencyOpService.refreshCurrencyLeaderboard("gems");

            // Falls back to the (empty, never-refreshed) primary leaderboard rather than throwing.
            assertThat(noCurrencyOpService.getTopPlayers(10, "gems")).isEmpty();
        }
    }

    /**
     * UltiKits/UltiEconomy#36: the leaderboard has no "default number of entries". Its only readers --
     * the {@code top_name_<N>} and {@code top_balance_<N>} placeholders -- pass their own N, so the
     * accessor that reported {@code leaderboard.display-count} had no caller and is deleted with the key.
     */
    @Test
    @DisplayName("the leaderboard has no default-display-count accessor; top-N takes N from its caller (UltiEconomy#36)")
    void noDefaultDisplayCountAccessor() {
        assertThat(java.util.Arrays.stream(LeaderboardService.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName))
                .contains("getTopPlayers")
                .noneMatch(name -> name.toLowerCase(java.util.Locale.ROOT).contains("displaycount"));
    }

    /**
     * The leaderboard cache is refreshed on a schedule the framework runs (UltiKits/UltiEconomy#15).
     * Before 6.3.0 nothing called either refresh method, so every rank and top-N placeholder read an
     * empty cache for the life of the server.
     *
     * <p>The period is {@code leaderboard.update-interval} seconds, bound through the framework's
     * config-bound {@code @Scheduled} (UltiKits/UltiTools-Reborn#531); the first refresh runs at load.
     */
    @Nested
    @DisplayName("Refreshing all currencies (UltiEconomy#15)")
    class RefreshAllTests {

        @Test
        @DisplayName("leaderboard.update-interval defaults to 60 seconds")
        void defaultRefreshInterval() {
            assertThat(com.ultikits.plugins.economy.config.ConfigEntryAccess.get(config, "leaderboard.update-interval"))
                    .isEqualTo(60);
        }

        @Test
        @DisplayName("a scheduled run fills the primary leaderboard and every configured currency's own leaderboard")
        void refreshesPrimaryAndEveryCurrency() {
            when(dataOperator.getAll()).thenReturn(Arrays.asList(
                    PlayerAccountEntity.builder().uuid(UUID_POOR.toString()).playerName("Poor").cash(100).bank(0).build(),
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(5000).bank(10000).build()));
            // In gems the order is the reverse of the primary one, so a gems result that fell back
            // to the primary leaderboard would put Rich first and fail.
            when(currencyDataOperator.getAll()).thenReturn(Arrays.asList(
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(1).bank(0).build(),
                    CurrencyBalanceEntity.builder().uuid(UUID_POOR.toString()).currencyId("gems").cash(900).bank(0).build()));
            service.refreshAll();

            assertThat(service.getPlayerRank(UUID_RICH)).isEqualTo(1);
            assertThat(service.getTopPlayers(1).get(0).getPlayerName()).isEqualTo("Rich");
            assertThat(service.getPlayerRank(UUID_POOR, "gems")).isEqualTo(1);
            assertThat(service.getTopPlayers(1, "gems").get(0).getPlayerName()).isEqualTo("Poor");
        }

        /**
         * The refresh runs on the main thread every 60 seconds. With two configured currencies it
         * read the accounts table three times and the balances table twice per run. One read of
         * each is enough.
         */
        @Test
        @DisplayName("a scheduled run reads each table once, however many currencies are configured")
        void readsEachTableOnce() {
            when(dataOperator.getAll()).thenReturn(Collections.singletonList(
                    PlayerAccountEntity.builder().uuid(UUID_RICH.toString()).playerName("Rich").cash(10).bank(0).build()));
            when(currencyDataOperator.getAll()).thenReturn(Collections.singletonList(
                    CurrencyBalanceEntity.builder().uuid(UUID_RICH.toString()).currencyId("gems").cash(5).bank(0).build()));
            service.refreshAll();

            org.mockito.Mockito.verify(dataOperator, org.mockito.Mockito.times(1)).getAll();
            org.mockito.Mockito.verify(currencyDataOperator, org.mockito.Mockito.times(1)).getAll();
            assertThat(service.getPlayerRank(UUID_RICH, "gems")).isEqualTo(1);
            assertThat(service.getTopPlayers(1, "gems").get(0).getTotalWealth()).isEqualTo(5.0);
        }
    }
}
