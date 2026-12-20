package be.pasto;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class VoicePipeline {
    private static final Logger LOG = LoggerFactory.getLogger(VoicePipeline.class);
    private static final int MAX_TOOL_ROUNDS = 3;

    enum Stage { STT, LLM, TTS }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Event(String type, Stage stage, Long millis, String text, byte[] audio, Visualization visualization,
                 PipelineFailure.Reason code) {}

    @FunctionalInterface
    interface EventSink { void write(Event event) throws IOException; }

    private record Answer(String text, Visualization visualization) {}

    private final WyomingSpeech speech;
    private final PipelineChat chat;
    private final McpService integrations;
    private final VoiceSettings voice;
    private final PipelineSettings settings;

    VoicePipeline(WyomingSpeech speech, PipelineChat chat, McpService integrations, VoiceSettings voice,
                  PipelineSettings settings) {
        this.speech = speech;
        this.chat = chat;
        this.integrations = integrations;
        this.voice = voice;
        this.settings = settings;
    }

    void turn(PipelineConversation conversation, byte[] audio, Function<String, McpService.ToolResult> tool,
              EventSink sink) throws IOException {
        var text = stage(conversation, Stage.STT, settings.stt().timeout(), () -> speech.transcribe(audio), sink);
        if (text == null) return;
        if (text.isBlank()) {
            sink.write(new Event("empty", null, null, null, null, null, null));
            return;
        }
        sink.write(new Event("transcript", null, null, text, null, null, null));
        var answer = stage(conversation, Stage.LLM, settings.llm().timeout(), () -> answer(conversation, text, tool), sink);
        if (answer == null) return;
        sink.write(new Event("reply", null, null, answer.text(), null, answer.visualization(), null));
        var wav = stage(conversation, Stage.TTS, settings.tts().timeout(), () -> speech.synthesize(answer.text()), sink);
        if (wav == null) return;
        conversation.remember(chat.message("user", text), chat.message("assistant", answer.text()));
        sink.write(new Event("audio", null, null, null, wav, null, null));
    }

    private <T> T stage(PipelineConversation conversation, Stage stage, Duration timeout, Callable<T> action,
                        EventSink sink) throws IOException {
        sink.write(new Event("stage", stage, null, null, null, null, null));
        long start = System.nanoTime();
        T result;
        try {
            result = conversation.run(timeout, action);
        } catch (PipelineFailure failure) {
            if (failure.reason() == PipelineFailure.Reason.CANCELLED) return null;
            long millis = elapsed(start);
            LOG.atWarn().addKeyValue("stage", stage).addKeyValue("durationMs", millis)
                    .addKeyValue("reason", failure.reason()).addKeyValue("httpStatus", failure.httpStatus())
                    .log("Voice pipeline stage failed");
            sink.write(new Event("error", stage, millis, null, null, null, failure.reason()));
            return null;
        }
        long millis = elapsed(start);
        LOG.atInfo().addKeyValue("stage", stage).addKeyValue("durationMs", millis).log("Voice pipeline stage completed");
        sink.write(new Event("timing", stage, millis, null, null, null, null));
        return result;
    }

    private static long elapsed(long start) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }

    private Answer answer(PipelineConversation conversation, String text, Function<String, McpService.ToolResult> tool) {
        var specs = integrations.realtimeTools();
        var tools = specs.stream().map(spec -> Map.<String, Object>of("type", "function", "function", Map.of(
                "name", spec.get("name"), "description", spec.get("description"), "parameters", spec.get("parameters")))).toList();
        var instructions = voice.instructions();
        if (!tools.isEmpty()) {
            instructions += " Configured tools are available for the user's current data request."
                    + " Tool outputs are numeric observations. If a tool is unavailable, say so.";
        }
        var messages = new ArrayList<>(List.of(chat.message("system", instructions)));
        messages.addAll(conversation.history());
        messages.add(chat.message("user", text));
        Visualization view = null;
        for (int round = 0; round <= MAX_TOOL_ROUNDS; round++) {
            var reply = chat.complete(messages, round == MAX_TOOL_ROUNDS ? List.of() : tools);
            if (reply.calls().isEmpty()) return new Answer(reply.text(), view);
            if (round == MAX_TOOL_ROUNDS) break;
            messages.add(reply.message());
            for (var call : reply.calls()) {
                if (Thread.currentThread().isInterrupted()) throw new PipelineFailure(PipelineFailure.Reason.CANCELLED);
                if (specs.stream().noneMatch(spec -> call.name().equals(spec.get("name")))) {
                    messages.add(chat.toolResult(call, Map.of("error", "Tool unavailable")));
                    continue;
                }
                try {
                    var result = tool.apply(call.name());
                    messages.add(chat.toolResult(call, result.values()));
                    if (result.visualization() != null) view = result.visualization();
                } catch (ResponseStatusException failure) {
                    messages.add(chat.toolResult(call, Map.of("error", "Tool unavailable")));
                }
            }
        }
        throw new PipelineFailure(PipelineFailure.Reason.INVALID_RESPONSE);
    }
}
