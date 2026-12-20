# PASTO

A self-hosted, single-owner voice assistant for a secondary monitor. Choose OpenAI Realtime over WebRTC or a modular pipeline with Wyoming Whisper, Ollama or an OpenAI-compatible LLM, and Wyoming Piper. Voice defaults to Belgian Dutch. The UI is in English.

![PASTO idle screen at 1920 × 1080](docs/pasto.jpg)

## Run with Docker Compose

From the repository root, create a private local configuration.

```sh
umask 077
cp .env.example .env
```

Set `PASTO_PASSWORD` in `.env` to a unique, randomly generated password of at least 12 characters and at most 72 UTF-8 bytes. The demo and local pipeline can run with an empty `OPENAI_API_KEY`. To enable Realtime, supply a dedicated OpenAI project key with access to the configured model. Keep credentials server-side. [Modular provider setup](docs/voice-providers.md)

```sh
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

Open [localhost](http://localhost:8080) and enter your password. Settings includes sign-out. Use `docker compose down` to stop. After editing the environment, run `docker compose up -d` again to recreate the service. Configuration lives in the host's private environment file. There is no database or volume to initialize.

- **Demo mode** cycles through the voice session states. Use **Preview state** to hold any of the seven states. Listening and Speaking use different simulated speech rhythms. Use **Visualization preview** to display a metric, gauge, battery level, line chart or energy flow with fictional data. The demo needs no microphone, OpenAI key or MCP connection. Exit demo to return to idle.
- Choose a voice provider in **Settings**. **Start Realtime** requests microphone permission and starts a potentially billable WebRTC session. Speak when Listening appears. Speak over Pasto to interrupt, or use Mute to pause outgoing audio.
- **Start pipeline** requests microphone permission for modular voice. Use **Record turn** and **Send turn** to speak. Settings shows the last turn's STT, LLM and TTS times. End session releases the device and clears the transcript in either mode.
- **Default microphone** selects a browser input. Some browsers hide device names until permission has been given. End the current session to change input.
- The upper-right controls toggle the transcript, settings and fullscreen where available. Reduced motion follows the OS and can also be enabled locally. The browser uses a simpler SVG visualization without WebGL 2.

## Development

Use Java 21, Maven 3.9, Node 24 and npm. Set `JAVA_HOME` to a JDK 21 installation. The Spring `local` profile imports the root `.env` as Java properties. Write one unquoted `KEY=value` per line and use `#` for comments. Regular Spring properties, JVM properties and process environment variables are also supported. [Spring Boot externalized configuration](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html)

```sh
cd frontend
npm ci
npm run lint
npm test
npm run build
cd ../backend
mvn clean verify
java -Dspring.profiles.active=local -jar target/pasto-0.1.0.jar
```

