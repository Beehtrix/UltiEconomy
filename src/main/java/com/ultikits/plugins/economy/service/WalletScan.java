package com.ultikits.plugins.economy.service;

import com.ultikits.ultitools.abstracts.data.BaseDataEntity;
import com.ultikits.ultitools.entities.Comparison;
import com.ultikits.ultitools.entities.WhereCondition;
import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.interfaces.impl.data.sqlite.SQLiteDataOperator;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

final class WalletScan {
    private static final int PAGE_SIZE = 128;

    private WalletScan() {}

    // page() has no ordering contract. Split full pages into disjoint primary-key ranges
    // around a sampled median so concurrent inserts cannot shift a row across offsets.
    // Each call closes its SQLite reader before the next range starts.
    static <T extends BaseDataEntity<String>> List<T> read(DataOperator<T> operator) {
        return read(operator, () -> false);
    }

    static <T extends BaseDataEntity<String>> List<T> read(DataOperator<T> operator, BooleanSupplier stopping) {
        if (!(operator instanceof SQLiteDataOperator<?>)) {
            return operator.getAll();
        }
        var rows = new ArrayList<T>();
        var pending = new ArrayDeque<Range>();
        pending.push(new Range(null, null));
        while (!pending.isEmpty() && !stopping.getAsBoolean()) {
            var range = pending.pop();
            var page = new ArrayList<>(operator.page(1, PAGE_SIZE, range.conditions()));
            if (page.size() < PAGE_SIZE) {
                rows.addAll(page);
                continue;
            }
            page.sort(Comparator.comparing(T::getId));
            T pivot = page.get(PAGE_SIZE / 2);
            rows.add(pivot);
            pending.push(new Range(pivot.getId(), range.upper()));
            pending.push(new Range(range.lower(), pivot.getId()));
        }
        return rows;
    }

    private record Range(String lower, String upper) {
        WhereCondition[] conditions() {
            var bounds = new ArrayList<WhereCondition>(2);
            if (lower != null) {
                bounds.add(WhereCondition.builder().column("id").comparison(Comparison.GREATER).value(lower).build());
            }
            if (upper != null) {
                bounds.add(WhereCondition.builder().column("id").comparison(Comparison.LESS).value(upper).build());
            }
            return bounds.toArray(WhereCondition[]::new);
        }
    }
}
