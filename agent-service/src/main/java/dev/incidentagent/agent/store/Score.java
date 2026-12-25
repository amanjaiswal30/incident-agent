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
 * @param level            how much the agent was prepared for this problem: known, gap, unlisted or new
 * @param rightPlace       the component is right, whatever the fault type
 * @param fix              the proposed action: right, missed, useless or harmful; null if it can't be judged
 * @param report           the evaluation this run belongs to: its ID and settings
 */
public record Score(@JsonProperty("case") String name, boolean correct, boolean confidentlyWrong, Boolean evidenceComplete,
        Boolean control, Map<String, Object> expected, String why, String level, Boolean rightPlace, String fix, Map<String, Object> report) {
}
