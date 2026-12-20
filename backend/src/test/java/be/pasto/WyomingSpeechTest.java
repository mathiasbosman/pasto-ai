package be.pasto;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WyomingSpeechTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private final ObjectMapper json = new ObjectMapper();

    private WyomingSpeech client(int port) {
        String endpoint = "tcp://127.0.0.1:" + port;
        return new WyomingSpeech(json, new PipelineSettings(
                new PipelineSettings.Whisper(endpoint, "whisper-model", "nl", TIMEOUT),
                new PipelineSettings.Llm(PipelineSettings.LlmProvider.OLLAMA, "", "", "", TIMEOUT),
                new PipelineSettings.Piper(endpoint, "nl_BE-nathalie-medium", "", TIMEOUT)));
    }

    @Test
    void sendsDutchAndPcmToWhisperAndReadsExtendedEventData() throws Exception {
        byte[] pcm = {1, 0, 2, 0};
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var fixture = new FutureTask<List<JsonNode>>(() -> {
                try (var peer = listener.accept()) {
                    peer.setSoTimeout(2000);
                    var stream = new BufferedInputStream(peer.getInputStream());
                    var events = new ArrayList<JsonNode>();
                    events.add(header(stream));
                    events.add(header(stream));
                    var chunk = header(stream);
                    events.add(chunk);
                    assertThat(stream.readNBytes(chunk.path("payload_length").asInt())).containsExactly(pcm);
                    events.add(header(stream));
                    byte[] data = json.writeValueAsBytes(Map.of("text", "Goeiemorgen"));
                    peer.getOutputStream().write(json.writeValueAsBytes(Map.of("type", "transcript", "data_length", data.length)));
                    peer.getOutputStream().write('\n');
                    peer.getOutputStream().write(data);
                    return events;
                }
            });
            Thread.startVirtualThread(fixture);
            assertThat(client(listener.getLocalPort()).transcribe(pcm)).isEqualTo("Goeiemorgen");
            var events = fixture.get(2, TimeUnit.SECONDS);
            assertThat(events).extracting(event -> event.path("type").asText())
                    .containsExactly("transcribe", "audio-start", "audio-chunk", "audio-stop");
            assertThat(events.getFirst().at("/data/language").asText()).isEqualTo("nl");
            assertThat(events.getFirst().at("/data/name").asText()).isEqualTo("whisper-model");
            assertThat(events.get(1).at("/data/rate").asInt()).isEqualTo(16000);
        }
    }

    @Test
    void sendsPiperVoiceAndWrapsItsPcmInAWaveHeader() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var fixture = new FutureTask<JsonNode>(() -> {
                try (var peer = listener.accept()) {
                    peer.setSoTimeout(2000);
                    var request = header(peer.getInputStream());
                    var frames = """
                            {"type":"audio-start","data":{"rate":22050,"width":2,"channels":1}}
                            {"type":"audio-chunk","data":{"rate":22050,"width":2,"channels":1},"payload_length":4}
                            """;
                    peer.getOutputStream().write(frames.getBytes(StandardCharsets.UTF_8));
                    peer.getOutputStream().write(new byte[]{1, 0, 2, 0});
                    peer.getOutputStream().write("{\"type\":\"audio-stop\"}\n".getBytes(StandardCharsets.UTF_8));
                    return request;
                }
            });
            Thread.startVirtualThread(fixture);
            var wav = client(listener.getLocalPort()).synthesize("Goeiemorgen");
            var request = fixture.get(2, TimeUnit.SECONDS);
            assertThat(request.path("type").asText()).isEqualTo("synthesize");
            assertThat(request.at("/data/voice/name").asText()).isEqualTo("nl_BE-nathalie-medium");
            assertThat(request.at("/data/text").asText()).isEqualTo("Goeiemorgen");
            assertThat(new String(wav, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("RIFF");
            assertThat(ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN).getInt(24)).isEqualTo(22050);
            assertThat(wav).endsWith((byte) 1, (byte) 0, (byte) 2, (byte) 0);
        }
    }

    @Test
    void connectionTestUsesDescribeAndRejectsAnUnadvertisedVoice() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var fixture = new FutureTask<String>(() -> {
                try (var peer = listener.accept()) {
                    peer.setSoTimeout(2000);
                    var type = header(peer.getInputStream()).path("type").asText();
                    peer.getOutputStream().write("""
                            {"type":"info","data":{"tts":[{"voices":[{"name":"other","installed":true}]}]}}
                            """.getBytes(StandardCharsets.UTF_8));
                    return type;
                }
            });
            Thread.startVirtualThread(fixture);
            var failure = assertThrows(PipelineFailure.class, () -> client(listener.getLocalPort()).testTts());
            assertThat(failure.reason()).isEqualTo(PipelineFailure.Reason.REJECTED);
            assertThat(fixture.get(2, TimeUnit.SECONDS)).isEqualTo("describe");
        }
    }

    private JsonNode header(InputStream stream) throws Exception {
        var line = new ByteArrayOutputStream();
        for (int value = stream.read(); value != '\n'; value = stream.read()) {
            if (value == -1) throw new IllegalStateException("Missing fixture frame");
            line.write(value);
        }
        return json.readTree(line.toByteArray());
    }
}
