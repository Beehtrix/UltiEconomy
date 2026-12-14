package com.ultikits.plugins.economy.text;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class AmountFormat {
    private AmountFormat() {
    }

    /** Keep fractional cents in storage without displaying them as spendable cents. */
    public static Number truncate(double amount) {
        return Double.isFinite(amount) ? BigDecimal.valueOf(amount).setScale(2, RoundingMode.DOWN) : amount;
    }

    public static String plain(double amount) {
        return String.format("%.2f", truncate(amount));
    }
}
