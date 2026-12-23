package dev.incidentagent.agent;

import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.stereotype.Component;

/** Asks the model for one reply. It never runs a tool; the investigation loop does that. */
@Component
class ModelClient {

    record ToolSpec(String name, String description, String inputSchema) {
    }

    record Reply(AssistantMessage message, int inputTokens, int outputTokens) {
    }

    private final ChatModel model;
    private final String reasoningEffort;

    ModelClient(ChatModel model, AgentProperties properties) {
        this.model = model;
        this.reasoningEffort = properties.reasoningEffort();
    }

    Reply ask(List<Message> messages, List<ToolSpec> tools) {
        ToolCallingChatOptions.Builder<?> options = ((ToolCallingChatOptions) model.getOptions()).mutate();
        options.toolCallbacks(tools.stream().<ToolCallback>map(DeclaredTool::new).toList());
        if (reasoningEffort != null && !reasoningEffort.isBlank()
                && options instanceof OpenAiChatOptions.Builder openAi) {
            openAi.reasoningEffort(reasoningEffort.trim());
        }
        var response = model.call(new Prompt(List.copyOf(messages), options.build()));
        var usage = response.getMetadata().getUsage();
        return new Reply(response.getResult().getOutput(), orZero(usage.getPromptTokens()),
                orZero(usage.getCompletionTokens()));
    }

    private static int orZero(Integer count) {
        return count == null ? 0 : count;
    }

    private record DeclaredTool(ToolSpec spec) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return ToolDefinition.builder().name(spec.name()).description(spec.description())
                    .inputSchema(spec.inputSchema()).build();
        }

        @Override
        public String call(String input) {
            throw new UnsupportedOperationException("Tools are run by the investigation loop");
        }
    }
}
