package dev.incidentagent.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.agent.Lessons.Feedback;
import dev.incidentagent.agent.Lessons.Lesson;
import java.util.List;
import org.junit.jupiter.api.Test;

class LessonsTest {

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
        assertThatCode(() -> Lessons.check(new Feedback("NO_FAULT", null, null, "Asha"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> Lessons.check(new Feedback("GREMLINS", "redis", "", "Asha"))).hasMessageContaining("faultType");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "fridge", "", "Asha"))).hasMessageContaining("component");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "redis", "", " "))).hasMessageContaining("person");
        assertThatThrownBy(() -> Lessons.check(new Feedback("CACHE_DOWN", "redis", "x".repeat(401), "Asha")))
                .hasMessageContaining("400");
    }
}
