package com.ultikits.plugins.economy.factory;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.testsupport.LiveEconomy;
import com.ultikits.ultitools.annotations.Autowired;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.ServerMock;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MoneyNoteFactoryTest extends LiveEconomy {
    @Autowired
    private UltiEconomy module;

    @Test
    void fractionalNoteKeepsExactValueAndDisplaysSpendableCents(ServerMock server) {
        var player = server.addPlayer();
        player.setLocale(Locale.US);
        var factory = module.getMoneyNoteFactory();
        var note = factory.createNote("gems", 0.196, player.getUniqueId(), player.getName(), player);

        assertThat(factory.getNoteValue(note)).isEqualTo(0.196);
        assertThat(note.getItemMeta().displayName()).isEqualTo(item("[Money Note] 0.19 gems", NamedTextColor.GOLD));
        assertThat(note.getItemMeta().lore()).contains(item("Value: 0.19", NamedTextColor.GRAY));
    }

    @Test
    void displaysCurrencyValueAndLiteralCreatorInTheRecipientsLanguage(ServerMock server) {
        var player = server.addPlayer();
        var factory = module.getMoneyNoteFactory();
        for (var locale : new Locale[]{Locale.US, Locale.SIMPLIFIED_CHINESE}) {
            player.setLocale(locale);
            boolean english = locale.equals(Locale.US);
            var note = factory.createNote("gems", 1000, player.getUniqueId(), "Mint<red>", player);
            assertThat(factory.isMoneyNote(note)).isTrue();
            assertThat(factory.getNoteValue(note)).isEqualTo(1000);
            assertThat(factory.getNoteCurrency(note)).isEqualTo("gems");
            var meta = note.getItemMeta();
            assertThat(meta.displayName()).isEqualTo(item((english ? "[Money Note]" : "[纸币]") + " 1000.00 gems",
                    NamedTextColor.GOLD));
            assertThat(meta.lore()).containsExactly(item((english ? "Currency: " : "货币: ") + "gems", NamedTextColor.GRAY),
                    item((english ? "Value: " : "面额: ") + "1000.00", NamedTextColor.GRAY),
                    item((english ? "Created by: " : "创建者: ") + "Mint<red>", NamedTextColor.GRAY));
        }
    }

    @Test
    void recognisesTypedPersistentValueNotAnOrdinaryItemOrTitle() {
        var factory = module.getMoneyNoteFactory();
        assertThat(factory.isMoneyNote(null)).isFalse();
        assertThat(factory.isMoneyNote(new ItemStack(Material.STONE))).isFalse();
        var paper = new ItemStack(Material.PAPER);
        var key = new NamespacedKey("ultitools", "note_value");
        paper.editMeta(meta -> {
            meta.displayName(Component.text("[Money Note] 100 coins"));
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "100");
        });
        assertThat(factory.isMoneyNote(paper)).isFalse();
        paper.editMeta(meta -> meta.getPersistentDataContainer().remove(key));
        assertThat(factory.isMoneyNote(paper)).isFalse();
        assertThat(factory.getNoteValue(paper)).isZero();
        assertThat(factory.getNoteCurrency(paper)).isEmpty();
    }

    @Test
    void handlesPaperWithNoItemMeta() {
        var unreadable = mock(ItemStack.class);
        when(unreadable.getType()).thenReturn(Material.PAPER);
        var factory = module.getMoneyNoteFactory();
        assertThat(factory.isMoneyNote(unreadable)).isFalse();
        assertThat(factory.getNoteValue(unreadable)).isZero();
        assertThat(factory.getNoteCurrency(unreadable)).isEmpty();
    }

    private static Component item(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }
}
