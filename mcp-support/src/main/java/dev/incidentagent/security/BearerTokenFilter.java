package dev.incidentagent.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Predicate;

/** Lets a request through only with the right "Authorization: Bearer" token. An empty token turns the check off. */
public class BearerTokenFilter extends HttpFilter {

    private static final String PREFIX = "Bearer ";

    private final String token;
    private final Predicate<String> open;

    /** @param open the paths that need no token; everything else does, including paths added later */
    public BearerTokenFilter(String token, Predicate<String> open) {
        this.token = token == null ? "" : token.trim();
        this.open = open;
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        // The servlet path is already decoded and normalized, so "/x/../mcp" can't slip through.
        if (token.isEmpty() || open.test(request.getServletPath()) || accepts(request.getHeader("Authorization"))) {
            chain.doFilter(request, response);
        } else {
            response.setHeader("WWW-Authenticate", "Bearer");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        }
    }

    boolean accepts(String header) {
        return header != null && header.startsWith(PREFIX) && same(header.substring(PREFIX.length()).trim(), token);
    }

    /** Takes equally long wherever the difference is, so the time doesn't reveal the token. */
    public static boolean same(String given, String expected) {
        return given != null && expected != null && MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
