package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.text.LegacyConfigText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.text.Text;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.Scheduled;
import com.ultikits.ultitools.annotations.Service;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.DataOperator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import com.ultikits.ultitools.scheduling.Scheduler;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.UUID;
import java.util.function.ObjDoubleConsumer;
import java.util.function.ToDoubleFunction;

/**
 * Pays bank interest every {@code interest.interval} seconds while {@code interest.enabled} is true.
 *
 * <p>The service is created whatever {@code interest.enabled} says at boot. The switch is read at
 * every scheduled run instead, so a {@code /ul reload} that turns interest on or off takes effect at
 * the next payment without rescheduling anything (UltiKits/UltiEconomy#15). Before this release this class
 * was {@code @ConditionalOnConfig} on the same key but nothing ever scheduled it, so no interest was
 * paid on any server.
 */
@Service
public class InterestService {

    private UltiToolsPlugin plugin;
    private final UltiEconomy owner;
    private EconomyService economyService;
    private EconomyConfig config;
    private DataOperator<PlayerAccountEntity> dataOperator;
    private DataOperator<CurrencyBalanceEntity> currencyDataOperator;
    private CurrencyManager currencyManager;

    private final ScheduledWork payments = new ScheduledWork();
    private final Messages messages;

    public InterestService(UltiToolsPlugin plugin, EconomyService economyService) {
        this(plugin, economyService, EconomyText.messagesFor(plugin));
    }

    public InterestService(UltiToolsPlugin plugin, EconomyService economyService, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.economyService = economyService;
        this.config = plugin.getConfig(EconomyConfig.class);
        this.dataOperator = plugin.getDataOperator(PlayerAccountEntity.class);
        this.currencyDataOperator = plugin.getDataOperator(CurrencyBalanceEntity.class);
        this.owner = (UltiEconomy) plugin;
        this.currencyManager = owner.getCurrencyManager();
    }

    /**
     * The scheduled payment: pays interest if {@code interest.enabled} is true right now, and does
     * nothing at all otherwise -- no account is read and nobody is notified.
     *
     * <p>Timing is bound to {@code interest.interval} (seconds) through the framework's config-bound
     * {@code @Scheduled} (UltiKits/UltiTools-Reborn#531) -- the default lives only in
     * {@link EconomyConfig}. The same key is the first delay, so the first payment comes one full
     * interval after the module loads, not at load: paying at load would pay an extra time on every
     * server restart. {@code /ul reload} applies a changed interval keeping the task's place in its
     * cycle, so a reload never pays early and never postpones a payment. The binding is sync only,
     * and requires {@code api-version: 630} in {@code plugin.yml}.
     *
     * <p>Capture the payment terms and online recipients before dispatch. Only successful credits
     * for those players need a server task, even when the database holds many offline accounts.
     *
     * <p>Every server that runs this task pays the full rate on every balance in its database. If
     * several servers share one database, interest must be on for exactly one of them (the load-time
     * warning says so).
     */
    @Scheduled(config = EconomyConfig.class, periodKey = "interest.interval", delayKey = "interest.interval")
    public void payInterestIfEnabled() {
        if (!config.isInterestEnabled()) {
            return;
        }
        Scheduler scheduler = plugin.getContext().getBean(Scheduler.class);
        var global = scheduler.global();
        var terms = terms();
        var online = Bukkit.getOnlinePlayers().stream()
                .map(player -> player.getUniqueId().toString()).collect(Collectors.toSet());
        payments.submit(scheduler.async(), () -> distributeInterest(terms, (uuid, notification) -> {
            if (!owner.isUnloading() && online.contains(uuid)) {
                global.execute(notification);
            }
        }));
    }

