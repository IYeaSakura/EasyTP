package net.sakurain.mc.easytp.economy;

import org.jetbrains.annotations.NotNull;

import java.util.Locale;

/**
 * The price ladder used by every "buy one more" feature.
 *
 * <p>The configuration value is a linear expression in {@code x}, where {@code x} is the price of
 * the previous step:</p>
 *
 * <table border="1">
 *   <caption>Accepted forms</caption>
 *   <tr><th>Configured</th><th>Meaning</th><th>Ladder from 100</th></tr>
 *   <tr><td>{@code x}</td><td>never grows (the default)</td><td>100, 100, 100, …</td></tr>
 *   <tr><td>{@code 1.5x}</td><td>grows by 50% each step</td><td>100, 150, 225, …</td></tr>
 *   <tr><td>{@code 1.1x+50}</td><td>grows by 10% plus a flat 50</td><td>100, 160, 226, …</td></tr>
 *   <tr><td>{@code x+50}</td><td>flat 50 each step</td><td>100, 150, 200, …</td></tr>
 *   <tr><td>{@code 250}</td><td>constant; the first price is ignored</td><td>250, 250, 250, …</td></tr>
 * </table>
 *
 * <p>Deliberately not a general expression evaluator: accepting only {@code a*x+b} keeps the parser
 * small, makes every misconfiguration a startup warning instead of a runtime surprise, and avoids
 * putting an eval-style engine in front of a value that decides what players are charged.</p>
 */
public final class PriceFormula {

    /** Upper bound for a single step, so a 1.5x ladder cannot overflow into nonsense. */
    private static final long MAX_PRICE = 1_000_000_000_000L;

    private final String raw;
    private final double factor;
    private final double offset;

    private PriceFormula(@NotNull String raw, double factor, double offset) {
        this.raw = raw;
        this.factor = factor;
        this.offset = offset;
    }

    /**
     * Parse a configured formula.
     *
     * @param raw the formula text
     * @return the parsed formula
     * @throws IllegalArgumentException when the text is not of the form {@code a*x+b}, {@code x} or a
     *                                  plain number
     */
    @NotNull
    public static PriceFormula parse(@NotNull String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT).replace(" ", "").replace("*", "");
        if (text.isEmpty()) {
            throw new IllegalArgumentException("empty formula");
        }

        int x = text.indexOf('x');
        if (x < 0) {
            double constant = parseNumber(text, raw);
            return new PriceFormula(raw, 0, constant);
        }
        if (text.indexOf('x', x + 1) >= 0) {
            throw new IllegalArgumentException("more than one x in " + raw);
        }

        String coefficient = text.substring(0, x);
        String tail = text.substring(x + 1);
        double factor = coefficient.isEmpty() ? 1 : parseNumber(coefficient, raw);
        double offset;
        if (tail.isEmpty()) {
            offset = 0;
        } else if (tail.startsWith("+")) {
            offset = parseNumber(tail.substring(1), raw);
        } else if (tail.startsWith("-")) {
            offset = -parseNumber(tail.substring(1), raw);
        } else {
            throw new IllegalArgumentException("unexpected text after x in " + raw);
        }
        if (factor < 0) {
            throw new IllegalArgumentException("negative factor in " + raw);
        }
        return new PriceFormula(raw, factor, offset);
    }

    private static double parseNumber(@NotNull String text, @NotNull String raw) {
        try {
            double value = Double.parseDouble(text);
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("not finite: " + raw);
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a number: " + raw);
        }
    }

    /**
     * The configured text, for console messages.
     *
     * @return the raw formula
     */
    @NotNull
    public String raw() {
        return raw;
    }

    /**
     * Whether the ladder never grows, which is what {@code x} and a constant both mean.
     *
     * @return {@code true} when every step costs the same
     */
    public boolean isFlat() {
        return factor == 0 || (factor == 1 && offset == 0);
    }

    /**
     * Price of the {@code step}-th purchase, counting from zero.
     *
     * @param firstPrice the price of the first purchase
     * @param step       how many purchases already happened; {@code 0} asks for the first one
     * @return the price, rounded to whole units and never negative
     */
    public long priceAt(long firstPrice, int step) {
        long clampedFirst = Math.max(0, Math.min(MAX_PRICE, firstPrice));
        if (factor == 0) {
            // Constant formula: the ladder ignores the first price entirely.
            return clamp(Math.round(offset));
        }
        long price = clampedFirst;
        for (int i = 0; i < step; i++) {
            if (price >= MAX_PRICE) {
                return MAX_PRICE;
            }
            price = clamp(Math.round(factor * price + offset));
        }
        return price;
    }

    private static long clamp(long value) {
        return Math.max(0, Math.min(MAX_PRICE, value));
    }
}
