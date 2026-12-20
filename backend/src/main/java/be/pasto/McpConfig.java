package be.pasto;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.HashSet;
import java.util.List;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;

record McpConfig(List<Server> servers) {
    record Server(String id, String name, boolean enabled, URI endpoint, String address,
                  boolean allowPrivateAddress, String bearerTokenEnv, List<Tool> tools) {
        Server {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }

        InetAddress pinnedAddress() {
            if (endpoint == null || !"https".equals(endpoint.getScheme()) || endpoint.getHost() == null
                    || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getFragment() != null
                    || endpoint.getPort() == 0 || endpoint.getPort() > 65535) throw invalid();
            byte[] ip = ipv4(address);
            String host = endpoint.getHost();
            if (!host.matches("(?i)([a-z0-9-]+\\.)+[a-z][a-z0-9-]*") && !host.equals(address)) throw invalid();
            int a = ip[0] & 255, b = ip[1] & 255, c = ip[2] & 255;
            boolean internal = a == 10 || a == 172 && b >= 16 && b <= 31 || a == 192 && b == 168;
            boolean reserved = a == 0 || a == 127 || a >= 224 || a == 169 && b == 254
                    || a == 100 && b >= 64 && b <= 127 || a == 198 && (b == 18 || b == 19)
                    || a == 192 && b == 0 && (c == 0 || c == 2) || a == 192 && b == 88 && c == 99
                    || a == 198 && b == 51 && c == 100 || a == 203 && b == 0 && c == 113;
            if (reserved || internal && !allowPrivateAddress) throw invalid();
            try {
                return InetAddress.getByAddress(host, ip);
            } catch (UnknownHostException failure) {
                throw invalid();
            }
        }

        private static byte[] ipv4(String value) {
            if (value == null || !value.matches("(0|[1-9][0-9]{0,2})(\\.(0|[1-9][0-9]{0,2})){3}")) throw invalid();
            var parts = value.split("\\.");
            var bytes = new byte[4];
            for (int i = 0; i < 4; i++) {
                int part = Integer.parseInt(parts[i]);
                if (part > 255) throw invalid();
                bytes[i] = (byte) part;
            }
            return bytes;
        }
    }

    record Tool(String alias, String remoteName, String description, JsonNode arguments,
                List<Field> fields, View view, WrappedYaml wrappedYaml) {}
    record WrappedYaml(String pointer, String prefix) {}
    record Field(String key, String pointer) {}
    record View(String kind, String title, String field, String unit, Double min, Double max,
                List<Flow> flows) {}
    record Flow(String from, String to, String field) {}

    static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid MCP configuration");
    }

    void validate() {
        if (servers == null || servers.size() > 8) throw invalid();
        var ids = new HashSet<String>();
        var aliases = new HashSet<String>();
        for (Server server : servers) {
            if (!name(server.id) || !ids.add(server.id) || !text(server.name, 60)) throw invalid();
            server.pinnedAddress();
            if (server.bearerTokenEnv != null && !server.bearerTokenEnv.matches("PASTO_MCP_TOKEN_[A-Z0-9_]+")) throw invalid();
            for (Tool tool : server.tools) {
                if (!name(tool.alias) || !aliases.add(tool.alias) || !name(tool.remoteName)
                        || !text(tool.description, 240) || tool.arguments != null && !tool.arguments.isObject()
                        || tool.fields == null || tool.fields.isEmpty() || tool.fields.size() > 8) throw invalid();
                var keys = new HashSet<String>();
                for (Field field : tool.fields) {
                    if (!name(field.key) || !keys.add(field.key) || !text(field.pointer, 300)
                            || !field.pointer.startsWith("/")) throw invalid();
                    JsonPointer.compile(field.pointer);
                }
                if (tool.wrappedYaml != null) {
                    if (!text(tool.wrappedYaml.pointer, 300) || !tool.wrappedYaml.pointer.startsWith("/")
                            || !text(tool.wrappedYaml.prefix, 200)) throw invalid();
                    JsonPointer.compile(tool.wrappedYaml.pointer);
                }
                validateView(tool.view, keys);
            }
        }
        if (aliases.size() > 16) throw invalid();
    }

    private static void validateView(View view, HashSet<String> keys) {
        if (view == null) return;
        if (!text(view.title, 60) || view.unit != null && !text(view.unit, 12)) throw invalid();
        if ("energyFlow".equals(view.kind)) {
            if (view.flows == null || view.flows.isEmpty() || view.flows.size() > 6) throw invalid();
            for (Flow flow : view.flows) {
                if (!text(flow.from, 32) || !text(flow.to, 32) || !keys.contains(flow.field)) throw invalid();
            }
            return;
        }
        if (view.kind == null || !List.of("metric", "gauge", "battery", "line").contains(view.kind)
                || !keys.contains(view.field)) throw invalid();
        if ("gauge".equals(view.kind) && (view.min == null || view.max == null || !Double.isFinite(view.min)
                || !Double.isFinite(view.max) || view.min >= view.max || Math.abs(view.min) > 1e12
                || Math.abs(view.max) > 1e12)) throw invalid();
    }

    static boolean name(String value) {
        return value != null && value.matches("[a-zA-Z0-9_-]{1,64}");
    }

    private static boolean text(String value, int max) {
        return value != null && !value.isBlank() && value.length() <= max && value.chars().noneMatch(Character::isISOControl);
    }
}
