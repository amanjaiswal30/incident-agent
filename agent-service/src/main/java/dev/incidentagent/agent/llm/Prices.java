package dev.incidentagent.agent.llm;

import dev.incidentagent.agent.config.AgentProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;

/** US dollars per million tokens. */
public record Prices(BigDecimal input, BigDecimal cacheRead, BigDecimal cacheWrite, BigDecimal output) {

    static final String FREE = "0,0,0,0";
    /** Use the list in agent-service/config/agent.yml. */
    static final String LISTED = "listed";

    /** Null if the price of this model isn't known. A wrong price would be worse than none. */
    public static Prices of(AgentProperties properties) {
        var model = properties.model();
        if (!LISTED.equals(model.prices())) return parse(model.prices());
        return properties.prices().stream().filter(price -> price.model().equals(model.name())).findFirst()
                .map(price -> new Prices(price.input(), price.cachedInput(), price.cacheWrite(), price.output())).orElse(null);
    }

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

    public BigDecimal cost(Tokens tokens) {
        int fresh = Math.max(0, tokens.input() - tokens.cacheRead() - tokens.cacheWrite());
        return input.multiply(BigDecimal.valueOf(fresh))
                .add(cacheRead.multiply(BigDecimal.valueOf(tokens.cacheRead())))
                .add(cacheWrite.multiply(BigDecimal.valueOf(tokens.cacheWrite())))
                .add(output.multiply(BigDecimal.valueOf(tokens.output())))
                .movePointLeft(6).setScale(8, RoundingMode.HALF_UP);
    }
}
