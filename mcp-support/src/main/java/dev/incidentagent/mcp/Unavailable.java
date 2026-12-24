package dev.incidentagent.mcp;

/**
 * The answer of a read tool whose source didn't respond. It is ordinary text, so it passes every layer unchanged, and
 * the agent can tell "nothing was found" from "nobody could look".
 */
public final class Unavailable {

    private static final String PREFIX = "UNAVAILABLE: ";
    /** Used when no tool can work at all. */
    public static final String TOOLS_SERVER = "The tools server";

    private Unavailable() {
    }

    public static String answer(String source, String reason) {
        return PREFIX + source + " did not answer. " + (reason == null ? "" : reason);
    }

    public static boolean is(String text) {
        return text.startsWith(PREFIX);
    }

    public static boolean isEverything(String text) {
        return text.startsWith(PREFIX + TOOLS_SERVER);
    }
}
