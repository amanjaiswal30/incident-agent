package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;

import dev.incidentagent.agent.OutsidePermission.Answer;
import dev.incidentagent.agent.OutsidePermission.Decision;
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
        assertThat(ask("PENDING_APPROVAL").answer()).isEqualTo(Answer.NOT_YET);
        assertThat(ask("ALREADY_APPROVED").answer()).isEqualTo(Answer.NOT_YET);
        assertThat(ask("ALREADY_EXECUTED").answer()).isEqualTo(Answer.YES);
    }

    @Test
    void anythingButAYesIsANo() {
        assertThat(ask("ALREADY_REJECTED").reason()).contains("declined");
        assertThat(ask("ALREADY_EXPIRED").reason()).contains("in time");
        for (String state : List.of("ALREADY_REJECTED", "ALREADY_EXPIRED", "ALREADY_FAILED", "ALREADY_UNKNOWN", "REFUSED", "HELLO")) {
            assertThat(ask(state).answer()).as(state).isEqualTo(Answer.NO);
        }
    }

    @Test
    void anUnreachableGatewayIsNotAYes() {
        assertThat(ask("DOWN").answer()).isEqualTo(Answer.NOT_YET);
    }

    private static Decision ask(String state) {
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
