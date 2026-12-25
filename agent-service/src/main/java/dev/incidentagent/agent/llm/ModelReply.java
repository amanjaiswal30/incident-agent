package dev.incidentagent.agent.llm;

import org.springframework.ai.chat.messages.AssistantMessage;

public record ModelReply(AssistantMessage message, Tokens tokens) {
}
