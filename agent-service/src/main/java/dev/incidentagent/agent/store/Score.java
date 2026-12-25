package dev.incidentagent.agent.store;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * All but the first three are only known to evals/run.py.
 *
 * @param confidentlyWrong wrong, with high confidence
 * @param control          a case where naming a fault is wrong
 * @param expected         the known answer
 * @param why              what went wrong
 * @param report           the evaluation this run belongs to: its ID and settings
 */
public record Score(@JsonProperty("case") String name, boolean correct, boolean confidentlyWrong, Boolean evidenceComplete,
        Boolean control, Map<String, Object> expected, String why, Map<String, Object> report) {
}
