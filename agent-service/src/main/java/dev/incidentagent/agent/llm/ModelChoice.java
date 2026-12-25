package dev.incidentagent.agent.llm;

import dev.incidentagent.security.Destination;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Which model to use. With an API key or a base URL it is a hosted model; with neither it is the free
 * one in the Ollama on this machine, prepared by infra/ollama.py.
 */
public record ModelChoice(boolean local, Provider provider, String baseUrl, String apiKey, String model,
        String reasoningEffort, String maxDuration, String timeout, String destination, String prices) {

    public static ModelChoice from(Map<String, String> env) {
        String key = get(env, "LLM_API_KEY", "");
        String url = get(env, "LLM_BASE_URL", "");
        String name = get(env, "LLM_PROVIDER", "");
        if (key.isEmpty() && url.isEmpty()) {
            // Without "none" a small model spends minutes thinking on a laptop CPU.
            return new ModelChoice(true, Provider.CUSTOM, get(env, "LOCAL_LLM_URL", "http://localhost:11434/v1"),
                    "not-needed", withLongContext(get(env, "LOCAL_MODEL", "qwen3.5:4b")), get(env, "LLM_REASONING_EFFORT", "none"),
                    get(env, "MAX_DURATION", ""), get(env, "LLM_TIMEOUT", "15m"), get(env, "LOCAL_LLM_URL", "http://localhost:11434/v1"),
                    Prices.FREE);
        }
        Provider provider = !name.isEmpty() ? Provider.named(name) : !url.isEmpty() ? Provider.CUSTOM : Provider.ofKey(key);
        if (provider == Provider.CUSTOM && url.isEmpty()) {
            throw new IllegalArgumentException("LLM_PROVIDER custom needs LLM_BASE_URL");
        }
        String model = get(env, "LLM_MODEL", provider.defaultModel);
        if (model.isEmpty()) {
            throw new IllegalArgumentException("Set LLM_MODEL to a model of "
                    + (provider == Provider.CUSTOM ? url : provider.name().toLowerCase(Locale.ROOT)) + " that can call tools");
        }
        String destination = switch (provider.format) {
            case OPENAI -> url.isEmpty() ? provider.baseUrl : url;
            case ANTHROPIC -> url.isEmpty() ? "https://api.anthropic.com" : url;
            // The Gemini client ignores LLM_BASE_URL.
            case GEMINI -> get(env, "GOOGLE_GEMINI_BASE_URL", "https://generativelanguage.googleapis.com");
        };
        // These models accept tools on the Chat Completions API only with reasoning off.
        String effort = provider == Provider.OPENAI && model.startsWith("gpt-6") ? "none" : "";
        return new ModelChoice(false, provider, url.isEmpty() ? provider.baseUrl : url, key.isEmpty() ? "not-needed" : key,
                model, get(env, "LLM_REASONING_EFFORT", effort), get(env, "MAX_DURATION", ""), get(env, "LLM_TIMEOUT", "60s"), destination,
                get(env, "LLM_PRICES", !Destination.isOutside(destination) ? Prices.FREE
                        : url.isEmpty() ? Prices.LISTED : ""));
    }

    /**
     * The variant that infra/ollama.py makes. Ollama's default context is often too short for an investigation, it then
     * drops the beginning without an error, and a request in OpenAI's format can't ask for more.
     */
    static String withLongContext(String model) {
        if (model.endsWith("-32k")) return model;
        return (model.contains(":") ? model : model + ":latest") + "-32k";
    }

    public Map<String, Object> properties() {
        var properties = new HashMap<String, Object>(Map.of(
                "spring.ai.model.chat", provider.format.springName,
                "agent.model.name", model,
                "agent.model.local", local,
                "agent.model.reasoning-effort", reasoningEffort,
                "agent.model.prices", prices,
                "agent.model.host", Destination.host(destination),
                "agent.model.outside", Destination.isOutside(destination)));
        // Otherwise agent-service/config/agent.yml decides.
        if (!maxDuration.isEmpty()) properties.put("agent.limits." + (local ? "local-" : "") + "max-duration", maxDuration);
        String prefix = switch (provider.format) {
            case OPENAI -> "spring.ai.openai";
            case ANTHROPIC -> "spring.ai.anthropic";
            case GEMINI -> "spring.ai.google.genai";
        };
        properties.put(prefix + ".api-key", apiKey);
        properties.put(prefix + ".chat.model", model);
        // Per request. The Gemini client has no such property.
        if (provider.format != ApiFormat.GEMINI) properties.put(prefix + ".timeout", timeout);
        // The Gemini client has no such property. It reads GOOGLE_GEMINI_BASE_URL itself.
        if (!baseUrl.isEmpty() && provider.format != ApiFormat.GEMINI) properties.put(prefix + ".base-url", baseUrl);
        return properties;
    }

    public String describe() {
        if (local) return "the free local model " + model + " (set LLM_API_KEY to use a hosted one)";
        return model + " from " + (provider == Provider.CUSTOM ? baseUrl : provider.name().toLowerCase(Locale.ROOT));
    }

    /** Docker Compose passes unset variables as empty strings. */
    private static String get(Map<String, String> env, String name, String fallback) {
        String value = env.get(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }
}
