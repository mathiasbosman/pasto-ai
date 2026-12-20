package be.pasto;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

final class LoginThrottle extends OncePerRequestFilter {
    private static final int CAPACITY = 5;
    private static final int REFILL_SECONDS = 12;
    private final Clock clock;
    private int available = CAPACITY;
    private Instant lastRefill;

    LoginThrottle(Clock clock) {
        this.clock = clock;
        this.lastRefill = clock.instant();
    }

    synchronized boolean acquire() {
        var now = clock.instant();
        long intervals = (now.getEpochSecond() - lastRefill.getEpochSecond()) / REFILL_SECONDS;
        if (intervals > 0) {
            available = (int) Math.min(CAPACITY, available + intervals);
            lastRefill = lastRefill.plusSeconds(intervals * REFILL_SECONDS);
        }
        if (available == 0) return false;
        available--;
        return true;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !"/login".equals(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (acquire()) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Integer.toString(REFILL_SECONDS));
        response.setContentType("text/plain;charset=UTF-8");
        response.getWriter().write("Too many sign-in attempts. Wait a moment and try again.");
    }
}
