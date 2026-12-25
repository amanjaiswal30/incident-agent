package dev.incidentagent.agent.llm;

import org.springframework.ai.chat.messages.AssistantMessage;

/** One reply of the model, and what it cost in tokens. */
public record ModelReply(AssistantMessage message, Tokens tokens) {
}
