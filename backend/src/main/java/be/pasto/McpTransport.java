package be.pasto;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.util.Timeout;

final class McpTransport implements AutoCloseable {
    private static final String VERSION = "2025-11-25";
    private static final Set<String> VERSIONS = Set.of(VERSION, "2025-06-18", "2025-03-26");
    private static final int MAX_BYTES = 128 * 1024;
    private final CloseableHttpClient client;
    private final McpConfig.Server server;
    private final ObjectMapper json;
    private final String token;
    private String sessionId;
    private String version;
    private int sequence;

    static CloseableHttpClient client(String host, InetAddress address) {
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(2))
                        .setSocketTimeout(Timeout.ofSeconds(3)).build())
                .setDnsResolver(new DnsResolver() {
                    @Override
                    public InetAddress[] resolve(String requested) throws UnknownHostException {
                        return new InetAddress[]{resolveAddress(requested)};
                    }

                    @Override
                    public String resolveCanonicalHostname(String requested) throws UnknownHostException {
                        resolveAddress(requested);
                        return host;
                    }

                    private InetAddress resolveAddress(String requested) throws UnknownHostException {
                        if (!host.equalsIgnoreCase(requested)) throw new UnknownHostException();
                        return address;
                    }
                }).build();
        return HttpClients.custom().setConnectionManager(manager)
                .setDefaultRequestConfig(RequestConfig.custom().setResponseTimeout(Timeout.ofSeconds(3)).build())
                .disableRedirectHandling().disableAutomaticRetries().disableCookieManagement()
                .disableContentCompression().build();
    }

    McpTransport(McpConfig.Server server, ObjectMapper json, String token, CloseableHttpClient client) {
        this.server = server;
        this.json = json;
        this.token = token;
        this.client = client;
    }

    void initialize() throws IOException {
        var initialized = rpc("initialize", Map.of("protocolVersion", VERSION, "capabilities", Map.of(),
                "clientInfo", Map.of("name", "PASTO", "version", "0.2")));
        version = initialized.path("protocolVersion").asText();
        if (!VERSIONS.contains(version) || !initialized.path("capabilities").path("tools").isObject()) throw failure();
        send("POST", Map.of("jsonrpc", "2.0", "method", "notifications/initialized"), 0);
    }

    JsonNode rpc(String method, Map<String, ?> params) throws IOException {
        int id = ++sequence;
        return send("POST", Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params), id);
    }

    private JsonNode send(String method, Map<String, ?> message, int id) throws IOException {
        var request = new HttpUriRequestBase(method, server.endpoint());
        if (message != null) request.setEntity(new StringEntity(json.writeValueAsString(message), ContentType.APPLICATION_JSON));
        request.setHeader("Accept", "application/json, text/event-stream");
        if (token != null) request.setHeader("Authorization", "Bearer " + token);
        if (sessionId != null) request.setHeader("Mcp-Session-Id", sessionId);
        if (version != null) request.setHeader("MCP-Protocol-Version", version);

        try (var response = client.executeOpen(null, request, null)) {
            try {
                if (response.getCode() < 200 || response.getCode() >= 300) throw failure();
                var session = response.getFirstHeader("Mcp-Session-Id");
                if (sequence == 1 && id == 1 && session != null) {
                    sessionId = session.getValue();
                    if (!sessionId.matches("[!-~]{1,256}")) {
                        sessionId = null;
                        throw failure();
                    }
                }
                if (id == 0) return null;
                var entity = response.getEntity();
                if (entity == null || entity.getContentType() == null) throw failure();
                String type = ContentType.parse(entity.getContentType()).getMimeType();
                var stream = entity.getContent();
                JsonNode reply = switch (type) {
                    case "application/json" -> readJson(stream);
                    case "text/event-stream" -> sse(stream, id);
                    default -> throw failure();
                };
                if (reply == null || !"2.0".equals(reply.path("jsonrpc").asText())
                        || !matchesId(reply, id) || !reply.path("result").isObject() || reply.has("error")) throw failure();
                return reply.get("result");
            } finally {
                // A stream can remain open after its answer. Never drain an untrusted body.
                request.cancel();
            }
        }
    }

    private JsonNode readJson(InputStream stream) throws IOException {
        var bytes = stream.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw failure();
        return json.readTree(bytes);
    }

    private JsonNode sse(InputStream stream, int id) throws IOException {
        var line = new java.io.ByteArrayOutputStream();
        var data = new StringBuilder();
        for (int count = 0; count < MAX_BYTES; count++) {
            int value = stream.read();
            if (value == -1) break;
            if (value != '\n') {
                line.write(value);
                continue;
            }
            String text = line.toString(StandardCharsets.UTF_8);
            line.reset();
            if (text.endsWith("\r")) text = text.substring(0, text.length() - 1);
            if (text.isEmpty() && !data.isEmpty()) {
                var response = json.readTree(data.toString());
                if (response != null && matchesId(response, id)) return response;
                data.setLength(0);
            }
            if (text.startsWith("data:")) data.append(text.substring(5)).append('\n');
        }
        throw failure();
    }

    private boolean matchesId(JsonNode reply, int id) {
        var replyId = reply.path("id");
        return replyId.isIntegralNumber() && replyId.canConvertToInt() && replyId.intValue() == id;
    }

    private static IOException failure() {
        return new IOException("Invalid MCP response");
    }

    @Override
    public void close() {
        if (sessionId != null && !Thread.currentThread().isInterrupted()) {
            try {
                send("DELETE", null, 0);
            } catch (Exception ignored) {
                // Some servers do not implement session deletion.
            }
        }
        abort();
    }

    void abort() {
        client.close(org.apache.hc.core5.io.CloseMode.IMMEDIATE);
    }
}
