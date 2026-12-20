package be.pasto;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"PASTO_PASSWORD=only-for-local-tests", "OPENAI_API_KEY=",
        "PASTO_VOICE_PROVIDER=pipeline", "PASTO_STT_ENDPOINT=tcp://whisper.invalid:10300",
        "PASTO_TTS_ENDPOINT=tcp://piper.invalid:10200", "PASTO_LLM_ENDPOINT=https://llm.invalid",
        "PASTO_LLM_MODEL=fixture", "PASTO_LLM_API_KEY=fixture-credential"})
@AutoConfigureMockMvc
class SecurityTest {
    private static final String PATH = "/api/sessions/aa7c43ed-ed4a-4081-a4dd-175ed4d3e2d6";
    private static final String SDP = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n";
    @Autowired MockMvc mvc;
    @MockitoBean VoiceProvider provider;
    @MockitoBean WyomingSpeech speech;
    @MockitoBean PipelineChat chat;
    @Autowired VoiceSessions sessions;

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/").accept("text/html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/api/config")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/integrations")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health").accept("application/json")).andExpect(status().isUnauthorized());
        mvc.perform(post(PATH).with(csrf()).contentType("application/sdp").content(SDP))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void rejectsCrossOriginAndMissingCsrf() throws Exception {
        mvc.perform(post(PATH).contentType("application/sdp").content(SDP)).andExpect(status().isForbidden());
        mvc.perform(post(PATH).header("Origin", "https://example.org").with(csrf())
                .contentType("application/sdp").content(SDP)).andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser
    void logoutEndsOnlyTheOwningVoiceSessionAndToolApiRequiresIt() throws Exception {
        var owner = new MockHttpSession();
        var other = new MockHttpSession();
        org.mockito.Mockito.when(provider.configured()).thenReturn(true);
        org.mockito.Mockito.when(provider.connect(SDP)).thenReturn(new VoiceProvider.Call("call-logout-test", "answer"));
        var id = java.util.UUID.randomUUID();
        try {
            sessions.start(id, SDP, owner);
            mvc.perform(post("/api/sessions/{id}/tools/not_allowed", id).session(owner))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/api/sessions/{id}/tools/not_allowed", id).with(csrf()).session(other))
                    .andExpect(status().isGone());
            mvc.perform(post("/api/sessions/{id}/tools/not_allowed", id).with(csrf()).session(owner))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/logout").with(csrf()).session(other)).andExpect(status().is3xxRedirection());
            org.mockito.Mockito.verify(provider, org.mockito.Mockito.never()).hangUp("call-logout-test");
            mvc.perform(post("/logout").with(csrf()).session(owner)).andExpect(status().is3xxRedirection());
            org.mockito.Mockito.verify(provider).hangUp("call-logout-test");
        } finally {
            sessions.shutdown();
        }
    }

    @Test
    void throttlesValidCsrfLoginAttemptsWithoutTrustingClientAddresses() throws Exception {
        for (int attempt = 0; attempt < 5; attempt++) {
            mvc.perform(post("/login").servletPath("/login").with(csrf())
                    .param("username", "pasto").param("password", "incorrect"))
                    .andExpect(status().is3xxRedirection());
        }
        mvc.perform(post("/login").servletPath("/login").with(csrf())
                .header("X-Forwarded-For", "192.0.2.10").param("username", "pasto").param("password", "incorrect"))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
    }

    @Test
    @WithMockUser
    void validatesOfferBeforeCheckingProvider() throws Exception {
        mvc.perform(get("/api/config")).andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.csrf").isNotEmpty()).andExpect(jsonPath("$.instructions").doesNotExist());
        mvc.perform(post(PATH).with(csrf()).contentType("application/sdp").content("bad"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(PATH).with(csrf()).contentType("application/sdp").content("a".repeat(65537)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(post(PATH).with(csrf()).contentType("application/sdp").content(SDP))
                .andExpect(status().isServiceUnavailable());
    }

    @ParameterizedTest
    @CsvSource({"CREDENTIALS, 502, provider_credentials", "TIMEOUT, 504, provider_timeout"})
    @WithMockUser
    void returnsOnlyAnApplicationErrorCodeForProviderFailures(VoiceProvider.FailureReason reason, int statusCode,
                                                              String code) throws Exception {
        org.mockito.Mockito.when(provider.configured()).thenReturn(true);
        org.mockito.Mockito.when(provider.connect(SDP)).thenThrow(new VoiceProvider.Failure(reason));

        mvc.perform(post("/api/sessions/{id}", UUID.randomUUID()).with(csrf())
                        .contentType("application/sdp").accept("application/sdp").content(SDP))
                .andExpect(status().is(statusCode))
                .andExpect(content().contentType("application/json"))
                .andExpect(content().json("{\"code\":\"" + code + "\"}", JsonCompareMode.STRICT));
    }

    @Test
    @WithMockUser
    void returnsSdpWithoutIncludingItInMvcDebugLogs() throws Exception {
        var answer = "v=0\r\ns=private-sdp-answer\r\n";
        org.mockito.Mockito.when(provider.configured()).thenReturn(true);
        org.mockito.Mockito.when(provider.connect(SDP)).thenReturn(new VoiceProvider.Call("call-test", answer));
        var logger = (Logger) LoggerFactory.getLogger("org.springframework.web.servlet.mvc.method.annotation");
        var originalLevel = logger.getLevel();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        logger.setLevel(Level.DEBUG);
        logger.addAppender(logs);
        try {
            mvc.perform(post("/api/sessions/{id}", UUID.randomUUID()).with(csrf())
                            .contentType("application/sdp").accept("application/sdp").content(SDP))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("application/sdp"))
                    .andExpect(content().string(answer));
            assertThat(logs.list).allSatisfy(event -> assertThat(event.getFormattedMessage()).doesNotContain("private-sdp-answer"));
        } finally {
            logger.detachAppender(logs);
            logger.setLevel(originalLevel);
            logs.stop();
            sessions.shutdown();
        }
    }

    @Test
    @WithMockUser
    void pipelineUsesTheSharedSlotAndOnlyTheOwningSessionCanSendAudio() throws Exception {
        var id = UUID.randomUUID();
        var owner = new MockHttpSession();
        var other = new MockHttpSession();
        var json = new ObjectMapper();
        when(provider.configured()).thenReturn(true);
        when(speech.transcribe(any(byte[].class))).thenReturn("Goeiemorgen");
        when(chat.message(anyString(), anyString())).thenReturn(json.createObjectNode());
        when(chat.complete(anyList(), anyList())).thenReturn(new PipelineChat.Reply(json.createObjectNode(), "Dag!", List.of()));
        when(speech.synthesize("Dag!")).thenReturn(new byte[]{1, 2});
        var audio = new byte[]{1, 0, 2, 0};
        String root = "/api/sessions/" + id;
        try {
            mvc.perform(post(root + "/pipeline").session(owner).with(csrf())).andExpect(status().isNoContent());
            mvc.perform(post("/api/sessions/{id}", UUID.randomUUID()).session(owner).with(csrf())
                    .contentType("application/sdp").content(SDP)).andExpect(status().isConflict());
            mvc.perform(post(root + "/turns").session(other).with(csrf())
                    .contentType("application/octet-stream").content(audio)).andExpect(status().isGone());
            mvc.perform(post(root + "/turns").session(owner)
                    .contentType("application/octet-stream").content(audio)).andExpect(status().isForbidden());
            var turn = mvc.perform(post(root + "/turns").session(owner).with(csrf())
                    .contentType("application/octet-stream").content(audio))
                    .andExpect(status().isOk()).andExpect(content().contentType("application/x-ndjson"))
                    .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            var types = new ArrayList<String>();
            for (var line : turn.lines().toList()) types.add(json.readTree(line).path("type").asText());
            assertThat(types)
                    .containsExactly("stage", "timing", "transcript", "stage", "timing", "reply", "stage", "timing", "audio");
            assertThat(turn).contains("Goeiemorgen", "Dag!", "AQI=");
            verify(provider, never()).connect(anyString());
        } finally {
            sessions.shutdown();
        }
    }

    @Test
    @WithMockUser
    void providerConfigurationAndTestsExposeNoEndpointsOrCredentials() throws Exception {
        mvc.perform(get("/api/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultProvider").value("pipeline"))
                .andExpect(jsonPath("$.pipeline.configured").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("fixture-credential"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("llm.invalid"))));
        mvc.perform(post("/api/providers/STT/test")).andExpect(status().isForbidden());
        mvc.perform(post("/api/providers/STT/test").with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connected").value(true));
        verify(speech).testStt();
        mvc.perform(post("/api/providers/STT/test").with(csrf())).andExpect(status().isTooManyRequests());
    }
}
