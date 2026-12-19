package com.mycompiler.compiler_backend;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@Component
public class OAuthSuccessHandler implements AuthenticationSuccessHandler {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final SecurityContextRepository contextRepository;

    public OAuthSuccessHandler(UserRepository users,
                               PasswordEncoder encoder,
                               SecurityContextRepository contextRepository) {
        this.users = users;
        this.encoder = encoder;
        this.contextRepository = contextRepository;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        if (!(authentication.getPrincipal() instanceof OAuth2User google)) {
            response.sendRedirect("/login.html?error=google");
            return;
        }

        // We only trust an email address that Google says it has verified
        String email = google.getAttribute("email");
        Boolean verified = google.getAttribute("email_verified");
        if (email == null || !Boolean.TRUE.equals(verified)) {
            response.sendRedirect("/login.html?error=google");
            return;
        }
        email = email.strip().toLowerCase();

        AppUser user = users.findByEmail(email).orElse(null);
        if (user == null) {
            // first time: create the account
            user = new AppUser(email, cleanName(google.getAttribute("name"), email), unusablePasswordHash());
            user.useGoogle(unusablePasswordHash());
            users.save(user);
        } else if (!"google".equals(user.getProvider())) {
            // An account made with a password already exists for this email. Google has proven the email
            // is theirs, so Google takes the account over and the old password stops working.
            user.useGoogle(unusablePasswordHash());
            users.save(user);
        }

        // Sign in exactly like the password login does: the session remembers the email
        Authentication login = new UsernamePasswordAuthenticationToken(
                user.getEmail(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(login);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);

        response.sendRedirect(nextUrl(request, response));
    }

    // A password nobody knows (BCrypt only accepts up to 72 characters, a UUID has 36)
    private String unusablePasswordHash() {
        return encoder.encode(UUID.randomUUID().toString());
    }

    // The login page leaves a small cookie with the page to return to
    private String nextUrl(HttpServletRequest request, HttpServletResponse response) {
        String next = "/";
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (!"login_next".equals(cookie.getName())) continue;

                String value = URLDecoder.decode(cookie.getValue(), StandardCharsets.UTF_8);
                // only paths on this site are allowed (no links to other sites, no line breaks)
                boolean safe = value.startsWith("/") && !value.startsWith("//") && !value.startsWith("/\\")
                        && !value.contains("\r") && !value.contains("\n");
                if (safe) next = value;
            }
        }

        Cookie clear = new Cookie("login_next", "");   // one use only
        clear.setPath("/");
        clear.setMaxAge(0);
        response.addCookie(clear);
        return next;
    }

    private String cleanName(String raw, String email) {
        String clean = raw == null ? "" : raw.replaceAll("[|,:\\p{Cntrl}]", "").strip();
        if (clean.isEmpty()) clean = email.substring(0, email.indexOf('@'));
        if (clean.length() > 20) clean = clean.substring(0, 20);
        return clean.isEmpty() ? "User" : clean;
    }
}