    /**
     * Distributes interest to all accounts with positive bank balance.
     * Handles both primary currency (PlayerAccountEntity) and per-currency balances
     * (CurrencyBalanceEntity) for bank-enabled currencies.
     * Called by {@link #payInterestIfEnabled()} on the framework's schedule.
     *
     * <p>Which balances earn interest: the primary currency's bank balance on the account row
     * ({@link PlayerAccountEntity}, what {@code /bank}, {@code /money}, {@code /eco check} and Vault
     * show), once per player; and the bank balance of every other currency whose
     * {@code bank-enabled} is true. The account row is the primary currency's only wallet
     * (UltiKits/UltiEconomy#25): the module creates no per-currency row for it, and merges the ones
     * 2.0.0 created into the accounts at load. Should one exist anyway, it earns nothing, so a player
     * is paid once for the primary currency and the per-payment cap is
     * {@code interest.max-interest}, not twice it.
     *
     * <p>How a payment writes (found reviewing UltiKits/UltiEconomy#15):
     * <ul>
     *   <li>Conditional writes protect against concurrent changes after each scan.</li>
     *   <li>A payment never takes a bank balance above its cap -- {@code bank.max-balance} for the
     *       primary currency, the currency's own {@code max-bank-balance} otherwise, each only when
     *       above 0, the same caps a deposit obeys. The credit is the smallest of rate x balance,
     *       {@code interest.max-interest} (when above 0) and the room left under the cap; a balance
     *       with no room gets nothing.</li>
     *   <li>The owner is told only after the write succeeded. A write that fails -- it throws, or it
     *       matches no stored row because another writer removed the row after it was read -- is
     *       logged, the row keeps its old balance, and the payment carries on with the next row.</li>
     * </ul>
     */
    public void distributeInterest() {
        distributeInterest(terms(), (uuid, notification) -> notification.run());
    }

    private void distributeInterest(Terms terms, BiConsumer<String, Runnable> notify) {
        // Primary currency interest
        List<PlayerAccountEntity> accounts = WalletScan.read(dataOperator, owner::isUnloading);
        for (PlayerAccountEntity account : accounts) {
            if (owner.isUnloading()) {
                return;
            }
            double interest = pay(dataOperator, account, PlayerAccountEntity::getCash, PlayerAccountEntity::getBank,
                    PlayerAccountEntity::setBank, row -> terms.creditFor(row.getBank(), terms.primaryCap()));
            if (interest > 0) {
                notify.accept(account.getUuid(), () -> notifyPlayer(account.getUuid(), interest));
            }
        }

        // Per-currency interest
        if (owner.isUnloading() || currencyDataOperator == null || currencyManager == null) {
            return;
        }

        List<CurrencyBalanceEntity> currencyBalances = WalletScan.read(currencyDataOperator, owner::isUnloading);
        for (CurrencyBalanceEntity balance : currencyBalances) {
            if (owner.isUnloading()) {
                return;
            }
            // The primary currency is paid once, above, on the account row -- its only wallet, the
            // bank balance /bank, /money, /eco check and Vault show. A per-currency row for it is no
            // longer created (UltiKits/UltiEconomy#25); should one exist it earns nothing.
            if (currencyManager.getPrimaryCurrencyId().equals(balance.getCurrencyId())) {
                continue;
            }
            CurrencyDefinition def = currencyManager.getCurrency(balance.getCurrencyId());
            if (def == null || !def.isBankEnabled()) {
                continue;
            }
            double interest = pay(currencyDataOperator, balance, CurrencyBalanceEntity::getCash,
                    CurrencyBalanceEntity::getBank, CurrencyBalanceEntity::setBank,
                    row -> terms.creditFor(row.getBank(), def.getMaxBankBalance()));
            if (interest > 0) {
                notify.accept(balance.getUuid(),
                        () -> notifyPlayer(balance.getUuid(), interest, balance.getCurrencyId()));
            }
        }
    }

    private Terms terms() {
        return new Terms(config.getInterestRate(), config.getMaxInterest(), config.getMaxBankBalance());
    }

    private record Terms(double rate, double maxInterest, double primaryCap) {
        double creditFor(double bank, double cap) {
            double interest = bank <= 0 ? 0 : bank * rate;
            if (maxInterest > 0) {
                interest = Math.min(interest, maxInterest);
            }
            return cap > 0 ? Math.min(interest, cap - bank) : interest;
        }
    }

    /** How many times one row's payment is attempted when another writer keeps changing the row. */
    private static final int MAX_WRITE_ATTEMPTS = 3;

