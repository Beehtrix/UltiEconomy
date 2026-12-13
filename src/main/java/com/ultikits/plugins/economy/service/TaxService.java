package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.exceptions.DataAccessException;
import com.ultikits.ultitools.exceptions.ErrorCode;
import com.ultikits.ultitools.interfaces.Cached;
import com.ultikits.ultitools.interfaces.DataOperator;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

public class TaxService {

    private final EconomyConfig config;
    private final DataOperator<TreasuryEntity> treasuryDataOperator;

    public TaxService(EconomyConfig config, DataOperator<TreasuryEntity> treasuryDataOperator) {
        this.config = config;
        this.treasuryDataOperator = treasuryDataOperator;
    }

    /**
     * The tax a transfer of {@code amount} pays, or 0 when no transaction tax applies.
     *
     * <p>{@code tax.enabled} is the master switch over all taxation and is checked first, then
     * {@code tax.transaction-tax.enabled}. Both are read on every call rather than cached, so a
     * {@code /ul reload} that changes either one applies to the next transfer (UltiKits/UltiEconomy#16).
     */
    public double calculateTransactionTax(double amount) {
        if (!Double.isFinite(amount)) {
            return config.isTaxEnabled() && config.isTransactionTaxEnabled()
                    ? amount * config.getTransactionTaxRate() : 0.0;
        }
        return calculateTransactionTax(BigDecimal.valueOf(amount)).doubleValue();
    }

    BigDecimal calculateTransactionTax(BigDecimal amount) {
        if (!config.isTaxEnabled() || !config.isTransactionTaxEnabled()) {
            return BigDecimal.ZERO;
        }
        return amount.multiply(BigDecimal.valueOf(config.getTransactionTaxRate()));
    }

    /** How many times one treasury change is attempted when another writer keeps changing the row. */
    private static final int MAX_WRITE_ATTEMPTS = 3;

    /** Whether the last treasury change on this thread gave up under contention. */
    private final ThreadLocal<Boolean> lastWriteBusy = ThreadLocal.withInitial(() -> Boolean.FALSE);

    /**
     * Whether the last treasury deposit or withdrawal on this thread failed only because another server
     * kept changing the row on every attempt (UltiKits/UltiEconomy#41); a caller then replies "busy, try
     * again" rather than "not enough in the treasury".
     *
     * @return true when the last change on this thread gave up under contention
     */
    public boolean isLastWriteBusy() {
        return lastWriteBusy.get();
    }

    /**
     * Adds {@code amount} to the treasury of {@code currencyId}. The write applies only while the row
     * still holds the balance read ({@code DataOperator#updateIf}), so a deposit another server made in
     * between is not overwritten (UltiKits/UltiEconomy#41); when it does not apply, the row is read
     * again, at most {@link #MAX_WRITE_ATTEMPTS} times. With no row -- none yet, or removed after it was
     * read (UltiKits/UltiEconomy#42) -- a row is created with an id derived from the currency
     * ({@link #treasuryId}), so two servers making the first deposit at once create one row: the second
     * insert is refused and that server reads again and adds to the row.
     *
     * @return true when the amount was stored; false on overflow, non-finite input or repeated contention
     */
    public boolean depositToTreasury(double amount, String currencyId) throws IllegalAccessException {
        lastWriteBusy.set(false);
        if (!Double.isFinite(amount)) {
            return false;
        }
        if (!(treasuryDataOperator instanceof Cached)) {
            return deposit(amount, currencyId);
        }
        // Keep JSON row creation and the balance update in the same transaction.
        try {
            return treasuryDataOperator.transaction(() -> deposit(amount, currencyId));
        } catch (IllegalAccessException | RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new DataAccessException(ErrorCode.TRANSACTION_FAILED, "Treasury deposit failed", failure);
        }
    }

    private boolean deposit(double amount, String currencyId) throws IllegalAccessException {
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            List<TreasuryEntity> results = treasuryDataOperator.query()
                    .where("currency_id").eq(currencyId)
                    .list();
            TreasuryEntity existing;
            if (!results.isEmpty()) {
                existing = results.get(0);
            } else {
                // A joined JSON transaction may not lock on read. Insert zero to acquire the write
                // lock, then read the winning row because JSON silently ignores duplicate keys.
                boolean cached = treasuryDataOperator instanceof Cached;
                TreasuryEntity entity = TreasuryEntity.builder()
                        .currencyId(currencyId)
                        .balance(cached ? 0 : amount)
                        .build();
                entity.setId(treasuryId(currencyId));
                try {
                    treasuryDataOperator.insert(entity);
                } catch (RuntimeException e) {
                    // The primary key refused it: another server created this currency's row first.
                    if (treasuryDataOperator.getById(entity.getId()) == null) {
                        throw e;
                    }
                    continue;
                }
                if (!cached) {
                    return true;
                }
                existing = treasuryDataOperator.getById(entity.getId());
            }
            double read = existing.getBalance();
            double balance = read + amount;
            if (!Double.isFinite(balance)) {
                return false;
            }
            existing.setBalance(balance);
            if (treasuryDataOperator.updateIf(existing, balanceIs(read))) {
                return true;
            }
            existing.setBalance(read);
        }
        lastWriteBusy.set(true);
        return false;
    }

    public double getTreasuryBalance(String currencyId) {
        List<TreasuryEntity> results = treasuryDataOperator.query()
                .where("currency_id").eq(currencyId)
                .list();
        if (results.isEmpty()) {
            return 0.0;
        }
        return results.get(0).getBalance();
    }

    /**
     * Takes {@code amount} from the treasury of {@code currencyId}: false when there is no row or not
     * enough in it. Conditional on the balance read, like {@link #depositToTreasury}; when the write does
     * not apply the row is read again and the withdrawal decided again (it may now be unaffordable, or
     * the row gone, UltiKits/UltiEconomy#42), at most {@link #MAX_WRITE_ATTEMPTS} times, then false.
     */
    public boolean withdrawFromTreasury(double amount, String currencyId) throws IllegalAccessException {
        lastWriteBusy.set(false);
        if (!Double.isFinite(amount)) {
            return false;
        }
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            List<TreasuryEntity> results = treasuryDataOperator.query()
                    .where("currency_id").eq(currencyId)
                    .list();
            if (results.isEmpty()) {
                return false;
            }
            TreasuryEntity entry = results.get(0);
            double read = entry.getBalance();
            if (read < amount || !Double.isFinite(read - amount)) {
                return false;
            }
            entry.setBalance(read - amount);
            if (treasuryDataOperator.updateIf(entry, balanceIs(read))) {
                return true;
            }
            entry.setBalance(read);
        }
        lastWriteBusy.set(true);
        return false;
    }

    /**
     * The id a treasury row this class creates gets: the same for a currency on every server, so the
     * primary key admits one; a plain (name-based) UUID, safe as a JSON file name.
     */
    static String treasuryId(String currencyId) {
        return UUID.nameUUIDFromBytes(("UltiEconomy treasury:" + currencyId).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static WhereCondition balanceIs(double balance) {
        return WhereCondition.builder().column("balance").value(balance).build();
    }
}
