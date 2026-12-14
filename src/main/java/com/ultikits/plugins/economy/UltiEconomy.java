package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.config.ConfigRanges;
import com.ultikits.plugins.economy.config.RemovedConfigKeys;
import com.ultikits.plugins.economy.config.StartupWarnings;
import com.ultikits.plugins.economy.entity.CurrencyBalanceEntity;
import com.ultikits.plugins.economy.entity.PlayerAccountEntity;
import com.ultikits.plugins.economy.entity.WalletMergeClaimEntity;
import com.ultikits.plugins.economy.factory.MoneyNoteFactory;
import com.ultikits.plugins.placeholderapi.economy.EconomyPlaceholderExpansion;
import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyService;
import com.ultikits.plugins.economy.service.LeaderboardService;
import com.ultikits.plugins.economy.service.MergeClaim;
import com.ultikits.plugins.economy.service.PrimaryWalletMerge;
import com.ultikits.plugins.economy.text.EconomyText;
import com.ultikits.plugins.economy.vault.VaultEconomyProvider;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.annotations.UltiToolsModule;
import com.ultikits.ultitools.text.Messages;
import com.ultikits.ultitools.interfaces.ConfigChangeListener;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.jar.JarFile;

@UltiToolsModule
public class UltiEconomy extends UltiToolsPlugin {

    @Autowired
    private Messages messages;

    private volatile boolean unloading;

    public boolean isUnloading() {
        return unloading;
    }

    private VaultEconomyProvider vaultProvider;
    // Created only when PlaceholderAPI is installed; unregistered again on unload (UltiKits/UltiEconomy#23).
    // Held as Object, not EconomyPlaceholderExpansion (UltiKits/UltiEconomy#34): the framework's
    // container reflects over this class's declared fields (AutowireFactory#autowireBean), and
    // Class#getDeclaredFields() eagerly resolves every field's declared type. A field typed
    // EconomyPlaceholderExpansion forces the JVM to load that class, which forces loading its
    // PlaceholderAPI supertype -- on a server without PlaceholderAPI this throws
    // NoClassDefFoundError and the whole module fails to load, regardless of whether PlaceholderAPI
    // is ever actually used. The concrete type is still used, and only used, inside the
    // PlaceholderAPI-present branches of registerSelf()/onUnregister() below, where the cast is
    // resolved lazily at first execution -- never on a server without PlaceholderAPI, because
    // those branches never run there.
    private Object placeholderExpansion;
    // Re-checks the interest settings after each reload; removed on unload (UltiKits/UltiEconomy#29)
    private ConfigChangeListener configRangesWatch;
    private volatile CurrencyManager currencyManager;
    private volatile MoneyNoteFactory noteFactory;

    public CurrencyManager getCurrencyManager() {
        if (currencyManager == null) {
            synchronized (this) {
                if (currencyManager == null) {
                    CurrencyManager created = new CurrencyManager(loadCurrencies());
                    // config.yml owns the primary currency's name and symbol (UltiKits/UltiEconomy#32).
                    EconomyConfig config = getConfig(EconomyConfig.class);
                    if (config != null) {
                        created.usePrimaryNaming(() -> EconomyText.primaryCurrencyName(messages, config), config::getCurrencySymbol);
                    }
                    currencyManager = created;
                }
            }
        }
        return currencyManager;
    }

    private YamlConfiguration loadCurrencies() {
        String path = "config/currencies.yml";
        File file = getConfigFile(path);
        if (!Files.notExists(file.toPath())) {
            return YamlConfiguration.loadConfiguration(file);
        }

        // Before config extraction, read only this module's defaults. Modules share a class loader.
        try {
            Path source = Path.of(UltiEconomy.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isDirectory(source)) {
                return YamlConfiguration.loadConfiguration(source.resolve(path).toFile());
            }
            try (JarFile jar = new JarFile(source.toFile())) {
                var entry = jar.getJarEntry(path);
                if (entry == null) {
                    throw new IllegalStateException("Missing bundled " + path);
                }
                try (var reader = new InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                    return YamlConfiguration.loadConfiguration(reader);
                }
            }
        } catch (IOException | URISyntaxException e) {
            throw new IllegalStateException("Cannot read bundled " + path, e);
        }
    }

