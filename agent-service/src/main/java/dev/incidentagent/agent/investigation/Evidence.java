package dev.incidentagent.agent.investigation;

/**
 * A quote that supports the diagnosis.
 *
 * @param id the result it comes from, such as E3
 * @param quote copied exactly; {@link EvidenceCheck} compares it
 */
public record Evidence(String id, String quote) {
}
