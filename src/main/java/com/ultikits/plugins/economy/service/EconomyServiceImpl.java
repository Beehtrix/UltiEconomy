package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.text.AmountFormat;
import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.text.Text;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.abstracts.data.BaseDataEntity;
import com.ultikits.ultitools.annotations.Service;
import com.ultikits.ultitools.exceptions.DataAccessException;
import com.ultikits.ultitools.exceptions.ErrorCode;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.Cached;
import com.ultikits.ultitools.interfaces.DataOperator;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.util.List;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class EconomyServiceImpl implements EconomyService {

    private UltiToolsPlugin plugin;
    private DataOperator<PlayerAccountEntity> dataOperator;
    private EconomyConfig config;
    private DataOperator<CurrencyBalanceEntity> currencyDataOperator;
    private CurrencyManager currencyManager;
    private TaxService taxService;
    private final DecimalFormat decimalFormat = new DecimalFormat("#,##0.00");

    private final Messages messages;

    public EconomyServiceImpl(UltiToolsPlugin plugin) {
        this(plugin, EconomyText.messagesFor(plugin));
    }

    public EconomyServiceImpl(UltiToolsPlugin plugin, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.dataOperator = plugin.getDataOperator(PlayerAccountEntity.class);
        this.config = plugin.getConfig(EconomyConfig.class);
        this.currencyDataOperator = plugin.getDataOperator(CurrencyBalanceEntity.class);
        this.currencyManager = ((UltiEconomy) plugin).getCurrencyManager();
        this.taxService = new TaxService(
                plugin.getConfig(EconomyConfig.class),
                plugin.getDataOperator(TreasuryEntity.class));
    }

    public void setTaxService(TaxService taxService) {
        this.taxService = taxService;
    }

    // --- Account-wallet methods ---
    // The primary currency's one and only wallet: the account row (table economy_accounts) that
    // Vault, /money, /pay, /bank and /eco use. The currency-aware methods below route the primary
    // currency's id here, so the primary currency is never kept anywhere else
    // (UltiKits/UltiEconomy#25).

    @Override
    public PlayerAccountEntity getAccount(UUID playerUuid) {
        List<PlayerAccountEntity> results = dataOperator.query()
                .where("uuid").eq(playerUuid.toString())
                .list();
        return firstWallet(results, playerUuid, "primary account");
    }

    @Override
    public PlayerAccountEntity getOrCreateAccount(UUID playerUuid, String playerName) {
        PlayerAccountEntity account = getAccount(playerUuid);
        if (account != null) {
            return account;
        }
        account = PlayerAccountEntity.builder()
                .uuid(playerUuid.toString())
                .playerName(playerName)
                .cash(initialBalance(config.getInitialCash(), null))
                .bank(0.0)
                .build();
        account.setId(PrimaryWalletMerge.createdAccountId(playerUuid.toString()));
        return insertWallet(dataOperator, account, () -> getAccount(playerUuid));
    }

    private <T> T firstWallet(List<T> rows, UUID player, String wallet) {
        if (rows.size() > 1) {
            plugin.getLogger().warn("Duplicate wallets for " + player + " (" + wallet + "), using the first row");
        }
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static <T extends BaseDataEntity<String>> T insertWallet(
            DataOperator<T> operator, T row, Supplier<T> lookup) {
        try {
            operator.insert(row);
            return row;
        } catch (RuntimeException failure) {
            // Another server may have inserted this wallet since the initial lookup.
            T winner = lookup.get();
            if (winner == null) {
                throw failure;
            }
            return winner;
        }
    }

    @Override
    public boolean hasAccount(UUID playerUuid) {
        return getAccount(playerUuid) != null;
    }

    @Override
    public boolean createAccountIfAbsent(UUID playerUuid, String playerName) {
        if (!(dataOperator instanceof Cached)) {
            return insertAccountIfAbsent(playerUuid, playerName);
        }
        // JSON silently ignores duplicate keys. Its transaction locks from the first read.
        try {
            return dataOperator.transaction(() -> insertAccountIfAbsent(playerUuid, playerName));
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new DataAccessException(ErrorCode.TRANSACTION_FAILED, "Account creation failed", failure);
        }
    }

    private boolean insertAccountIfAbsent(UUID playerUuid, String playerName) {
        if (hasAccount(playerUuid)) {
            return false;
        }

        // Competing inserts must use the same primary key, even across servers.
        String uuid = playerUuid.toString();
        var account = new PlayerAccountEntity(uuid, playerName, initialBalance(config.getInitialCash(), null), 0.0);
        account.setId(PrimaryWalletMerge.createdAccountId(uuid));
        try {
            dataOperator.insert(account);
            return true;
        } catch (RuntimeException failure) {
            if (hasAccount(playerUuid)) {
                return false;
            }
            throw failure;
        }
    }

    @Override
    public double getCash(UUID playerUuid) {
        PlayerAccountEntity account = getAccount(playerUuid);
        return account != null ? account.getCash() : 0.0;
    }

    @Override
    public double getBank(UUID playerUuid) {
        PlayerAccountEntity account = getAccount(playerUuid);
        return account != null ? account.getBank() : 0.0;
    }

    @Override
    public double getTotalWealth(UUID playerUuid) {
        PlayerAccountEntity account = getAccount(playerUuid);
        return account != null ? account.getTotalWealth() : 0.0;
    }

    @Override
    public boolean setCash(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount < 0) {
            return false;
        }
        return changeAccount(playerUuid, getAccount(playerUuid), a -> {
            a.setCash(amount);
            return true;
        }) != null;
    }

    @Override
    public boolean setBank(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount < 0) {
            return false;
        }
        return changeAccount(playerUuid, getAccount(playerUuid), a -> {
            a.setBank(amount);
            return true;
        }) != null;
    }

    @Override
    public boolean addCash(UUID playerUuid, double amount) {
        return addCashWithBalance(playerUuid, amount).isPresent();
    }

    @Override
    public OptionalDouble addCashWithBalance(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return OptionalDouble.empty();
        }
        var written = changeAccount(playerUuid, getAccount(playerUuid), a -> {
            a.setCash(a.getCash() + amount);
            return true;
        });
        return written == null ? OptionalDouble.empty() : OptionalDouble.of(written.getCash());
    }

    @Override
    public boolean addBank(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeAccount(playerUuid, getAccount(playerUuid), a -> {
            a.setBank(a.getBank() + amount);
            return true;
        }) != null;
    }

    @Override
    public boolean takeCash(UUID playerUuid, double amount) {
        return takeCashWithBalance(playerUuid, amount).isPresent();
    }

    @Override
    public OptionalDouble takeCashWithBalance(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return OptionalDouble.empty();
        }
        var written = changeAccount(playerUuid, getAccount(playerUuid), a -> {
            if (a.getCash() < amount) {
                return false;
            }
            a.setCash(a.getCash() - amount);
            return true;
        });
        return written == null ? OptionalDouble.empty() : OptionalDouble.of(written.getCash());
    }

    @Override
    public boolean takeBank(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeAccount(playerUuid, getAccount(playerUuid), a -> {
            if (a.getBank() < amount) {
                return false;
            }
            a.setBank(a.getBank() - amount);
            return true;
        }) != null;
    }

    /**
     * The transaction tax on a transfer of {@code amount} by {@code payer}: none for a payer holding
     * {@code tax.transaction-tax.exempt-permission} (UltiKits/UltiEconomy#26). A transfer is started
     * by an online player ({@code /pay}), whose permissions are read here; a payer who is not
     * online cannot be checked and is taxed.
     */
    private double transactionTax(UUID payer, double amount) {
        if (taxService == null) {
            return 0.0;
        }
        String exemptPermission = config.getTransactionTaxExemptPermission();
        if (exemptPermission != null && !exemptPermission.isEmpty()) {
            // No server means no online player whose permission could be read (the service used
            // on its own, outside a running server): the payer is taxed.
            Player player = Bukkit.getServer() == null ? null : Bukkit.getPlayer(payer);
            if (player != null && player.hasPermission(exemptPermission)) {
                return 0.0;
            }
        }
        return exactDouble(taxService.calculateTransactionTax(BigDecimal.valueOf(amount)));
    }

    @Override
    public boolean transfer(UUID from, UUID to, double amount) {
        return transferWithReceipt(from, to, amount).isSuccess();
    }

    @Override
    public TransferReceipt transferWithReceipt(UUID from, UUID to, double amount) {
        if (!beginChange(amount) || amount <= 0 || from.equals(to)) {
            return TransferReceipt.refused();
        }
        TransferReceipt receipt = inTransaction(dataOperator, () -> transferAccounts(from, to, amount));
        if (receipt.isSuccess() && receipt.getTax() > 0 && taxService != null) {
            depositTax(receipt.getTax(), getPrimaryCurrencyId());
        }
        return receipt;
    }

    // Check the decimal values that round-trip through storage on every conditional-write attempt.
    private static double transferCash(double cash, double delta) {
        return exactDouble(BigDecimal.valueOf(cash).add(BigDecimal.valueOf(delta)));
    }

    private static double exactDouble(BigDecimal expected) {
        double updated = expected.doubleValue();
        // Let change() classify overflow and restore the row before any write.
        if (Double.isFinite(updated) && BigDecimal.valueOf(updated).compareTo(expected) != 0) {
            throw new InexactTransfer();
        }
        return updated;
    }

    private static final class InexactTransfer extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private TransferReceipt transferAccounts(UUID from, UUID to, double amount) {
        PlayerAccountEntity sender = getAccount(from);
        if (sender == null || sender.getCash() < amount) {
            return TransferReceipt.refused();
        }
        PlayerAccountEntity receiver = getAccount(to);
        if (receiver == null) {
            return TransferReceipt.refused();
        }
        double tax = transactionTax(from, amount);
        double received = transferCash(amount, -tax);
        // Both conditional writes belong to one storage transaction (#44). A refused credit must
        // abort the callback, not return normally and commit the debit.
        PlayerAccountEntity debited = changeAccount(from, sender, s -> {
            if (s.getCash() < amount) {
                return false;
            }
            s.setCash(transferCash(s.getCash(), -amount));
            return true;
        });
        if (debited == null) {
            return TransferReceipt.refused();
        }
        if (!credited(() -> changeAccount(to, receiver, r -> {
            r.setCash(transferCash(r.getCash(), received));
            return true;
        }), true)) {
            throw new TransferAborted();
        }
        return TransferReceipt.completed(received, tax);
    }

    // Positive bank deltas deposit cash. Recheck both decimal balances on every write attempt.
    private static <T> Change<T> bankMovement(Money<T> money, double bankDelta, double maxBalance) {
        BigDecimal delta = BigDecimal.valueOf(bankDelta);
        return row -> {
            double cash = money.cash(row);
            double bank = money.bank(row);
            if (bankDelta > 0 ? cash < bankDelta : bank < -bankDelta) {
                return false;
            }
            BigDecimal nextCash = BigDecimal.valueOf(cash).subtract(delta);
            BigDecimal nextBank = BigDecimal.valueOf(bank).add(delta);
            double updatedCash = nextCash.doubleValue();
            double updatedBank = nextBank.doubleValue();
            if (!Double.isFinite(updatedCash) || !Double.isFinite(updatedBank)
                    || BigDecimal.valueOf(updatedCash).compareTo(nextCash) != 0
                    || BigDecimal.valueOf(updatedBank).compareTo(nextBank) != 0) {
                lastFailure.set(Failure.INVALID);
                return false;
            }
            if (maxBalance <= 0 || updatedBank <= maxBalance) {
                money.restore(row, updatedCash, updatedBank);
                return true;
            }
            lastFailure.set(Failure.BANK_FULL);
            return false;
        };
    }

    @Override
    public boolean depositToBank(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        if (amount < config.getMinDeposit()) {
            return false;
        }
        double maxBalance = config.getMaxBankBalance();
        return changeAccount(playerUuid, getAccount(playerUuid),
                bankMovement(ACCOUNT_MONEY, amount, maxBalance)) != null;
    }

    @Override
    public boolean withdrawFromBank(UUID playerUuid, double amount) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeAccount(playerUuid, getAccount(playerUuid),
                bankMovement(ACCOUNT_MONEY, -amount, -1)) != null;
    }

    private String formatNumber(double amount) {
        return decimalFormat.format(AmountFormat.truncate(amount));
    }

    @Override
    public String formatAmount(double amount) {
        return config.getCurrencySymbol() + formatNumber(amount);
    }

    // --- Currency-aware methods ---
    // A non-primary currency keeps its own row in currency_balances. The primary currency's id is
    // routed to the account-wallet methods above, whichever path names it (/money coins,
    // /pay ... coins, /eco ... coins, /note ... coins, %ultieconomy_coins_*%), so the primary
    // currency has exactly one wallet. Its limits come from config.yml (maintainer decision
    // 2026-09-24, UltiKits/UltiEconomy#25).

    /** Whether {@code currencyId} names the primary currency, whose one wallet is the account row. */
    private boolean isPrimary(String currencyId) {
        return currencyManager != null && currencyManager.getPrimaryCurrencyId().equals(currencyId);
    }

    /**
     * The primary currency's balance as a detached snapshot of the account row, or null when the
     * player has no account. Writing to the returned object changes nothing; use the service methods.
     */
    private static CurrencyBalanceEntity accountView(PlayerAccountEntity account, String currencyId) {
        if (account == null) {
            return null;
        }
        return CurrencyBalanceEntity.builder()
                .uuid(account.getUuid())
                .currencyId(currencyId)
                .cash(account.getCash())
                .bank(account.getBank())
                .build();
    }

    @Override
    public CurrencyBalanceEntity getBalance(UUID playerUuid, String currencyId) {
        if (isPrimary(currencyId)) {
            return accountView(getAccount(playerUuid), currencyId);
        }
        List<CurrencyBalanceEntity> results = currencyDataOperator.query()
                .where("uuid").eq(playerUuid.toString())
                .and("currency_id").eq(currencyId)
                .list();
        return firstWallet(results, playerUuid, currencyId);
    }

    @Override
    public CurrencyBalanceEntity getOrCreateBalance(UUID playerUuid, String playerName, String currencyId) {
        if (isPrimary(currencyId)) {
            // Never a second primary-currency row: the account, created with config.yml's initial-cash.
            return accountView(getOrCreateAccount(playerUuid, playerName), currencyId);
        }
        CurrencyBalanceEntity balance = getBalance(playerUuid, currencyId);
        if (balance != null) {
            return balance;
        }
        double initialCash = 0.0;
        if (currencyManager != null) {
            CurrencyDefinition def = currencyManager.getCurrency(currencyId);
            if (def != null) {
                initialCash = def.getInitialCash();
            }
        }
        balance = CurrencyBalanceEntity.builder()
                .uuid(playerUuid.toString())
                .currencyId(currencyId)
                .cash(initialBalance(initialCash, currencyId))
                .bank(0.0)
                .build();
        String key = playerUuid + ":" + currencyId;
        balance.setId(UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString());
        return insertWallet(currencyDataOperator, balance, () -> getBalance(playerUuid, currencyId));
    }

    @Override
    public boolean hasBalance(UUID playerUuid, String currencyId) {
        if (isPrimary(currencyId)) {
            return hasAccount(playerUuid);
        }
        return getBalance(playerUuid, currencyId) != null;
    }

    @Override
    public double getCash(UUID playerUuid, String currencyId) {
        if (isPrimary(currencyId)) {
            return getCash(playerUuid);
        }
        CurrencyBalanceEntity balance = getBalance(playerUuid, currencyId);
        return balance != null ? balance.getCash() : 0.0;
    }

    @Override
    public double getBank(UUID playerUuid, String currencyId) {
        if (isPrimary(currencyId)) {
            return getBank(playerUuid);
        }
        CurrencyBalanceEntity balance = getBalance(playerUuid, currencyId);
        return balance != null ? balance.getBank() : 0.0;
    }

    @Override
    public double getTotalWealth(UUID playerUuid, String currencyId) {
        if (isPrimary(currencyId)) {
            return getTotalWealth(playerUuid);
        }
        CurrencyBalanceEntity balance = getBalance(playerUuid, currencyId);
        return balance != null ? balance.getTotalWealth() : 0.0;
    }

    @Override
    public boolean setCash(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return setCash(playerUuid, amount);
        }
        if (!beginChange(amount) || amount < 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            b.setCash(amount);
            return true;
        }) != null;
    }

    @Override
    public boolean setBank(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return setBank(playerUuid, amount);
        }
        if (!beginChange(amount) || amount < 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            b.setBank(amount);
            return true;
        }) != null;
    }

    @Override
    public boolean addCash(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return addCash(playerUuid, amount);
        }
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            b.setCash(b.getCash() + amount);
            return true;
        }) != null;
    }

    @Override
    public boolean addBank(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return addBank(playerUuid, amount);
        }
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            b.setBank(b.getBank() + amount);
            return true;
        }) != null;
    }

    @Override
    public boolean takeCash(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return takeCash(playerUuid, amount);
        }
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            if (b.getCash() < amount) {
                return false;
            }
            b.setCash(b.getCash() - amount);
            return true;
        }) != null;
    }

    @Override
    public boolean takeBank(UUID playerUuid, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return takeBank(playerUuid, amount);
        }
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId), b -> {
            if (b.getBank() < amount) {
                return false;
            }
            b.setBank(b.getBank() - amount);
            return true;
        }) != null;
    }

    @Override
    public boolean transfer(UUID from, UUID to, double amount, String currencyId) {
        return transferWithReceipt(from, to, amount, currencyId).isSuccess();
    }

    @Override
    public TransferReceipt transferWithReceipt(UUID from, UUID to, double amount, String currencyId) {
        if (isPrimary(currencyId)) {
            return transferWithReceipt(from, to, amount);
        }
        if (!beginChange(amount) || amount <= 0 || from.equals(to)) {
            return TransferReceipt.refused();
        }
        TransferReceipt receipt = inTransaction(currencyDataOperator,
                () -> transferBalances(from, to, amount, currencyId));
        if (receipt.isSuccess() && receipt.getTax() > 0 && taxService != null) {
            depositTax(receipt.getTax(), currencyId);
        }
        return receipt;
    }

    private TransferReceipt transferBalances(UUID from, UUID to, double amount, String currencyId) {
        CurrencyBalanceEntity sender = getBalance(from, currencyId);
        if (sender == null || sender.getCash() < amount) {
            return TransferReceipt.refused();
        }
        CurrencyBalanceEntity receiver = getBalance(to, currencyId);
        if (receiver == null) {
            return TransferReceipt.refused();
        }
        double tax = transactionTax(from, amount);
        double received = transferCash(amount, -tax);
        // The same transaction boundary as the primary wallet: no compensating third write.
        CurrencyBalanceEntity debited = changeBalance(from, currencyId, sender, s -> {
            if (s.getCash() < amount) {
                return false;
            }
            s.setCash(transferCash(s.getCash(), -amount));
            return true;
        });
        if (debited == null) {
            return TransferReceipt.refused();
        }
        if (!credited(() -> changeBalance(to, currencyId, receiver, r -> {
            r.setCash(transferCash(r.getCash(), received));
            return true;
        }), false)) {
            throw new TransferAborted();
        }
        return TransferReceipt.completed(received, tax);
    }

    @Override
    public boolean depositToBank(UUID playerUuid, double amount, String currencyId) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        if (isPrimary(currencyId)) {
            // config.yml governs the primary currency: bank.enabled here, bank.min-deposit and
            // bank.max-balance in depositToBank(UUID, double).
            return config.isBankEnabled() && depositToBank(playerUuid, amount);
        }
        CurrencyDefinition def = currencyManager != null ? currencyManager.getCurrency(currencyId) : null;
        if (def != null) {
            if (!def.isBankEnabled()) {
                return false;
            }
            if (amount < def.getMinDeposit()) {
                return false;
            }
        }
        double maxBalance = def != null ? def.getMaxBankBalance() : -1;
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId),
                bankMovement(BALANCE_MONEY, amount, maxBalance)) != null;
    }

    @Override
    public boolean withdrawFromBank(UUID playerUuid, double amount, String currencyId) {
        if (!beginChange(amount) || amount <= 0) {
            return false;
        }
        if (isPrimary(currencyId)) {
            // config.yml's bank.enabled governs the primary currency, as /withdraw <amount> applies it.
            return config.isBankEnabled() && withdrawFromBank(playerUuid, amount);
        }
        return changeBalance(playerUuid, currencyId, getBalance(playerUuid, currencyId),
                bankMovement(BALANCE_MONEY, -amount, -1)) != null;
    }

    @Override
    public String formatAmount(double amount, String currencyId) {
        if (currencyManager != null) {
            CurrencyDefinition def = currencyManager.getCurrency(currencyId);
            if (def != null) {
                return def.getSymbol() + formatNumber(amount);
            }
        }
        return formatNumber(amount);
    }

    @Override
    public String getPrimaryCurrencyId() {
        return currencyManager != null ? currencyManager.getPrimaryCurrencyId() : "coins";
    }

    public CurrencyManager getCurrencyManager() {
        return currencyManager;
    }

    /** How many times one balance change is attempted when another writer keeps changing the row. */
    private static final int MAX_WRITE_ATTEMPTS = 3;

    private double initialBalance(double cash, String currencyId) {
        if (!Double.isFinite(cash)) {
            boolean primary = currencyId == null;
            var failure = new InvalidInitialCashException(primary ? getPrimaryCurrencyId() : currencyId, cash);
            logWriteFailed(primary, Text.plain(failure.getMessage()));
            throw failure;
        }
        return cash;
    }

    private enum Failure { NONE, BUSY, INVALID, BANK_FULL }

    private static final ThreadLocal<Failure> lastFailure = ThreadLocal.withInitial(() -> Failure.NONE);

    /** Reset the previous result even when this request is refused before reading a row. */
    private static boolean beginChange(double amount) {
        boolean finite = Double.isFinite(amount);
        lastFailure.set(finite ? Failure.NONE : Failure.INVALID);
        return finite;
    }

    @Override
    public boolean isLastChangeBusy() {
        return lastFailure.get() == Failure.BUSY;
    }

    @Override
    public boolean isLastChangeBankFull() {
        return lastFailure.get() == Failure.BANK_FULL;
    }

    @Override
    public boolean isLastChangeInvalid() {
        return lastFailure.get() == Failure.INVALID;
    }

    /**
     * Runs a wallet transfer in the framework's storage transaction (#44). Every shipped backend
     * rolls back a callback that throws; JSON also journals the complete commit for crash recovery.
     * A refused credit throws the private abort signal so returning a refusal cannot commit a debit.
     * Commit errors are deliberately not caught as refusals or retried: on JDBC their outcome may be
     * unknown, and compensation could create money. An ambient transaction keeps the framework's
     * join semantics; the caller still owns its final commit.
     */
    private <T extends BaseDataEntity<String>> TransferReceipt inTransaction(
            DataOperator<T> operator, Supplier<TransferReceipt> transfer) {
        try (var ignored = SqliteWrites.acquire(operator)) {
            return operator.transaction((java.util.concurrent.Callable<TransferReceipt>) transfer::get);
        } catch (InexactTransfer inexact) {
            return TransferReceipt.inexact();
        } catch (TransferAborted aborted) {
            return TransferReceipt.creditFailed();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new DataAccessException(ErrorCode.TRANSACTION_FAILED, "Transfer transaction failed", failure);
        }
    }

    /** Internal callback failure, caught only after the storage transaction rolled back. */
    private static final class TransferAborted extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /**
     * Attempts the credit inside the wallet transaction. A refusal or a throwing write aborts the
     * whole transaction, including a write that applied before throwing. No refund is written.
     *
     * @return whether the credit was staged successfully
     */
    private boolean credited(Supplier<?> credit, boolean accountRow) {
        try {
            return credit.get() != null;
        } catch (InexactTransfer inexact) {
            throw inexact;
        } catch (RuntimeException e) {
            lastFailure.set(Failure.NONE);
            logWriteFailed(accountRow, Text.plain(String.valueOf(e.getMessage())));
            return false;
        }
    }

    /** One balance change, applied to a row as read; false refuses it (for example, not enough cash). */
    private interface Change<T> {
        boolean apply(T row);
    }

    /** Reads and puts back a row's two balances. */
    private interface Money<T> {
        double cash(T row);

        double bank(T row);

        void restore(T row, double cash, double bank);
    }

    private static final Money<PlayerAccountEntity> ACCOUNT_MONEY = new Money<PlayerAccountEntity>() {
        @Override
        public double cash(PlayerAccountEntity row) {
            return row.getCash();
        }

        @Override
        public double bank(PlayerAccountEntity row) {
            return row.getBank();
        }

        @Override
        public void restore(PlayerAccountEntity row, double cash, double bank) {
            row.setCash(cash);
            row.setBank(bank);
        }
    };

    private static final Money<CurrencyBalanceEntity> BALANCE_MONEY = new Money<CurrencyBalanceEntity>() {
        @Override
        public double cash(CurrencyBalanceEntity row) {
            return row.getCash();
        }

        @Override
        public double bank(CurrencyBalanceEntity row) {
            return row.getBank();
        }

        @Override
        public void restore(CurrencyBalanceEntity row, double cash, double bank) {
            row.setCash(cash);
            row.setBank(bank);
        }
    };

    /** {@link #change} on a player's account row. */
    private PlayerAccountEntity changeAccount(UUID playerUuid, PlayerAccountEntity read, Change<PlayerAccountEntity> change) {
        return change(read, () -> getAccount(playerUuid), dataOperator, ACCOUNT_MONEY, change, true);
    }

    /** {@link #change} on a player's non-primary currency row. */
    private CurrencyBalanceEntity changeBalance(UUID playerUuid, String currencyId, CurrencyBalanceEntity read,
                                                Change<CurrencyBalanceEntity> change) {
        return change(read, () -> getBalance(playerUuid, currencyId), currencyDataOperator, BALANCE_MONEY, change, false);
    }

    /**
     * Applies one balance change to a row and writes it so that it applies only while the stored row
     * still holds the cash and bank this change read ({@code DataOperator#updateIf},
     * UltiKits/UltiEconomy#41). Servers sharing one database used to write absolute values read
     * earlier, so a change another server made in between was overwritten -- money created or
     * destroyed. When the write does not apply, the row is read again and the change decided again (it
     * may now be refused, for example for lack of cash), at most {@link #MAX_WRITE_ATTEMPTS} times.
     *
     * <p>Failure is the path a failed write always took: the row object is given back the balances it
     * was read with, one line is logged with the reason, and {@code null} comes back -- for a row that
     * is gone on the re-read (another writer removed it, UltiKits/UltiEconomy#42), for a row that kept
     * changing on every attempt, and for an entity whose fields could not be read. Any other storage
     * failure propagates, as before. A change the row refuses (not enough cash, over the cap) logs
     * nothing.
     *
     * @param read   the row as the caller read it; null when the player has no such row
     * @param reread reads the row again, after a write that did not apply
     * @return the row as written, or null when nothing was written
     */
    private <T extends BaseDataEntity<String>> T change(T read, Supplier<T> reread, DataOperator<T> operator,
                                                       Money<T> money, Change<T> change, boolean accountRow) {
        T row = read;
        lastFailure.set(Failure.NONE);
        for (int attempt = 1; ; attempt++) {
            if (row == null) {
                if (attempt > 1) {
                    logWriteFailed(accountRow, Text.of(messages.key("economy.log.row_gone")));
                }
                return null;
            }
            double cash = money.cash(row);
            double bank = money.bank(row);
            if (!Double.isFinite(cash) || !Double.isFinite(bank)) {
                lastFailure.set(Failure.INVALID);
                return null;
            }
            if (!change.apply(row)) {
                money.restore(row, cash, bank);
                return null;
            }
            if (!Double.isFinite(money.cash(row)) || !Double.isFinite(money.bank(row))) {
                lastFailure.set(Failure.INVALID);
                money.restore(row, cash, bank);
                return null;
            }
            boolean written;
            try {
                written = operator.updateIf(row, where("cash", cash), where("bank", bank));
            } catch (DataAccessException e) {
                money.restore(row, cash, bank);
                // The framework wraps a failure to read the entity's fields in this exception; anything
                // else is a storage failure and propagates as before.
                if (!(e.getCause() instanceof IllegalAccessException)) {
                    throw e;
                }
                logWriteFailed(accountRow, Text.plain(String.valueOf(e.getCause().getMessage())));
                return null;
            }
            if (written) {
                return row;
            }
            money.restore(row, cash, bank);
            if (attempt >= MAX_WRITE_ATTEMPTS) {
                logWriteFailed(accountRow, Text.of(messages.key("economy.log.write_contended")));
                lastFailure.set(Failure.BUSY);
                return null;
            }
            row = reread.get();
        }
    }

    private void logWriteFailed(boolean accountRow, Text reason) {
        String key = accountRow ? "economy.log.account_update_failed" : "economy.log.balance_update_failed";
        plugin.getLogger().error(EconomyText.plain(messages, key, Arg.text("reason", reason)));
    }

    /**
     * Adds a transfer's tax to the treasury. The transfer itself is done by then; a tax the treasury
     * could not take (its row kept changing on every attempt, #41) is logged, not undone.
     */
    private void depositTax(double tax, String currencyId) {
        Text reason = null;
        try {
            if (!taxService.depositToTreasury(tax, currencyId)) {
                reason = taxService.isLastWriteBusy() ? Text.of(messages.key("economy.log.write_contended"))
                        : Text.of(messages.key("economy.error.invalid_amount"));
            }
        } catch (IllegalAccessException | RuntimeException e) {
            // A storage error here must not turn a completed transfer into an error for its caller,
            // who might then retry it (gate-1 top-up F-E2).
            reason = Text.plain(String.valueOf(e.getMessage()));
        }
        if (reason != null && plugin.getLogger() != null) {
            plugin.getLogger().error(EconomyText.plain(messages, "economy.log.treasury_write_failed",
                    Arg.string("amount", String.valueOf(tax)), Arg.string("currency", String.valueOf(currencyId)),
                    Arg.text("reason", reason)));
        }
    }

    private static WhereCondition where(String column, double value) {
        return WhereCondition.builder().column(column).value(value).build();
    }
}
