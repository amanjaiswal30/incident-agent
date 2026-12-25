package dev.incidentagent.security;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Tells whether an address leaves this machine. Anything unclear counts as outside. */
public final class Destination {

    private static final Set<String> INSIDE = Set.of("localhost", "127.0.0.1", "[::1]", "host.docker.internal");

    private Destination() {
    }

    public static String host(String url) {
        try {
            String host = URI.create(url.trim()).getHost();
            return host == null ? "unknown" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "unknown";
        }
    }

    /** A name without a dot is a service on the project's own Docker network. */
    public static boolean isOutside(String url) {
        String host = host(url);
        return host.equals("unknown") || !INSIDE.contains(host) && (host.contains(".") || host.contains(":"));
    }
}
