package be.pasto;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

@Service
class McpService {
    record Integration(String id, String name, boolean enabled) {}
    record DiscoveredTool(String name, boolean readOnly, boolean approved) {}
    record ToolResult(Map<String, Object> values, Visualization visualization) {}

    private record Approved(McpConfig.Server server, McpConfig.Tool tool) {}
    private record RemoteTool(String name, boolean readOnly) {}
    @FunctionalInterface
    interface TransportFactory {
        McpTransport open(McpConfig.Server server);
    }
    @FunctionalInterface
    private interface Operation<T> {
        T run(McpTransport transport) throws IOException;
    }

    private final Map<String, McpConfig.Server> servers = new LinkedHashMap<>();
    private final Map<String, Approved> approved = new LinkedHashMap<>();
    private final Map<String, Instant> tested = new HashMap<>();
    private final ObjectMapper json;
    private final Clock clock;
    private final TransportFactory transportFactory;
    private final Semaphore slots = new Semaphore(2);
    private final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    McpService(ObjectMapper json, Clock clock, Environment environment, @Value("${PASTO_MCP_CONFIG:}") String configPath) {
        this(json, clock, load(json, configPath), server -> {
            return new McpTransport(server, json, bearerToken(environment, server),
                    McpTransport.client(server.endpoint().getHost(), server.pinnedAddress()));
        });
    }

    static String bearerToken(Environment environment, McpConfig.Server server) {
        String token = environment.getProperty("pasto.mcp.tokens." + server.id());
        if (token == null && server.bearerTokenEnv() != null) token = environment.getProperty(server.bearerTokenEnv());
        if ((token != null && !token.matches("[!-~]{1,4096}")) || token == null && server.bearerTokenEnv() != null) {
            throw new IllegalStateException("MCP credentials unavailable");
        }
        return token;
    }

    McpService(ObjectMapper json, Clock clock, McpConfig config, TransportFactory transportFactory) {
        this.json = json;
        this.clock = clock;
        this.transportFactory = transportFactory;
        config.validate();
        for (var server : config.servers()) {
            servers.put(server.id(), server);
            if (server.enabled()) server.tools().forEach(tool -> approved.put(tool.alias(), new Approved(server, tool)));
        }
    }

