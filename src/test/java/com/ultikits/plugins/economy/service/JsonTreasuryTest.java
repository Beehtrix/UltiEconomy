package com.ultikits.plugins.economy.service;

import com.ultikits.plugins.economy.config.EconomyConfig;
import com.ultikits.plugins.economy.entity.TreasuryEntity;
import com.ultikits.ultitools.interfaces.impl.data.json.SimpleJsonDataOperator;
import com.ultikits.ultitools.interfaces.impl.data.json.JsonStore;
import com.ultikits.ultitools.manager.DataScope;
import com.ultikits.ultitools.manager.DataStoreManager;
import com.ultikits.ultitools.manager.JsonTransactionManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class JsonTreasuryTest {
    @Test
    void concurrentFirstDepositsKeepBothPayments(@TempDir Path directory) throws Exception {
        var storage = spy(new SimpleJsonDataOperator<>(directory.resolve("treasury").toString(), TreasuryEntity.class));
        assertBothPayments(storage, null);
        assertThat(directory.resolveSibling(directory.getFileName() + ".ultitools-journal")).doesNotExist();
    }

    @Test
    void firstDepositsJoiningDefaultTransactionsKeepBothPayments(@TempDir Path directory) throws Exception {
        var scope = mock(DataScope.class);
        when(scope.getDataFolder()).thenReturn(directory.toFile());
        // Keep this store out of the global registry.
        try (var registry = mockStatic(DataStoreManager.class)) {
            var store = new JsonStore(directory.toString());
            var storage = (SimpleJsonDataOperator<TreasuryEntity>) store.getOperatorUnchecked(scope, TreasuryEntity.class);
            assertBothPayments(spy(storage), store.transactionManagerFor(scope));
        }
    }

    private void assertBothPayments(SimpleJsonDataOperator<TreasuryEntity> storage,
                                    JsonTransactionManager outer) throws Exception {
        var service = new TaxService(new EconomyConfig(), storage);
        var inserts = new CountDownLatch(2);
        doAnswer(call -> {
            // Let both empty reads finish before inserting. Only a transaction that locks on read prevents the second insert.
            inserts.countDown();
            inserts.await(2, TimeUnit.SECONDS);
            return call.callRealMethod();
        }).when(storage).insert(any(TreasuryEntity.class));

        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return deposit(service, outer, 3);
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return deposit(service, outer, 7);
            });
            assertThat(first.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(10, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(storage.getAll()).hasSize(1);
        assertThat(service.getTreasuryBalance("coins")).isEqualTo(10);
    }

    private boolean deposit(TaxService service, JsonTransactionManager outer, double amount) throws Exception {
        if (outer == null) {
            return service.depositToTreasury(amount, "coins");
        }
        outer.begin();
        try {
            outer.setIsolationLevel(-1);
            boolean deposited = service.depositToTreasury(amount, "coins");
            outer.commit();
            return deposited;
        } finally {
            if (outer.hasActiveTransaction()) {
                outer.rollback();
            }
        }
    }
}
