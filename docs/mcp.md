# MCP integrations

PASTO connects to operator-configured MCP servers over HTTPS. Integrations are optional. Settings shows the configured integrations and, for enabled entries, **Test connection** checks the MCP handshake and discovers tools without calling any of them.

## Configure a server

Save a private JSON file outside the repository and point `PASTO_MCP_CONFIG` at it. Use the example below as a starting point. Changes take effect when the server restarts. Set `enabled` to `false` to disable an integration. Start with an empty `tools` array to discover available names in Settings before approving any.

- `name` appears in Settings and `id` uniquely identifies the integration.
- `endpoint` is the remote HTTPS MCP URL. Use a valid TLS certificate for the endpoint hostname. `address` is the server's exact IPv4 address. The client connects only to that address and continues to verify the hostname for TLS. For an RFC 1918 address explicitly set `allowPrivateAddress` to `true`. Loopback, link-local and other special-use addresses are blocked.
- Set the bearer credential as a Spring property named `pasto.mcp.tokens.<server-id>`, for example `pasto.mcp.tokens.homeassistant`. The legacy `bearerTokenEnv` field names a property prefixed with `PASTO_MCP_TOKEN_` and continues to resolve process environment variables. Spring also resolves these properties from imported files, including the development `.env`. The dotted property takes precedence. For a server without authentication, omit the token property and `bearerTokenEnv`. Keep URLs, pins, credentials and fixed arguments in server configuration.
- Each approved tool has a unique `alias`, a discovered `remoteName`, an operator-written `description` and optional fixed `arguments`. Both voice providers receive the approved alias and description. PASTO supplies the fixed arguments. The remote tool must advertise `readOnlyHint: true` on each call. Use a trusted server and a least-privilege credential. An annotation is a claim made by the server.
- `fields` maps result JSON Pointers to names in the numeric output. A field can hold a finite number, a decimal string, or up to 120 such values. Missing or invalid fields produce a tool error. The model and browser receive only the projected readings. Discovered descriptions, arbitrary text, and raw results stay out of the model context.
- An optional `view` gives a projected reading a display type. See the table below.

Use an external Compose override if using Docker. Substitute an absolute host path and restrict access to the config file while allowing the container user to read it. Export the token before launching Compose, or supply it through your deployment's environment management.

```yaml
services:
  pasto:
    volumes:
      - /path/to/integrations.local.json:/run/pasto-integrations.json:ro
    environment:
      PASTO_MCP_CONFIG: /run/pasto-integrations.json
      PASTO_MCP_TOKEN_HOME: ${PASTO_MCP_TOKEN_HOME:?Set the MCP token}
```

Include the override with `docker compose -f compose.yaml -f /path/to/compose.mcp.yaml up -d --build`.

To supply the dotted property with a Docker-mounted Spring configuration file, also mount that file read-only and set `SPRING_CONFIG_IMPORT=file:/run/pasto-secrets.yml` in the same override. Restrict its permissions to the intended operator and container user. [Spring Boot externalized configuration](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html)

## Home Assistant example

Enable **Model Context Protocol Server** in Home Assistant. Use its main `/api/mcp` URL with **Read-only** enabled. Expose only the required entities to Assist and use a non-admin account where supported. The example uses an existing bearer access token supplied outside PASTO. PASTO does not do browser OAuth login, registration or token refresh. A read-only MCP route and a restricted account limit what the credential can reach. [Home Assistant MCP server setup](https://www.home-assistant.io/integrations/mcp_server)

The example filters `homeassistant__GetLiveContext` to one uniquely named sensor. PASTO can parse the tool's YAML snapshot out of its JSON text response. The generic `wrappedYaml` option requires the configured prefix and a list containing exactly one record. YAML is parsed as data with bounded depth and no application object construction. Adjust the tool name, fixed filter and output shape for your server version.

The example hostname and address are placeholders. Replace them with the same server's TLS hostname and IPv4 address.

```json
{
  "servers": [
    {
      "id": "home",
      "name": "Home Assistant",
      "enabled": true,
      "endpoint": "https://home.example.com/api/mcp",
      "address": "192.0.2.10",
      "allowPrivateAddress": true,
      "bearerTokenEnv": "PASTO_MCP_TOKEN_HOME",
      "tools": [
        {
          "alias": "temperature",
          "remoteName": "homeassistant__GetLiveContext",
          "description": "Read the studio temperature in degrees Celsius",
          "arguments": { "name": "Studio Temperature", "domain": "sensor" },
          "wrappedYaml": {
            "pointer": "/result",
            "prefix": "Live Context: An overview of the areas and the devices in this smart home:"
          },
          "fields": [{ "key": "temperature", "pointer": "/state" }],
          "view": { "kind": "metric", "title": "Studio temperature", "field": "temperature", "unit": "°C" }
        }
      ]
    }
  ]
}
```

For a server that already returns MCP `structuredContent`, omit `wrappedYaml` and point `fields` at its JSON data. A single text content block containing a JSON object is also accepted.

## Visualizations

Every view requires `kind` and `title`. Units and labels come from the server configuration. The browser renders a typed React component. Readings replace the previous view, disappear on the next spoken turn or after 30 seconds, and can be dismissed. Ending the voice session clears the view.

| Kind | Configuration |
| --- | --- |
| `metric` | `field`, optional `unit` |
| `gauge` | `field`, `min`, `max`, optional `unit` |
| `battery` | `field` with a value between 0 and 100 |
| `line` | `field` holding ordered readings, optional `unit` |
| `energyFlow` | Up to six `flows`, each with `from`, `to` and `field`. A negative reading reverses the arrow. Optional `unit`. |

## Scope and limits

PASTO implements MCP Streamable HTTP with the initialize handshake from 2025-03-26 through 2025-11-25. It supports JSON and SSE responses to POST requests and best-effort session deletion. It does not open a standalone SSE stream, invoke resources or prompts, or perform sampling. The owner browser relays Realtime function events to PASTO. The authenticated API rechecks the active voice session, the server allowlist, and the remote tool annotation before execution. An authenticated owner can invoke the same approved readings via the session API.

Each call negotiates MCP afresh to recheck the discovered tool. Operations have an eight-second total timeout, a 128 KiB response limit per request, and service-wide concurrency of two. Each voice session can run one tool at a time with up to 12 attempts. Connection tests have a five-second cooldown per integration. Only the projected readings and operator-written tool descriptions go to OpenAI. Leave the integration disabled if that data should stay local.
