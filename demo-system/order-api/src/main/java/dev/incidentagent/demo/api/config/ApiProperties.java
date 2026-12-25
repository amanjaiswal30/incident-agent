package dev.incidentagent.demo.api.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param eventVersion    1 publishes the amount as a number, 2 as an object with a currency
 * @param paymentAttempts how many times to call payments before giving up, with no pause between tries
 */
@ConfigurationProperties("app")
public record ApiProperties(int eventVersion, URI paymentsUrl, Duration paymentTimeout, int paymentAttempts) {
}
