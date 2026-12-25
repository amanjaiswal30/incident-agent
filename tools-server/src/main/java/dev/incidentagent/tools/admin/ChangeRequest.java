package dev.incidentagent.tools.admin;

/**
 * A change to record.
 *
 * @param setting null to record only a note, without changing anything
 */
record ChangeRequest(String service, String setting, String value, String summary) {
}