The packaged application serves the compiled UI at [localhost:8080](http://localhost:8080). Build the frontend before packaging the jar. For iteration use `mvn -Dspring-boot.run.profiles=local spring-boot:run` in `backend/` and `npm run dev` in `frontend/` in separate terminals. Open [127.0.0.1:5173](http://127.0.0.1:5173). Vite proxies login, logout and API requests to port 8080 with the original host. Use Vite only for local development. Its source assets are public to local clients. Spring protects the packaged UI and API.

In IntelliJ, import the backend Maven module and run **PASTO Backend** from the shared run configurations with JDK 21. The configuration starts from the project root and sets the `local` profile and `PASTO_ENV_FILE=.env`. Existing run configurations that use the `backend/` working directory and `-Dspring.config.import=file:../.env[.properties]` can keep those settings. Resolve relative paths such as `PASTO_MCP_CONFIG` against the working directory, or use an absolute path for both IntelliJ and the terminal.

The CI workflow runs frontend lint, tests and build, the Java verification lifecycle and a multi-stage Docker build. Tests use synthetic inputs and provider fixtures. No paid session or physical microphone is required.

## Configuration

| Environment variable | Default | Purpose |
| --- | --- | --- |
| `PASTO_PASSWORD` | required | Single owner password, hashed with BCrypt on startup. The login form supplies the fixed username `pasto`. |
| `OPENAI_API_KEY` | empty | Server-only API key for OpenAI Realtime. |
| `PASTO_VOICE_PROVIDER` | `realtime` | Initial selection in Settings. Use `pipeline` for the modular provider. |
| `PASTO_MODEL` | `gpt-realtime-2.1` | Realtime speech-to-speech model supported by your project. |
| `PASTO_VOICE` | `marin` | Compatible built-in output voice. |
| `PASTO_INSTRUCTIONS` | [built-in prompt](backend/src/main/resources/application.yml) | Full replacement for Pasto's instructions. Do not put secrets in it. |
| `PASTO_TRANSCRIPTION` | empty | Optional input transcription with the Dutch language hint. Set a model only if it supports conversational WebRTC with server VAD and the `languages` hint. |
| `PASTO_MAX_SECONDS` | 900 | Absolute session limit, 30–3600 seconds. |
| `PASTO_IDLE_SECONDS` | 120 | Inactivity limit, 15–3600 seconds. |
| `PASTO_STARTS_PER_HOUR` | 10 | Rolling hourly start attempts per server, 1–100. Failed negotiations count. |
| `PASTO_PORT` | 8080 | Compose host port or standalone HTTP port. |
| `PASTO_FORWARD_HEADERS` | `none` | Set to `framework` only behind a trusted proxy. |
| `PASTO_BIND` | `127.0.0.1` | Standalone bind address. Inside Docker the service listens on all container interfaces and Compose publishes only on host loopback. |

If your environment still sets `PASTO_TRANSCRIPTION=gpt-transcribe`, clear it and restart Pasto. OpenAI documents that model for committed Realtime turns over WebSocket. The browser's voice conversation and assistant transcripts work with input transcription disabled. [OpenAI Realtime transcription guide](https://developers.openai.com/api/docs/guides/realtime-transcription)

For a failed voice start, look for `OpenAI Realtime operation failed` in the backend logs. The warning identifies the provider operation and includes the HTTP status and request ID when available. OpenAI error messages are summarized using recognized diagnostics, and unfamiliar types and codes are redacted. For transport failures, check the exception class. Use the request ID to correlate the failure with OpenAI support. [OpenAI request debugging](https://developers.openai.com/api/reference/overview/#debugging-requests)

## Private HTTPS deployment

Docker Compose runs on a Docker host with a CPU alone. Use the repository root as the build context and supply private variables through your deployment environment. Docker operators with container inspection access can see environment variables.

1. Keep the service private. The default mapping is suitable for a reverse proxy running on the same host. A containerized proxy can instead share a private Docker network and target `pasto:8080`. A separate proxy host requires an explicitly restricted route and firewall rules. A remote browser cannot reach the default loopback binding.
2. Serve the root path on one dedicated HTTPS origin with a trusted certificate. Proxy all paths, including login, assets and API. Do not cache authenticated responses or record request bodies. Preserve the external Host and replace untrusted forwarded headers with the external scheme, host and port. Set `PASTO_FORWARD_HEADERS=framework` only when direct untrusted access to the backend is blocked. Rate-limit sign-in attempts at the proxy.
3. Realtime needs outbound HTTPS from the server to OpenAI and WebRTC connectivity from the browser to OpenAI. The pipeline needs network access from the server to the configured external providers. Allow streaming API responses through the proxy so pipeline stages appear as they run. Microphone access requires HTTPS or localhost. [Browser microphone permissions](https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia)
4. Sign in, verify the demo, then test a short authorized call with a headset. Check both speech directions, interruption, mute and the browser capture indicator after ending. The authenticated health endpoint is `GET /actuator/health`.

## MCP integrations

Configure optional, read-only MCP readings in a private server-side file. Test connectivity and discover tools from Settings, then approve individual tools in the file. Pasto can show the resulting data next to the orb during a conversation. [Integration setup and Home Assistant example](docs/mcp.md)

## Architecture and privacy

- Spring Boot 3.5.16 serves the Vite build, form authentication, session cookies, CSRF protection, same-origin checks, security headers and health. Only the sign-in page and its assets are public. The session cookie is HTTP-only and SameSite Strict. The sign-in session expires after 12 hours of HTTP inactivity. Logout or HTTP session expiry also ends the voice call owned by that session. Sign-in accepts a burst of five attempts and replenishes one attempt every 12 seconds across the server.
- `GET /api/config` returns the CSRF token, model and voice names, limits, and configuration status for each provider. Connection tests are explicit in Settings.
- After an explicit start, the browser creates a WebRTC audio track and data channel. It posts an SDP offer of at most 64 KiB to `/api/sessions/{uuid}` with the CSRF header. The server reserves the single active slot, creates a [30-second client secret](https://developers.openai.com/api/reference/resources/realtime/subresources/client_secrets/methods/create/) and immediately redeems it at [Realtime calls](https://developers.openai.com/api/reference/resources/realtime/subresources/calls/methods/create/). The browser receives the SDP answer only. The server retains the provider call ID for [hangup](https://developers.openai.com/api/reference/resources/realtime/subresources/calls/methods/hangup/).
- The browser sends empty authenticated POSTs to the session's `/activity` path during speech and playback, and `/end` on termination. The server checks expiry once a second. Both ends enforce time limits. The client closes media tracks, the data channel, peer and AudioContext on cancellation, failure, navigation or end.
- [Realtime events](https://developers.openai.com/api/docs/guides/realtime-conversations) drive turn state. Server VAD handles interruptions. Playback buffer events distinguish generated audio from audio still playing. Web Audio analysers feed input and output amplitudes into the particle shader. The renderer caps frame requests and pauses idle rendering in hidden tabs.
- `VoiceProvider` isolates the Java provider adapter. On the frontend `Session` and `SessionEvents` separate WebRTC from the UI. The visualization consumes only phase, motion preferences, demo status and levels. A different transport or provider can implement these boundaries.
- Audio goes to OpenAI during Realtime calls. The modular pipeline sends microphone audio to the configured Whisper server, text to the selected LLM, and reply text to the Piper server. The optional overlay shows up to 40 recent transcript entries held in browser memory. Closing the overlay hides text. Ending a call clears it. Realtime transcription can incur charges even with the overlay closed. App logs omit credentials, transcripts and audio. The only persisted UI preference is reduced motion.

## Limitations

This version is for one trusted owner and one server process. Session state, login sessions and rate limits reset on restart. Activity reporting relies on the browser. Background throttling or network interruptions can end a call. Provider hangup is best effort if connectivity fails. Use separate provider-side usage controls and monitor costs. Local session limits do not guarantee a monetary cap.

Model availability, transcription quality, latency and network reachability depend on the selected providers and browser. Failed sessions require manual restart. Home Assistant support reads approved numeric sensor data. Device actions, persistent memory, calendar, notifications, wake word, and private knowledge are outside the current scope. Local inference runs on the configured services. [Modular pipeline limits](docs/voice-providers.md#limits)

## License

[MIT](LICENSE)
