package be.pasto;

import java.net.URI;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiRealtimeTest {
    @Test
    void redeemsShortLivedSecretAndKeepsCallControlServerSide() {
        var builder = RestClient.builder().baseUrl("https://api.openai.com/v1/realtime");
        var server = MockRestServiceServer.bindTo(builder).build();
        var provider = new OpenAiRealtime(builder.build(),
                new VoiceSettings("model", "marin", "gpt-transcribe", "prompt", 30, 20, 2), org.mockito.Mockito.mock(McpService.class), "permanent");
        server.expect(requestTo("https://api.openai.com/v1/realtime/client_secrets"))
                .andExpect(header("Authorization", "Bearer permanent"))
                .andExpect(jsonPath("$.expires_after.seconds").value(30))
                .andExpect(jsonPath("$.session.audio.input.turn_detection.interrupt_response").value(true))
                .andExpect(jsonPath("$.session.audio.output.voice").value("marin"))
                .andRespond(withSuccess("{\"value\":\"temporary\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.openai.com/v1/realtime/calls"))
                .andExpect(header("Authorization", "Bearer temporary"))
                .andExpect(content().string("offer"))
                .andRespond(withStatus(HttpStatus.CREATED).location(URI.create("/v1/realtime/calls/rtc_test"))
                        .contentType(MediaType.parseMediaType("application/sdp")).body("v=0\r\nanswer"));
        server.expect(requestTo("https://api.openai.com/v1/realtime/calls/rtc_test/hangup"))
                .andExpect(header("Authorization", "Bearer permanent")).andRespond(withSuccess());
        var call = provider.connect("offer");
        assertThat(call.answer()).isEqualTo("v=0\r\nanswer");
        provider.hangUp(call.id());
        server.verify();
    }
}
