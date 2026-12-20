package be.pasto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class VoiceController {
    private static final int MAX_OFFER = 65536;
    private final VoiceSessions sessions;
    private final VoiceSettings settings;
    private final VoiceProvider provider;

    VoiceController(VoiceSessions sessions, VoiceSettings settings, VoiceProvider provider) {
        this.sessions = sessions;
        this.settings = settings;
        this.provider = provider;
    }

    record Config(String csrf, boolean configured, int maxSeconds, int idleSeconds, String voice, String model) {}

    @GetMapping("/config")
    Config config(CsrfToken csrf) {
        return new Config(csrf.getToken(), provider.configured(), settings.maxSeconds(), settings.idleSeconds(),
                settings.voice(), settings.model());
    }

    @PostMapping(value = "/sessions/{id}", consumes = "application/sdp", produces = "application/sdp")
    String start(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        var bytes = request.getInputStream().readNBytes(MAX_OFFER + 1);
        if (bytes.length > MAX_OFFER) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        var offer = new String(bytes, StandardCharsets.UTF_8);
        if (!offer.startsWith("v=0\r\n") || !offer.contains("\r\nm=audio ") || !offer.contains("\r\nm=application ")
                || offer.contains("\r\nm=video ")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return sessions.start(id, offer, request.getSession());
    }

    @PostMapping("/sessions/{id}/activity")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void activity(@PathVariable UUID id, HttpServletRequest request) {
        sessions.activity(id, request.getSession().getId());
    }

    @PostMapping("/sessions/{id}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void end(@PathVariable UUID id, HttpServletRequest request) {
        sessions.end(id, request.getSession().getId());
    }
}
