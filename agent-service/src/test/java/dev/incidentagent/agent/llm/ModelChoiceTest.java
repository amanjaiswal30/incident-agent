package dev.incidentagent.agent.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ModelChoiceTest {

    @Test
    void withoutAKeyItUsesTheFreeLocalModel() {
        var choice = ModelChoice.from(Map.of("LLM_API_KEY", "", "LLM_BASE_URL", " ", "LLM_MODEL", "gpt-6-luna"));

        assertThat(choice.local()).isTrue();
        assertThat(choice.model()).isEqualTo("qwen3.5:4b-32k");
        assertThat(choice.baseUrl()).contains("11434");
    }

    @Test
    void theLocalModelIsAlwaysTheOneWithRoomForAnInvestigation() {
        assertThat(ModelChoice.withLongContext("llama")).isEqualTo("llama:latest-32k");
        assertThat(ModelChoice.withLongContext("qwen3.5:4b-32k")).isEqualTo("qwen3.5:4b-32k");
    }

    @Test
    void aKeyAloneIsEnoughForAHostedModel() {
        var choice = ModelChoice.from(Map.of("LLM_API_KEY", "sk-secret"));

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
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-secret")).describe()).doesNotContain("secret");
    }

    @Test
    void theKeyAloneSelectsItsProvider() {
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-ant-x")).provider()).isEqualTo(Provider.ANTHROPIC);
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "AIzax")).provider()).isEqualTo(Provider.GEMINI);
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "gsk_x")).baseUrl()).contains("groq");
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-or-x", "LLM_MODEL", "m")).provider())
                .isEqualTo(Provider.OPENROUTER);
    }

    @Test
    void eachFormatConfiguresItsOwnClient() {
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "sk-ant-x")).properties())
                .containsEntry("spring.ai.model.chat", "anthropic").containsEntry("spring.ai.anthropic.api-key", "sk-ant-x")
                .doesNotContainKey("spring.ai.openai.api-key");
        assertThat(ModelChoice.from(Map.of("LLM_API_KEY", "k", "LLM_PROVIDER", "Gemini")).properties())
                .containsEntry("spring.ai.model.chat", "google-genai");
    }

    @Test
    void anUnclearSetupExplainsWhatToSet() {
        assertThatThrownBy(() -> ModelChoice.from(Map.of("LLM_API_KEY", "xyz"))).hasMessageContaining("Set LLM_PROVIDER")
                .hasMessageNotContaining("xyz");
        assertThatThrownBy(() -> ModelChoice.from(Map.of("LLM_API_KEY", "sk-or-x"))).hasMessageContaining("Set LLM_MODEL");
        assertThatThrownBy(() -> ModelChoice.from(Map.of("LLM_API_KEY", "x", "LLM_PROVIDER", "nope")))
                .hasMessageContaining("anthropic");
    }

    @Test
    void onlyModelsOnThisMachineNeedNoPermission() {
        assertThat(outside(Map.of())).isFalse();
        assertThat(outside(Map.of("LLM_BASE_URL", "http://host.docker.internal:11434/v1", "LLM_MODEL", "m"))).isFalse();
        assertThat(outside(Map.of("LLM_API_KEY", "sk-x"))).isTrue();
        assertThat(outside(Map.of("LLM_API_KEY", "sk-ant-x"))).isTrue();
        assertThat(outside(Map.of("LLM_API_KEY", "AIzax"))).isTrue();
        // The Gemini client doesn't use LLM_BASE_URL, so it can't make the call look local.
        assertThat(outside(Map.of("LLM_API_KEY", "AIzax", "LLM_PROVIDER", "gemini", "LLM_BASE_URL", "http://localhost")))
                .isTrue();
    }

    private static boolean outside(Map<String, String> env) {
        return (boolean) ModelChoice.from(env).properties().get("agent.model.outside");
    }
}
