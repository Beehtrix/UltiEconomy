package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.Cached;
import com.ultikits.ultitools.interfaces.DataOperator;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Merges the primary currency's second wallet into the account wallet, once (UltiKits/UltiEconomy#25).
 *
 * <p>UltiEconomy 2.0.0 kept the primary currency in two wallets: the account row
 * ({@code economy_accounts}) that Vault, {@code /money}, {@code /pay} and {@code /bank} use, and a
 * {@code currency_balances} row that every path naming the currency used. The maintainer decided
 * (2026-09-24, confirmed 2026-09-25) that the account row is the only wallet, and that on the first
 * start after the upgrade each player's second-wallet cash and bank are added to it in full, logged
 * per player with a total. This class does that at load, before the module registers anything a
 * player or another plugin can reach.
 *
 * <p><b>Once, and safe against a crash between any two writes.</b> A player's merge is three steps,
 * each a single-row write:
 * <ol>
 *   <li>mark: every second-wallet row of the player gets a {@code currency_id} that records the
 *       account's balances before the merge and the amounts to add ({@link #MARKER_PREFIX});</li>
 *   <li>credit: if the account still holds the recorded "before" balances, it is set to "before plus
 *       the amounts"; if it already holds that, the credit happened in an earlier, interrupted start;
 *       anything else means the account changed since, and the row is left for an operator;</li>
 *   <li>remove the player's second-wallet rows; only marked rows are ever removed (a start that
 *       finds a player's marking interrupted finishes it first).</li>
 * </ol>
 * The credit writes absolute values computed from the marker, not an increment, so repeating it
 * changes nothing; a start first settles any marker an earlier start left. Every step is made durable
 * before the next one starts: on SQLite and MySQL each write is its own auto-committed statement,
 * durable when it returns; on the JSON backend, whose writes reach disk only when its cache is
 * flushed, this class flushes the markers before any credit and the credits before any removal. So
 * whatever point a crash interrupts, the next start ends with the same balances -- never more, never
 * less. (A crash while the JSON backend is rewriting one record's file can still leave that file
 * unreadable; that is the framework's file write, not something a module can make atomic.)
 *
 * <p>Servers that share one database run it through {@link MergeClaim}, which lets one server at a
 * time run it. One overlap remains that a claim cannot prevent: a holder that stalls for longer than
 * the takeover right after a check, and then goes on while the server that took over is merging
 * (UltiKits/UltiEconomy#39). So every write to an account or a second-wallet row is conditional
 * ({@code DataOperator#updateIf}, maintainer decision 2026-09-29): it applies only while the stored row
 * still holds what this merge read -- an account its "before" balances, a row its amounts and the
 * primary currency's id -- and when it does not apply, the merge reads that player's rows and account
 * again and decides again, never writing on top. An account the merge creates gets an id derived from
 * the player ({@link #createdAccountId}), so the table's primary key admits one such account per player
 * and a second server's insert is refused instead of creating a duplicate.
 */
public final class PrimaryWalletMerge {

    /**
     * {@code currency_id} prefix of a second-wallet row whose merge has started and not finished:
     * {@code <prefix><cash before>/<bank before>:<cash to add>/<bank to add>}, "before" being
     * {@code none} when the player had no account. Only this class writes it: every other
     * {@code currency_id} is a key of {@code currencies.yml}'s {@code currencies} section, and Bukkit
     * reads a {@code .} in a key as a path separator, so no key -- and no currency, now or in any
     * earlier version -- can start with a prefix that contains one.
     */
    static final String MARKER_PREFIX = "~merging-into-account.marker:";

    private static final String NONE = "none";

    /** Name space of {@link #createdAccountId}: no other id this module or the framework makes is derived from it. */
    private static final String CREATED_ACCOUNT_NAMESPACE = "UltiEconomy primary-wallet merge account:";

    /**
     * How many times one player's settlement is decided, at most: a decision ends early only when one of
     * its conditional writes did not apply because another writer changed the player's rows or account
     * since they were read. Each further decision reads them again; a player still refused after this
     * many is left for an operator, like any other merge that no longer adds up.
     */
    private static final int MAX_DECISIONS = 3;

    private final UltiToolsPlugin plugin;
    private final Messages messages;
    private final DataOperator<PlayerAccountEntity> accounts;
    private final DataOperator<CurrencyBalanceEntity> balances;
    private final String primaryId;
    private final Function<String, String> nameOf;

    private int merged;
    private BigDecimal cashAdded = BigDecimal.ZERO;
    private BigDecimal bankAdded = BigDecimal.ZERO;
    private int emptyRemoved;
    private final Set<String> unsettledPlayers = new HashSet<>();
    private Runnable heartbeat = () -> { };
    private Runnable beforeAccountWrite = () -> { };

    /**
     * @param plugin    the module, for its logger and language catalogue
     * @param accounts  the account wallets ({@code economy_accounts})
     * @param balances  the per-currency wallets ({@code currency_balances})
     * @param primaryId the primary currency's id
     * @param nameOf    the name to give an account created for a player who has only a second
     *                  wallet, from the player's UUID
     */
    public PrimaryWalletMerge(UltiToolsPlugin plugin,
                              DataOperator<PlayerAccountEntity> accounts,
                              DataOperator<CurrencyBalanceEntity> balances,
                              String primaryId,
                              Function<String, String> nameOf) {
        this(plugin, accounts, balances, primaryId, nameOf, EconomyText.messagesFor(plugin));
    }

    public PrimaryWalletMerge(UltiToolsPlugin plugin,
                              DataOperator<PlayerAccountEntity> accounts,
                              DataOperator<CurrencyBalanceEntity> balances,
                              String primaryId,
                              Function<String, String> nameOf,
                              Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
        this.accounts = accounts;
        this.balances = balances;
        this.primaryId = primaryId;
        this.nameOf = nameOf;
    }

    /**
     * Makes the merge call {@code heartbeat} between its steps -- before each player and each row
     * removal -- so that {@link MergeClaim} can show the servers waiting for it that this one is still
     * merging, and {@code beforeAccountWrite} right before each write to an account, the one write a
     * second writer could not repeat harmlessly. Either stops the merge by throwing (another server has
     * taken the claim over), which ends it like a storage failure.
     */
    PrimaryWalletMerge withClaim(Runnable heartbeat, Runnable beforeAccountWrite) {
        this.heartbeat = heartbeat;
        this.beforeAccountWrite = beforeAccountWrite;
        return this;
    }

    /**
     * Whether anything is left to merge: a second-wallet row of the primary currency, or a row an
     * earlier start marked. False on a fresh install and on a database whose merge is finished.
     */
    public boolean pending() {
        for (CurrencyBalanceEntity row : balances.getAll()) {
            String id = row.getCurrencyId();
            if (primaryId.equals(id) || (id != null && id.startsWith(MARKER_PREFIX))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Settles any merge an earlier start left unfinished, merges every remaining second wallet, and
     * logs one line per merged player and one total line when there was anything to do.
     *
     * @return true when the merge finished (rows an operator must settle do not stop it); false when
     *         storage failed, which the caller must treat as "do not start": the next start resumes
     */
    public boolean run() {
        try {
            settleMarked();
            markSecondWallets();
            settleMarked();
        } catch (RuntimeException e) {
            plugin.getLogger().error(EconomyText.plain(messages, "economy.log.wallet_merge.failed", Arg.string("reason", String.valueOf(e.getMessage()))));
            return false;
        }
        if (merged > 0 || emptyRemoved > 0 || !unsettledPlayers.isEmpty()) {
            plugin.getLogger().info(EconomyText.plain(messages, "economy.log.wallet_merge.total", Arg.string("players", String.valueOf(merged)), Arg.string("cash", String.valueOf(cashAdded.toPlainString())), Arg.string("bank", String.valueOf(bankAdded.toPlainString())), Arg.string("empty", String.valueOf(emptyRemoved)), Arg.string("unmerged", String.valueOf(unsettledPlayers.size()))));
        }
        return true;
    }

    /** Step 1 for every player: record what the merge will do on each of their second-wallet rows. */
    private void markSecondWallets() {
        heartbeat.run();
        Map<String, List<CurrencyBalanceEntity>> byPlayer = group(balances.getAll(
                WhereCondition.builder().column("currency_id").value(primaryId).build()));
        if (byPlayer.isEmpty()) {
            return;
        }
        Map<String, PlayerAccountEntity> byUuid = accountsByUuid();
        boolean marked = false;
        List<CurrencyBalanceEntity> empty = new ArrayList<>();
        List<String> emptyWithoutAccount = new ArrayList<>();
        for (Map.Entry<String, List<CurrencyBalanceEntity>> player : byPlayer.entrySet()) {
            heartbeat.run();
            if (unsettledPlayers.contains(player.getKey())) {
                // An operator has to settle this player's earlier merge first.
                continue;
            }
            PlayerAccountEntity account = byUuid.get(player.getKey());
            String name = nameFor(player.getKey(), account);
            CurrencyBalanceEntity nonFinite = firstNonFinite(player.getValue());
            if (nonFinite != null) {
                // Not an amount of money: leave it for an operator rather than stop the module.
                unsettledPlayers.add(player.getKey());
                plugin.getLogger().warn(EconomyText.plain(messages, "economy.log.wallet_merge.too_large", Arg.string("cash", String.valueOf(nonFinite.getCash())), Arg.string("bank", String.valueOf(nonFinite.getBank())), Arg.string("player", String.valueOf(name))));
                continue;
            }
            BigDecimal addCash = BigDecimal.ZERO;
            BigDecimal addBank = BigDecimal.ZERO;
            for (CurrencyBalanceEntity row : player.getValue()) {
                // A negative amount (no command of this module can produce one) is not taken from
                // the account: nobody's balance goes down.
                if (row.getCash() < 0) {
                    plugin.getLogger().warn(EconomyText.plain(messages, "economy.log.wallet_merge.negative_cash", Arg.string("player", String.valueOf(name)), Arg.string("cash", String.valueOf(plain(row.getCash())))));
                }
                if (row.getBank() < 0) {
                    plugin.getLogger().warn(EconomyText.plain(messages, "economy.log.wallet_merge.negative_bank", Arg.string("player", String.valueOf(name)), Arg.string("bank", String.valueOf(plain(row.getBank())))));
                }
                addCash = addCash.add(positivePart(row.getCash()));
                addBank = addBank.add(positivePart(row.getBank()));
            }
            if (addCash.signum() == 0 && addBank.signum() == 0) {
                // Nothing to move: removing the rows cannot lose money, so no marker is needed. A player
                // with no account keeps one holding what the wallet held -- nothing -- as a player whose
                // wallet held money gets one holding that; without it, a first join would grant
                // initial-cash the stored state never held.
                if (account == null) {
                    emptyWithoutAccount.add(player.getKey());
                }
                empty.addAll(player.getValue());
                emptyRemoved += player.getValue().size();
                continue;
            }
            double beforeCash = account == null ? 0.0 : account.getCash();
            double beforeBank = account == null ? 0.0 : account.getBank();
            if (exactTarget(beforeCash, addCash) == null || exactTarget(beforeBank, addBank) == null) {
                // The account could not hold the result exactly: move nothing, keep the rows unmarked.
                unsettledPlayers.add(player.getKey());
                plugin.getLogger().warn(EconomyText.plain(messages, "economy.log.wallet_merge.too_large", Arg.string("cash", String.valueOf(addCash.toPlainString())), Arg.string("bank", String.valueOf(addBank.toPlainString())), Arg.string("player", String.valueOf(name))));
                continue;
            }
            String marker = MARKER_PREFIX
                    + (account == null ? NONE : account.getCash() + "/" + account.getBank())
                    + ":" + encode(addCash) + "/" + encode(addBank);
            for (CurrencyBalanceEntity row : player.getValue()) {
                double readCash = row.getCash();
                double readBank = row.getBank();
                row.setCurrencyId(marker);
                if (!balances.updateIf(row, where("currency_id", primaryId), where("cash", readCash),
                        where("bank", readBank))) {
                    // Another writer changed or removed this row since it was read (a server that took
                    // the claim over): stop marking this player. The settle pass that follows reads every
                    // row again and decides from what is on disk.
                    break;
                }
                marked = true;
            }
        }
        if (marked) {
            // Every marker is on disk before any account is credited.
            flush(balances);
        }
        if (!emptyWithoutAccount.isEmpty()) {
            for (String uuid : emptyWithoutAccount) {
                PlayerAccountEntity created = PlayerAccountEntity.builder()
                        .uuid(uuid)
                        .playerName(nameFor(uuid, null))
                        .cash(0.0)
                        .bank(0.0)
                        .build();
                created.setId(createdAccountId(uuid));
                beforeAccountWrite.run();
                // Refused only when another server created this player's account meanwhile: nothing left to do.
                insertAccount(created);
            }
            // Every such account is on disk before its empty wallet is removed; a start interrupted in
            // between finds the account and only removes the rows.
            flush(accounts);
        }
        // Durable like every other removal, so a restart cannot bring the rows back.
        remove(empty);
    }

    /**
     * Steps 2 and 3 for every player with a marked row: credit the account once, then remove the
     * player's rows. Only marked rows are ever removed, so once removal has started every row the
     * player has left is marked, and an account holding the marker's target means "done".
     *
     * <p>A start interrupted while marking can leave a player with some rows marked and some not.
     * The marker records the sum of all the player's rows at marking time, and marking changes only
     * {@code currency_id}, so those unmarked rows are the ones whose amounts, added to the marked
     * rows', give the recorded sum. This start finishes that marking (durably) before it credits or
     * removes anything. Rows that do not add up are left for an operator.
     *
     * <p>Every write here is conditional on what this pass read (UltiKits/UltiEconomy#39). When one does
     * not apply -- another server wrote the player's rows or account since -- the player's rows and
     * account are read again and the decision is made again from them: credited by the other server
     * means only the removal is left, nothing marked left means the other server finished the player,
     * and anything else is decided exactly as on a first reading.
     */
    private void settleMarked() {
        heartbeat.run();
        Map<String, List<CurrencyBalanceEntity>> markedByPlayer = new LinkedHashMap<>();
        Map<String, List<CurrencyBalanceEntity>> unmarkedByPlayer = new LinkedHashMap<>();
        for (CurrencyBalanceEntity row : balances.getAll()) {
            classify(row, markedByPlayer, unmarkedByPlayer);
        }
        markedByPlayer.keySet().removeAll(unsettledPlayers);
        if (markedByPlayer.isEmpty()) {
            return;
        }
        Map<String, PlayerAccountEntity> byUuid = accountsByUuid();
        Pass pass = new Pass();
        for (Map.Entry<String, List<CurrencyBalanceEntity>> player : markedByPlayer.entrySet()) {
            heartbeat.run();
            String uuid = player.getKey();
            List<CurrencyBalanceEntity> markedRows = player.getValue();
            List<CurrencyBalanceEntity> unmarkedRows = unmarkedByPlayer.containsKey(uuid)
                    ? unmarkedByPlayer.get(uuid) : new ArrayList<CurrencyBalanceEntity>();
            PlayerAccountEntity account = byUuid.get(uuid);
            for (int decision = 1; ; decision++) {
                if (settlePlayer(uuid, markedRows, unmarkedRows, account, pass)) {
                    break;
                }
                // A conditional write did not apply: read this player's rows and account again.
                Map<String, List<CurrencyBalanceEntity>> marked = new LinkedHashMap<>();
                Map<String, List<CurrencyBalanceEntity>> unmarked = new LinkedHashMap<>();
                for (CurrencyBalanceEntity row : balances.getAll(where("uuid", uuid))) {
                    classify(row, marked, unmarked);
                }
                List<PlayerAccountEntity> accountRows = accounts.getAll(where("uuid", uuid));
                PlayerAccountEntity reread = accountRows.isEmpty() ? null : accountRows.get(0);
                if (!marked.containsKey(uuid)) {
                    // Nothing marked is left: the server that wrote first finished this player's merge.
                    break;
                }
                markedRows = marked.get(uuid);
                unmarkedRows = unmarked.containsKey(uuid) ? unmarked.get(uuid) : new ArrayList<CurrencyBalanceEntity>();
                account = reread;
                if (decision >= MAX_DECISIONS) {
                    leaveUnsettled(uuid, account, markedRows.get(0));
                    break;
                }
            }
        }
        if (pass.completedMarking) {
            // Every row is marked on disk before any row is removed.
            flush(balances);
        }
        if (pass.credited) {
            // Every credit is on disk before any row is removed.
            flush(accounts);
        }
        remove(pass.markedDone);
    }

    /**
     * Decides and carries out one player's settlement from the rows and account given.
     *
     * @return true when the player is decided -- credited, found credited, or left for an operator;
     *         false when one of its conditional writes did not apply, so the caller reads again
     */
    private boolean settlePlayer(String uuid, List<CurrencyBalanceEntity> markedRows,
                                 List<CurrencyBalanceEntity> unmarkedRows, PlayerAccountEntity account,
                                 Pass pass) {
        Marker m = Marker.parse(markedRows.get(0).getCurrencyId());
        if (m == null || !sameMarker(markedRows)) {
            leaveUnsettled(uuid, account, markedRows.get(0));
            return true;
        }
        if (!unmarkedRows.isEmpty()) {
            if (!addsUpTo(m, markedRows, unmarkedRows)) {
                leaveUnsettled(uuid, account, markedRows.get(0));
                return true;
            }
            // Finish the interrupted marking, so that no row is ever removed unmarked.
            for (CurrencyBalanceEntity row : unmarkedRows) {
                double readCash = row.getCash();
                double readBank = row.getBank();
                row.setCurrencyId(markedRows.get(0).getCurrencyId());
                if (!balances.updateIf(row, where("currency_id", primaryId), where("cash", readCash),
                        where("bank", readBank))) {
                    return false;
                }
                markedRows.add(row);
                pass.completedMarking = true;
            }
            unmarkedRows.clear();
        }
        Double exactCash = exactTarget(m.hasBefore ? m.cashBefore : 0.0, m.cashToAdd);
        Double exactBank = exactTarget(m.hasBefore ? m.bankBefore : 0.0, m.bankToAdd);
        if (exactCash == null || exactBank == null) {
            // Marking never records such a merge; a marker that leads here was not written by it.
            leaveUnsettled(uuid, account, markedRows.get(0));
            return true;
        }
        double targetCash = exactCash;
        double targetBank = exactBank;
        if (account != null && holds(account, targetCash, targetBank)) {
            if (!withinMarker(m, markedRows)) {
                // What an interrupted removal leaves is some of the marked rows, so never more than
                // the marker's amounts; more means these rows were not marked by this merge.
                leaveUnsettled(uuid, account, markedRows.get(0));
                return true;
            }
            // Credited by an earlier, interrupted start, or by another server: only the removal is left.
            pass.markedDone.addAll(markedRows);
            return true;
        }
        if (!addsUpTo(m, markedRows, new ArrayList<CurrencyBalanceEntity>())) {
            // Not credited yet, so every row the marking recorded is still there, holding what it
            // held (marking changes only currency_id): together they hold exactly the marker's
            // amounts. Rows that do not were not marked by this merge -- a currency id that only
            // has the marker's shape -- and move nothing.
            leaveUnsettled(uuid, account, markedRows.get(0));
            return true;
        }
        if (!m.hasBefore && account == null) {
            account = PlayerAccountEntity.builder()
                    .uuid(uuid)
                    .playerName(nameFor(uuid, null))
                    .cash(targetCash)
                    .bank(targetBank)
                    .build();
            account.setId(createdAccountId(uuid));
            beforeAccountWrite.run();
            if (!insertAccount(account)) {
                return false;
            }
        } else if (m.hasBefore && account != null && holds(account, m.cashBefore, m.bankBefore)) {
            account.setCash(targetCash);
            account.setBank(targetBank);
            beforeAccountWrite.run();
            // Applies only while the account still holds the "before" balances this pass read.
            if (!accounts.updateIf(account, where("cash", m.cashBefore), where("bank", m.bankBefore))) {
                return false;
            }
        } else {
            leaveUnsettled(uuid, account, markedRows.get(0));
            return true;
        }
        pass.credited = true;
        pass.markedDone.addAll(markedRows);
        merged++;
        cashAdded = cashAdded.add(m.cashToAdd);
        bankAdded = bankAdded.add(m.bankToAdd);
        plugin.getLogger().info(EconomyText.plain(messages, "economy.log.wallet_merge.player", Arg.string("cash", String.valueOf(m.cashToAdd.toPlainString())), Arg.string("bank", String.valueOf(m.bankToAdd.toPlainString())), Arg.string("player", String.valueOf(nameFor(uuid, account))), Arg.string("final_cash", String.valueOf(plain(targetCash))), Arg.string("final_bank", String.valueOf(plain(targetBank)))));
        return true;
    }

    /**
     * Inserts an account this merge creates. On SQLite and MySQL the table's primary key refuses a
     * second account with the same id, so a refused insert whose id is now stored means another server
     * created this player's account since this one read the accounts.
     *
     * @return true when this insert stored the account; false when another server's did
     */
    private boolean insertAccount(PlayerAccountEntity created) {
        try {
            accounts.insert(created);
            return true;
        } catch (RuntimeException e) {
            if (accounts.getById(created.getId()) != null) {
                return false;
            }
            throw e;
        }
    }

    /**
     * The id of an account this merge creates for {@code uuid}: the same on every server, so on SQLite and
     * MySQL the table's primary key refuses a second server's insert of the same player's account
     * (UltiKits/UltiEconomy#39); and a plain UUID (a name-based, version 3 one), because the JSON backend
     * stores each record as {@code <id>.json} and Windows refuses a file name containing {@code :}.
     * Normal account creation uses this same key. Existing random ids stay unchanged.
     */
    static String createdAccountId(String uuid) {
        return UUID.nameUUIDFromBytes((CREATED_ACCOUNT_NAMESPACE + uuid).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Files a second-wallet row under its player: marked by this merge, or still the primary currency's. */
    private void classify(CurrencyBalanceEntity row, Map<String, List<CurrencyBalanceEntity>> markedByPlayer,
                          Map<String, List<CurrencyBalanceEntity>> unmarkedByPlayer) {
        String id = row.getCurrencyId();
        if (id != null && id.startsWith(MARKER_PREFIX)) {
            add(markedByPlayer, row);
        } else if (primaryId.equals(id)) {
            add(unmarkedByPlayer, row);
        }
    }

    private static WhereCondition where(String column, Object value) {
        return WhereCondition.builder().column(column).value(value).build();
    }

    /** What one settle pass has done so far, for the flushes and the removal at its end. */
    private static final class Pass {
        private final List<CurrencyBalanceEntity> markedDone = new ArrayList<>();
        private boolean credited;
        private boolean completedMarking;
    }

    /** Removes {@code rows} and makes the removal durable before returning. */
    private void remove(List<CurrencyBalanceEntity> rows) {
        if (rows.isEmpty()) {
            return;
        }
        for (CurrencyBalanceEntity row : rows) {
            heartbeat.run();
            balances.delById(row.getId());
        }
        flush(balances);
        if (balances instanceof Cached) {
            ((Cached) balances).gc();
        }
    }

    private void leaveUnsettled(String uuid, PlayerAccountEntity account, CurrencyBalanceEntity row) {
        unsettledPlayers.add(uuid);
        Marker m = Marker.parse(row.getCurrencyId());
        plugin.getLogger().warn(EconomyText.plain(messages, "economy.log.wallet_merge.unsettled", Arg.string("player", String.valueOf(nameFor(uuid, account))), Arg.string("cash", String.valueOf(m != null ? m.cashToAdd.toPlainString() : plain(row.getCash()))), Arg.string("bank", String.valueOf(m != null ? m.bankToAdd.toPlainString() : plain(row.getBank()))), Arg.string("currency", String.valueOf(row.getCurrencyId()))));
    }

    /**
     * The balance a merge stores: {@code before} plus {@code add}, added as the decimals they print
     * as (so 0.1 + 0.2 is 0.3), or null when no balance can hold that sum exactly -- it overflows, it
     * has more significant digits than a balance keeps, or {@code before} is not a number. One rule
     * instead of one check per way a sum can go wrong: the credit writes this absolute value, and
     * "the account already holds it" must mean "credited", which only an exact sum guarantees (a sum
     * that rounded back to {@code before} would read as done and lose the rows). Deterministic, so a
     * later start computes the same value from the same marker.
     */
    static Double exactTarget(double before, BigDecimal add) {
        if (!Double.isFinite(before)) {
            return null;
        }
        BigDecimal sum = BigDecimal.valueOf(before).add(add);
        double target = sum.doubleValue();
        if (!Double.isFinite(target) || BigDecimal.valueOf(target).compareTo(sum) != 0) {
            return null;
        }
        return target;
    }

    /** The first row holding an amount that is not a finite number, or null. */
    private static CurrencyBalanceEntity firstNonFinite(List<CurrencyBalanceEntity> rows) {
        for (CurrencyBalanceEntity row : rows) {
            if (!Double.isFinite(row.getCash()) || !Double.isFinite(row.getBank())) {
                return row;
            }
        }
        return null;
    }

    /** Whether every marked row carries the same marker, as one marking writes. */
    private static boolean sameMarker(List<CurrencyBalanceEntity> markedRows) {
        String first = markedRows.get(0).getCurrencyId();
        for (CurrencyBalanceEntity row : markedRows) {
            if (!first.equals(row.getCurrencyId())) {
                return false;
            }
        }
        return true;
    }

    /** Whether the marked and unmarked rows together hold exactly the sums the marker recorded. */
    private static boolean addsUpTo(Marker m, List<CurrencyBalanceEntity> markedRows,
                                    List<CurrencyBalanceEntity> unmarkedRows) {
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal bank = BigDecimal.ZERO;
        List<CurrencyBalanceEntity> all = new ArrayList<>(markedRows);
        all.addAll(unmarkedRows);
        for (CurrencyBalanceEntity row : all) {
            cash = cash.add(positivePart(row.getCash()));
            bank = bank.add(positivePart(row.getBank()));
        }
        return cash.compareTo(m.cashToAdd) == 0 && bank.compareTo(m.bankToAdd) == 0;
    }

    /** Whether the rows hold, together, no more than the marker's amounts (the part of them left). */
    private static boolean withinMarker(Marker m, List<CurrencyBalanceEntity> rows) {
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal bank = BigDecimal.ZERO;
        for (CurrencyBalanceEntity row : rows) {
            cash = cash.add(positivePart(row.getCash()));
            bank = bank.add(positivePart(row.getBank()));
        }
        return cash.compareTo(m.cashToAdd) <= 0 && bank.compareTo(m.bankToAdd) <= 0;
    }

    /** {@code amount} when it is above 0, as the exact decimal it prints as; otherwise 0. */
    private static BigDecimal positivePart(double amount) {
        return amount > 0 ? BigDecimal.valueOf(amount) : BigDecimal.ZERO;
    }

    private static Map<String, List<CurrencyBalanceEntity>> group(List<CurrencyBalanceEntity> rows) {
        Map<String, List<CurrencyBalanceEntity>> byPlayer = new LinkedHashMap<>();
        for (CurrencyBalanceEntity row : rows) {
            add(byPlayer, row);
        }
        return byPlayer;
    }

    private static void add(Map<String, List<CurrencyBalanceEntity>> byPlayer, CurrencyBalanceEntity row) {
        List<CurrencyBalanceEntity> list = byPlayer.get(row.getUuid());
        if (list == null) {
            list = new ArrayList<>();
            byPlayer.put(row.getUuid(), list);
        }
        list.add(row);
    }

    private Map<String, PlayerAccountEntity> accountsByUuid() {
        Map<String, PlayerAccountEntity> byUuid = new HashMap<>();
        for (PlayerAccountEntity account : accounts.getAll()) {
            if (!byUuid.containsKey(account.getUuid())) {
                byUuid.put(account.getUuid(), account);
            }
        }
        return byUuid;
    }

    private String nameFor(String uuid, PlayerAccountEntity account) {
        if (account != null && account.getPlayerName() != null) {
            return account.getPlayerName();
        }
        return nameOf.apply(uuid);
    }

    private static boolean holds(PlayerAccountEntity account, double cash, double bank) {
        return account.getCash() == cash && account.getBank() == bank;
    }

    /**
     * An amount as the marker stores it, short enough that a whole marker fits the
     * {@code VARCHAR(255)} column the framework gives {@code currency_id}: the plain decimal when it
     * is short (every realistic balance), else its scientific form, else -- only for an absurd sum
     * with hundreds of significant digits -- the nearest {@code double}, which then fails
     * {@link #addsUpTo} and leaves the player for an operator rather than moving a wrong amount.
     */
    private static String encode(BigDecimal amount) {
        String plain = amount.toPlainString();
        if (plain.length() <= 40) {
            return plain;
        }
        String scientific = amount.stripTrailingZeros().toString();
        return scientific.length() <= 40 ? scientific : Double.toString(amount.doubleValue());
    }

    private static String plain(double amount) {
        return BigDecimal.valueOf(amount).toPlainString();
    }

    private static void flush(DataOperator<?> operator) {
        if (operator instanceof Cached) {
            ((Cached) operator).flush();
        }
    }

    /** A parsed {@link #MARKER_PREFIX} currency id. */
    private static final class Marker {
        private boolean hasBefore;
        private double cashBefore;
        private double bankBefore;
        private BigDecimal cashToAdd;
        private BigDecimal bankToAdd;

        static Marker parse(String currencyId) {
            try {
                String[] parts = currencyId.substring(MARKER_PREFIX.length()).split(":");
                if (parts.length != 2) {
                    return null;
                }
                Marker m = new Marker();
                if (!NONE.equals(parts[0])) {
                    String[] before = parts[0].split("/");
                    if (before.length != 2) {
                        return null;
                    }
                    m.hasBefore = true;
                    m.cashBefore = Double.parseDouble(before[0]);
                    m.bankBefore = Double.parseDouble(before[1]);
                }
                String[] add = parts[1].split("/");
                if (add.length != 2) {
                    return null;
                }
                m.cashToAdd = new BigDecimal(add[0]);
                m.bankToAdd = new BigDecimal(add[1]);
                return m;
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
