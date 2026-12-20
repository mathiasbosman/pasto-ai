package be.pasto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import static be.pasto.PipelineFailure.Reason.*;

@Component
class WyomingSpeech {
    static final int INPUT_RATE = 16000;
    private static final int MAX_EVENT_BYTES = 512 * 1024;
    private static final int MAX_TTS_BYTES = 4 * 1024 * 1024;
    private static final byte[] EMPTY = new byte[0];
    private static final Format INPUT_FORMAT = new Format(INPUT_RATE, 2, 1);

    private final ObjectMapper json;
    private final PipelineSettings settings;

    WyomingSpeech(ObjectMapper json, PipelineSettings settings) {
        this.json = json;
        this.settings = settings;
    }

    String transcribe(byte[] pcm) {
        var stt = settings.stt();
        return exchange(stt.endpoint(), stt.timeout(), connection -> {
            var options = new HashMap<String, Object>();
            if (!stt.model().isBlank()) options.put("name", stt.model());
            if (!stt.language().isBlank()) options.put("language", stt.language());
            connection.send("transcribe", options, EMPTY);
            connection.send("audio-start", INPUT_FORMAT.fields(), EMPTY);
            for (int position = 0; position < pcm.length; position += 4096) {
                connection.send("audio-chunk", INPUT_FORMAT.fields(),
                        Arrays.copyOfRange(pcm, position, Math.min(position + 4096, pcm.length)));
            }
            connection.send("audio-stop", Map.of(), EMPTY);
            for (Frame frame = connection.read(); ; frame = connection.read()) {
                if ("transcript".equals(frame.type())) {
                    var text = frame.data().path("text").textValue();
                    if (text == null || text.length() > 4000) throw new PipelineFailure(INVALID_RESPONSE);
                    return text.strip();
                }
            }
        });
    }

    byte[] synthesize(String text) {
        var tts = settings.tts();
        return exchange(tts.endpoint(), tts.timeout(), connection -> {
            var options = new HashMap<String, Object>();
            options.put("text", text);
            if (!tts.voice().isBlank() || !tts.speaker().isBlank()) {
                var voice = new HashMap<String, String>();
                if (!tts.voice().isBlank()) voice.put("name", tts.voice());
                if (!tts.speaker().isBlank()) voice.put("speaker", tts.speaker());
                options.put("voice", voice);
            }
            connection.send("synthesize", options, EMPTY);
            var audio = new ByteArrayOutputStream();
            Format format = null;
            while (true) {
                var frame = connection.read();
                switch (frame.type()) {
                    case "audio-start" -> {
                        if (audio.size() > 0) throw new PipelineFailure(INVALID_RESPONSE);
                        format = Format.from(frame.data());
                    }
                    case "audio-chunk" -> {
                        var chunkFormat = Format.from(frame.data());
                        // Older servers can start with the first chunk instead of audio-start.
                        if (format == null) format = chunkFormat;
                        if (!format.equals(chunkFormat) || frame.payload().length % format.alignment() != 0
                                || audio.size() + frame.payload().length > MAX_TTS_BYTES) {
                            throw new PipelineFailure(INVALID_RESPONSE);
                        }
                        audio.write(frame.payload());
                    }
                    case "audio-stop" -> {
                        if (format == null || audio.size() == 0) throw new PipelineFailure(INVALID_RESPONSE);
                        return format.wav(audio.toByteArray());
                    }
                    default -> { /* Ignore extension events. */ }
                }
            }
        });
    }

    void testStt() {
        var stt = settings.stt();
        describe(stt.endpoint(), stt.timeout(), "asr", "models", stt.model());
    }

    void testTts() {
        var tts = settings.tts();
        describe(tts.endpoint(), tts.timeout(), "tts", "voices", tts.voice());
    }

    private void describe(String endpoint, Duration timeout, String capability, String entries, String name) {
        exchange(endpoint, timeout, connection -> {
            connection.send("describe", Map.of(), EMPTY);
            var frame = connection.read();
            if (!"info".equals(frame.type())) throw new PipelineFailure(INVALID_RESPONSE);
            for (var program : frame.data().path(capability)) {
                if (name.isBlank()) return null;
                for (var option : program.path(entries)) {
                    if (name.equals(option.path("name").asText()) && option.path("installed").asBoolean(true)) return null;
                }
            }
            throw new PipelineFailure(REJECTED);
        });
    }

