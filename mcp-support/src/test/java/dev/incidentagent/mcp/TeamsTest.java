package dev.incidentagent.mcp;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.mcp.Teams.Channel;
import dev.incidentagent.mcp.Teams.Team;
import dev.incidentagent.mcp.Teams.Type;
import java.util.List;
import org.junit.jupiter.api.Test;

class TeamsTest {

    @Test
    void mistakesInTheFileAreFoundAtStart() {
        var a = new Team("a", List.of("redis"), "inbox", true);
        assertThatThrownBy(() -> teams("a", a, new Team("b", List.of("redis"), "inbox", true))).hasMessageContaining("Two teams own redis");
        assertThatThrownBy(() -> teams("a", a, new Team("a", List.of(), "inbox", true))).hasMessageContaining("Two teams are named a");
        assertThatThrownBy(() -> teams("a", new Team("a", List.of(), "fax", true))).hasMessageContaining("unknown channel fax");
        assertThatThrownBy(() -> teams("nobody", a)).hasMessageContaining("on-call is not one of the teams");
    }

    private static Teams teams(String onCall, Team... teams) {
        return new Teams(true, onCall, List.of("HIGH"), List.of(teams), List.of(new Channel("inbox", Type.INBOX, "")));
    }
}
