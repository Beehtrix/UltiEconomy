package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.text.LegacyConfigText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.TaxService;
import com.ultikits.ultitools.abstracts.command.BaseCommandExecutor;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.command.*;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

@CmdExecutor(
        permission = "ultieconomy.admin",
        description = "economy.command.eco.description",
        alias = {"eco"}
)
public class EcoAdminCommand extends BaseCommandExecutor {

    private UltiToolsPlugin plugin;
    private EconomyService economyService;
    private TaxService taxService;
    private CurrencyManager currencyManager;

    private final Messages messages;

    public EcoAdminCommand(UltiToolsPlugin plugin, EconomyService economyService) {
        this(plugin, economyService, EconomyText.messagesFor(plugin));
    }

    public EcoAdminCommand(UltiToolsPlugin plugin, EconomyService economyService, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.economyService = economyService;
        this.taxService = new TaxService(
                plugin.getConfig(EconomyConfig.class),
                plugin.getDataOperator(TreasuryEntity.class));
        this.currencyManager = ((UltiEconomy) plugin).getCurrencyManager();
    }

    @CmdMapping(format = "give <player> <amount>")
    public void onGive(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr) {

        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        boolean success = economyService.addCash(target.getUniqueId(), amount);
        if (success) {
            String formatted = economyService.formatAmount(amount);
            EconomyText.send(messages, sender, "economy.admin.gave", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.operation_failed");
        }
    }

    @CmdMapping(format = "take <player> <amount>")
    public void onTake(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr) {

        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        boolean success = economyService.takeCash(target.getUniqueId(), amount);
        if (success) {
            String formatted = economyService.formatAmount(amount);
            EconomyText.send(messages, sender, "economy.admin.took", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.insufficient_balance");
        }
    }

    @CmdMapping(format = "set <player> <amount>")
    public void onSet(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr) {

        double amount = parseAmount(sender, amountStr);
        if (amount < 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        boolean success = economyService.setCash(target.getUniqueId(), amount);
        if (success) {
            String formatted = economyService.formatAmount(amount);
            EconomyText.send(messages, sender, "economy.admin.set", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.operation_failed");
        }
    }

    @CmdMapping(format = "check <player>")
    public void onCheck(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName) {

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        double cash = economyService.getCash(target.getUniqueId());
        double bank = economyService.getBank(target.getUniqueId());
        double total = economyService.getTotalWealth(target.getUniqueId());

        EconomyText.send(messages, sender, "economy.admin.header", Arg.string("player", target.getName()));
        EconomyText.send(messages, sender, "economy.admin.check_cash", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(cash))));
        EconomyText.send(messages, sender, "economy.admin.check_bank", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(bank))));
        EconomyText.send(messages, sender, "economy.money.total", Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(total))));
    }

    // --- Currency-aware overloads ---

    @CmdMapping(format = "give <player> <amount> <currency>")
    public void onGiveCurrency(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {

        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        CurrencyDefinition currency = currencyManager.resolve(currencyId);
        if (currency == null) {
            EconomyText.send(messages, sender, "economy.error.currency_not_found");
            return;
        }

        boolean success = economyService.addCash(target.getUniqueId(), amount, currency.getId());
        if (success) {
            String formatted = economyService.formatAmount(amount, currency.getId());
            EconomyText.send(messages, sender, "economy.admin.gave", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.operation_failed");
        }
    }

    @CmdMapping(format = "take <player> <amount> <currency>")
    public void onTakeCurrency(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {

        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        CurrencyDefinition currency = currencyManager.resolve(currencyId);
        if (currency == null) {
            EconomyText.send(messages, sender, "economy.error.currency_not_found");
            return;
        }

        boolean success = economyService.takeCash(target.getUniqueId(), amount, currency.getId());
        if (success) {
            String formatted = economyService.formatAmount(amount, currency.getId());
            EconomyText.send(messages, sender, "economy.admin.took", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.insufficient_balance");
        }
    }

    @CmdMapping(format = "set <player> <amount> <currency>")
    public void onSetCurrency(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {

        double amount = parseAmount(sender, amountStr);
        if (amount < 0) return;

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        CurrencyDefinition currency = currencyManager.resolve(currencyId);
        if (currency == null) {
            EconomyText.send(messages, sender, "economy.error.currency_not_found");
            return;
        }

        boolean success = economyService.setCash(target.getUniqueId(), amount, currency.getId());
        if (success) {
            String formatted = economyService.formatAmount(amount, currency.getId());
            EconomyText.send(messages, sender, "economy.admin.set", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.operation_failed");
        }
    }

    @CmdMapping(format = "check <player> <currency>")
    public void onCheckCurrency(
            @CmdSender CommandSender sender,
            @CmdParam("player") String playerName,
            @CmdParam("currency") String currencyId) {

        OfflinePlayer target = resolvePlayer(sender, playerName);
        if (target == null) return;

        CurrencyDefinition currency = currencyManager.resolve(currencyId);
        if (currency == null) {
            EconomyText.send(messages, sender, "economy.error.currency_not_found");
            return;
        }
        String resolvedId = currency.getId();

        double cash = economyService.getCash(target.getUniqueId(), resolvedId);
        double bank = economyService.getBank(target.getUniqueId(), resolvedId);
        double total = economyService.getTotalWealth(target.getUniqueId(), resolvedId);

        EconomyText.send(messages, sender, "economy.admin.header_currency", Arg.string("player", target.getName()), Arg.string("currency", resolvedId));
        EconomyText.send(messages, sender, "economy.admin.check_cash", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(cash, resolvedId))));
        EconomyText.send(messages, sender, "economy.admin.check_bank", Arg.string("player", String.valueOf(target.getName())), Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(bank, resolvedId))));
        EconomyText.send(messages, sender, "economy.money.total", Arg.component("amount", LegacyConfigText.text(economyService.formatAmount(total, resolvedId))));
    }

    @CmdMapping(format = "treasury")
    public void onTreasury(@CmdSender CommandSender sender) {
        if (currencyManager != null) {
            for (com.ultikits.plugins.economy.model.CurrencyDefinition def : currencyManager.getAllCurrencies()) {
                double balance = taxService.getTreasuryBalance(def.getId());
                String formatted = economyService.formatAmount(balance, def.getId());
                EconomyText.send(messages, sender, "economy.treasury.balance",
                        EconomyText.currencyName(messages, plugin, sender, def.isPrimary(), def.getDisplayName()),
                        Arg.component("amount", LegacyConfigText.text(formatted)));
            }
        }
    }

    @CmdMapping(format = "treasury withdraw <amount>")
    public void onTreasuryWithdraw(
            @CmdSender CommandSender sender,
            @CmdParam("amount") String amountStr) {
        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;
        String primaryId = currencyManager.getPrimaryCurrency().getId();
        try {
            boolean success = taxService.withdrawFromTreasury(amount, primaryId);
            if (success) {
                String formatted = economyService.formatAmount(amount, primaryId);
                EconomyText.send(messages, sender, "economy.treasury.withdrawn", Arg.component("amount", LegacyConfigText.text(formatted)));
            } else {
                EconomyText.send(messages, sender, taxService.isLastWriteBusy() ? "economy.error.busy" : "economy.treasury.insufficient");
            }
        } catch (IllegalAccessException e) {
            EconomyText.send(messages, sender, "economy.error.operation_failed");
        }
    }

    @CmdMapping(format = "treasury withdraw <amount> <currency>")
    public void onTreasuryWithdrawCurrency(
            @CmdSender CommandSender sender,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {
        double amount = parseAmount(sender, amountStr);
        if (amount <= 0) return;
        try {
            boolean success = taxService.withdrawFromTreasury(amount, currencyId);
            if (success) {
                String formatted = economyService.formatAmount(amount, currencyId);
                EconomyText.send(messages, sender, "economy.treasury.withdrawn", Arg.component("amount", LegacyConfigText.text(formatted)));
            } else {
                EconomyText.send(messages, sender, taxService.isLastWriteBusy() ? "economy.error.busy" : "economy.treasury.insufficient");
            }
        } catch (IllegalAccessException e) {
            EconomyText.send(messages, sender, "economy.error.operation_failed");
        }
    }

    @Override
    protected void handleHelp(CommandSender sender) {
        EconomyText.send(messages, sender, "economy.help.header.admin");
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco give <player> <amount> [currency]"));
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco take <player> <amount> [currency]"));
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco set <player> <amount> [currency]"));
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco check <player> [currency]"));
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco treasury"));
        EconomyText.send(messages, sender, "economy.help.command", Arg.string("command", "/eco treasury withdraw <amount> [currency]"));
    }

    @SuppressWarnings("deprecation")
    private OfflinePlayer resolvePlayer(CommandSender sender, String name) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(name);
        if (!player.hasPlayedBefore() && !player.isOnline()) {
            EconomyText.send(messages, sender, "economy.error.player_not_found");
            return null;
        }
        return player;
    }

    private double parseAmount(CommandSender sender, String amountStr) {
        try {
            double amount = CommandAmount.parse(amountStr);
            if (amount < 0) {
                EconomyText.send(messages, sender, "economy.error.invalid_amount");
                return -1;
            }
            return amount;
        } catch (NumberFormatException e) {
            EconomyText.send(messages, sender, "economy.error.invalid_amount");
            return -1;
        }
    }
}