    private <T> T exchange(String endpoint, Duration timeout, Exchange<T> action) {
        if (endpoint.isBlank()) throw new PipelineFailure(NOT_CONFIGURED);
        var uri = URI.create(endpoint);
        try (var socket = new Socket()) {
            int timeoutMs = Math.toIntExact(timeout.toMillis());
            socket.connect(new InetSocketAddress(uri.getHost(), uri.getPort()), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            return action.run(new Connection(socket));
        } catch (SocketTimeoutException failure) {
            throw new PipelineFailure(TIMEOUT);
        } catch (IOException failure) {
            throw new PipelineFailure(UNREACHABLE);
        }
    }

    @FunctionalInterface
    private interface Exchange<T> {
        T run(Connection connection) throws IOException;
    }

    private record Frame(String type, JsonNode data, byte[] payload) {}

    private final class Connection {
        private final BufferedInputStream input;
        private final BufferedOutputStream output;

        Connection(Socket socket) throws IOException {
            input = new BufferedInputStream(socket.getInputStream());
            output = new BufferedOutputStream(socket.getOutputStream());
        }

        void send(String type, Map<String, Object> data, byte[] payload) throws IOException {
            output.write(json.writeValueAsBytes(Map.of("type", type, "data", data, "payload_length", payload.length)));
            output.write('\n');
            output.write(payload);
            output.flush();
        }

        Frame read() throws IOException {
            var line = new ByteArrayOutputStream();
            for (int value = input.read(); value != '\n'; value = input.read()) {
                if (value == -1 || line.size() >= MAX_EVENT_BYTES) throw new PipelineFailure(INVALID_RESPONSE);
                line.write(value);
            }
            var header = parseObject(line.toByteArray());
            var type = header.path("type").textValue();
            if (type == null) throw new PipelineFailure(INVALID_RESPONSE);
            if ("error".equals(type)) throw new PipelineFailure(REJECTED);
            var data = json.createObjectNode();
            if (header.get("data") instanceof ObjectNode inline) data.setAll(inline);
            var extra = readBytes(header, "data_length");
            if (extra.length > 0) data.setAll(parseObject(extra));
            return new Frame(type, data, readBytes(header, "payload_length"));
        }

        private byte[] readBytes(JsonNode header, String field) throws IOException {
            var node = header.path(field);
            if (node.isMissingNode()) return EMPTY;
            if (!node.isIntegralNumber() || !node.canConvertToInt()
                    || node.intValue() < 0 || node.intValue() > MAX_EVENT_BYTES) {
                throw new PipelineFailure(INVALID_RESPONSE);
            }
            byte[] bytes = input.readNBytes(node.intValue());
            if (bytes.length != node.intValue()) throw new PipelineFailure(INVALID_RESPONSE);
            return bytes;
        }

        private ObjectNode parseObject(byte[] bytes) {
            try {
                if (json.readTree(bytes) instanceof ObjectNode node) return node;
            } catch (IOException ignored) {
                // Parsing diagnostics can contain provider content.
            }
            throw new PipelineFailure(INVALID_RESPONSE);
        }
    }

    private record Format(int rate, int width, int channels) {
        static Format from(JsonNode node) {
            var format = new Format(node.path("rate").asInt(), node.path("width").asInt(), node.path("channels").asInt());
            if (format.rate < 8000 || format.rate > 96000 || format.width != 2
                    || format.channels < 1 || format.channels > 2) throw new PipelineFailure(INVALID_RESPONSE);
            return format;
        }

        Map<String, Object> fields() { return Map.of("rate", rate, "width", width, "channels", channels); }

        int alignment() { return width * channels; }

        byte[] wav(byte[] pcm) {
            var buffer = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
            buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length);
            buffer.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1);
            buffer.putShort((short) channels).putInt(rate).putInt(rate * alignment());
            buffer.putShort((short) alignment()).putShort((short) (width * 8));
            buffer.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm);
            return buffer.array();
        }
    }
}
