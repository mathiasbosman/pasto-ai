package be.pasto;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class VoiceSessionsTest {
    private final VoiceProvider provider = mock(VoiceProvider.class);
    private final Clock clock = mock(Clock.class);
    private final UUID id = UUID.randomUUID();
    private final VoiceSessions sessions = new VoiceSessions(provider,
            new VoiceSettings("model", "voice", "", "prompt", 30, 20, 2), clock);

    @BeforeEach
    void configure() {
        when(clock.instant()).thenReturn(Instant.EPOCH);
        when(provider.configured()).thenReturn(true);
        when(provider.connect("offer")).thenReturn(new VoiceProvider.Call("call", "answer"));
    }

    private void assertRejected(HttpStatus expected, Runnable action) {
        var failure = assertThrows(ResponseStatusException.class, action::run);
        assertThat(failure.getStatusCode()).isEqualTo(expected);
    }

    @Test
    void limitsAttemptsAcrossSessionsAndResetsAfterAnHour() {
        assertThat(sessions.start(id, "offer")).isEqualTo("answer");
        sessions.end(UUID.randomUUID());
        assertRejected(HttpStatus.CONFLICT, () -> sessions.start(UUID.randomUUID(), "offer"));
        sessions.end(id);
        sessions.start(UUID.randomUUID(), "offer");
        sessions.shutdown();
        assertRejected(HttpStatus.TOO_MANY_REQUESTS, () -> sessions.start(UUID.randomUUID(), "offer"));
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(3600));
        sessions.start(id, "offer");
        verify(provider, times(3)).connect("offer");
    }

    @Test
    void activityCannotExtendAbsoluteDeadline() {
        sessions.start(id, "offer");
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(14));
        sessions.activity(id);
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(20));
        sessions.expire();
        verify(provider, never()).hangUp(any());
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(30));
        sessions.expire();
        sessions.expire();
        verify(provider).hangUp("call");
        assertRejected(HttpStatus.GONE, () -> sessions.activity(id));
    }

    @Test
    void abandonedSessionTimesOut() {
        sessions.start(id, "offer");
        when(clock.instant()).thenReturn(Instant.ofEpochSecond(20));
        sessions.expire();
        verify(provider).hangUp("call");
    }

    @Test
    void handlesCancellationDuringNegotiation() {
        when(provider.connect("offer")).thenAnswer(invocation -> {
            sessions.end(id);
            assertRejected(HttpStatus.CONFLICT, () -> sessions.start(id, "offer"));
            return new VoiceProvider.Call("late-call", "answer");
        });
        assertRejected(HttpStatus.GONE, () -> sessions.start(id, "offer"));
        verify(provider).hangUp("late-call");
    }

    @Test
    void providerErrorsDoNotLeakOrBlockRetry() {
        when(provider.connect("bad")).thenThrow(new IllegalArgumentException("sensitive provider body"));
        assertRejected(HttpStatus.BAD_GATEWAY, () -> sessions.start(id, "bad"));
        assertThat(sessions.start(UUID.randomUUID(), "offer")).isEqualTo("answer");
    }
}
