package be.pasto;

import org.springframework.http.MediaType;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LoginController {
    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    String login(CsrfToken csrf, @RequestParam(required = false) String error) {
        return """
                <!doctype html>
                <html lang="en"><head>
                <meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Sign in · PASTO</title><link rel="icon" href="/pasto.svg">
                <link rel="stylesheet" href="/login.css"></head>
                <body><main>
                <img src="/pasto.svg" width="56" alt=""><h1>PASTO</h1>
                <form action="/login" method="post">
                <input type="hidden" name="_csrf" value="%s">
                <input type="hidden" name="username" value="pasto" autocomplete="username">
                <label for="password">Password</label>
                <input id="password" name="password" autocomplete="current-password" type="password" required autofocus>
                %s<button type="submit">Sign in</button>
                </form></main></body></html>
                """.formatted(csrf.getToken(), error == null ? "" : "<p role='alert'>Sign-in failed. Try again.</p>");
    }
}
