package dev.incidentagent.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class SecurityTest {

    private static final String TOKEN = "0123456789abcdef";

    @Test
    void onlyTheRightTokenOpensAClosedPath() throws Exception {
        assertThat(status(TOKEN, "/mcp", null)).isEqualTo(401);
        assertThat(status(TOKEN, "/mcp", "Bearer wrong")).isEqualTo(401);
        assertThat(status(TOKEN, "/mcp", TOKEN)).isEqualTo(401);
        assertThat(status(TOKEN, "/anything-added-later", null)).isEqualTo(401);
        assertThat(status(TOKEN, "/mcp", "Bearer " + TOKEN)).isEqualTo(200);
        assertThat(status(TOKEN, "/open", null)).isEqualTo(200);
    }

    @Test
    void withoutAConfiguredTokenNothingIsChecked() throws Exception {
        assertThat(status("", "/mcp", null)).isEqualTo(200);
    }

    @Test
    void weakSecretsAreNamedButNeverShown() {
        var secrets = new HashMap<String, String>(Map.of("GOOD", TOKEN, "SHORT", "hunter2", "KNOWN", "local-demo"));
        secrets.put("MISSING", null);

        assertThatThrownBy(() -> Secrets.requireStrong(secrets)).hasMessageContaining("KNOWN, MISSING, SHORT")
                .hasMessageNotContaining("hunter2").hasMessageNotContaining("GOOD");
        assertThatCode(() -> Secrets.requireStrong(Map.of("GOOD", TOKEN))).doesNotThrowAnyException();
    }

    private static int status(String token, String path, String header) throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        if (header != null) request.addHeader("Authorization", header);
        var response = new MockHttpServletResponse();
        new BearerTokenFilter(token, "/open"::equals).doFilter(request, response, new MockFilterChain());
        return response.getStatus();
    }
}
