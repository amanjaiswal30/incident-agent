package dev.incidentagent.agent.llm;

enum ApiFormat {
    OPENAI("openai"), ANTHROPIC("anthropic"), GEMINI("google-genai");

    /** The value of spring.ai.model.chat. */
    final String springName;

    ApiFormat(String springName) {
        this.springName = springName;
    }
}
