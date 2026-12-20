package be.pasto;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"PASTO_PASSWORD=only-for-local-tests", "OPENAI_API_KEY="})
@AutoConfigureMockMvc
class SecurityTest {
    private static final String PATH = "/api/sessions/aa7c43ed-ed4a-4081-a4dd-175ed4d3e2d6";
    private static final String SDP = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\nm=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n";
    @Autowired MockMvc mvc;
    @MockitoBean VoiceProvider provider;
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
}
