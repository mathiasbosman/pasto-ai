package be.pasto;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class PipelineController {
    private static final int MAX_AUDIO_BYTES = WyomingSpeech.INPUT_RATE * 2 * 20;

    enum Component { REALTIME, STT, LLM, TTS }

    record ConnectionTest(boolean connected, long millis, String code) {}

    private final VoiceSessions sessions;
    private final VoicePipeline pipeline;
    private final PipelineSettings settings;
    private final WyomingSpeech speech;
    private final PipelineChat chat;
    private final VoiceProvider realtime;
    private final McpService integrations;
    private final ObjectMapper json;
    private final Clock clock;
    private final EnumMap<Component, Instant> lastTest = new EnumMap<>(Component.class);
    private final EnumSet<Component> testing = EnumSet.noneOf(Component.class);

    PipelineController(VoiceSessions sessions, VoicePipeline pipeline, PipelineSettings settings, WyomingSpeech speech,
                       PipelineChat chat, VoiceProvider realtime, McpService integrations, ObjectMapper json, Clock clock) {
        this.sessions = sessions;
        this.pipeline = pipeline;
        this.settings = settings;
        this.speech = speech;
        this.chat = chat;
        this.realtime = realtime;
        this.integrations = integrations;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping("/sessions/{id}/pipeline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void start(@PathVariable UUID id, HttpServletRequest request) {
        sessions.startPipeline(id, request.getSession(), settings.configured());
    }

    @PostMapping(value = "/sessions/{id}/turns", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    void turn(@PathVariable UUID id, HttpServletRequest request, HttpServletResponse response) throws IOException {
        var session = request.getSession(false);
        if (session == null) throw new ResponseStatusException(HttpStatus.GONE);
        String owner = session.getId();
        sessions.requireActive(id, owner);
        byte[] pcm = request.getInputStream().readNBytes(MAX_AUDIO_BYTES + 1);
        if (pcm.length > MAX_AUDIO_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        if (pcm.length == 0 || pcm.length % 2 != 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var conversation = sessions.beginPipelineTurn(id, owner);
        try {
            response.setContentType("application/x-ndjson");
            response.setHeader("X-Accel-Buffering", "no");
            var output = response.getOutputStream();
            pipeline.turn(conversation, pcm, alias -> sessions.runTool(id, owner, () -> integrations.call(alias)), event -> {
                sessions.requireActive(id, owner);
                output.write(json.writeValueAsBytes(event));
                output.write('\n');
                output.flush();
            });
        } catch (ResponseStatusException failure) {
            // Once streaming has begun the client handles a closed stream as an ended turn.
            if (!response.isCommitted()) throw failure;
        } finally {
            sessions.finishPipelineTurn(conversation);
        }
    }

    @PostMapping("/providers/{component}/test")
    ConnectionTest test(@PathVariable Component component) {
        var started = beginTest(component);
        try {
            var probe = new PipelineConversation();
            probe.run(timeout(component), () -> {
                switch (component) {
                    case REALTIME -> {
                        if (!realtime.configured()) throw new PipelineFailure(PipelineFailure.Reason.NOT_CONFIGURED);
                        try {
                            realtime.testConnection();
                        } catch (VoiceProvider.Failure failure) {
                            throw new PipelineFailure(switch (failure.reason()) {
                                case NETWORK -> PipelineFailure.Reason.UNREACHABLE;
                                case TIMEOUT -> PipelineFailure.Reason.TIMEOUT;
                                case UNAVAILABLE -> PipelineFailure.Reason.INVALID_RESPONSE;
                                default -> PipelineFailure.Reason.REJECTED;
                            });
                        }
                    }
                    case STT -> speech.testStt();
                    case LLM -> chat.testConnection();
                    case TTS -> speech.testTts();
                }
                return null;
            });
            return new ConnectionTest(true, elapsed(started), null);
        } catch (PipelineFailure failure) {
            return new ConnectionTest(false, elapsed(started), failure.reason().name());
        } finally {
            synchronized (this) {
                testing.remove(component);
            }
        }
    }

    private synchronized long beginTest(Component component) {
        var now = clock.instant();
        var previous = lastTest.get(component);
        if (testing.contains(component) || previous != null && now.isBefore(previous.plusSeconds(5))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        lastTest.put(component, now);
        testing.add(component);
        return System.nanoTime();
    }

    private Duration timeout(Component component) {
        return switch (component) {
            case REALTIME -> Duration.ofSeconds(15);
            case STT -> settings.stt().timeout();
            case LLM -> settings.llm().timeout();
            case TTS -> settings.tts().timeout();
        };
    }

    private static long elapsed(long started) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }
}
