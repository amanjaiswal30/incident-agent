package dev.incidentagent.agent.queue;

import static org.assertj.core.api.Assertions.assertThat;

import dev.incidentagent.agent.config.TestConfig;
import dev.incidentagent.mcp.ToolBox;
import dev.incidentagent.mcp.ToolCallException;
import dev.incidentagent.mcp.ToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OutsidePermissionTest {

    @Test
    void waitsForAnAnswer() {
        assertThat(ask("PENDING_APPROVAL").answer()).isEqualTo(PermissionAnswer.NOT_YET);
        assertThat(ask("ALREADY_APPROVED").answer()).isEqualTo(PermissionAnswer.NOT_YET);
        assertThat(ask("ALREADY_EXECUTED").answer()).isEqualTo(PermissionAnswer.YES);
    }

    @Test
    void anythingButAYesIsANo() {
        assertThat(ask("ALREADY_REJECTED").reason()).contains("declined");
        assertThat(ask("ALREADY_EXPIRED").reason()).contains("in time");
        for (String state : List.of("ALREADY_REJECTED", "ALREADY_EXPIRED", "ALREADY_FAILED", "ALREADY_UNKNOWN", "REFUSED", "HELLO")) {
            assertThat(ask(state).answer()).as(state).isEqualTo(PermissionAnswer.NO);
        }
    }

    @Test
    void anUnreachableGatewayIsNotAYes() {
        assertThat(ask("DOWN").answer()).isEqualTo(PermissionAnswer.NOT_YET);
    }

    private static PermissionDecision ask(String state) {
        return new OutsidePermission(new ToolBox() {
            @Override
            public List<Tool> list() {
                return List.of();
            }

            @Override
            public ToolResult call(String tool, Map<String, Object> args, Map<String, Object> meta) {
                assertThat(args).containsEntry("destination", "api.example.com");
                if (state.equals("DOWN")) throw new ToolCallException("down", null);
                return new ToolResult(state + " approvalId=x", state.equals("REFUSED"));
            }
        }, TestConfig.with(Map.of())).check(UUID.randomUUID());
    }
}
