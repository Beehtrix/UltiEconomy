package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.text.LegacyConfigText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.TransferReceipt;
import com.ultikits.ultitools.abstracts.command.BaseCommandExecutor;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.command.*;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

@CmdExecutor(
        permission = "ultieconomy.pay",
        description = "economy.command.pay.description",
        alias = {"pay"}
)
public class PayCommand extends BaseCommandExecutor {

    private final UltiToolsPlugin plugin;
    private final EconomyService economyService;

    private final Messages messages;

    public PayCommand(UltiToolsPlugin plugin, EconomyService economyService) {
        this(plugin, economyService, EconomyText.messagesFor(plugin));
    }

    public PayCommand(UltiToolsPlugin plugin, EconomyService economyService, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.economyService = economyService;
    }

    @CmdMapping(format = "<player> <amount>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onPay(
            @CmdSender Player sender,
            @CmdParam("player") String targetName,
            @CmdParam("amount") String amountStr) {

        double amount;
        try {
            amount = CommandAmount.parse(amountStr);
        } catch (NumberFormatException e) {
            EconomyText.send(messages, sender, "economy.error.invalid_amount");
            return;
        }

        if (amount <= 0) {
            EconomyText.send(messages, sender, "economy.error.amount_not_positive");
            return;
        }

        Player target = Bukkit.getPlayer(targetName);
        if (target == null) {
            EconomyText.send(messages, sender, "economy.error.player_not_found");
            return;
        }

        if (target.getUniqueId().equals(sender.getUniqueId())) {
            EconomyText.send(messages, sender, "economy.pay.self");
            return;
        }

        TransferReceipt receipt = economyService.transferWithReceipt(sender.getUniqueId(), target.getUniqueId(), amount);
        if (receipt.isSuccess()) {
            // Both lines name what the receiver was credited, after any transaction tax
            // (UltiKits/UltiEconomy#18).
            String formatted = economyService.formatAmount(receipt.getCredited());
            EconomyText.send(messages, sender, "economy.pay.sent", Arg.component("amount", LegacyConfigText.text(formatted)), Arg.string("player", String.valueOf(target.getName())));
            EconomyText.send(messages, target, "economy.pay.received", Arg.string("player", String.valueOf(sender.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, receipt.isInexact() || economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : receipt.isCreditFailed()
                    ? "economy.error.operation_failed" : "economy.error.insufficient_balance");
        }
    }

    @CmdMapping(format = "<player> <amount> <currency>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onPayWithCurrency(
            @CmdSender Player sender,
            @CmdParam("player") String targetName,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {

        double amount;
        try {
            amount = CommandAmount.parse(amountStr);
        } catch (NumberFormatException e) {
            EconomyText.send(messages, sender, "economy.error.invalid_amount");
            return;
        }

        if (amount <= 0) {
            EconomyText.send(messages, sender, "economy.error.amount_not_positive");
            return;
        }

        CurrencyDefinition currency = CurrencyArguments.resolveOrRefuse(plugin, messages, sender, currencyId);
        if (currency == null) {
            return;
        }
        String resolvedId = currency.getId();

        Player target = Bukkit.getPlayer(targetName);
        if (target == null) {
            EconomyText.send(messages, sender, "economy.error.player_not_found");
            return;
        }

        if (target.getUniqueId().equals(sender.getUniqueId())) {
            EconomyText.send(messages, sender, "economy.pay.self");
            return;
        }

        TransferReceipt receipt = economyService.transferWithReceipt(
                sender.getUniqueId(), target.getUniqueId(), amount, resolvedId);
        if (receipt.isSuccess()) {
            String formatted = economyService.formatAmount(receipt.getCredited(), resolvedId);
            EconomyText.send(messages, sender, "economy.pay.sent", Arg.component("amount", LegacyConfigText.text(formatted)), Arg.string("player", String.valueOf(target.getName())));
            EconomyText.send(messages, target, "economy.pay.received", Arg.string("player", String.valueOf(sender.getName())), Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, sender, receipt.isInexact() || economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : receipt.isCreditFailed()
                    ? "economy.error.operation_failed" : "economy.error.insufficient_balance");
        }
    }

    @Override
    protected void handleHelp(CommandSender sender) {
        EconomyText.send(messages, sender, "economy.help.header.pay");
        EconomyText.usage(messages, sender, "/pay <player> <amount>", "economy.help.pay");
        EconomyText.usage(messages, sender, "/pay <player> <amount> <currency>", "economy.help.pay_currency");
    }
}