    private static McpConfig load(ObjectMapper json, String configPath) {
        if (configPath.isBlank()) return new McpConfig(List.of());
        try (var stream = Files.newInputStream(Path.of(configPath))) {
            var bytes = stream.readNBytes(65537);
            if (bytes.length > 65536) throw McpConfig.invalid();
            return json.readerFor(McpConfig.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(bytes);
        } catch (Exception failure) {
            throw new IllegalStateException("Cannot load MCP configuration");
        }
    }

    List<Integration> integrations() {
        return servers.values().stream().map(s -> new Integration(s.id(), s.name(), s.enabled())).toList();
    }

    List<Map<String, Object>> realtimeTools() {
        return approved.values().stream().map(entry -> Map.<String, Object>of(
                "type", "function", "name", entry.tool.alias(), "description", entry.tool.description(),
                "parameters", Map.of("type", "object", "properties", Map.of(), "additionalProperties", false))).toList();
    }

    List<DiscoveredTool> test(String id) {
        var server = servers.get(id);
        if (server == null || !server.enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        synchronized (tested) {
            var now = clock.instant();
            var last = tested.get(id);
            if (last != null && now.isBefore(last.plusSeconds(5))) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            tested.put(id, now);
        }
        return exchange(server, transport -> discover(transport).stream().map(tool -> new DiscoveredTool(tool.name,
                tool.readOnly, tool.readOnly && server.tools().stream().anyMatch(a -> a.remoteName().equals(tool.name))))
                .toList());
    }

    ToolResult call(String alias) {
        var entry = approved.get(alias);
        if (entry == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return exchange(entry.server, transport -> {
            var tool = entry.tool;
            var matches = discover(transport).stream().filter(remote -> remote.name.equals(tool.remoteName())).toList();
            if (matches.size() != 1 || !matches.getFirst().readOnly) throw unavailable();
            var result = transport.rpc("tools/call", Map.of("name", tool.remoteName(),
                    "arguments", tool.arguments() == null ? Map.of() : tool.arguments()));
            return project(tool, result);
        });
    }

    private List<RemoteTool> discover(McpTransport transport) throws IOException {
        var tools = new ArrayList<RemoteTool>();
        String cursor = "";
        for (int page = 0; page < 8; page++) {
            var result = transport.rpc("tools/list", cursor.isEmpty() ? Map.of() : Map.of("cursor", cursor));
            var items = result.path("tools");
            if (!items.isArray() || tools.size() + items.size() > 256) throw unavailable();
            for (var item : items) {
                String name = item.path("name").asText();
                var hint = item.path("annotations").path("readOnlyHint");
                if (McpConfig.name(name)) tools.add(new RemoteTool(name, hint.isBoolean() && hint.booleanValue()));
            }
            cursor = result.path("nextCursor").asText("");
            if (cursor.isEmpty()) return tools;
            if (cursor.length() > 512) throw unavailable();
        }
        throw unavailable();
    }

    private ToolResult project(McpConfig.Tool tool, JsonNode result) throws IOException {
        if (result.path("isError").asBoolean() || result.path("is_error").asBoolean()) throw unavailable();
        var data = result.path("structuredContent");
        if (data.isMissingNode()) {
            var content = result.path("content");
            if (!content.isArray() || content.size() != 1 || !"text".equals(content.get(0).path("type").asText())) {
                throw unavailable();
            }
            data = json.readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readValue(content.get(0).path("text").asText());
        }
        if (data == null || !data.isObject()) throw unavailable();
        if (tool.wrappedYaml() != null) data = readWrappedYaml(data, tool.wrappedYaml());
        var values = new LinkedHashMap<String, Object>();
        var numbers = new LinkedHashMap<String, Double>();
        var series = new LinkedHashMap<String, List<Double>>();
        for (var field : tool.fields()) {
            var value = data.at(field.pointer());
            if (value.isArray() && !value.isEmpty() && value.size() <= 120) {
                var points = new ArrayList<Double>();
                for (var point : value) points.add(number(point));
                series.put(field.key(), List.copyOf(points));
                values.put(field.key(), series.get(field.key()));
            } else {
                double number = number(value);
                numbers.put(field.key(), number);
                values.put(field.key(), number);
            }
        }
        return new ToolResult(Map.copyOf(values), visualize(tool.view(), numbers, series));
    }

    private JsonNode readWrappedYaml(JsonNode data, McpConfig.WrappedYaml wrapped) {
        String text = data.at(wrapped.pointer()).asText("");
        String prefix = wrapped.prefix() + "\n";
        if (!text.startsWith(prefix) || text.length() > 16384) throw unavailable();
        var limits = new LoaderOptions();
        limits.setMaxAliasesForCollections(0);
        limits.setNestingDepthLimit(12);
        limits.setAllowDuplicateKeys(false);
        var parsed = new Yaml(new SafeConstructor(limits)).load(text.substring(prefix.length()));
        // A named sensor query must resolve to one entity before we read its state.
        if (!(parsed instanceof List<?> list) || list.size() != 1 || !(list.getFirst() instanceof Map<?, ?>)) throw unavailable();
        return json.valueToTree(list.getFirst());
    }

    private static double number(JsonNode node) {
        double value;
        if (node.isNumber()) value = node.doubleValue();
        else if (node.isTextual() && node.textValue().matches("-?[0-9]{1,13}(\\.[0-9]{1,12})?")) {
            value = Double.parseDouble(node.textValue());
        } else throw unavailable();
        if (!Double.isFinite(value) || Math.abs(value) > 1e12) throw unavailable();
        return value;
    }

    private static Visualization visualize(McpConfig.View view, Map<String, Double> numbers,
                                            Map<String, List<Double>> series) {
        if (view == null) return null;
        Double value = numbers.get(view.field());
        String unit = view.unit() == null ? "" : view.unit();
        return switch (view.kind()) {
            case "metric" -> value == null ? null : new Visualization.Metric(view.title(), value, unit);
            case "gauge" -> value == null ? null : new Visualization.Gauge(view.title(), value, view.min(), view.max(), unit);
            case "battery" -> value == null || value < 0 || value > 100 ? null : new Visualization.Battery(view.title(), value);
            case "line" -> series.containsKey(view.field()) ? new Visualization.Line(view.title(), series.get(view.field()), unit) : null;
            case "energyFlow" -> view.flows().stream().allMatch(flow -> numbers.containsKey(flow.field()))
                    ? new Visualization.EnergyFlow(view.title(), view.flows().stream().map(flow ->
                        new Visualization.Flow(flow.from(), flow.to(), numbers.get(flow.field()))).toList(), unit) : null;
            default -> null;
        };
    }

    private <T> T exchange(McpConfig.Server server, Operation<T> operation) {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            var transport = transportFactory.open(server);
            var job = executor.submit(() -> {
                try (transport) {
                    transport.initialize();
                    return operation.run(transport);
                }
            });
            try {
                return job.get(8, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (ExecutionException | TimeoutException failure) {
                throw unavailable();
            } finally {
                if (!job.isDone()) {
                    job.cancel(true);
                    transport.abort();
                }
            }
        } catch (ResponseStatusException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw unavailable();
        } finally {
            slots.release();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Integration unavailable");
    }

    @PreDestroy
    void close() {
        executor.shutdownNow();
    }
}
