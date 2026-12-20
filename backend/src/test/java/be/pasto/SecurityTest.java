package be.pasto;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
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

    @Test
    void requiresAuthentication() throws Exception {
        mvc.perform(get("/").accept("text/html")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/api/config")).andExpect(status().isUnauthorized());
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
