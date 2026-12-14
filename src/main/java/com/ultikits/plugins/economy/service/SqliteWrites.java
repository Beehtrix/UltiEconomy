package com.ultikits.plugins.economy.service;

import com.ultikits.ultitools.interfaces.DataOperator;
import com.ultikits.ultitools.interfaces.impl.data.sqlite.SQLiteDataOperator;

import java.util.concurrent.locks.ReentrantLock;

/** Keep a background write out of a deferred transfer's read-to-write upgrade.
 * SQLite has one writer across both wallet tables. Yield between individual credits. */
final class SqliteWrites implements AutoCloseable {
    private static final ReentrantLock WRITER = new ReentrantLock(true);
    private static final SqliteWrites HELD = new SqliteWrites();

    private SqliteWrites() {}

    static SqliteWrites acquire(DataOperator<?> operator) {
        if (!(operator instanceof SQLiteDataOperator<?>)) {
            return null;
        }
        WRITER.lock();
        return HELD;
    }

    @Override
    public void close() {
        WRITER.unlock();
    }
}
