package be.pasto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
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
    private final PipelineSettings pipeline;
    private final String defaultProvider;

    VoiceController(VoiceSessions sessions, VoiceSettings settings, VoiceProvider provider, PipelineSettings pipeline,
                    @Value("${pasto.voice-provider}") String defaultProvider) {
        this.sessions = sessions;
        this.settings = settings;
        this.provider = provider;
        this.pipeline = pipeline;
        if (!Set.of("realtime", "pipeline").contains(defaultProvider)) {
            throw new IllegalArgumentException("PASTO_VOICE_PROVIDER must be realtime or pipeline");
        }
        this.defaultProvider = defaultProvider;
    }

    record Config(String csrf, boolean configured, int maxSeconds, int idleSeconds, String voice, String model,
                  String defaultProvider, PipelineConfig pipeline) {}

    record PipelineConfig(boolean configured, boolean sttConfigured, boolean llmConfigured, boolean ttsConfigured,
                          String sttModel, String sttLanguage, PipelineSettings.LlmProvider llmProvider,
                          String llmModel, String ttsVoice) {}

    record SessionError(String code) {}

    @GetMapping("/config")
    Config config(CsrfToken csrf) {
        return new Config(csrf.getToken(), provider.configured(), settings.maxSeconds(), settings.idleSeconds(),
                settings.voice(), settings.model(), defaultProvider, new PipelineConfig(
                pipeline.configured(), pipeline.stt().configured(), pipeline.llm().configured(), pipeline.tts().configured(),
                pipeline.stt().model(), pipeline.stt().language(), pipeline.llm().provider(),
                pipeline.llm().model(), pipeline.tts().voice()));
    }

    @PostMapping(value = "/sessions/{id}", consumes = "application/sdp", produces = "application/sdp")
    void start(@PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var bytes = request.getInputStream().readNBytes(MAX_OFFER + 1);
        if (bytes.length > MAX_OFFER) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        var offer = new String(bytes, StandardCharsets.UTF_8);
        if (!offer.startsWith("v=0\r\n") || !offer.contains("\r\nm=audio ") || !offer.contains("\r\nm=application ")
                || offer.contains("\r\nm=video ")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var answer = sessions.start(id, offer, request.getSession());
        // Writing SDP through an MVC message converter would expose the answer in DEBUG logs.
        response.setContentType("application/sdp");
        response.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
    }

    @ExceptionHandler(VoiceSessions.StartFailure.class)
    ResponseEntity<SessionError> startFailure(VoiceSessions.StartFailure failure) {
        return ResponseEntity.status(failure.getStatusCode()).contentType(MediaType.APPLICATION_JSON)
                .body(new SessionError("provider_" + failure.reason().name().toLowerCase(Locale.ROOT)));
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
