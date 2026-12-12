package com.ultikits.plugins.economy.commands;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommandAmountTest {
    @ParameterizedTest
    @ValueSource(strings = {"9007199254740993", "100.000000000000001", "1e-400", "1e309", "NaN", "Infinity"})
    void rejectsAmountsThatCannotRoundTrip(String input) {
        assertThrows(NumberFormatException.class, () -> CommandAmount.parse(input));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.10", "1e-1", "5.40", "9007199254740992", "0", "-1"})
    void preservesExactDecimalsForCommandSpecificValidation(String input) {
        assertEquals(Double.parseDouble(input), CommandAmount.parse(input));
    }
}
