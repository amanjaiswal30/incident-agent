package dev.incidentagent.agent;

import java.util.Map;

/**
 * Which model to use. With an API key or a base URL it is a hosted model; with neither it is the free
 * one that Docker Compose starts next to the agent. The same rule is in docker-compose.yml, which
 * leaves the local model out when it isn't needed.
 */
record ModelChoice(boolean local, String baseUrl, String apiKey, String model, String reasoningEffort,
        String maxDuration) {

    static ModelChoice from(Map<String, String> env) {
        String key = get(env, "LLM_API_KEY", "");
        String url = get(env, "LLM_BASE_URL", "");
        if (key.isEmpty() && url.isEmpty()) {
            // Without "none" a small model spends minutes thinking on a laptop CPU.
            return new ModelChoice(true, get(env, "LOCAL_LLM_URL", "http://localhost:11434/v1"), "not-needed",
                    get(env, "LOCAL_MODEL", "qwen3.5:4b"), get(env, "LLM_REASONING_EFFORT", "none"),
                    get(env, "MAX_DURATION", "15m"));
        }
        String model = get(env, "LLM_MODEL", "gpt-6-luna");
        // These models accept tools on the Chat Completions API only with reasoning off.
        String effort = model.startsWith("gpt-6") ? "none" : "";
        return new ModelChoice(false, url.isEmpty() ? "https://api.openai.com/v1" : url,
                key.isEmpty() ? "not-needed" : key, model, get(env, "LLM_REASONING_EFFORT", effort),
                get(env, "MAX_DURATION", "2m"));
    }

    Map<String, Object> properties() {
        return Map.of(
                "spring.ai.openai.base-url", baseUrl,
                "spring.ai.openai.api-key", apiKey,
                "spring.ai.openai.chat.model", model,
                "agent.model-name", model,
                "agent.reasoning-effort", reasoningEffort,
                "agent.max-duration", maxDuration);
    }

    String describe() {
        return local ? "the free local model " + model + " (set LLM_API_KEY to use a hosted one)"
                : model + " at " + baseUrl;
    }

    /** Docker Compose passes unset variables as empty strings. */
    private static String get(Map<String, String> env, String name, String fallback) {
        String value = env.get(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
