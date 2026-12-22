package dev.incidentagent.demo.worker;

import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class OrderParser {

    private final JsonMapper json;

    OrderParser(JsonMapper json) {
        this.json = json;
    }

    Order parse(String payload) {
        try {
            return json.readValue(payload, Order.class);
        } catch (JacksonException e) {
            throw new InvalidOrderException("Cannot parse order payload: " + e.getOriginalMessage(), e);
        }
    }
}
