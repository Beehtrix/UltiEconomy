package com.ultikits.plugins.economy.commands;

import java.math.BigDecimal;

final class CommandAmount {
    private CommandAmount() {
    }

    static double parse(String input) {
        BigDecimal typed = new BigDecimal(input);
        double amount = typed.doubleValue();
        // Compare the stored decimal value, ignoring trailing zeros and exponent notation.
        if (!Double.isFinite(amount) || BigDecimal.valueOf(amount).compareTo(typed) != 0) {
            throw new NumberFormatException("Amount cannot be represented exactly");
        }
        return amount;
    }
}
