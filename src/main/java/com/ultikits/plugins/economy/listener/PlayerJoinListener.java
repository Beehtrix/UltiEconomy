package com.ultikits.plugins.economy.listener;

import com.ultikits.plugins.economy.UltiEconomy;
import com.ultikits.plugins.economy.model.CurrencyDefinition;
import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.EventListener;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

@EventListener
public class PlayerJoinListener implements Listener {

    private EconomyService economyService;
    private CurrencyManager currencyManager;

    public PlayerJoinListener(UltiToolsPlugin plugin, EconomyService economyService) {
        this.economyService = economyService;
        this.currencyManager = ((UltiEconomy) plugin).getCurrencyManager();
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        try {
            economyService.getOrCreateAccount(player.getUniqueId(), player.getName());
        } catch (EconomyService.InvalidInitialCashException ignored) {
            // The service logged the invalid setting. Other currencies have independent defaults.
        }

        if (currencyManager != null) {
            String primaryId = currencyManager.getPrimaryCurrencyId();
            for (CurrencyDefinition currency : currencyManager.getAllCurrencies()) {
                // The primary currency's one wallet is the account created above; a second row
                // for it would credit the starting amount twice (UltiKits/UltiEconomy#25).
                if (primaryId.equals(currency.getId())) {
                    continue;
                }
                try {
                    economyService.getOrCreateBalance(
                            player.getUniqueId(), player.getName(), currency.getId());
                } catch (EconomyService.InvalidInitialCashException ignored) {
                    // Only this currency is unavailable.
                }
            }
        }
    }
}
