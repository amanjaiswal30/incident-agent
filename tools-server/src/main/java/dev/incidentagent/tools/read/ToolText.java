package dev.incidentagent.tools.read;

import dev.incidentagent.mcp.Unavailable;
import dev.incidentagent.tools.config.ToolsProperties;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * What all read tools have in common: how they write times, numbers and long texts, and how they say that a source
 * didn't answer. Every tool returns short plain text, because that is what a model reads best and cheapest.
 */
final class ToolText {

    private static final Logger log = LoggerFactory.getLogger(ToolText.class);

    private ToolText() {
    }

    /** Not the same as "nothing found". The agent recognises this text and marks the investigation as degraded. */
    static String unavailable(String source, RuntimeException e) {
        log.warn("{} did not answer", source, e);
        String reason = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage().lines().findFirst().orElse("");
        return Unavailable.answer(source, shorten(reason, 200));
    }

    static String clock(Instant time) {
        return time.truncatedTo(ChronoUnit.SECONDS).toString().substring(11, 19);
    }

    static String number(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.format(Locale.ROOT, "%.2f", value);
    }

    static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max) + "... [" + (text.length() - max) + " more characters]";
    }

    /** Models sometimes write "null" or an empty text instead of leaving a filter out. */
    static boolean isSet(String text) {
        return text != null && !text.isBlank() && !"null".equalsIgnoreCase(text.trim());
    }

    /** How far to look back. The model may leave it out, or ask for more than is allowed. */
    static int clampMinutes(Integer minutes, ToolsProperties limits) {
        return Math.max(1, Math.min(limits.maxMinutes(), minutes == null ? limits.defaultMinutes() : minutes));
    }
}
