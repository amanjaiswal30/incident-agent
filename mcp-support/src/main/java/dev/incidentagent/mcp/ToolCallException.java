package dev.incidentagent.mcp;

/** The call could not be completed, so whether the tool ran is unknown. */
public class ToolCallException extends RuntimeException {

    public ToolCallException(String message, Throwable cause) {
        super(message, cause);
    }
}