    /**
     * Credits one row its interest and writes it so that the write applies only while the stored row
     * still holds the cash and bank this payment read ({@code DataOperator#updateIf},
     * UltiKits/UltiEconomy#41): a change another server made in between -- a deposit, a payment -- is
     * not overwritten. When the write does not apply the row is read again by id and its interest
     * worked out again from the balance now stored, at most {@link #MAX_WRITE_ATTEMPTS} times.
     *
     * <p>A failure -- the write throws, the row is gone on the re-read (another writer removed it,
     * UltiKits/UltiEconomy#40), or it kept changing on every attempt -- is logged, the row object keeps
     * its old balance, and 0 comes back, so the caller tells nobody.
     *
     * @return the interest written, or 0 when nothing was credited
     */
    private <T extends com.ultikits.ultitools.abstracts.data.BaseDataEntity<String>> double pay(
            DataOperator<T> operator, T row, ToDoubleFunction<T> cash, ToDoubleFunction<T> bank,
            ObjDoubleConsumer<T> setBank, ToDoubleFunction<T> creditFor) {
        T current = row;
        for (int attempt = 1; ; attempt++) {
            double readCash = cash.applyAsDouble(current);
            double before = bank.applyAsDouble(current);
            double interest = creditFor.applyAsDouble(current);
            if (!Double.isFinite(readCash) || !Double.isFinite(before + interest)) {
                logFailure(Text.of(messages.key("economy.error.invalid_amount")));
                return 0;
            }
            if (interest <= 0) {
                return 0;
            }
            boolean written;
            try (var ignored = SqliteWrites.acquire(operator)) {
                // Unload may have started while the scan or a competing transfer held us up.
                if (owner.isUnloading()) {
                    return 0;
                }
                setBank.accept(current, before + interest);
                written = operator.updateIf(current, where("cash", readCash), where("bank", before));
            } catch (RuntimeException e) {
                setBank.accept(current, before);
                logFailure(Text.plain(String.valueOf(e.getMessage())));
                return 0;
            }
            if (written) {
                return interest;
            }
            setBank.accept(current, before);
            T fresh = operator.getById(current.getId());
            if (fresh == null) {
                logFailure(Text.of(messages.key("economy.log.interest_row_gone")));
                return 0;
            }
            if (attempt >= MAX_WRITE_ATTEMPTS) {
                logFailure(Text.of(messages.key("economy.log.write_contended")));
                return 0;
            }
            current = fresh;
        }
    }

    private void logFailure(Text reason) {
        plugin.getLogger().error(EconomyText.plain(messages, "economy.log.interest_write_failed", Arg.text("reason", reason)));
    }

    private static WhereCondition where(String column, double value) {
        return WhereCondition.builder().column(column).value(value).build();
    }

    /**
     * Calculates interest for a specific bank balance.
     * Visible for testing.
     */
    double calculateInterest(double bankBalance) {
        return terms().creditFor(bankBalance, -1);
    }

    private void notifyPlayer(String uuid, double interest) {
        try {
            Player player = Bukkit.getPlayer(UUID.fromString(uuid));
            if (player != null && player.isOnline()) {
                String formatted = economyService.formatAmount(interest);
                EconomyText.send(messages, player, "economy.interest.received", Arg.component("amount", LegacyConfigText.text(formatted)));
            }
        } catch (IllegalArgumentException ignored) {
            // Invalid UUID — skip notification
        }
    }

    private void notifyPlayer(String uuid, double interest, String currencyId) {
        try {
            Player player = Bukkit.getPlayer(UUID.fromString(uuid));
            if (player != null && player.isOnline()) {
                String formatted = economyService.formatAmount(interest, currencyId);
                CurrencyDefinition def = currencyManager.getCurrency(currencyId);
                String currencyName = def != null ? def.getDisplayName() : currencyId;
                EconomyText.send(messages, player, "economy.interest.received_currency",
                        Arg.component("currency", LegacyConfigText.text(currencyName)),
                        Arg.component("amount", LegacyConfigText.text(formatted)));
            }
        } catch (IllegalArgumentException ignored) {
            // Invalid UUID — skip notification
        }
    }
}
