package dev.incidentagent.mcp;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * config/teams.yml. The agent uses it to find the owner of a component, the gateway to know whether a page needs a
 * person, and the tools server to deliver it.
 *
 * @param onCall     the team that receives the alerts
 * @param confidence levels at which another team may be paged
 */
@Validated
@ConfigurationProperties(prefix = "paging", ignoreUnknownFields = false)
public record Teams(boolean enabled, @NotBlank String onCall, @NotEmpty List<String> confidence,
        @Valid @NotEmpty List<Team> teams, @Valid @NotEmpty List<Channel> channels) {

    /** The tool that sends a page. */
    public static final String TOOL = "page_team";

    public enum Type { INBOX, SLACK, WEBHOOK }

    /** @param approval false if this team may be paged without asking a person */
    public record Team(@NotBlank String name, @DefaultValue List<String> owns, @NotBlank String channel,
            @DefaultValue("true") boolean approval) {
    }

    /** @param url empty for the inbox, and in services that don't deliver pages */
    public record Channel(@NotBlank String name, @NotNull Type type, @DefaultValue("") String url) {
    }

    /** Mistakes in the file stop the service at start, and not at night when a page can't be sent. */
    public Teams {
        var names = new HashSet<String>();
        var owned = new HashSet<String>();
        for (Team team : teams) {
            if (!names.add(team.name())) throw new IllegalArgumentException("Two teams are named " + team.name());
            for (String component : team.owns()) {
                if (!owned.add(component)) throw new IllegalArgumentException("Two teams own " + component);
            }
            if (channels.stream().noneMatch(channel -> channel.name().equals(team.channel()))) {
                throw new IllegalArgumentException(team.name() + " uses the unknown channel " + team.channel());
            }
        }
        if (!names.contains(onCall)) throw new IllegalArgumentException("on-call is not one of the teams: " + onCall);
    }

    public Optional<Team> find(String name) {
        return teams.stream().filter(team -> team.name().equals(name)).findFirst();
    }

    public Optional<Team> ownerOf(String component) {
        return teams.stream().filter(team -> team.owns().contains(component)).findFirst();
    }

    public Channel channelOf(Team team) {
        return channels.stream().filter(channel -> channel.name().equals(team.channel())).findFirst().orElseThrow();
    }
}
