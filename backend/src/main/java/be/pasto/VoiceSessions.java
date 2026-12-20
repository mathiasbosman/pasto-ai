package be.pasto;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.UUID;

import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpSession;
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
    private String owner;
    private int toolRuns;
    private boolean runningTool;
    private String callId;
    private Instant deadline;
    private Instant idleDeadline;

    VoiceSessions(VoiceProvider provider, VoiceSettings settings, Clock clock) {
        this.provider = provider;
        this.settings = settings;
        this.clock = clock;
    }

    static final class StartFailure extends ResponseStatusException {
        private final VoiceProvider.FailureReason reason;

        StartFailure(VoiceProvider.FailureReason reason) {
            super(reason == VoiceProvider.FailureReason.TIMEOUT ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY);
            this.reason = reason;
        }

        VoiceProvider.FailureReason reason() {
            return reason;
        }
    }

    private synchronized void reserve(UUID id, HttpSession session) {
        try {
            session.getCreationTime();
        } catch (IllegalStateException failure) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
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
        owner = session.getId();
        toolRuns = 0;
        runningTool = false;
        deadline = now.plusSeconds(settings.maxSeconds());
        idleDeadline = now.plusSeconds(settings.idleSeconds());
    }

    String start(UUID id, String offer, HttpSession session) {
        reserve(id, session);
        VoiceProvider.Call call;
        try {
            call = provider.connect(offer);
        } catch (RuntimeException failure) {
            end(id, session.getId());
            if (failure instanceof VoiceProvider.Failure providerFailure) {
                throw new StartFailure(providerFailure.reason());
            }
            logUnexpectedFailure("CONNECT", failure);
            throw new StartFailure(VoiceProvider.FailureReason.UNAVAILABLE);
        }
        synchronized (this) {
            if (id.equals(active) && !expired()) {
                callId = call.id();
                return call.answer();
            }
        }
        // The user may have cancelled while the HTTP exchange was in progress.
        hangUp(call.id());
        end(id, session.getId());
        throw new ResponseStatusException(HttpStatus.GONE);
    }

    private boolean expired() {
        var now = clock.instant();
        return !now.isBefore(deadline) || !now.isBefore(idleDeadline);
    }

    synchronized void requireActive(UUID id, String owner) {
        if (!belongsTo(id, owner) || expired() || callId == null) throw new ResponseStatusException(HttpStatus.GONE);
    }

    private boolean belongsTo(UUID id, String owner) {
        return id.equals(active) && owner.equals(this.owner);
    }

    synchronized void activity(UUID id, String owner) {
        requireActive(id, owner);
        idleDeadline = clock.instant().plusSeconds(settings.idleSeconds());
    }

    synchronized void beginToolRun(UUID id, String owner) {
        requireActive(id, owner);
        if (runningTool || toolRuns >= 12) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        runningTool = true;
        toolRuns++;
    }

    synchronized void finishToolRun(UUID id, String owner) {
        if (belongsTo(id, owner)) runningTool = false;
    }

    void end(UUID id, String owner) {
        String previous;
        synchronized (this) {
            if (!belongsTo(id, owner)) return;
            previous = clear();
        }
        if (previous != null) hangUp(previous);
    }

    private void hangUp(String id) {
        try {
            provider.hangUp(id);
        } catch (VoiceProvider.Failure failure) {
            // The provider already logged the failed request. The local slot is released.
        } catch (RuntimeException failure) {
            logUnexpectedFailure("HANG_UP_CALL", failure);
        }
    }

    private static void logUnexpectedFailure(String operation, RuntimeException failure) {
        LOG.atWarn().addKeyValue("providerOperation", operation)
                .addKeyValue("exceptionClass", failure.getClass().getName())
                .log("Unexpected Realtime provider failure");
    }

    private String clear() {
        String previous = callId;
        active = null;
        owner = null;
        callId = null;
        return previous;
    }

    void endOwnedBy(String sessionId) {
        String previous;
        synchronized (this) {
            if (!sessionId.equals(owner)) return;
            previous = clear();
        }
        if (previous != null) hangUp(previous);
    }

    @Scheduled(fixedDelay = 1000)
    void expire() {
        String previous;
        synchronized (this) {
            if (active == null || !expired()) return;
            previous = clear();
        }
        if (previous != null) hangUp(previous);
    }

    @PreDestroy
    void shutdown() {
        String previous;
        synchronized (this) {
            previous = clear();
        }
        if (previous != null) hangUp(previous);
    }
}
