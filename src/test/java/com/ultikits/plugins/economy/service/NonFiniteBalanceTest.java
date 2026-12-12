package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.testsupport.EconomyFixtures;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.plugins.economy.i18n.CatalogueText;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.interfaces.Query;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.StringReader;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * A credit that overflows a double must be refused, and the account must stay readable
 * (UltiKits/UltiEconomy#73).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Non-finite balances are refused")
class NonFiniteBalanceTest extends com.ultikits.plugins.economy.testsupport.LiveEconomy {

    @Mock private UltiToolsPlugin plugin;
    @Mock private DataOperator<PlayerAccountEntity> dataOperator;
    @Mock private DataOperator<CurrencyBalanceEntity> currencyDataOperator;
    @Mock private Query<PlayerAccountEntity> query;
    @Mock private Query<CurrencyBalanceEntity> currencyQuery;

    private EconomyConfig config;
    private CurrencyManager currencyManager;
    private EconomyServiceImpl service;

    private static final UUID PLAYER_UUID = UUID.fromString("550e8400-e29b-41d4-a716-446655440077");

    private static final String CURRENCIES_YAML =
            "currencies:\n" +
            "  coins:\n" +
            "    display-name: 'Coins'\n" +
            "    symbol: '$'\n" +
            "    initial-cash: 1000.0\n" +
            "    bank-enabled: true\n" +
            "    min-deposit: 100.0\n" +
            "    max-bank-balance: -1\n" +
            "    primary: true\n";

    @BeforeEach
    void setUp() throws Exception {
        lenient().when(dataOperator.transaction(any(java.util.concurrent.Callable.class))).thenCallRealMethod();
        lenient().when(currencyDataOperator.transaction(any(java.util.concurrent.Callable.class))).thenCallRealMethod();
        config = new EconomyConfig();
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(CURRENCIES_YAML));
        currencyManager = new CurrencyManager(yaml);
        CatalogueText.bind(plugin, "zh");
        service = EconomyFixtures.economy(plugin, dataOperator, config, currencyDataOperator, currencyManager);
        lenient().when(dataOperator.updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class))).thenReturn(true);
        lenient().when(currencyDataOperator.updateIf(any(CurrencyBalanceEntity.class), any(WhereCondition[].class))).thenReturn(true);
    }

    private PlayerAccountEntity mockAccount(double cash, double bank) {
        PlayerAccountEntity account = PlayerAccountEntity.builder()
                .uuid(PLAYER_UUID.toString())
                .playerName("Steve")
                .cash(cash)
                .bank(bank)
                .build();
        lenient().when(dataOperator.query()).thenReturn(query);
        lenient().when(query.where("uuid")).thenReturn(query);
        lenient().when(query.eq(PLAYER_UUID.toString())).thenReturn(query);
        lenient().when(query.list()).thenReturn(Collections.singletonList(account));
        return account;
    }

    @Test
    @DisplayName("an infinite credit is refused and the balance is unchanged")
    void infiniteCreditIsRefused() {
        PlayerAccountEntity account = mockAccount(1000.0, 0.0);

        assertThat(service.addCash(PLAYER_UUID, Double.POSITIVE_INFINITY)).isFalse();
        assertThat(account.getCash()).isEqualTo(1000.0);
        verify(dataOperator, never()).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
    }

    @Test
    @DisplayName("two finite amounts that overflow are refused and the row stays readable")
    void finiteOverflowIsRefused() {
        PlayerAccountEntity account = mockAccount(Double.MAX_VALUE, 0.0);

        assertThat(service.addCash(PLAYER_UUID, Double.MAX_VALUE)).isFalse();
        assertThat(account.getCash()).isEqualTo(Double.MAX_VALUE);
        assertThat(Double.isInfinite(service.getAccount(PLAYER_UUID).getCash())).isFalse();
        verify(dataOperator, never()).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
    }

    @Test
    @DisplayName("a large but finite credit is still applied")
    void largeFiniteCreditStillWorks() {
        PlayerAccountEntity account = mockAccount(1000.0, 0.0);

        assertThat(service.addCash(PLAYER_UUID, 1.0e300)).isTrue();
        assertThat(account.getCash()).isEqualTo(1.0e300);
        verify(dataOperator).updateIf(any(PlayerAccountEntity.class), any(WhereCondition[].class));
    }

    @Test
    @DisplayName("a NaN credit is refused")
    void nanCreditIsRefused() {
        PlayerAccountEntity account = mockAccount(1000.0, 0.0);

        assertThat(service.addCash(PLAYER_UUID, Double.NaN)).isFalse();
        assertThat(account.getCash()).isEqualTo(1000.0);
    }
}
