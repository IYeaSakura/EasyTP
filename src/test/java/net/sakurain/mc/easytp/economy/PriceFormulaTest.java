package net.sakurain.mc.easytp.economy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the price ladder.
 *
 * <p>The formula decides what a player is charged, so the interesting cases are the ones an operator
 * is likely to type: the default {@code x}, a multiplier, a multiplier plus a constant, and a plain
 * number. Everything else must be rejected loudly rather than silently priced as something else.</p>
 */
class PriceFormulaTest {

    @Test
    void defaultFormulaNeverGrows() {
        PriceFormula formula = PriceFormula.parse("x");

        assertEquals(100, formula.priceAt(100, 0));
        assertEquals(100, formula.priceAt(100, 5));
        assertTrue(formula.isFlat());
    }

    @Test
    void multiplierCompounds() {
        PriceFormula formula = PriceFormula.parse("1.5x");

        assertEquals(100, formula.priceAt(100, 0));
        assertEquals(150, formula.priceAt(100, 1));
        assertEquals(225, formula.priceAt(100, 2));
        assertEquals(338, formula.priceAt(100, 3), "337.5 rounds to 338");
        assertFalse(formula.isFlat());
    }

    @Test
    void multiplierPlusConstant() {
        PriceFormula formula = PriceFormula.parse("1.1x+50");

        assertEquals(100, formula.priceAt(100, 0));
        assertEquals(160, formula.priceAt(100, 1));
        assertEquals(226, formula.priceAt(100, 2));
    }

    @Test
    void flatIncrement() {
        PriceFormula formula = PriceFormula.parse("x+50");

        assertEquals(100, formula.priceAt(100, 0));
        assertEquals(150, formula.priceAt(100, 1));
        assertEquals(200, formula.priceAt(100, 2));
    }

    @Test
    void constantIgnoresTheFirstPrice() {
        PriceFormula formula = PriceFormula.parse("250");

        assertEquals(250, formula.priceAt(100, 0));
        assertEquals(250, formula.priceAt(9999, 4));
    }

    @Test
    void whitespaceAndCaseAreTolerated() {
        assertEquals(PriceFormula.parse("1.5X + 50").priceAt(100, 1),
                PriceFormula.parse("1.5x+50").priceAt(100, 1));
        assertEquals(150, PriceFormula.parse(" 1.5 * x ").priceAt(100, 1));
    }

    @Test
    void malformedFormulasAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse(""));
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse("abc"));
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse("x+x"));
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse("2x*3"));
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse("-1x"));
        assertThrows(IllegalArgumentException.class, () -> PriceFormula.parse("x+"));
    }

    @Test
    void ladderNeverGoesNegative() {
        // A subtracting formula would drive the price below zero; the ladder clamps at zero rather
        // than paying the player to buy a slot.
        PriceFormula formula = PriceFormula.parse("0.5x-100");

        assertEquals(0, formula.priceAt(100, 2));
        assertEquals(0, formula.priceAt(100, 40));
    }
}
