package dev.incidentagent.demo.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/** The part of the demo shop that works in the background. It reads orders from Kafka and saves them. */
@SpringBootApplication
@ConfigurationPropertiesScan
public class OrderWorkerApplication {

    public static final String DEAD_LETTER_TOPIC = "orders.dlq";

    public static void main(String[] args) {
        SpringApplication.run(OrderWorkerApplication.class, args);
    }

    /** Declared here too, so the worker can start before order-api. */
    @Bean
    KafkaAdmin.NewTopics topics() {
        return new KafkaAdmin.NewTopics(
                TopicBuilder.name("orders").partitions(3).replicas(1).build(),
                TopicBuilder.name(DEAD_LETTER_TOPIC).partitions(1).replicas(1).build());
    }

    /**
     * DELIBERATELY FRAGILE. Retries every failure forever and never uses the dead-letter topic by
     * itself. This keeps records in order, but one record that can never succeed blocks its partition.
     */
    @Bean
    DefaultErrorHandler retryForever() {
        return new DefaultErrorHandler(new FixedBackOff(1_000L, FixedBackOff.UNLIMITED_ATTEMPTS));
    }
}
