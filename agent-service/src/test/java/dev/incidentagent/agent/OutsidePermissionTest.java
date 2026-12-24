package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;

import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OutsidePermissionTest {

    private final Deque<String> answers = new ArrayDeque<>();

    @Test
    void waitsUntilAPersonAgrees() {
        assertThat(ask("PENDING_APPROVAL", "PENDING_APPROVAL", "ALREADY_EXECUTED")).isNull();
        assertThat(answers).isEmpty();
    }

    @Test
    void anythingButAYesIsANo() {
        assertThat(ask("ALREADY_REJECTED")).contains("declined");
        assertThat(ask("PENDING_APPROVAL", "ALREADY_EXPIRED")).contains("in time");
        assertThat(ask("REFUSED")).contains("REFUSED");
    }

    @Test
    void anUnreachableGatewayIsNotAYes() {
        assertThat(ask("DOWN", "DOWN", "ALREADY_REJECTED")).contains("declined");
    }

    private String ask(String... script) {
        answers.clear();
        answers.addAll(List.of(script));
        var properties = new AgentProperties("", "m", "", "", "api.example.com", true, 1, 1, Duration.ofMinutes(1), 1);
        return new OutsidePermission(new ToolBox() {
            @Override
            public List<Tool> list() {
                return List.of();
            }

            @Override
            public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
                assertThat(args).containsEntry("destination", "api.example.com");
                String answer = answers.remove();
                if (answer.equals("DOWN")) throw new ToolCallException("down", null);
                return new ToolResult(answer + " approvalId=x", answer.equals("REFUSED"));
            }
        }, properties, Duration.ofMillis(1)).await(UUID.randomUUID());
    }
}
