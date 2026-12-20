# Voice providers

Choose **OpenAI Realtime** or **Modular pipeline** in Settings. Set `PASTO_VOICE_PROVIDER` to `realtime` or `pipeline` for the default when the page loads. The Settings selection applies to the current page. Provider failures end the affected session. PASTO sends requests only to the selected provider and its configured endpoints.

**OpenAI Realtime** uses the existing OpenAI key, speech model, voice and WebRTC conversation. See the [Realtime configuration](../README.md#configuration).

**Modular pipeline** takes a recorded turn from the browser, transcribes it with Wyoming Whisper, generates a reply with the selected LLM, and synthesizes the reply with Wyoming Piper. Configure each service from the PASTO server or its container. The standard Compose file runs only PASTO and requires no GPU.

## Local pipeline

Enter the addresses of services you already operate. These example addresses are placeholders.

```dotenv
PASTO_VOICE_PROVIDER=pipeline
PASTO_STT_ENDPOINT=tcp://whisper.example.lan:10300
PASTO_STT_LANGUAGE=nl
PASTO_LLM_PROVIDER=ollama
PASTO_LLM_ENDPOINT=http://ollama.example.lan:11434
PASTO_LLM_MODEL=qwen3:8b
PASTO_TTS_ENDPOINT=tcp://piper.example.lan:10200
```

Choose an installed multilingual Ollama model. Choose a Belgian Dutch voice on the existing Piper server. Its default voice is used when `PASTO_TTS_VOICE` is empty. To select a voice explicitly, use its existing Wyoming name, for example `nl_BE-nathalie-medium`. Some Piper deployments fetch weights for unavailable catalog voices, so use a voice already present on your server. [Wyoming protocol](https://github.com/OHF-Voice/wyoming) · [Belgian Dutch Piper voice](https://huggingface.co/rhasspy/piper-voices/blob/main/nl/nl_BE/nathalie/medium/MODEL_CARD)

## Hybrid pipeline

Keep the Whisper and Piper endpoints from the local example. Replace the three LLM settings and set a server-side credential if the endpoint requires one.

```dotenv
PASTO_LLM_PROVIDER=openai-compatible
PASTO_LLM_ENDPOINT=https://llm.example.com/v1
PASTO_LLM_MODEL=your-chat-model
PASTO_LLM_API_KEY=
```

Use the API base URL up to and including its version prefix. PASTO appends `/chat/completions` for replies and `/models/{model}` for connection tests. The endpoint must support non-streaming Chat Completions with a `max_completion_tokens` limit. With MCP integrations, choose a model and API that support function tools and tool-result messages. Keep the compatibility key in private server configuration. Any remote LLM receives the transcript, recent conversation text and approved tool readings needed for the reply. Audio goes to the configured speech services. [OpenAI Chat Completions](https://developers.openai.com/api/reference/resources/chat) · [Ollama Chat API](https://docs.ollama.com/api/chat)

## Pipeline configuration

| Variable | Default | Purpose |
| --- | --- | --- |
| `PASTO_STT_ENDPOINT` | empty | Wyoming Whisper address, `tcp://host:port`. |
| `PASTO_STT_MODEL` | empty | Model name to send to Whisper. Empty uses the server selection. Some Wyoming Whisper servers run a single fixed model. |
| `PASTO_STT_LANGUAGE` | `nl` | Dutch language hint. An empty value leaves language selection to Whisper. |
| `PASTO_STT_TIMEOUT` | `20s` | Deadline for a transcription or connection test. |
| `PASTO_LLM_PROVIDER` | `ollama` | `ollama` or `openai-compatible`. |
| `PASTO_LLM_ENDPOINT` | empty | HTTP(S) base URL. Ollama uses the server root. OpenAI-compatible APIs typically include `/v1`. |
| `PASTO_LLM_MODEL` | empty | Model name configured on the chosen endpoint. |
| `PASTO_LLM_API_KEY` | empty | Optional bearer credential for the chosen endpoint. |
| `PASTO_LLM_TIMEOUT` | `60s` | Deadline for the language-model stage, including any MCP calls, or its connection test. |
| `PASTO_TTS_ENDPOINT` | empty | Wyoming Piper address, `tcp://host:port`. |
| `PASTO_TTS_VOICE` | empty | Existing Piper voice name. Empty uses the server default. |
| `PASTO_TTS_SPEAKER` | empty | Optional speaker name for a voice with multiple speakers. |
| `PASTO_TTS_TIMEOUT` | `20s` | Deadline for synthesis or a connection test. |

Timeouts accept Spring duration values from `100ms` to `2m`. Configure changes in `.env` for Compose or the development profile, or use Spring Boot external configuration with equivalent `pasto.pipeline.*` properties. Reload the server after changing them. For a service on the Docker host, use an address reachable from the container. Container loopback reaches PASTO's own container. Wyoming TCP carries unencrypted audio and text. Keep its ports on a trusted network.

## Testing and timing

Use **Test** beside a configured provider in Settings. Whisper and Piper check Wyoming service metadata. Ollama checks the configured model with `/api/show`. OpenAI-compatible endpoints use the model lookup. Realtime checks whether OpenAI will issue a short-lived client secret. Tests use no microphone audio and make no generation or synthesis request. A successful test confirms the relevant metadata or credential exchange. Exercise a full turn to check inference, playback and, where applicable, tool calling.

The orb listens while recording, thinks while the server is processing STT, LLM and TTS, and speaks while the browser is playing the reply. Settings reports the last turn's separate stage durations. The same timings appear in the backend logs as `stage` and `durationMs`. The timings include provider network and processing time. Browser recording, upload, download and playback are outside those measurements. For a reverse proxy, allow response streaming and a read timeout that accommodates the longest configured provider stage.

## Limits

- Pipeline turns are press-to-record and press-to-send, with automatic submission at 20 seconds. Speech recognition, text generation and synthesis run in sequence. For hands-free conversation and voice interruption during playback, use Realtime.
- Capture needs HTTPS or localhost and a browser with Web Audio and AudioWorklet. Wyoming Whisper receives 16 kHz, 16-bit mono PCM. Piper replies must be 16-bit PCM with a fixed format per reply. PASTO buffers up to 4 MiB of reply audio before playback.
- The pipeline retains up to eight recent turns in memory for the active session. When the session ends, PASTO clears its local conversation buffers. External providers have their own retention policies.
- Both providers share the single active voice slot, duration and inactivity limits, and MCP call limits. Approved MCP tools still use fixed arguments and produce the same numeric visualizations.
