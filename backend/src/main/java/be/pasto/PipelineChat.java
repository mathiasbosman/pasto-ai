package be.pasto;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import static be.pasto.PipelineFailure.Reason.*;

@Component
class PipelineChat {
    private static final int MAX_RESPONSE = 256 * 1024;
    private static final int MAX_REPLY_CHARS = 2000;

    private final ObjectMapper json;
    private final PipelineSettings.Llm settings;
    private final HttpClient client;

    PipelineChat(ObjectMapper json, PipelineSettings pipeline) {
        this.json = json;
        settings = pipeline.llm();
        client = HttpClient.newBuilder().connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    record ToolCall(String name, String id) {}
    record Reply(ObjectNode message, String text, List<ToolCall> calls) {}

    ObjectNode message(String role, String text) {
        return json.createObjectNode().put("role", role).put("content", text);
    }

    Reply complete(List<ObjectNode> messages, List<Map<String, Object>> tools) {
        var request = json.createObjectNode().put("model", settings.model()).put("stream", false);
        request.set("messages", json.valueToTree(messages));
        if (!tools.isEmpty()) request.set("tools", json.valueToTree(tools));
        if (ollama()) request.putObject("options").put("num_predict", 512);
        else request.put("max_completion_tokens", 512);
        var response = exchange(ollama() ? "api/chat" : "chat/completions", request);
        var result = ollama() ? response.path("message") : response.path("choices").path(0).path("message");
        if (!result.isObject()) throw new PipelineFailure(INVALID_RESPONSE);

        var text = result.path("content").asText("").strip();
        int limit = Math.min(MAX_REPLY_CHARS, text.codePointCount(0, text.length()));
        text = text.substring(0, text.offsetByCodePoints(0, limit));
        var assistant = message("assistant", text);
        var calls = new ArrayList<ToolCall>();
        var toolCalls = result.path("tool_calls");
        if (toolCalls.isArray() && !toolCalls.isEmpty()) {
            if (toolCalls.size() > 12) throw new PipelineFailure(INVALID_RESPONSE);
            var normalized = assistant.putArray("tool_calls");
            for (var call : toolCalls) {
                var function = call.path("function");
                var name = function.path("name").asText();
                var id = call.path("id").asText();
                if (name.isBlank() || name.length() > 128 || !ollama() && (id.isBlank() || id.length() > 256)) {
                    throw new PipelineFailure(INVALID_RESPONSE);
                }
                // Approved MCP tools have fixed arguments. Never forward provider-supplied arguments.
                var item = normalized.addObject();
                if (!ollama()) item.put("id", id).put("type", "function");
                var normalizedFunction = item.putObject("function").put("name", name);
                if (ollama()) normalizedFunction.putObject("arguments");
                else normalizedFunction.put("arguments", "{}");
                calls.add(new ToolCall(name, id));
            }
            if (ollama() && result.path("thinking").isTextual()) assistant.set("thinking", result.get("thinking"));
        }
        if (text.isEmpty() && calls.isEmpty()) throw new PipelineFailure(INVALID_RESPONSE);
        return new Reply(assistant, text, List.copyOf(calls));
    }

    ObjectNode toolResult(ToolCall call, Map<String, ?> result) {
        // Serialize only the numeric projection provided by McpService or a fixed failure message.
        var message = message("tool", json.valueToTree(result).toString());
        if (ollama()) message.put("tool_name", call.name());
        else message.put("tool_call_id", call.id());
        return message;
    }

    void testConnection() {
        var response = ollama()
                ? exchange("api/show", json.createObjectNode().put("model", settings.model()))
                : exchange("models/" + UriUtils.encodePathSegment(settings.model(), StandardCharsets.UTF_8), null);
        if (response.isEmpty() || !ollama() && !response.path("id").isTextual()) {
            throw new PipelineFailure(INVALID_RESPONSE);
        }
    }

    private boolean ollama() {
        return settings.provider() == PipelineSettings.LlmProvider.OLLAMA;
    }

    private JsonNode exchange(String path, ObjectNode body) {
        if (!settings.configured()) throw new PipelineFailure(NOT_CONFIGURED);
        var base = settings.endpoint();
        var uri = URI.create((base.endsWith("/") ? base : base + "/") + path);
        var request = HttpRequest.newBuilder(uri).timeout(settings.timeout()).header("Accept", "application/json");
        if (!settings.apiKey().isBlank()) {
            if (!settings.apiKey().matches("[!-~]{1,4096}")) throw new PipelineFailure(NOT_CONFIGURED);
            request.header("Authorization", "Bearer " + settings.apiKey());
        }
        try {
            if (body != null) {
                request.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
            }
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
            try (var input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new PipelineFailure(REJECTED, response.statusCode());
                }
                byte[] bytes = input.readNBytes(MAX_RESPONSE + 1);
                if (bytes.length > MAX_RESPONSE) throw new PipelineFailure(INVALID_RESPONSE);
                try {
                    var parsed = json.readTree(bytes);
                    if (parsed != null && parsed.isObject() && !parsed.hasNonNull("error")) return parsed;
                } catch (IOException ignored) {
                    // Provider error bodies can echo conversation content.
                }
                throw new PipelineFailure(INVALID_RESPONSE);
            }
        } catch (HttpTimeoutException failure) {
            throw new PipelineFailure(TIMEOUT);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new PipelineFailure(CANCELLED);
        } catch (IOException failure) {
            throw new PipelineFailure(UNREACHABLE);
        }
    }
}
