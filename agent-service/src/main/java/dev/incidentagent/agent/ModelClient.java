package dev.incidentagent.agent;

import com.openai.models.completions.CompletionUsage;
import java.util.List;
import org.springframework.ai.anthropic.AnthropicCacheOptions;
import org.springframework.ai.anthropic.AnthropicCacheStrategy;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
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

    record Reply(AssistantMessage message, Tokens tokens) {
    }

    private final ChatModel model;
    private final String reasoningEffort;

    ModelClient(ChatModel model, AgentProperties properties) {
        this.model = model;
        this.reasoningEffort = properties.model().reasoningEffort();
    }

    Reply ask(List<Message> messages, List<ToolSpec> tools) {
        ToolCallingChatOptions.Builder<?> options = ((ToolCallingChatOptions) model.getOptions()).mutate();
        options.toolCallbacks(tools.stream().<ToolCallback>map(DeclaredTool::new).toList());
        if (reasoningEffort != null && !reasoningEffort.isBlank()
                && options instanceof OpenAiChatOptions.Builder openAi) {
            openAi.reasoningEffort(reasoningEffort.trim());
        }
        // OpenAI and Gemini cache by themselves. Claude does it only when asked, and only up to the marked places:
        // the tools, the system prompt, the opening message and the latest tool result.
        if (options instanceof AnthropicChatOptions.Builder claude) {
            claude.cacheOptions(AnthropicCacheOptions.builder().strategy(AnthropicCacheStrategy.CONVERSATION_HISTORY)
                    .cacheToolResults(true).build());
        }
        var response = model.call(new Prompt(List.copyOf(messages), options.build()));
        return new Reply(response.getResult().getOutput(), tokens(response.getMetadata().getUsage()));
    }

    static Tokens tokens(Usage usage) {
        int input = orZero(usage.getPromptTokens());
        // Gemini leaves hidden reasoning out of the completion tokens but bills it as output. The total has it.
        int output = Math.max(orZero(usage.getCompletionTokens()), orZero(usage.getTotalTokens()) - input);
        return new Tokens(input, orZero(usage.getCacheReadInputTokens()), cacheWrite(usage), output);
    }

    /** Spring AI doesn't pass on what OpenAI reports here. */
    private static int cacheWrite(Usage usage) {
        if (usage.getNativeUsage() instanceof CompletionUsage openAi) {
            return openAi.promptTokensDetails().flatMap(CompletionUsage.PromptTokensDetails::cacheWriteTokens)
                    .map(Long::intValue).orElse(0);
        }
        return orZero(usage.getCacheWriteInputTokens());
    }

    private static int orZero(Number count) {
        return count == null ? 0 : count.intValue();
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
