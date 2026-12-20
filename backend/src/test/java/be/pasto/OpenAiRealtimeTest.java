package be.pasto;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class OpenAiRealtimeTest {
    private static final String BASE = "https://api.openai.com/v1/realtime";
    private static final String OFFER = "v=0\r\nm=audio private-sdp";
    private static final String KEY = "sk-private-permanent";
    private static final String SECRET = "ek_private_temporary";

    private final RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final ObjectMapper json = new ObjectMapper();
    private final Logger logger = (Logger) LoggerFactory.getLogger(OpenAiRealtime.class);
    private final ListAppender<ILoggingEvent> warnings = new ListAppender<>();

    @BeforeEach
    void captureWarnings() {
        warnings.start();
        logger.addAppender(warnings);
    }

    @AfterEach
    void stopCapturingWarnings() {
        logger.detachAppender(warnings);
        warnings.stop();
    }

    private OpenAiRealtime provider(String transcription) {
        return new OpenAiRealtime(builder.build(), json,
                new VoiceSettings("model", "marin", transcription, "private instructions", 30, 20, 2),
                mock(McpService.class), KEY);
    }

    private void expectSecret() {
        server.expect(requestTo(BASE + "/client_secrets"))
                .andExpect(header("Authorization", "Bearer " + KEY))
                .andExpect(jsonPath("$.expires_after.seconds").value(30))
                .andExpect(jsonPath("$.session.audio.input.turn_detection.interrupt_response").value(true))
                .andExpect(jsonPath("$.session.audio.input.transcription").doesNotExist())
                .andExpect(jsonPath("$.session.audio.output.voice").value("marin"))
                .andRespond(withSuccess("{\"value\":\"" + SECRET + "\"}", MediaType.APPLICATION_JSON));
    }

    private Map<String, Object> warningFields() {
        assertThat(warnings.list).hasSize(1);
        var warning = warnings.list.getFirst();
        assertThat(warning.getThrowableProxy()).isNull();
        return warning.getKeyValuePairs().stream().filter(pair -> pair.value != null)
                .collect(Collectors.toMap(pair -> pair.key, pair -> pair.value));
    }

    @Test
    void redeemsShortLivedSecretAndKeepsCallControlServerSide() {
        var provider = provider("");
        expectSecret();
        server.expect(requestTo(BASE + "/calls"))
                .andExpect(header("Authorization", "Bearer " + SECRET))
                .andExpect(content().contentType("application/sdp"))
                .andExpect(content().string(OFFER))
                .andRespond(withStatus(HttpStatus.CREATED).location(URI.create("/v1/realtime/calls/rtc_test"))
                        .contentType(MediaType.parseMediaType("application/sdp")).body("v=0\r\nanswer"));
        server.expect(requestTo(BASE + "/calls/rtc_test/hangup"))
                .andExpect(header("Authorization", "Bearer " + KEY)).andRespond(withSuccess());
        var clientLogger = (Logger) LoggerFactory.getLogger("org.springframework.web.client.DefaultRestClient");
        var originalLevel = clientLogger.getLevel();
        clientLogger.setLevel(Level.DEBUG);
        clientLogger.addAppender(warnings);
        try {
            var call = provider.connect(OFFER);
            assertThat(call.answer()).isEqualTo("v=0\r\nanswer");
            provider.hangUp(call.id());
            assertThat(warnings.list).allSatisfy(event ->
                    assertThat(event.getFormattedMessage()).doesNotContain(KEY, SECRET, "private-sdp", "private instructions"));
        } finally {
            clientLogger.detachAppender(warnings);
            clientLogger.setLevel(originalLevel);
        }
        server.verify();
    }

    @Test
    void logsClientSecretRejectionWithSafeConfigurationDetails() throws Exception {
        var provider = provider("configured-model");
        var body = json.writeValueAsString(Map.of("error", Map.of(
                "type", "invalid_request_error", "code", "unknown_parameter",
                "param", "session.audio.input.transcription.languages",
                "message", "Unknown parameter. " + KEY + " " + SECRET + " " + OFFER
                        + " audio-base64 private conversation private instructions")));
        server.expect(requestTo(BASE + "/client_secrets"))
                .andExpect(jsonPath("$.session.audio.input.transcription.model").value("configured-model"))
                .andRespond(withBadRequest().body(body).contentType(MediaType.APPLICATION_JSON)
                        .header("X-Request-Id", "req_config123"));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.CONFIGURATION);
        assertThat(failure).hasNoCause();
        var fields = warningFields();
        assertThat(fields.get("providerOperation").toString()).isEqualTo("CREATE_CLIENT_SECRET");
        assertThat(fields).containsEntry("httpStatus", 400).containsEntry("openAiRequestId", "req_config123")
                .containsEntry("openAiErrorType", "invalid_request_error").containsEntry("openAiErrorCode", "unknown_parameter")
                .containsEntry("openAiErrorMessage", "Unknown parameter. Parameter: session.audio.input.transcription.languages");
        assertThat(fields.toString()).doesNotContain(KEY, SECRET, "private-sdp", "audio-base64",
                "private conversation", "private instructions");
        server.verify();
    }

    @Test
    void distinguishesQuotaFromRateLimitingDuringCallCreation() {
        var provider = provider("");
        expectSecret();
        server.expect(requestTo(BASE + "/calls")).andRespond(withTooManyRequests()
                .contentType(MediaType.APPLICATION_JSON).header("x-request-id", "req_quota123")
                .body("""
                        {"error":{"type":"insufficient_quota","code":"credit_balance_exhausted","message":"Check billing."}}
                        """));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.QUOTA);
        var fields = warningFields();
        assertThat(fields.get("providerOperation").toString()).isEqualTo("CREATE_CALL");
        assertThat(fields).containsEntry("httpStatus", 429).containsEntry("openAiRequestId", "req_quota123")
                .containsEntry("openAiErrorCode", "credit_balance_exhausted");
        server.verify();
    }

    @Test
    void recognizesAnSdpRejectionWithoutLoggingTheOffer() throws Exception {
        var provider = provider("");
        expectSecret();
        var body = json.writeValueAsString(Map.of("error", Map.of(
                "type", "invalid_request_error", "message", "Failed to parse SDP: " + OFFER)));
        server.expect(requestTo(BASE + "/calls")).andRespond(withBadRequest().body(body));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.OFFER_REJECTED);
        assertThat(warningFields()).containsEntry("openAiErrorMessage", "OpenAI could not use the SDP offer.");
        server.verify();
    }

    @Test
    void redactsUnrecognizedErrorTextAndIdentifiers() throws Exception {
        var provider = provider("");
        var body = json.writeValueAsString(Map.of("error", Map.of(
                "type", KEY, "code", SECRET, "param", "private_instructions", "message", "private conversation")));
        server.expect(requestTo(BASE + "/client_secrets")).andRespond(withUnauthorizedRequest()
                .contentType(MediaType.APPLICATION_JSON).body(body).header("x-request-id", SECRET));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.CREDENTIALS);
        assertThat(warningFields()).containsEntry("httpStatus", 401)
                .containsEntry("openAiErrorType", "[redacted]").containsEntry("openAiErrorCode", "[redacted]")
                .containsEntry("openAiErrorMessage", "Provider message redacted.").doesNotContainKey("openAiRequestId");
        server.verify();
    }

    @Test
    void logsMetadataForMalformedCallAnswerWithoutLoggingTheBody() {
        var provider = provider("");
        expectSecret();
        server.expect(requestTo(BASE + "/calls")).andRespond(withCreatedEntity(URI.create("/v1/realtime/calls/rtc_test"))
                .header("x-request-id", "req_answer123").body("private audio and conversation"));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.UNAVAILABLE);
        assertThat(warningFields()).containsEntry("httpStatus", 201).containsEntry("openAiRequestId", "req_answer123")
                .containsEntry("openAiErrorMessage", "Expected an SDP answer.");
        server.verify();
    }

    @Test
    void logsMetadataForMalformedClientSecretResponse() {
        server.expect(requestTo(BASE + "/client_secrets")).andRespond(withSuccess(SECRET, MediaType.APPLICATION_JSON)
                .header("x-request-id", "req_secret123"));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider("").connect(OFFER));

        assertThat(failure.reason()).isEqualTo(VoiceProvider.FailureReason.UNAVAILABLE);
        assertThat(warningFields()).containsEntry("httpStatus", 200).containsEntry("openAiRequestId", "req_secret123")
                .containsEntry("openAiErrorMessage", "Expected a client secret in the response.");
        server.verify();
    }

    @Test
    void logsHangupFailureWithStatusWhenTheErrorBodyIsNotJson() {
        server.expect(requestTo(BASE + "/calls/rtc_test/hangup")).andRespond(withServiceUnavailable()
                .header("x-request-id", "req_hangup123").body("secret content " + OFFER));

        assertThrows(VoiceProvider.Failure.class, () -> provider("").hangUp("rtc_test"));

        var fields = warningFields();
        assertThat(fields.get("providerOperation").toString()).isEqualTo("HANG_UP_CALL");
        assertThat(fields).containsEntry("httpStatus", 503).containsEntry("openAiRequestId", "req_hangup123")
                .containsEntry("openAiErrorMessage", "No structured OpenAI error message.");
        assertThat(fields.toString()).doesNotContain("secret content", "private-sdp");
        server.verify();
    }

    @ParameterizedTest
    @MethodSource("transportFailures")
    void logsOnlyTheUnderlyingTransportExceptionClass(IOException cause, VoiceProvider.FailureReason reason) {
        var provider = provider("");
        expectSecret();
        server.expect(requestTo(BASE + "/calls")).andRespond(withException(cause));

        var failure = assertThrows(VoiceProvider.Failure.class, () -> provider.connect(OFFER));

        assertThat(failure.reason()).isEqualTo(reason);
        var fields = warningFields();
        assertThat(fields.get("providerOperation").toString()).isEqualTo("CREATE_CALL");
        assertThat(fields).containsEntry("exceptionClass", cause.getClass().getName())
                .doesNotContainKeys("httpStatus", "openAiRequestId");
        assertThat(fields.toString()).doesNotContain(cause.getMessage());
        server.verify();
    }

    static Stream<Arguments> transportFailures() {
        return Stream.of(
                Arguments.of(new ConnectException("private network address"), VoiceProvider.FailureReason.NETWORK),
                Arguments.of(new SocketTimeoutException(SECRET), VoiceProvider.FailureReason.TIMEOUT));
    }
}
