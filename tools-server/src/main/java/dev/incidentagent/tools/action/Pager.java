package dev.incidentagent.tools.action;

import dev.incidentagent.team.Teams;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Delivers a page to the channel of a team. Never tries twice, because the first one may have arrived. */
@Component
public class Pager {

    private final Teams teams;
    private final JsonMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public Pager(Teams teams, JsonMapper json) {
        this.teams = teams;
        this.json = json;
    }

    String send(String teamName, String title, String message) {
        var team = teams.find(teamName).orElseThrow(() -> new IllegalArgumentException("Unknown team " + teamName));
        var channel = teams.channelOf(team);
        Object body = switch (channel.type()) {
            case INBOX -> null;
            case SLACK -> Map.of("text", "*" + slackText(title) + "*\n" + slackText(message));
            case WEBHOOK -> Map.of("team", teamName, "title", title, "message", message);
        };
        if (body == null) return "Delivered to the inbox of " + teamName + " on the web page";
        if (channel.url().isBlank()) throw new IllegalStateException("The channel " + channel.name() + " has no address. Set it in .env");
        try {
            var request = HttpRequest.newBuilder(URI.create(channel.url())).timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            int status = http.send(request, BodyHandlers.discarding()).statusCode();
            // The address is a secret, so it never appears in a message.
            if (status >= 300) throw new IllegalStateException("The channel " + channel.name() + " answered HTTP " + status);
            return "Delivered to " + teamName + " through " + channel.name();
        } catch (IOException e) {
            throw new IllegalStateException("The channel " + channel.name() + " did not answer. The page may have arrived");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted");
        }
    }

    /** Log text could otherwise contain "<!channel>" and wake everyone. */
    public static String slackText(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
