package dev.incidentagent.agent;

import dev.incidentagent.agent.Briefing.Known;
import dev.incidentagent.agent.Diagnosis.Action;
import dev.incidentagent.agent.InvestigationStore.Investigation;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Remembers what people said the real cause was. Later investigations of the same alert are told about earlier wrong
 * answers, and begin with the runbook step for the most frequent confirmed cause. The model itself never changes; it only gets better advice.
 *
 * <p>The model can't write here. If it could store its own conclusions, one wrong guess would teach the next.
 */
@Component
class Lessons {

    static final String NO_FAULT = "NO_FAULT";
    static final int MAX_NOTE_LENGTH = 400;

    /**
     * @param faultType the real cause, or NO_FAULT
     * @param component where it was; not needed for NO_FAULT
     * @param note      how to recognise it next time
     */
    record Feedback(String faultType, String component, String note, String person) {
    }

    record Lesson(String concluded, String actual, String note, int times) {
    }

    record Saved(boolean correct, String concluded, String actual) {
    }

    private final JdbcClient jdbc;
    private final AgentProperties properties;
    private final JsonMapper json;

    Lessons(JdbcClient jdbc, AgentProperties properties, JsonMapper json) {
        this.json = json;
        this.jdbc = jdbc;
        this.properties = properties;
    }

    /** Correcting the same investigation again replaces the earlier answer. */
    Saved save(Investigation run, Feedback feedback) {
        check(feedback, properties.system());
        String actual = answer(feedback.faultType(), feedback.component());
        String concluded = concluded(run);
        boolean correct = concluded.equals(actual);
        jdbc.sql("""
                INSERT INTO lesson (investigation_id, alert_name, concluded, actual, correct, note, person)
                VALUES (:id, :alert, :concluded, :actual, :correct, :note, :person)
                ON CONFLICT (investigation_id) DO UPDATE SET actual = excluded.actual, correct = excluded.correct,
                    note = excluded.note, person = excluded.person, created_at = now()
                """)
                .param("id", run.id()).param("alert", run.alert().name()).param("concluded", concluded)
                .param("actual", actual).param("correct", correct)
                .param("note", feedback.note() == null ? "" : feedback.note().trim())
                .param("person", feedback.person().trim()).update();
        return new Saved(correct, concluded, actual);
    }

    /** The most frequent mistakes for this alert, as text for the model. Empty if there are none. */
    String recall(Alert alert) {
        return describe(jdbc.sql("""
                SELECT concluded, actual, count(*) AS times,
                       coalesce((array_agg(note ORDER BY created_at DESC) FILTER (WHERE note <> ''))[1], '') AS note
                FROM lesson WHERE alert_name = :alert AND NOT correct
                GROUP BY concluded, actual ORDER BY times DESC, max(created_at) DESC LIMIT :limit
                """).param("alert", alert.name()).param("limit", properties.maxLessons()).query(Lesson.class).list());
    }

    /** Causes that people confirmed or named for this alert, and the action after which it cleared. */
    List<Known> known(Alert alert) {
        return jdbc.sql("""
                SELECT l.actual, count(*) AS times,
                       coalesce((array_agg(l.note ORDER BY l.created_at DESC) FILTER (WHERE l.note <> ''))[1], '') AS note,
                       (array_agg(i.diagnosis -> 'proposedAction' ORDER BY l.created_at DESC)
                           FILTER (WHERE l.correct AND i.follow_up = 'RESOLVED'))[1] AS action
                FROM lesson l JOIN investigation i ON i.id = l.investigation_id
                WHERE l.alert_name = :alert AND l.actual <> :none
                GROUP BY l.actual ORDER BY times DESC, max(l.created_at) DESC LIMIT :limit
                """).param("alert", alert.name()).param("none", NO_FAULT).param("limit", properties.maxLessons())
                .query((row, n) -> new Known(row.getString("actual"), row.getString("note"), row.getInt("times"),
                        row.getString("action") == null ? null : json.readValue(row.getString("action"), Action.class))).list();
    }

    static String describe(List<Lesson> lessons) {
        return lessons.stream().map(lesson -> "- Concluded %s, but it was %s%s.%s".formatted(lesson.concluded(),
                        lesson.actual(), lesson.times() > 1 ? " (" + lesson.times() + " times)" : "",
                        lesson.note().isEmpty() ? "" : " How to tell: " + lesson.note()))
                .collect(Collectors.joining("\n"));
    }

    static void check(Feedback feedback, SystemProfile system) {
        boolean known = NO_FAULT.equals(feedback.faultType())
                || system.faultNames().contains(String.valueOf(feedback.faultType()));
        if (!known) throw new IllegalArgumentException("faultType must be one of the listed values");
        if (!NO_FAULT.equals(feedback.faultType()) && !system.components().contains(String.valueOf(feedback.component()))) {
            throw new IllegalArgumentException("component must be one of " + system.components());
        }
        if (feedback.person() == null || feedback.person().isBlank()) {
            throw new IllegalArgumentException("person is required");
        }
        if (feedback.note() != null && feedback.note().length() > MAX_NOTE_LENGTH) {
            throw new IllegalArgumentException("note can have at most " + MAX_NOTE_LENGTH + " characters");
        }
    }

    static String concluded(Investigation run) {
        return "DIAGNOSED".equals(run.status())
                ? answer(run.diagnosis().faultType(), run.diagnosis().component()) : run.status();
    }

    private static String answer(String faultType, String component) {
        return NO_FAULT.equals(faultType) ? NO_FAULT : faultType + " in " + component;
    }
}
