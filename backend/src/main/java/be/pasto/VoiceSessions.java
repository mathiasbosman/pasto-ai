package be.pasto;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class VoiceSessions {
    private static final Logger LOG = LoggerFactory.getLogger(VoiceSessions.class);
    private final VoiceProvider provider;
    private final VoiceSettings settings;
    private final Clock clock;
    private final LinkedHashMap<UUID, Instant> starts = new LinkedHashMap<>();
    private UUID active;
    private String callId;
    private Instant deadline;
    private Instant idleDeadline;

    VoiceSessions(VoiceProvider provider, VoiceSettings settings, Clock clock) {
        this.provider = provider;
        this.settings = settings;
        this.clock = clock;
    }

    private synchronized void reserve(UUID id) {
        if (!provider.configured()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        if (active != null) throw new ResponseStatusException(HttpStatus.CONFLICT);
        var now = clock.instant();
        while (!starts.isEmpty() && !starts.firstEntry().getValue().isAfter(now.minusSeconds(3600))) {
            starts.pollFirstEntry();
        }
        // Never attach a late provider answer to a new call using the same client ID.
        if (starts.containsKey(id)) throw new ResponseStatusException(HttpStatus.CONFLICT);
        if (starts.size() >= settings.startsPerHour()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        starts.put(id, now);
        active = id;
        deadline = now.plusSeconds(settings.maxSeconds());
        idleDeadline = now.plusSeconds(settings.idleSeconds());
    }

    String start(UUID id, String offer) {
        reserve(id);
        VoiceProvider.Call call;
        try {
            call = provider.connect(offer);
        } catch (RuntimeException failure) {
            // Provider exceptions can contain sensitive response bodies.
            LOG.warn("Realtime negotiation failed");
            end(id);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        synchronized (this) {
            if (id.equals(active) && !expired()) {
                callId = call.id();
                return call.answer();
            }
        }
        // The user may have cancelled while the HTTP exchange was in progress.
        hangUp(call.id());
        end(id);
        throw new ResponseStatusException(HttpStatus.GONE);
    }

    private boolean expired() {
        var now = clock.instant();
        return !now.isBefore(deadline) || !now.isBefore(idleDeadline);
    }

    synchronized void activity(UUID id) {
        if (!id.equals(active) || expired()) throw new ResponseStatusException(HttpStatus.GONE);
        idleDeadline = clock.instant().plusSeconds(settings.idleSeconds());
    }

    void end(UUID id) {
        String previous;
        synchronized (this) {
            if (!id.equals(active)) return;
            previous = callId;
            active = null;
            callId = null;
        }
        if (previous != null) hangUp(previous);
    }

    private void hangUp(String id) {
        try {
            provider.hangUp(id);
        } catch (RuntimeException failure) {
            LOG.warn("Realtime hangup unconfirmed");
        }
    }

    @Scheduled(fixedDelay = 1000)
    void expire() {
        UUID id;
        synchronized (this) {
            if (active == null || !expired()) return;
            id = active;
        }
        end(id);
    }

    @PreDestroy
    void shutdown() {
        UUID id;
        synchronized (this) {
            id = active;
        }
        if (id != null) end(id);
    }
}
