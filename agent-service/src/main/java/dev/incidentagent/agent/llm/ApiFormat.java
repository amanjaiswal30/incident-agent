package dev.incidentagent.agent.llm;

/** The API formats that Spring AI has a client for. */
enum ApiFormat {
    OPENAI("openai"), ANTHROPIC("anthropic"), GEMINI("google-genai");

    /** The value of spring.ai.model.chat. */
    final String springName;

    ApiFormat(String springName) {
        this.springName = springName;
    }
}
