package dev.incidentagent.agent.learning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.agent.config.SystemProfile;
import dev.incidentagent.agent.config.TestConfig;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LessonsTest {

    private static final SystemProfile SYSTEM = TestConfig.with(Map.of()).system();

    @Test
    void describesAMistakeAndHowToAvoidIt() {
        assertThat(Lessons.describe(List.of(
                new Lesson("BAD_RELEASE in payments", "POISON_MESSAGE in order-worker", "one offset repeats", 3),
                new Lesson("INSUFFICIENT_EVIDENCE", "CONSUMER_DOWN in order-worker", "", 1)))).isEqualTo("""
                - Concluded BAD_RELEASE in payments, but it was POISON_MESSAGE in order-worker (3 times). How to tell: one offset repeats
                - Concluded INSUFFICIENT_EVIDENCE, but it was CONSUMER_DOWN in order-worker.""");
        assertThat(Lessons.describe(List.of())).isEmpty();
    }

    @Test
    void acceptsOnlyKnownAnswersFromANamedPerson() {
        assertThatCode(() -> Lessons.check(new Feedback("NO_FAULT", null, null, "Asha"), SYSTEM)).doesNotThrowAnyException();
        assertThatThrownBy(() -> Lessons.check(new Feedback("GREMLINS", "redis", "", "Asha"), SYSTEM)).hasMessageContaining("faultType");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "fridge", "", "Asha"), SYSTEM)).hasMessageContaining("component");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "redis", "", " "), SYSTEM)).hasMessageContaining("person");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "redis", "x".repeat(401), "Asha"), SYSTEM))
                .hasMessageContaining("400");
    }
}
