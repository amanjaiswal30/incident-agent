package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    void builtInPricesApplyOnlyToTheModelTheyBelongTo() {
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-ant-x")).prices()).startsWith("0.10");
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-ant-x", "LLM_MODEL", "other")).prices()).isEmpty();
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-ant-x", "LLM_MODEL", "other", "LLM_PRICES", "1,1,1,1")).prices())
                .isEqualTo("1,1,1,1");
        assertThat(ModelChoice.from(Map.of()).prices()).isEqualTo(Prices.FREE);
        for (Provider provider : Provider.values()) Prices.parse(provider.pricesOf(provider.defaultModel));
    }

    @Test
    void hiddenReasoningCountsAsOutput() {
        assertThat(ModelClient.tokens(new DefaultUsage(100, 20, 170))).isEqualTo(new Tokens(100, 0, 0, 70));
    }
}
