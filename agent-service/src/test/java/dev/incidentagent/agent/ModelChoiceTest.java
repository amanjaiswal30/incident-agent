package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelChoiceTest {

    @Test
    void withoutAKeyItUsesTheFreeLocalModel() {
        var choice = ModelChoice.from(Map.of("LLM_API_KEY", "", "LLM_BASE_URL", " ", "LLM_MODEL", "gpt-6-luna"));

        assertThat(choice.local()).isTrue();
        assertThat(choice.model()).isEqualTo("qwen3.5:4b");
        assertThat(choice.baseUrl()).contains("11434");
    }

    @Test
    void aKeyAloneIsEnoughForAHostedModel() {
        var choice = ModelChoice.from(Map.of("LLM_API_KEY", "secret"));

        assertThat(choice.local()).isFalse();
        assertThat(choice.baseUrl()).isEqualTo("https://api.openai.com/v1");
        assertThat(choice.model()).isEqualTo("gpt-6-luna");
        assertThat(choice.reasoningEffort()).isEqualTo("none");
    }

    @Test
    void otherProvidersGetNoReasoningSettingUnlessAsked() {
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "k", "LLM_BASE_URL", "https://example.com/v1",
                "LLM_MODEL", "some-model")).reasoningEffort()).isEmpty();
    }

    @Test
    void aServerThatNeedsNoKeyWorksWithOnlyItsAddress() {
        var choice = ModelChoice.from(Map.of("LLM_BASE_URL", "http://host.docker.internal:11434/v1", "LLM_MODEL", "m"));

        assertThat(choice.local()).isFalse();
        assertThat(choice.apiKey()).isNotBlank();
    }

    @Test
    void theDescriptionNeverContainsTheKey() {
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "secret")).describe()).doesNotContain("secret");
    }
}
