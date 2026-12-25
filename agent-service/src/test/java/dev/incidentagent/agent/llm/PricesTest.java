package dev.incidentagent.agent.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.agent.config.TestConfig;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.metadata.DefaultUsage;

class PricesTest {

    @Test
    void cachedTokensAreNotAlsoChargedAtTheFullPrice() {
        var prices = Prices.parse("2, 0.1, 2.5, 10");

        // 100k fresh at $2, 800k cached at $0.10, 100k written at $2.50, 10k output at $10.
        assertThat(prices.cost(new Tokens(1_000_000, 800_000, 100_000, 10_000))).isEqualByComparingTo("0.63");
    }

    @Test
    void anUnknownPriceIsNotZero() {
        assertThat(Prices.parse("")).isNull();
        assertThatThrownBy(() -> Prices.parse("0.10,0.50")).hasMessageContaining("four numbers");
        assertThatThrownBy(() -> Prices.parse("a,b,c,d")).hasMessageContaining("four numbers");
    }

    @Test
    void listedPricesApplyOnlyToTheModelTheyBelongTo() {
        assertThat(priceFor(Map.of("LLM_API_KEY", "sk-ant-x"))).isNotNull();
        assertThat(priceFor(Map.of("LLM_API_KEY", "sk-ant-x", "LLM_MODEL", "other"))).isNull();
        assertThat(priceFor(Map.of("LLM_API_KEY", "x", "LLM_BASE_URL", "https://example.com/v1", "LLM_MODEL", "gpt-6-luna"))).isNull();
        assertThat(priceFor(Map.of("LLM_API_KEY", "sk-ant-x", "LLM_MODEL", "other", "LLM_PRICES", "1,1,1,1")).output())
                .isEqualByComparingTo("1");
        assertThat(priceFor(Map.of()).output()).isZero();
    }

    @Test
    void everyDefaultModelHasAListedPrice() {
        for (String key : new String[] {"sk-x", "sk-ant-x", "AIzax", "gsk_x"}) {
            assertThat(priceFor(Map.of("LLM_API_KEY", key))).as(key).isNotNull();
        }
    }

    private static Prices priceFor(Map<String, String> env) {
        var settings = new HashMap<>(ModelChoice.from(env).properties());
        settings.keySet().removeIf(name -> !name.startsWith("agent."));
        return Prices.of(TestConfig.with(settings));
    }

    @Test
    void hiddenReasoningCountsAsOutput() {
        assertThat(ModelClient.tokens(new DefaultUsage(100, 20, 170))).isEqualTo(new Tokens(100, 0, 0, 70));
    }
}
