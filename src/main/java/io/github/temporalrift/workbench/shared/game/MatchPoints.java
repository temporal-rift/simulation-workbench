package io.github.temporalrift.workbench.shared.game;

/**
 * An exact, non-negative number of era-placement match points: a fraction kept in lowest terms, so equal values have
 * equal fields and a tie is exact. Two values compare by cross-multiplication and are never rounded.
 */
public record MatchPoints(int numerator, int denominator) implements Comparable<MatchPoints> {

    /** No match points: what a seat holds before the first era is placed. */
    public static final MatchPoints ZERO = new MatchPoints(0, 1);

    public MatchPoints {
        if (numerator < 0 || denominator < 1) {
            throw new IllegalArgumentException(
                    "match points must be a non-negative fraction with a positive denominator: " + numerator + "/"
                            + denominator);
        }
        var divisor = gcd(numerator, denominator);
        numerator /= divisor;
        denominator /= divisor;
    }

    private static int gcd(int a, int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    @Override
    public int compareTo(MatchPoints other) {
        return Long.compare((long) numerator * other.denominator, (long) other.numerator * denominator);
    }

    @Override
    public String toString() {
        return denominator == 1 ? Integer.toString(numerator) : numerator + "/" + denominator;
    }
}
