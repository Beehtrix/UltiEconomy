package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;

import java.util.OptionalDouble;
import java.util.UUID;

public interface EconomyService {

    // --- Account-wallet methods ---
    // The primary currency's one wallet: the account row (economy_accounts) that Vault, /money,
    // /pay and /bank use. The currency-aware methods below, given the primary currency's id,
    // read and write this same wallet (UltiKits/UltiEconomy#25).

    /** The service received a non-finite balance despite the configuration fallback. */
    final class InvalidInitialCashException extends IllegalArgumentException {
        InvalidInitialCashException(String currencyId, double value) {
            super("initial-cash for " + currencyId + " must be finite (configured " + value + ")");
        }
    }

    PlayerAccountEntity getAccount(UUID playerUuid);

    PlayerAccountEntity getOrCreateAccount(UUID playerUuid, String playerName);

    /** Returns true only if this call inserted the primary account. */
    boolean createAccountIfAbsent(UUID playerUuid, String playerName);

    boolean hasAccount(UUID playerUuid);

    double getCash(UUID playerUuid);

    double getBank(UUID playerUuid);

    double getTotalWealth(UUID playerUuid);

    boolean setCash(UUID playerUuid, double amount);

    boolean setBank(UUID playerUuid, double amount);

    boolean addCash(UUID playerUuid, double amount);

    /** Returns the resulting balance on success. Legacy implementations can only read it separately. */
    default OptionalDouble addCashWithBalance(UUID playerUuid, double amount) {
        return addCash(playerUuid, amount) ? OptionalDouble.of(getCash(playerUuid)) : OptionalDouble.empty();
    }

    boolean addBank(UUID playerUuid, double amount);

    boolean takeCash(UUID playerUuid, double amount);

    /** Returns the resulting balance on success. Legacy implementations can only read it separately. */
    default OptionalDouble takeCashWithBalance(UUID playerUuid, double amount) {
        return takeCash(playerUuid, amount) ? OptionalDouble.of(getCash(playerUuid)) : OptionalDouble.empty();
    }

    boolean takeBank(UUID playerUuid, double amount);

    boolean transfer(UUID from, UUID to, double amount);

    /**
     * Transfers primary-currency cash and reports what the receiver was credited after tax.
     *
     * @return the receipt; {@link TransferReceipt#isSuccess()} is what {@link #transfer(UUID, UUID, double)} returns
     */
    TransferReceipt transferWithReceipt(UUID from, UUID to, double amount);

    boolean depositToBank(UUID playerUuid, double amount);

    boolean withdrawFromBank(UUID playerUuid, double amount);

    String formatAmount(double amount);

    // --- Currency-aware methods ---
    // A non-primary currency has its own row in currency_balances; the primary currency's id is
    // routed to the account-wallet methods above.

    CurrencyBalanceEntity getBalance(UUID playerUuid, String currencyId);

    CurrencyBalanceEntity getOrCreateBalance(UUID playerUuid, String playerName, String currencyId);

    boolean hasBalance(UUID playerUuid, String currencyId);

    double getCash(UUID playerUuid, String currencyId);

    double getBank(UUID playerUuid, String currencyId);

    double getTotalWealth(UUID playerUuid, String currencyId);

    boolean setCash(UUID playerUuid, double amount, String currencyId);

    boolean setBank(UUID playerUuid, double amount, String currencyId);

    boolean addCash(UUID playerUuid, double amount, String currencyId);

    boolean addBank(UUID playerUuid, double amount, String currencyId);

    boolean takeCash(UUID playerUuid, double amount, String currencyId);

    boolean takeBank(UUID playerUuid, double amount, String currencyId);

    boolean transfer(UUID from, UUID to, double amount, String currencyId);

    /**
     * Transfers cash in a currency and reports what the receiver was credited after tax.
     *
     * @return the receipt; {@link TransferReceipt#isSuccess()} is what {@link #transfer(UUID, UUID, double, String)} returns
     */
    TransferReceipt transferWithReceipt(UUID from, UUID to, double amount, String currencyId);

    boolean depositToBank(UUID playerUuid, double amount, String currencyId);

    boolean withdrawFromBank(UUID playerUuid, double amount, String currencyId);

    String formatAmount(double amount, String currencyId);

    String getPrimaryCurrencyId();

    /**
     * Whether the last balance change made on this thread failed only because another server kept
     * changing the row on every attempt (UltiKits/UltiEconomy#41) -- the balance may well have been
     * enough. A caller replies "busy, try again" instead of "insufficient funds" when this is true.
     *
     * @return true when the last change on this thread gave up under contention
     */
    default boolean isLastChangeBusy() {
        return false;
    }

    /** Whether the last change on this thread refused a non-finite amount or balance. */
    default boolean isLastChangeInvalid() {
        return false;
    }

    /** Whether the last change on this thread would have exceeded the bank balance limit. */
    default boolean isLastChangeBankFull() {
        return false;
    }
}
