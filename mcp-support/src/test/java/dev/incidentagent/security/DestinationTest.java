package dev.incidentagent.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DestinationTest {

    @Test
    void thisMachineAndTheDockerNetworkAreInside() {
        for (String url : new String[] {"http://ollama:11434/v1", "http://localhost:1", "http://127.0.0.1:1",
                "http://host.docker.internal:11434/v1"}) {
            assertThat(Destination.isOutside(url)).as(url).isFalse();
        }
    }

    @Test
    void everythingElseIsOutside() {
        for (String url : new String[] {"https://api.openai.com/v1", "http://10.0.0.5/v1", "http://[2001:db8::1]/",
                "https://localhost.example.com", "http://ollama@evil.example", "not a url", ""}) {
            assertThat(Destination.isOutside(url)).as(url).isTrue();
        }
    }
}
