package com.ultikits.plugins.economy;

import com.ultikits.plugins.economy.service.CurrencyManager;
import com.ultikits.plugins.economy.service.EconomyServiceImpl;
import com.ultikits.plugins.economy.testsupport.LiveEconomy;
import com.ultikits.ultitools.abstracts.UltiToolsPlugin;
import com.ultikits.ultitools.annotations.Autowired;
import com.ultikits.ultitools.context.SimpleContainer;
import com.ultikits.ultitools.text.Messages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

class CurrencyStartupTest extends LiveEconomy {
    @Autowired private UltiEconomy live;
    @TempDir Path folder;

    // Construct the service before the framework copies bundled files to the module folder.
    private UltiEconomy start() {
        UltiEconomy module = spy(new UltiEconomy());
        doAnswer(call -> live.getDataOperator(call.getArgument(0))).when(module).getDataOperator(any());
        doAnswer(call -> live.getConfig(call.getArgument(0))).when(module).getConfig(any(Class.class));
        module.setResourceFolderPath(folder.toString());
        SimpleContainer container = new SimpleContainer();
        try {
            container.registerBean(EconomyServiceImpl.class, module, live.getContext().getBean(Messages.class));
            assertThat(container.getBean(EconomyServiceImpl.class)).isNotNull();
            return module;
        } finally {
            container.close();
        }
    }

    @Test
    void freshInstallLoadsBundledCurrencies() {
        assertThat(start().getCurrencyManager().getPrimaryCurrencyId()).isEqualTo("coins");
        assertThat(folder.resolve("config/currencies.yml")).doesNotExist();
    }

    @Test
    void usesOwnJarWhenAnotherModuleShipsCurrenciesFirst() throws Exception {
        String path = "config/currencies.yml";
        Path other = Files.createDirectory(folder.resolve("other"));
        Files.createDirectory(other.resolve("config"));
        Files.writeString(other.resolve(path), "currencies: {tokens: {primary: true}}");
        Path jar = folder.resolve("economy.jar");
        Path classes = Path.of(UltiEconomy.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (var out = new JarOutputStream(Files.newOutputStream(jar))) {
            for (String entry : new String[]{UltiEconomy.class.getName().replace('.', '/') + ".class", "plugin.yml", path}) {
                out.putNextEntry(new JarEntry(entry));
                Files.copy(classes.resolve(entry), out);
                out.closeEntry();
            }
        }

        // Keep the test runner's own copy of the module out of resource lookup.
        URL[] modules = {other.toUri().toURL(), jar.toUri().toURL()};
        try (var loader = new URLClassLoader(modules, getClass().getClassLoader()) {
            @Override public URL getResource(String name) {
                return path.equals(name) ? findResource(name) : super.getResource(name);
            }

            Class<?> loadModule() throws ClassNotFoundException {
                return findClass(UltiEconomy.class.getName());
            }
        }) {
            Class<?> type = loader.loadModule();
            assertThat(type.getResource("/" + path)).isEqualTo(other.resolve(path).toUri().toURL());
            var module = (UltiToolsPlugin) type.getConstructor().newInstance();
            module.setResourceFolderPath(folder.resolve("data").toString());
            var currencies = (CurrencyManager) type.getMethod("getCurrencyManager").invoke(module);
            assertThat(currencies.getPrimaryCurrencyId()).isEqualTo("coins");
        }
    }

    @Test
    void existingFileWithoutCurrenciesIsRejectedAndPreserved() throws IOException {
        Path file = Files.createDirectories(folder.resolve("config")).resolve("currencies.yml");
        Files.writeString(file, "other: true\n");

        assertThatThrownBy(this::start).hasRootCauseMessage("No 'currencies' section in currencies.yml");
        assertThat(Files.readString(file)).isEqualTo("other: true\n");
    }
}
