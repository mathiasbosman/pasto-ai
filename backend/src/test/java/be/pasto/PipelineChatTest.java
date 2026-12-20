package be.pasto;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PipelineChatTest {
    private HttpServer server;
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<JsonNode> request = new AtomicReference<>();

    @BeforeEach
    void bindFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void stopFixture() {
        server.stop(0);
    }

    @Test
    void ollamaUsesNativeChatToolResultsAndMetadataTest() {
        server.createContext("/api/show", exchange -> respond(exchange, 200, "{\"capabilities\":[\"tools\"]}"));
        server.createContext("/api/chat", exchange -> {
            request.set(json.readTree(exchange.getRequestBody()));
            respond(exchange, 200, """
                    {"message":{"role":"assistant","content":"","tool_calls":[{"function":{"name":"sensor","arguments":{"injected":1}}}]},"done":true}
                    """);
        });
        server.start();
        var chat = client(PipelineSettings.LlmProvider.OLLAMA, "", "");
        chat.testConnection();
        var reply = chat.complete(List.of(chat.message("user", "Hoeveel?")), List.of(Map.of("type", "function")));
        var call = reply.calls().getFirst();

        assertThat(request.get().path("model").asText()).isEqualTo("fixture-model");
        assertThat(request.get().path("stream").asBoolean()).isFalse();
        assertThat(reply.message().at("/tool_calls/0/function/arguments").isEmpty()).isTrue();
        assertThat(chat.toolResult(call, Map.of("watts", 42)).path("tool_name").asText()).isEqualTo("sensor");
    }

    @Test
    void compatibilityModeUsesConfiguredPrefixCredentialsAndToolCallIds() {
        var authorization = new AtomicReference<String>();
        server.createContext("/custom/v1/models/fixture-model", exchange -> respond(exchange, 200, "{\"id\":\"fixture-model\"}"));
        server.createContext("/custom/v1/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            request.set(json.readTree(exchange.getRequestBody()));
            respond(exchange, 200, """
                    {"choices":[{"message":{"role":"assistant","content":null,"tool_calls":[
                    {"id":"call123","type":"function","function":{"name":"sensor","arguments":"{}"}}]}}]}
                    """);
        });
        server.start();
        var chat = client(PipelineSettings.LlmProvider.OPENAI_COMPATIBLE, "/custom/v1", "fixture-token");
        chat.testConnection();
        var reply = chat.complete(List.of(chat.message("user", "Hoeveel?")), List.of(Map.of("type", "function")));

        assertThat(authorization.get()).isEqualTo("Bearer fixture-token");
        assertThat(reply.calls()).containsExactly(new PipelineChat.ToolCall("sensor", "call123"));
        assertThat(chat.toolResult(reply.calls().getFirst(), Map.of("watts", 42)).path("tool_call_id").asText()).isEqualTo("call123");
        assertThat(request.get().at("/messages/0/content").asText()).isEqualTo("Hoeveel?");
    }

    @Test
    void providerErrorsStayPrivateAndRedirectsAreNotFollowed() {
        server.createContext("/v1/chat/completions", exchange -> {
            exchange.getResponseHeaders().set("Location", "/unexpected");
            respond(exchange, 307, "private provider data");
        });
        var redirected = new AtomicReference<Boolean>(false);
        server.createContext("/unexpected", exchange -> {
            redirected.set(true);
            respond(exchange, 200, "{}");
        });
        server.start();
        var chat = client(PipelineSettings.LlmProvider.OPENAI_COMPATIBLE, "/v1", "fixture-token");
        var failure = assertThrows(PipelineFailure.class, () -> chat.complete(List.of(chat.message("user", "Private prompt")), List.of()));

        assertThat(failure.httpStatus()).isEqualTo(307);
        assertThat(failure).hasMessage("REJECTED").hasNoCause();
        assertThat(redirected.get()).isFalse();
    }

    private PipelineChat client(PipelineSettings.LlmProvider provider, String path, String token) {
        var timeout = Duration.ofSeconds(2);
        var endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + path;
        return new PipelineChat(json, new PipelineSettings(
                new PipelineSettings.Whisper("", "", "nl", timeout),
                new PipelineSettings.Llm(provider, endpoint, "fixture-model", token, timeout),
                new PipelineSettings.Piper("", "", "", timeout)));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        try (exchange) {
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