    public MoneyNoteFactory getMoneyNoteFactory() {
        if (noteFactory == null) {
            synchronized (this) {
                if (noteFactory == null) {
                    Plugin bukkitPlugin = Bukkit.getPluginManager().getPlugin("UltiTools");
                    noteFactory = new MoneyNoteFactory(bukkitPlugin, messages);
                }
            }
        }
        return noteFactory;
    }

    @Override
    public boolean registerSelf() {
        // UltiKits/UltiEconomy#25: the primary currency has one wallet, the account. Merge the second
        // wallet UltiEconomy 2.0.0 kept for it (once; a later start finds nothing) before registering
        // anything through which a player or another plugin could read or move a balance. A merge
        // that cannot finish refuses the module; the next start resumes it. Servers sharing one
        // database take turns through the claim, and a server whose turn has not come waits here.
        PrimaryWalletMerge merge = new PrimaryWalletMerge(this,
                getDataOperator(PlayerAccountEntity.class),
                getDataOperator(CurrencyBalanceEntity.class),
                getCurrencyManager().getPrimaryCurrencyId(),
                UltiEconomy::offlinePlayerName, messages);
        boolean merged = new MergeClaim(this, () -> getDataOperator(WalletMergeClaimEntity.class), messages)
                .runExclusively(merge);
        if (!merged) {
            return false;
        }
        EconomyService economyService = getContext().getBean(EconomyService.class);
        EconomyConfig config = getConfig(EconomyConfig.class);
        // An interest rate, interest cap or transaction tax rate outside what the module can use falls back
        // to its default, now and after every reload (UltiKits/UltiEconomy#29); warned before the start-up
        // warnings print them.
        configRangesWatch = ConfigRanges.watch(config, getLogger(), messages, getCurrencyManager().getPrimaryCurrencyId());
        // Switches whose effect changed in 6.3.0 take the value on the operator's disk, which
        // they may never have chosen; say so once per boot (maintainer decision 2026-09-23).
        StartupWarnings.log(config, getLogger(), messages);
        StartupWarnings.logPrimaryCurrencyConflicts(config, getCurrencyManager(), getLogger(), messages);
        // A setting this module no longer reads that is still in the operator's file is named once per boot.
        RemovedConfigKeys.warnIfStillPresent(config, getLogger(), messages);
        StartupWarnings.logRefusedInitialCash(getCurrencyManager(), getLogger(), messages);
        // A non-primary currency's bank cap that is neither -1 nor above 0 is refused (UltiKits/UltiEconomy#35).
        StartupWarnings.logRefusedCurrencyBankCaps(getCurrencyManager(), getLogger(), messages);
        StartupWarnings.logNonNumericSettings(getCurrencyManager(), getLogger(), messages);
        vaultProvider = new VaultEconomyProvider(economyService, config, messages);

        Plugin vaultPlugin = Bukkit.getPluginManager().getPlugin("Vault");
        if (vaultPlugin != null) {
            Bukkit.getServicesManager().register(
                    Economy.class, vaultProvider, vaultPlugin, ServicePriority.Normal);
        }

        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            LeaderboardService leaderboardService = getContext().getBean(LeaderboardService.class);
            EconomyPlaceholderExpansion expansion = new EconomyPlaceholderExpansion(economyService,
                    leaderboardService, getCurrencyManager());
            expansion.register();
            placeholderExpansion = expansion;
        }

        return true;
    }

    @Override
    protected void onUnregister() {
        unloading = true;
        if (vaultProvider != null) {
            Bukkit.getServicesManager().unregister(Economy.class, vaultProvider);
        }
        // The expansion would otherwise keep answering placeholders from this unloaded module until
        // the server restarts (UltiKits/UltiEconomy#23).
        if (placeholderExpansion != null) {
            ((EconomyPlaceholderExpansion) placeholderExpansion).unregister();
            placeholderExpansion = null;
        }
        if (configRangesWatch != null) {
            EconomyConfig config = getConfig(EconomyConfig.class);
            if (config != null) {
                config.removeChangeListener(configRangesWatch);
            }
            configRangesWatch = null;
        }
    }

    /**
     * The name the server knows for {@code uuid}, for an account the wallet merge creates for a
     * player who had only a second wallet; the UUID itself when the server knows no name.
     */
    static String offlinePlayerName(String uuid) {
        try {
            String name = Bukkit.getOfflinePlayer(UUID.fromString(uuid)).getName();
            return name != null ? name : uuid;
        } catch (RuntimeException e) {
            return uuid;
        }
    }

}
