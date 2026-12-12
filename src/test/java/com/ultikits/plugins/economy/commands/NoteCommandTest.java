package com.ultikits.plugins.economy.commands;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.ultitools.UltiTools;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.testkit.UltiToolsTest;
import com.ultikits.ultitools.testkit.config.ConfigOverride;
import com.ultikits.ultitools.testkit.text.MessageAssertions;
import com.ultikits.ultitools.text.Arg;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.text.Text;
import fixture.economy.vault.VaultPresenceFixture;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

@UltiToolsTest(value = {VaultPresenceFixture.class, UltiEconomy.class}, config = @ConfigOverride(
        module = UltiEconomy.class, file = "config/currencies.yml", key = "currencies",
        value = "{coins: {display-name: Coins, primary: true}, gems: {display-name: Gems, symbol: G, bank-enabled: true}}"))
class NoteCommandTest {
    @Autowired private UltiEconomy module;
    @Autowired private NoteCommand command;
    @Autowired private EconomyService economy;

    private Messages messages;
    private PlayerMock player;

    @BeforeEach
    void setUp(ServerMock server) {
        player = server.addPlayer();
        player.setLocale(Locale.SIMPLIFIED_CHINESE);
        player.setOp(true);
        messages = module.getContext().getBean(Messages.class);
        assertThat(economy.setCash(player.getUniqueId(), 2000)).isTrue();
        assertThat(economy.setCash(player.getUniqueId(), 2000, "gems")).isTrue();
        while (player.nextComponentMessage() != null) {
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"500", "20 gems"})
    void fullStorageRefusesIssuance(String arguments, ServerMock server) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < 36; slot++) {
            inventory.setItem(slot, new ItemStack(Material.STONE, 64));
        }
        var before = inventory.getContents();
        dispatch(server, arguments);
        assertUntouchedBalances();
        assertThat(inventory.getContents()).containsExactly(before);
        assertThat(player.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class)).isEmpty();
        message("economy.note.inventory_full");
    }

    @Test
    void rejectedInsertionDoesNotCharge() {
        var recipient = spy(player);
        var inventory = spy(player.getInventory());
        doReturn(inventory).when(recipient).getInventory();
        doAnswer(call -> {
            var leftovers = new HashMap<Integer, ItemStack>();
            leftovers.put(0, call.getArgument(0));
            return leftovers;
        }).when(inventory).addItem(any(ItemStack.class));

        command.onCreateCurrencyNote(recipient, "20", "gems");
        assertUntouchedBalances();
        assertThat(inventory.isEmpty()).isTrue();
        message("economy.note.inventory_full");
    }

    @ParameterizedTest
    @CsvSource({"coins, '', 500, '$500.00'", "gems, ' gems', 1000, 'G1,000.00'"})
    void issuingAndRedeemingTouchesOnlyTheSelectedWallet(String currency, String suffix, int amount,
                                                        String formatted, ServerMock server) {
        dispatch(server, amount + suffix);
        message("economy.note.created", Arg.component("amount", Component.text(formatted)));
        var held = player.getInventory().getItemInMainHand();
        var factory = module.getMoneyNoteFactory();
        assertThat(factory.isMoneyNote(held)).isTrue();
        assertThat(factory.getNoteCurrency(held)).isEqualTo(currency);
        assertThat(factory.getNoteValue(held)).isEqualTo(amount);
        assertThat(cash(currency)).isEqualTo(2000 - amount);
        assertThat(cash(currency.equals("coins") ? "gems" : "coins")).isEqualTo(2000);

        dispatch(server, "redeem");
        message("economy.note.redeemed", Arg.component("amount", Component.text(formatted)));
        assertThat(player.getInventory().getItemInMainHand().getType()).isEqualTo(Material.AIR);
        assertUntouchedBalances();
    }

    @ParameterizedTest
    @CsvSource({"abc,invalid_amount", "100.000000000000001,invalid_amount", "NaN,invalid_amount", "Infinity,invalid_amount",
            "-Infinity,invalid_amount", "1e309,invalid_amount", "0,amount_not_positive", "3000,insufficient_balance"})
    void refusesToIssueWithoutTakingCashOrCreatingItems(String amount, String reason, ServerMock server) {
        for (String suffix : new String[]{"", " gems"}) {
            dispatch(server, amount + suffix);
            message("economy.error." + reason);
            assertThat(player.getInventory().isEmpty()).isTrue();
            assertUntouchedBalances();
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    void rejectsNonFiniteAmountsInBothWallets(double amount, ServerMock server) {
        var sender = player.getUniqueId();
        var receiver = server.addPlayer().getUniqueId();
        for (String currency : new String[]{"coins", "gems"}) {
            assertThat(economy.depositToBank(sender, 500, currency)).as("fund %s bank", currency).isTrue();
            assertThat(economy.setCash(receiver, 800, currency)).isTrue();
            assertThat(economy.setBank(receiver, 300, currency)).isTrue();

            assertRejected(sender, receiver, currency, economy.takeCash(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.addCash(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.setCash(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.takeBank(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.addBank(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.setBank(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.depositToBank(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.withdrawFromBank(sender, amount, currency));
            assertRejected(sender, receiver, currency, economy.transfer(sender, receiver, amount, currency));
        }
    }

    private void assertRejected(UUID sender, UUID receiver, String currency, boolean accepted) {
        assertThat(accepted).isFalse();
        assertThat(economy.getCash(sender, currency)).isEqualTo(1500);
        assertThat(economy.getBank(sender, currency)).isEqualTo(500);
        assertThat(economy.getCash(receiver, currency)).isEqualTo(800);
        assertThat(economy.getBank(receiver, currency)).isEqualTo(300);
    }

    @ParameterizedTest
    @ValueSource(strings = {"bogus", "   "})
    void refusesAnUnknownOrBlankCurrency(String currency) {
        var storage = module.getDataOperator(CurrencyBalanceEntity.class);
        var count = storage.getAll().size();
        command.onCreateCurrencyNote(player, "500", currency);
        message("economy.error.currency_not_found");
        assertThat(player.getInventory().isEmpty()).isTrue();
        assertThat(storage.getAll()).hasSize(count);
        assertUntouchedBalances();
    }

    @ParameterizedTest
    @CsvSource({"coins, RIGHT_CLICK_AIR, 500, '$500.00'", "gems, RIGHT_CLICK_BLOCK, 250, 'G250.00'"})
    void rightClickRedeemsOneNoteInTheCorrectWallet(String currency, Action action, int amount,
                                                   String formatted, ServerMock server) {
        holdNote(currency, amount, 1);
        assertThat(use(server, action).isCancelled()).isTrue();
        message("economy.note.redeemed", Arg.component("amount", Component.text(formatted)));
        assertThat(player.getInventory().getItemInMainHand().getType()).isEqualTo(Material.AIR);
        assertThat(cash(currency)).isEqualTo(2000 + amount);
        assertThat(cash(currency.equals("coins") ? "gems" : "coins")).isEqualTo(2000);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void commandAndRightClickConsumeExactlyOneNoteFromAStack(boolean byCommand, ServerMock server) {
        int stackSize = byCommand ? 3 : 5;
        var note = holdNote("coins", 100, stackSize);
        if (byCommand) {
            dispatch(server, "redeem");
        } else {
            assertThat(use(server, Action.RIGHT_CLICK_AIR).isCancelled()).isTrue();
        }
        message("economy.note.redeemed", Arg.component("amount", Component.text("$100.00")));
        var held = player.getInventory().getItemInMainHand();
        assertThat(held.isSimilar(note)).isTrue();
        assertThat(held.getAmount()).isEqualTo(stackSize - 1);
        assertThat(cash("coins")).isEqualTo(2100);
        assertThat(cash("gems")).isEqualTo(2000);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void removedCurrencyNotesAreKeptAndLogged(boolean byCommand, ServerMock server) throws Exception {
        var storage = module.getDataOperator(CurrencyBalanceEntity.class);
        storage.insert(CurrencyBalanceEntity.builder().uuid(player.getUniqueId().toString())
                .currencyId("rubies").cash(300).build());
        var note = holdNote("rubies", 500, 1).clone();
        var logger = UltiTools.getInstance().getLogger();
        var warnings = new ArrayList<String>();
        var handler = new Handler() {
            @Override public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) warnings.add(record.getMessage());
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        logger.addHandler(handler);
        try {
            if (byCommand) dispatch(server, "redeem");
            else assertThat(use(server, Action.RIGHT_CLICK_AIR).isCancelled()).isTrue();
        } finally {
            logger.removeHandler(handler);
        }
        message("economy.note.currency_removed", Arg.string("currency", "rubies"));
        assertThat(warnings).anySatisfy(line -> assertThat(line).contains("rubies", player.getName(), "500.0"));
        assertThat(player.getInventory().getItemInMainHand()).isEqualTo(note);
        assertUntouchedBalances();
        assertThat(storage.getAll().stream().filter(row -> row.getUuid().equals(player.getUniqueId().toString())
                && row.getCurrencyId().equals("rubies"))).singleElement()
                .satisfies(row -> assertThat(row.getCash()).isEqualTo(300));
    }

    @Test
    void leftClickDoesNotRedeemAndOrdinaryPaperIsNotANote(ServerMock server) {
        var note = holdNote("coins", 100, 1).clone();
        assertThat(use(server, Action.LEFT_CLICK_AIR).isCancelled()).isFalse();
        assertThat(player.getInventory().getItemInMainHand()).isEqualTo(note);
        var paper = new ItemStack(Material.PAPER);
        player.getInventory().setItemInMainHand(paper);
        assertThat(use(server, Action.RIGHT_CLICK_AIR).isCancelled()).isFalse();
        assertThat(player.nextComponentMessage()).isNull();
        dispatch(server, "redeem");
        message("economy.note.not_holding");
        assertThat(player.getInventory().getItemInMainHand()).isEqualTo(paper);
        assertUntouchedBalances();
    }

    @Test
    void helpListsIssueAndRedeemForms() {
        command.handleHelp(player);
        var assertion = new MessageAssertions(messages);
        assertion.assertMessage(player, messages.key("economy.help.header.notes"));
        help(assertion, "/note <amount>", "economy.help.note_create");
        help(assertion, "/note <amount> <currency>", "economy.help.note_create_currency");
        help(assertion, "/note redeem", "economy.help.note_redeem");
        assertThat(player.nextComponentMessage()).isNull();
    }

    private void help(MessageAssertions assertion, String usage, String key) {
        assertion.assertMessage(player, messages.key("economy.help.usage"), Arg.string("command", usage),
                Arg.text("description", Text.of(messages.key(key))));
    }

    private ItemStack holdNote(String currency, int amount, int count) {
        var item = module.getMoneyNoteFactory().createNote(currency, amount, player.getUniqueId(), player.getName());
        item.setAmount(count);
        player.getInventory().setItemInMainHand(item);
        return item;
    }

    private PlayerInteractEvent use(ServerMock server, Action action) {
        var event = new PlayerInteractEvent(player, action, player.getInventory().getItemInMainHand(),
                null, BlockFace.SELF, EquipmentSlot.HAND);
        event.setCancelled(false);
        server.getPluginManager().callEvent(event);
        return event;
    }

    private void dispatch(ServerMock server, String arguments) {
        assertThat(server.dispatchCommand(player, "note " + arguments)).isTrue();
    }

    private double cash(String currency) {
        return economy.getCash(player.getUniqueId(), currency);
    }

    private void assertUntouchedBalances() {
        assertThat(cash("coins")).isEqualTo(2000);
        assertThat(cash("gems")).isEqualTo(2000);
    }

    private void message(String key, Arg... arguments) {
        new MessageAssertions(messages).assertMessage(player, messages.key(key), arguments);
        assertThat(player.nextComponentMessage()).isNull();
    }
}
