package dev.incidentagent.agent;

import java.util.Arrays;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Known model providers. Claude and Gemini have their own APIs; the others, and most that aren't listed,
 * accept OpenAI's format. The key prefixes let a key alone select its provider.
 */
enum Provider {
    OPENAI(Format.OPENAI, "https://api.openai.com/v1", "gpt-6-luna", "sk-"),
    ANTHROPIC(Format.ANTHROPIC, "", "claude-haiku-5-5", "sk-ant-"),
    GEMINI(Format.GEMINI, "", "gemini-3.8-flash", "AIza"),
    GROQ(Format.OPENAI, "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", "gsk_"),
    OPENROUTER(Format.OPENAI, "https://openrouter.ai/api/v1", "", "sk-or-"),
    MISTRAL(Format.OPENAI, "https://api.mistral.ai/v1", "", null),
    DEEPSEEK(Format.OPENAI, "https://api.deepseek.com/v1", "", null),
    /** Anything else that accepts OpenAI's format. Needs LLM_BASE_URL. */
    CUSTOM(Format.OPENAI, "", "", null);

    enum Format {
        OPENAI("openai"), ANTHROPIC("anthropic"), GEMINI("google-genai");

        /** The value of spring.ai.model.chat. */
        final String springName;

        Format(String springName) {
            this.springName = springName;
        }
    }

    final Format format;
    final String baseUrl;
    /** Empty if there is no sensible default. */
    final String defaultModel;
    private final String keyPrefix;

    Provider(Format format, String baseUrl, String defaultModel, String keyPrefix) {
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
