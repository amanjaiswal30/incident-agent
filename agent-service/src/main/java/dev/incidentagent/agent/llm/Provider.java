package dev.incidentagent.agent.llm;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Known model providers. Claude and Gemini have their own APIs; the others, and most that aren't listed,
 * accept OpenAI's format. The key prefixes let a key alone select its provider.
 */
enum Provider {
    OPENAI(ApiFormat.OPENAI, "https://api.openai.com/v1", "gpt-6-luna", "sk-"),
    ANTHROPIC(ApiFormat.ANTHROPIC, "", "claude-haiku-5-5", "sk-ant-"),
    GEMINI(ApiFormat.GEMINI, "", "gemini-3.8-flash", "AIza"),
    GROQ(ApiFormat.OPENAI, "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", "gsk_"),
    OPENROUTER(ApiFormat.OPENAI, "https://openrouter.ai/api/v1", "", "sk-or-"),
    MISTRAL(ApiFormat.OPENAI, "https://api.mistral.ai/v1", "", null),
    DEEPSEEK(ApiFormat.OPENAI, "https://api.deepseek.com/v1", "", null),
    /** Anything else that accepts OpenAI's format. Needs LLM_BASE_URL. */
    CUSTOM(ApiFormat.OPENAI, "", "", null);

    final ApiFormat format;
    final String baseUrl;
    /** Empty if there is no sensible default. */
    final String defaultModel;
    private final String keyPrefix;

    Provider(ApiFormat format, String baseUrl, String defaultModel, String keyPrefix) {
        this.format = format;
        this.baseUrl = baseUrl;
        this.defaultModel = defaultModel;
        this.keyPrefix = keyPrefix;
    }

    static Provider named(String name) {
        try {
            return valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("LLM_PROVIDER is '" + name + "'. Use one of: "
                    + Arrays.stream(values()).map(p -> p.name().toLowerCase(Locale.ROOT)).collect(Collectors.joining(", ")));
        }
    }

    /** The longest matching prefix wins, because "sk-ant-" also starts with "sk-". */
    static Provider ofKey(String key) {
        return Arrays.stream(values()).filter(p -> p.keyPrefix != null && key.startsWith(p.keyPrefix))
                .max((a, b) -> Integer.compare(a.keyPrefix.length(), b.keyPrefix.length()))
                .orElseThrow(() -> new IllegalArgumentException(
                        "The provider can't be told from this LLM_API_KEY. Set LLM_PROVIDER, or LLM_BASE_URL and LLM_MODEL."));
    }
}
