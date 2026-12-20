package be.pasto;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class OpenAiRealtime implements VoiceProvider {
    private static final MediaType SDP = MediaType.parseMediaType("application/sdp");
    private static final Pattern CALL_PATH = Pattern.compile("/v1/realtime/calls/([a-zA-Z0-9_-]+)");
    private final RestClient client;
    private final VoiceSettings settings;
    private final String key;

    OpenAiRealtime(RestClient client, VoiceSettings settings, @Value("${OPENAI_API_KEY:}") String key) {
        this.client = client;
        this.settings = settings;
        this.key = key;
    }

    @Override
    public boolean configured() {
        return !key.isBlank();
    }

    private Map<String, Object> session() {
        var input = new HashMap<String, Object>();
        input.put("turn_detection", Map.of("type", "server_vad", "create_response", true,
                "interrupt_response", true, "silence_duration_ms", 550));
        if (!settings.transcription().isBlank()) {
            input.put("transcription", Map.of("model", settings.transcription(), "languages", List.of("nl")));
        }
        return Map.of("type", "realtime", "model", settings.model(), "instructions", settings.instructions(),
                "output_modalities", List.of("audio"), "max_output_tokens", 1024,
                "audio", Map.of("input", input, "output", Map.of("voice", settings.voice())));
    }

    @Override
    public Call connect(String offer) {
        var secret = client.post().uri("/client_secrets").headers(h -> h.setBearerAuth(key))
                .header("OpenAI-Safety-Identifier", "pasto-owner")
                .body(Map.of("expires_after", Map.of("anchor", "created_at", "seconds", 30), "session", session()))
                .retrieve().body(JsonNode.class);
        if (secret == null || secret.path("value").asText("").isBlank()) {
            throw new IllegalStateException("Missing session credential");
        }
        // Redeem once here. A reusable browser token could bypass the single-call limit.
        var response = client.post().uri("/calls")
                .headers(h -> h.setBearerAuth(secret.get("value").asText()))
                .contentType(SDP).accept(SDP).body(offer).retrieve().toEntity(String.class);
        var location = response.getHeaders().getLocation();
        var path = CALL_PATH.matcher(location == null ? "" : location.getPath());
        if (!path.matches() || response.getBody() == null || !response.getBody().startsWith("v=0")) {
            throw new IllegalStateException("Invalid call response");
        }
        return new Call(path.group(1), response.getBody());
    }

    @Override
    public void hangUp(String callId) {
        client.post().uri("/calls/{id}/hangup", callId).headers(h -> h.setBearerAuth(key))
                .retrieve().toBodilessEntity();
    }
}
