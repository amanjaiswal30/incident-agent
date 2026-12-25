package dev.incidentagent.tools.change;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.incidentagent.tools.config.TestConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class ChangeLogTest {

    @TempDir
    Path dir;
    private ChangeLog log;

    @BeforeEach
    void create() {
        log = new ChangeLog(TestConfig.properties(dir), JsonMapper.builder().build());
    }

    @Test
    void undoesAChange() throws Exception {
        var change = log.set("order-worker", "app.release", "1.5.0", "Deploy 1.5.0");
        log.rollBack(change.id());

        assertThat(Files.readString(dir.resolve("config/order-worker.properties"))).doesNotContain("app.release");
    }

    @Test
    void neverUndoesANewerChangeByAccident() {
        var first = log.set("order-worker", "app.release", "1.5.0", "Deploy 1.5.0");
        log.set("order-worker", "app.release", "1.6.0", "Deploy 1.6.0");

        assertThatThrownBy(() -> log.rollBack(first.id())).hasMessageContaining("changed again");
    }

    @Test
    void aServiceNameCannotPointOutsideTheFolder() {
        assertThatThrownBy(() -> log.set("../../evil", "a", "b", "c")).hasMessageContaining("Unknown service");
        assertThat(dir.resolve("../evil.properties")).doesNotExist();
    }
}
