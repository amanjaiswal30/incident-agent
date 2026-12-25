package dev.incidentagent.agent.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The system that is investigated, from agent-service/config/agent.yml. The components and fault types are closed lists, so a
 * diagnosis can be scored by comparing values instead of asking another model.
 *
 * @param restartable services that restart_service may be proposed for
 */
public record SystemProfile(@NotBlank String description, @NotEmpty List<String> components,
        @DefaultValue List<String> restartable, @Valid @NotEmpty List<FaultType> faultTypes) {

    public List<String> faultNames() {
        return faultTypes.stream().map(FaultType::name).toList();
    }

    SystemProfile withoutFaultType(String name) {
        return new SystemProfile(description, components, restartable,
                faultTypes.stream().filter(type -> !type.name().equals(name)).toList());
    }

    public String describeFaultTypes() {
        return faultTypes.stream().map(type -> type.name() + ": " + type.meaning()).collect(Collectors.joining("\n"));
    }
}
