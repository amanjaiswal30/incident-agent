package dev.incidentagent.team;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** @param url empty for the inbox, and in services that don't deliver pages */
public record Channel(@NotBlank String name, @NotNull ChannelType type, @DefaultValue("") String url) {
}
