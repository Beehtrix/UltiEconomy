package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.text.LegacyConfigText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.ultitools.abstracts.command.BaseCommandExecutor;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.command.*;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

@CmdExecutor(
        permission = "ultieconomy.withdraw",
        description = "economy.help.withdraw",
        alias = {"withdraw", "qk"}
)
public class WithdrawCommand extends BaseCommandExecutor {

    private final UltiToolsPlugin plugin;
    private final EconomyService economyService;
    private final EconomyConfig config;

    private final Messages messages;

    public WithdrawCommand(UltiToolsPlugin plugin, EconomyService economyService, EconomyConfig config) {
        this(plugin, economyService, config, EconomyText.messagesFor(plugin));
    }

    public WithdrawCommand(UltiToolsPlugin plugin, EconomyService economyService, EconomyConfig config, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.economyService = economyService;
        this.config = config;
    }

    @CmdMapping(format = "<amount>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onWithdraw(@CmdSender Player player, @CmdParam("amount") String amountStr) {
        if (!config.isBankEnabled()) {
            EconomyText.send(messages, player, "economy.error.bank_disabled");
            return;
        }

        double amount;
        try {
            amount = CommandAmount.parse(amountStr);
        } catch (NumberFormatException e) {
            EconomyText.send(messages, player, "economy.error.invalid_amount");
            return;
        }

        if (amount <= 0) {
            EconomyText.send(messages, player, "economy.error.amount_not_positive");
            return;
        }

        boolean success = economyService.withdrawFromBank(player.getUniqueId(), amount);
        if (success) {
            String formatted = economyService.formatAmount(amount);
            EconomyText.send(messages, player, "economy.withdraw.success", Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, player, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.insufficient_bank_balance");
        }
    }

    @CmdMapping(format = "<amount> <currency>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onWithdrawCurrency(
            @CmdSender Player player,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {

        double amount;
        try {
            amount = CommandAmount.parse(amountStr);
        } catch (NumberFormatException e) {
            EconomyText.send(messages, player, "economy.error.invalid_amount");
            return;
        }

        if (amount <= 0) {
            EconomyText.send(messages, player, "economy.error.amount_not_positive");
            return;
        }

        CurrencyDefinition currency = CurrencyArguments.resolveOrRefuse(plugin, messages, player, currencyId);
        if (currency == null) {
            return;
        }
        String resolvedId = currency.getId();

        boolean success = economyService.withdrawFromBank(player.getUniqueId(), amount, resolvedId);
        if (success) {
            String formatted = economyService.formatAmount(amount, resolvedId);
            EconomyText.send(messages, player, "economy.withdraw.success", Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            EconomyText.send(messages, player, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.insufficient_bank_balance");
        }
    }

    @Override
    protected void handleHelp(CommandSender sender) {
        EconomyText.send(messages, sender, "economy.help.header.withdraw");
        EconomyText.usage(messages, sender, "/withdraw <amount>", "economy.help.withdraw");
        EconomyText.usage(messages, sender, "/withdraw <amount> <currency>", "economy.help.withdraw_currency");
    }
}
