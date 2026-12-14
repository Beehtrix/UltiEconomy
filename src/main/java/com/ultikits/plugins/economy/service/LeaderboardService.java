package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.annotations.Service;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.scheduling.Scheduler;
import lombok.Getter;

import java.util.*;

@Service
public class LeaderboardService {

    private final UltiToolsPlugin plugin;
    private final ScheduledWork refreshes = new ScheduledWork();
    private DataOperator<PlayerAccountEntity> dataOperator;
    private DataOperator<CurrencyBalanceEntity> currencyDataOperator;
    private CurrencyManager currencyManager;
    private volatile Rankings rankings = new Rankings(List.of(), Map.of());

    private record Rankings(List<LeaderboardEntry> primary, Map<String, List<LeaderboardEntry>> currencies) {
        List<LeaderboardEntry> forCurrency(String id) {
            var entries = id == null ? null : currencies.get(id);
            return entries == null || entries.isEmpty() ? primary : entries;
        }
    }

    public LeaderboardService(UltiToolsPlugin plugin) {
        this.plugin = plugin;
        this.dataOperator = plugin.getDataOperator(PlayerAccountEntity.class);
        this.currencyDataOperator = plugin.getDataOperator(CurrencyBalanceEntity.class);
        this.currencyManager = ((UltiEconomy) plugin).getCurrencyManager();
    }

    /** The config-bound trigger runs on the server. Currency presentation can read live config. */
    @Scheduled(config = EconomyConfig.class, periodKey = "leaderboard.update-interval")
    public void scheduleRefresh() {
        var currencies = currencies();
        refreshes.submit(plugin.getContext().getBean(Scheduler.class).async(), () -> rebuild(currencies));
    }

    /** Direct callers still receive a completed refresh before this returns. */
    public void refreshAll() {
        rebuild(currencies());
    }

    private Collection<CurrencyDefinition> currencies() {
        return currencyManager == null ? List.of() : currencyManager.getAllCurrencies();
    }

    // Serialize writers only. Readers retain the previous complete snapshot during either scan.
    private synchronized void rebuild(Collection<CurrencyDefinition> currencies) {
        List<PlayerAccountEntity> accounts = WalletScan.read(dataOperator);
        var primary = primaryEntries(accounts);
        if (currencies.isEmpty() || currencyDataOperator == null) {
            rankings = new Rankings(primary, rankings.currencies());
            return;
        }
        Map<String, String> nameMap = nameMap(accounts);
        List<CurrencyBalanceEntity> balances = WalletScan.read(currencyDataOperator);
        Map<String, List<LeaderboardEntry>> updated = new HashMap<>(rankings.currencies());
        String primaryId = currencyManager.getPrimaryCurrencyId();
        for (CurrencyDefinition currency : currencies) {
            // The primary currency's one wallet is the account row, so its named board is the
            // primary board (UltiKits/UltiEconomy#25).
            updated.put(currency.getId(), primaryId.equals(currency.getId())
                    ? primary
                    : currencyEntries(currency.getId(), balances, nameMap));
        }
        rankings = new Rankings(primary, Map.copyOf(updated));
    }

    /**
     * Refreshes the leaderboard cache from the database.
     */
    public synchronized void refreshLeaderboard() {
        rankings = new Rankings(primaryEntries(WalletScan.read(dataOperator)), rankings.currencies());
    }

    /**
     * Refreshes the leaderboard cache for a specific currency.
     * Builds a UUID→playerName map from primary accounts, then filters
     * currency balances by currencyId and sorts by total wealth.
     */
    public synchronized void refreshCurrencyLeaderboard(String currencyId) {
        if (currencyDataOperator == null) {
            return;
        }
        List<LeaderboardEntry> entries = currencyManager != null
                && currencyManager.getPrimaryCurrencyId().equals(currencyId)
                ? primaryEntries(WalletScan.read(dataOperator))
                : currencyEntries(currencyId, WalletScan.read(currencyDataOperator), nameMap(WalletScan.read(dataOperator)));
        Map<String, List<LeaderboardEntry>> updated = new HashMap<>(rankings.currencies());
        updated.put(currencyId, entries);
        rankings = new Rankings(rankings.primary(), Map.copyOf(updated));
    }

    private static List<LeaderboardEntry> primaryEntries(List<PlayerAccountEntity> accounts) {
        return accounts.stream()
                .map(a -> new LeaderboardEntry(a.getUuid(), a.getPlayerName(), a.getTotalWealth()))
                .sorted(Comparator.comparingDouble(LeaderboardEntry::getTotalWealth).reversed())
                .toList();
    }

    private static Map<String, String> nameMap(List<PlayerAccountEntity> accounts) {
        Map<String, String> nameMap = new HashMap<>();
        for (PlayerAccountEntity account : accounts) {
            nameMap.put(account.getUuid(), account.getPlayerName());
        }
        return nameMap;
    }

    private static List<LeaderboardEntry> currencyEntries(String currencyId,
                                                          List<CurrencyBalanceEntity> balances,
                                                          Map<String, String> nameMap) {
        return balances.stream()
                .filter(b -> currencyId.equals(b.getCurrencyId()))
                .map(b -> new LeaderboardEntry(
                        b.getUuid(),
                        nameMap.getOrDefault(b.getUuid(), b.getUuid()),
                        b.getTotalWealth()))
                .sorted(Comparator.comparingDouble(LeaderboardEntry::getTotalWealth).reversed())
                .toList();
    }

    /**
     * Returns the top N players from the cached leaderboard.
     */
    public List<LeaderboardEntry> getTopPlayers(int count) {
        return getTopPlayers(count, rankings.primary());
    }

    private static List<LeaderboardEntry> getTopPlayers(int count, List<LeaderboardEntry> snapshot) {
        if (count >= snapshot.size()) {
            return new ArrayList<>(snapshot);
        }
        return new ArrayList<>(snapshot.subList(0, count));
    }

    /**
     * Returns a player's 1-based rank, or -1 if not found.
     */
    public int getPlayerRank(UUID playerUuid) {
        return getPlayerRank(playerUuid, rankings.primary());
    }

    private static int getPlayerRank(UUID playerUuid, List<LeaderboardEntry> snapshot) {
        String uuidStr = playerUuid.toString();
        for (int i = 0; i < snapshot.size(); i++) {
            if (uuidStr.equals(snapshot.get(i).getUuid())) {
                return i + 1;
            }
        }
        return -1;
    }

    /**
     * Returns the top N players for a specific currency from the cached leaderboard.
     * Falls back to primary leaderboard if no per-currency data available.
     */
    public List<LeaderboardEntry> getTopPlayers(int count, String currencyId) {
        return getTopPlayers(count, rankings.forCurrency(currencyId));
    }

    /**
     * Returns a player's 1-based rank for a specific currency, or -1 if not found.
     */
    public int getPlayerRank(UUID playerUuid, String currencyId) {
        return getPlayerRank(playerUuid, rankings.forCurrency(currencyId));
    }

    @Getter
    public static class LeaderboardEntry {
        private final String uuid;
        private final String playerName;
        private final double totalWealth;

        public LeaderboardEntry(String uuid, String playerName, double totalWealth) {
            this.uuid = uuid;
            this.playerName = playerName;
            this.totalWealth = totalWealth;
        }
    }
}
