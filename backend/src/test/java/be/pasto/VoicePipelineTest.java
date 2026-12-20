package be.pasto;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class VoicePipelineTest {
    private final ObjectMapper json = new ObjectMapper();
    private final WyomingSpeech speech = mock(WyomingSpeech.class);
    private final PipelineChat chat = mock(PipelineChat.class);
    private final McpService integrations = mock(McpService.class);
    private final PipelineSettings settings = new PipelineSettings(
            new PipelineSettings.Whisper("tcp://localhost:10300", "", "nl", Duration.ofSeconds(1)),
            new PipelineSettings.Llm(PipelineSettings.LlmProvider.OLLAMA, "http://localhost:11434", "model", "", Duration.ofSeconds(1)),
            new PipelineSettings.Piper("tcp://localhost:10200", "", "", Duration.ofSeconds(1)));
    private final VoicePipeline pipeline = new VoicePipeline(speech, chat, integrations,
            new VoiceSettings("realtime", "marin", "", "Speak Belgian Dutch.", 900, 120, 10), settings);
    private final byte[] pcm = {1, 0, 2, 0};
    private final byte[] wav = {3, 4};
    private final PipelineConversation conversation = new PipelineConversation();
    private final List<VoicePipeline.Event> events = new ArrayList<>();

    private void stubMessages() {
        when(chat.message(anyString(), anyString())).thenAnswer(invocation -> json.createObjectNode()
                .put("role", invocation.<String>getArgument(0)).put("content", invocation.<String>getArgument(1)));
    }

    @Test
    void reportsEachStageAndKeepsRecentTurnsWithApprovedToolVisualization() throws Exception {
        stubMessages();
        var view = new Visualization.Metric("Solar", 12, "W");
        var call = new PipelineChat.ToolCall("solar", "call1");
        var assistant = json.createObjectNode().put("role", "assistant");
        var samples = new ArrayList<List<ObjectNode>>();
        when(integrations.realtimeTools()).thenReturn(List.of(Map.of(
                "name", "solar", "description", "Read solar power", "parameters", Map.of("type", "object"))));
        when(speech.transcribe(pcm)).thenReturn("Hoeveel zonne-energie?");
        when(chat.complete(anyList(), anyList())).thenAnswer(invocation -> {
            samples.add(List.copyOf(invocation.getArgument(0)));
            return samples.size() == 1
                    ? new PipelineChat.Reply(assistant, "", List.of(call))
                    : new PipelineChat.Reply(assistant, "Twaalf watt.", List.of());
        });
        when(chat.toolResult(eq(call), anyMap())).thenReturn(json.createObjectNode().put("role", "tool"));
        when(speech.synthesize("Twaalf watt.")).thenReturn(wav);
        var aliases = new ArrayList<String>();

        pipeline.turn(conversation, pcm, alias -> {
            aliases.add(alias);
            return new McpService.ToolResult(Map.of("power", 12), view);
        }, events::add);

        assertThat(aliases).containsExactly("solar");
        assertThat(events).extracting(VoicePipeline.Event::type)
                .containsExactly("stage", "timing", "transcript", "stage", "timing", "reply", "stage", "timing", "audio");
        assertThat(events.stream().filter(event -> "timing".equals(event.type())))
                .extracting(VoicePipeline.Event::stage).containsExactly(VoicePipeline.Stage.STT, VoicePipeline.Stage.LLM, VoicePipeline.Stage.TTS);
        assertThat(events.stream().filter(event -> "timing".equals(event.type()))).allSatisfy(event -> assertThat(event.millis()).isNotNegative());
        assertThat(events.get(5).visualization()).isEqualTo(view);
        assertThat(events.getLast().audio()).containsExactly(wav);
        assertThat(samples.getFirst().getFirst().path("content").asText()).contains("Belgian Dutch");
        assertThat(samples.get(1)).extracting(node -> node.path("role").asText())
                .containsExactly("system", "user", "assistant", "tool");

        pipeline.turn(conversation, pcm, alias -> { throw new AssertionError(alias); }, event -> {});
        assertThat(samples.get(2)).extracting(node -> node.path("role").asText())
                .containsExactly("system", "user", "assistant", "user");
    }

    @Test
    void stopsOnSttFailureWithoutCallingAnLlmOrTts() throws Exception {
        when(speech.transcribe(pcm)).thenThrow(new PipelineFailure(PipelineFailure.Reason.TIMEOUT));
        pipeline.turn(conversation, pcm, alias -> { throw new AssertionError(alias); }, events::add);

        assertThat(events).extracting(VoicePipeline.Event::type).containsExactly("stage", "error");
        assertThat(events.getLast().code()).isEqualTo(PipelineFailure.Reason.TIMEOUT);
        assertThat(events.getLast().millis()).isNotNegative();
        verifyNoInteractions(chat);
        verify(speech, never()).synthesize(anyString());
    }

    @Test
    void returnsAnEmptyTurnWithoutGeneratingAReply() throws Exception {
        when(speech.transcribe(pcm)).thenReturn("");
        pipeline.turn(conversation, pcm, alias -> { throw new AssertionError(alias); }, events::add);
        assertThat(events).extracting(VoicePipeline.Event::type).containsExactly("stage", "timing", "empty");
        verifyNoInteractions(chat);
    }

    @Test
    void closingConversationInterruptsInflightProviderWorkAndClearsHistory() throws Exception {
        var running = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var reason = new AtomicReference<PipelineFailure.Reason>();
        conversation.remember(json.createObjectNode(), json.createObjectNode());
        var caller = Thread.startVirtualThread(() -> {
            try {
                conversation.run(Duration.ofSeconds(5), () -> {
                    running.countDown();
                    try {
                        Thread.sleep(Duration.ofSeconds(10));
                    } catch (InterruptedException stopped) {
                        interrupted.countDown();
                    }
                    return null;
                });
            } catch (PipelineFailure failure) {
                reason.set(failure.reason());
            }
        });
        try {
            assertThat(running.await(2, TimeUnit.SECONDS)).isTrue();
            conversation.close();
            assertThat(interrupted.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(caller.join(Duration.ofSeconds(2))).isTrue();
            assertThat(reason.get()).isEqualTo(PipelineFailure.Reason.CANCELLED);
            assertThat(conversation.history()).isEmpty();
        } finally {
            conversation.close();
        }
    }
}
