package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.text.LegacyConfigText;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.factory.MoneyNoteFactory;
import com.ultikits.plugins.economy.listener.NoteRedeemListener;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.ultitools.abstracts.command.BaseCommandExecutor;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.command.*;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;

@CmdExecutor(
        permission = "ultieconomy.note",
        description = "economy.command.note.description",
        alias = {"note"}
)
public class NoteCommand extends BaseCommandExecutor {

    private UltiToolsPlugin plugin;
    private EconomyService economyService;
    private MoneyNoteFactory noteFactory;
    private CurrencyManager currencyManager;

    private final Messages messages;

    public NoteCommand(UltiToolsPlugin plugin, EconomyService economyService) {
        this(plugin, economyService, EconomyText.messagesFor(plugin));
    }

    public NoteCommand(UltiToolsPlugin plugin, EconomyService economyService, Messages messages) {
        this.messages = messages;
        this.plugin = plugin;
        this.economyService = economyService;
        this.noteFactory = ((UltiEconomy) plugin).getMoneyNoteFactory();
        this.currencyManager = ((UltiEconomy) plugin).getCurrencyManager();
    }

    @CmdMapping(format = "<amount>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onCreateNote(@CmdSender Player player, @CmdParam("amount") String amountStr) {
        double amount = parseAmount(player, amountStr);
        if (amount <= 0) return;

        issueNote(player, amount, economyService.getPrimaryCurrencyId(), true);
    }

    @CmdMapping(format = "<amount> <currency>")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onCreateCurrencyNote(
            @CmdSender Player player,
            @CmdParam("amount") String amountStr,
            @CmdParam("currency") String currencyId) {
        double amount = parseAmount(player, amountStr);
        if (amount <= 0) return;

        CurrencyDefinition currency = currencyManager.resolve(currencyId);
        if (currency == null) {
            EconomyText.send(messages, player, "economy.error.currency_not_found");
            return;
        }
        issueNote(player, amount, currency.getId(), false);
    }

    private void issueNote(Player player, double amount, String currencyId, boolean useDefaultFormat) {
        var inventory = player.getInventory();
        ItemStack note = noteFactory.createNote(currencyId, amount, player.getUniqueId(), player.getName(), player);
        boolean hasSpace = Arrays.stream(inventory.getStorageContents()).anyMatch(slot ->
                slot == null || slot.isEmpty() || (slot.isSimilar(note) && slot.getAmount() < slot.getMaxStackSize()));
        if (!hasSpace || !inventory.addItem(note.clone()).isEmpty()) {
            EconomyText.send(messages, player, "economy.note.inventory_full");
            return;
        }

        // Stage one note on the server thread so failed delivery never requires a wallet refund.
        boolean paid = false;
        try {
            paid = economyService.takeCash(player.getUniqueId(), amount, currencyId);
        } finally {
            if (!paid) inventory.removeItem(note);
        }
        if (!paid) {
            EconomyText.send(messages, player, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.insufficient_balance");
            return;
        }

        String formatted = useDefaultFormat ? economyService.formatAmount(amount) : economyService.formatAmount(amount, currencyId);
        EconomyText.send(messages, player, "economy.note.created", Arg.component("amount", LegacyConfigText.text(formatted)));
    }

    @CmdMapping(format = "redeem")
    @CmdTarget(CmdTarget.CmdTargetType.PLAYER)
    public void onRedeem(@CmdSender Player player) {
        ItemStack held = player.getInventory().getItemInMainHand();
        if (!noteFactory.isMoneyNote(held)) {
            EconomyText.send(messages, player, "economy.note.not_holding");
            return;
        }

        double value = noteFactory.getNoteValue(held);
        String currencyId = noteFactory.getNoteCurrency(held);
        // A note of a currency no longer in currencies.yml is refused and kept (UltiKits/UltiEconomy#37).
        if (!currencyId.equals(economyService.getPrimaryCurrencyId()) && !currencyManager.hasCurrency(currencyId)) {
            NoteRedeemListener.refuseRemovedCurrency(plugin, messages, player, value, currencyId);
            return;
        }

        boolean success;
        if (currencyId.equals(economyService.getPrimaryCurrencyId())) {
            success = economyService.addCash(player.getUniqueId(), value);
        } else {
            success = economyService.addCash(player.getUniqueId(), value, currencyId);
        }

        if (success) {
            if (held.getAmount() > 1) {
                held.setAmount(held.getAmount() - 1);
            } else {
                player.getInventory().setItemInMainHand(null);
            }
            String formatted = economyService.formatAmount(value, currencyId);
            EconomyText.send(messages, player, "economy.note.redeemed", Arg.component("amount", LegacyConfigText.text(formatted)));
        } else {
            // Failed credits keep the note, whether busy or refused for another reason (#45).
            EconomyText.send(messages, player, economyService.isLastChangeInvalid()
                    ? "economy.error.invalid_amount" : economyService.isLastChangeBusy()
                    ? "economy.error.busy" : "economy.error.operation_failed");
        }
    }

    @Override
    protected void handleHelp(CommandSender sender) {
        EconomyText.send(messages, sender, "economy.help.header.notes");
        EconomyText.usage(messages, sender, "/note <amount>", "economy.help.note_create");
        EconomyText.usage(messages, sender, "/note <amount> <currency>", "economy.help.note_create_currency");
        EconomyText.usage(messages, sender, "/note redeem", "economy.help.note_redeem");
    }

    private double parseAmount(Player player, String amountStr) {
        try {
            double amount = CommandAmount.parse(amountStr);
            if (amount <= 0) {
                EconomyText.send(messages, player, "economy.error.amount_not_positive");
                return -1;
            }
            return amount;
        } catch (NumberFormatException e) {
            EconomyText.send(messages, player, "economy.error.invalid_amount");
            return -1;
        }
    }
}
