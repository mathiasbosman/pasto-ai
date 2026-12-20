package be.pasto;

import java.nio.charset.StandardCharsets;
import java.time.Clock;

import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;

@Configuration
class SecurityConfig {
    @Bean
    UserDetailsService users(@Value("${PASTO_PASSWORD:}") String password) {
        if (password.isBlank() || password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("Set PASTO_PASSWORD (at least 12 characters, at most 72 UTF-8 bytes)");
        }
        var encoded = "{bcrypt}" + new BCryptPasswordEncoder().encode(password);
        return new InMemoryUserDetailsManager(User.withUsername("pasto").password(encoded).roles("OWNER").build());
    }

    @Bean
    ServletListenerRegistrationBean<HttpSessionListener> sessionListener(VoiceSessions sessions) {
        return new ServletListenerRegistrationBean<>(new HttpSessionListener() {
            @Override
            public void sessionDestroyed(HttpSessionEvent event) {
                sessions.endOwnedBy(event.getSession().getId());
            }
        });
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, Clock clock, VoiceSessions sessions) throws Exception {
        return http
                .authorizeHttpRequests(auth -> auth.requestMatchers("/login", "/login.css", "/pasto.svg").permitAll()
                        .anyRequest().authenticated())
                .cors(cors -> cors.configurationSource(request -> new CorsConfiguration()))
                .formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/", true).permitAll())
                .addFilterBefore(new LoginThrottle(clock), UsernamePasswordAuthenticationFilter.class)
                .logout(logout -> logout.addLogoutHandler((request, response, auth) -> {
                    var session = request.getSession(false);
                    if (session != null) sessions.endOwnedBy(session.getId());
                }).logoutSuccessUrl("/login"))
                .exceptionHandling(errors -> errors.defaultAuthenticationEntryPointFor(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        PathPatternRequestMatcher.withDefaults().matcher("/api/**")))
                .headers(headers -> {
                    headers.contentSecurityPolicy(csp -> csp.policyDirectives(
                            "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
                            + "object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'"));
                    headers.permissionsPolicyHeader(p -> p.policy("microphone=(self), camera=(), geolocation=()"));
                }).build();
    }
}
