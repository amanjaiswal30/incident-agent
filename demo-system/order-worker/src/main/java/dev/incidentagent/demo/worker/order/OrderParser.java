package dev.incidentagent.demo.worker.order;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Turns the JSON of a record into an order. */
@Component
public class OrderParser {

    private final JsonMapper json;

    public OrderParser(JsonMapper json) {
        this.json = json;
    }

    public Order parse(String payload) {
        try {
            return json.readValue(payload, Order.class);
        } catch (JacksonException e) {
            throw new InvalidOrderException("Cannot parse order payload: " + e.getOriginalMessage(), e);
        }
    }
}
