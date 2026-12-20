package be.pasto;

import java.net.URI;
import java.time.Duration;
import java.util.Set;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("pasto.pipeline")
record PipelineSettings(Whisper stt, Llm llm, Piper tts) {
    record Whisper(String endpoint, String model, String language, Duration timeout) {
        Whisper {
            validateEndpoint(endpoint, Set.of("tcp"));
            validateTimeout(timeout);
        }

        boolean configured() { return !endpoint.isBlank(); }
    }

    record Llm(LlmProvider provider, String endpoint, String model, String apiKey, Duration timeout) {
        Llm {
            validateEndpoint(endpoint, Set.of("http", "https"));
            validateTimeout(timeout);
        }

        boolean configured() { return !endpoint.isBlank() && !model.isBlank(); }

        @Override
        public String toString() { return "Llm[provider=" + provider + ", configured=" + configured() + "]"; }
    }

    record Piper(String endpoint, String voice, String speaker, Duration timeout) {
        Piper {
            validateEndpoint(endpoint, Set.of("tcp"));
            validateTimeout(timeout);
        }

        boolean configured() { return !endpoint.isBlank(); }
    }

    enum LlmProvider { OLLAMA, OPENAI_COMPATIBLE }

    boolean configured() { return stt.configured() && llm.configured() && tts.configured(); }

    private static void validateEndpoint(String endpoint, Set<String> schemes) {
        if (endpoint.isBlank()) return;
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException ignored) {
            throw new IllegalArgumentException("Invalid pipeline endpoint");
        }
        if (uri.getScheme() == null || !schemes.contains(uri.getScheme()) || uri.getHost() == null
                || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535
                || "tcp".equals(uri.getScheme()) && (uri.getPort() < 1 || !uri.getPath().isEmpty())) {
            throw new IllegalArgumentException("Invalid pipeline endpoint");
        }
    }

    private static void validateTimeout(Duration timeout) {
        if (timeout.compareTo(Duration.ofMillis(100)) < 0 || timeout.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("Pipeline timeouts must be between 100ms and 2m");
        }
    }
}
