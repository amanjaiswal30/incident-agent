package dev.incidentagent.team;

import jakarta.validation.constraints.NotBlank;
import java.util.List;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** @param approval false if this team may be paged without asking a person */
public record Team(@NotBlank String name, @DefaultValue List<String> owns, @NotBlank String channel,
        @DefaultValue("true") boolean approval) {
}
