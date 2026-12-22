package dev.incidentagent.agent;

import java.util.Arrays;
import java.util.stream.Collectors;

/** A closed list, so a diagnosis can be scored by comparing values instead of asking another model. */
enum FaultType {
    POISON_MESSAGE("one record cannot be parsed and blocks its partition"),
    CONSTRAINT_VIOLATION("one record parses but breaks a database rule and blocks its partition"),
    SLOW_CONSUMER("processing each record takes too long, without rebalances"),
    REBALANCE_LOOP("the consumer keeps being removed from its group for polling too rarely"),
    HOT_PARTITION("one key sends more traffic to a partition than its consumer can handle"),
    CONSUMER_DOWN("the consumer process is not running"),
    INCOMPATIBLE_SCHEMA("a producer changed the format of all new records"),
    CACHE_DOWN("Redis is unavailable"),
    CACHE_TTL_TOO_SHORT("cached entries expire almost at once"),
    CACHE_EVICTION("Redis removes entries because it is at its memory limit"),
    CONNECTION_LEAK("database connections are taken and never returned"),
    MISSING_INDEX("a query reads a whole table because an index is gone"),
    LOCK_CONTENTION("a transaction holds a lock that others wait for"),
    BAD_CREDENTIALS("a service can no longer log in to a dependency"),
    BAD_RELEASE("a new release contains a bug"),
    WRONG_TOPIC("a consumer reads from the wrong topic"),
    MEMORY_LEAK("a service keeps objects until it runs out of heap"),
    THREAD_POOL_EXHAUSTED("a service has too few request threads for its traffic"),
    DEPENDENCY_TIMEOUT("a dependency answers too slowly"),
    RETRY_STORM("retries keep a dependency over its limit after the first problem has passed"),
    OTHER("none of these");

    private final String meaning;

    FaultType(String meaning) {
        this.meaning = meaning;
    }

    static String describeAll() {
        return Arrays.stream(values()).map(type -> type + ": " + type.meaning).collect(Collectors.joining("\n"));
    }
}
