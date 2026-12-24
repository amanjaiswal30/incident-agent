package dev.incidentagent.agent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;

/** US dollars per million tokens. Providers change these, so LLM_PRICES overrides the built-in ones. */
record Prices(BigDecimal input, BigDecimal cacheRead, BigDecimal cacheWrite, BigDecimal output) {

    static final String FREE = "0,0,0,0";

    /** Four numbers: input, cached input, cache write, output. Null if the text is empty: the price isn't known. */
    static Prices parse(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            List<BigDecimal> p = Arrays.stream(text.split(",")).map(String::trim).map(BigDecimal::new).toList();
            if (p.size() == 4 && p.stream().allMatch(price -> price.signum() >= 0)) {
                return new Prices(p.get(0), p.get(1), p.get(2), p.get(3));
            }
        } catch (NumberFormatException e) {
            // Falls through to the message below.
        }
        throw new IllegalArgumentException("LLM_PRICES is '" + text + "'. It needs four numbers in dollars per million"
                + " tokens: input,cached input,cache write,output. For example 0.10,0.01,0.125,0.50");
    }

    BigDecimal cost(Tokens tokens) {
        int fresh = Math.max(0, tokens.input() - tokens.cacheRead() - tokens.cacheWrite());
        return input.multiply(BigDecimal.valueOf(fresh))
                .add(cacheRead.multiply(BigDecimal.valueOf(tokens.cacheRead())))
                .add(cacheWrite.multiply(BigDecimal.valueOf(tokens.cacheWrite())))
                .add(output.multiply(BigDecimal.valueOf(tokens.output())))
                .movePointLeft(6).setScale(8, RoundingMode.HALF_UP);
    }
}
