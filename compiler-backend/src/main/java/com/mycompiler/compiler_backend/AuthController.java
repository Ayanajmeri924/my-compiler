package com.mycompiler.compiler_backend;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record RegisterRequest(String email, String password, String displayName, String inviteCode) {}
    public record LoginRequest(String email, String password) {}

    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");
    private static final int MIN_PASSWORD = 8;
    private static final int MAX_PASSWORD = 72;   // BCrypt only looks at the first 72 characters

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final SecurityContextRepository contextRepository;
    private final RateLimiter rateLimiter;
    private final boolean inviteOnly;
    private final String inviteCode;
    private final String dummyHash;   // used to take equally long when an email does not exist

    public AuthController(UserRepository users,
                          PasswordEncoder encoder,
                          SecurityContextRepository contextRepository,
                          RateLimiter rateLimiter,
                          @Value("${app.registration-mode:open}") String registrationMode,
                          @Value("${app.invite-code:}") String inviteCode) {
        this.users = users;
        this.encoder = encoder;
        this.contextRepository = contextRepository;
        this.rateLimiter = rateLimiter;
        this.inviteOnly = "invite".equalsIgnoreCase(registrationMode);
        this.inviteCode = inviteCode;
        this.dummyHash = encoder.encode("this-is-not-a-real-password");
    }

    // POST /api/auth/register
    @PostMapping("/register")
    public ResponseEntity<Map<String, String>> register(@RequestBody RegisterRequest request,
                                                        HttpServletRequest http,
                                                        HttpServletResponse response) {
        if (!rateLimiter.allow("register", http.getRemoteAddr(), 5, 3_600_000L)) {
            return error(429, "Too many sign-ups from this network. Please try again later.");
        }
        if (inviteOnly && !sameSecret(request.inviteCode(), inviteCode)) {
            return error(403, "A valid invite code is needed to sign up.");
        }

        String email = normalizeEmail(request.email());
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            return error(400, "Please enter a valid email address.");
        }
        String password = request.password() == null ? "" : request.password();
        if (password.length() < MIN_PASSWORD || password.length() > MAX_PASSWORD) {
            return error(400, "The password must have " + MIN_PASSWORD + " to " + MAX_PASSWORD + " characters.");
        }
        if (users.existsByEmail(email)) {
            return error(409, "An account with this email already exists.");
        }

        AppUser user = new AppUser(email, cleanName(request.displayName(), email), encoder.encode(password));
        try {
            users.save(user);
        } catch (DataIntegrityViolationException e) {
            return error(409, "An account with this email already exists.");   // someone signed up at the same moment
        }

        startSession(user, http, response);   // the new user is logged in straight away
        return ResponseEntity.ok(userInfo(user));
    }

    // POST /api/auth/login
    @PostMapping("/login")
    public ResponseEntity<Map<String, String>> login(@RequestBody LoginRequest request,
                                                     HttpServletRequest http,
                                                     HttpServletResponse response) {
        String email = normalizeEmail(request.email());

        // Slows down anyone who tries many passwords, from one network or against one account
        if (!rateLimiter.allow("login-ip", http.getRemoteAddr(), 20, 600_000L)
                || !rateLimiter.allow("login-email", email, 10, 600_000L)) {
            return error(429, "Too many attempts. Please wait a few minutes.");
        }

        String password = request.password() == null ? "" : request.password();
        AppUser user = users.findByEmail(email).orElse(null);

        // If the email is unknown we still check against a dummy hash, so the answer takes the same time
        boolean passwordOk = password.length() <= MAX_PASSWORD
                && encoder.matches(password, user == null ? dummyHash : user.getPasswordHash());

        if (user == null || !passwordOk) {
            return error(401, "Wrong email or password.");   // the same message for both cases
        }

        startSession(user, http, response);
        return ResponseEntity.ok(userInfo(user));
    }

    // POST /api/auth/logout
    @PostMapping("/logout")
    public ResponseEntity<Map<String, String>> logout(HttpServletRequest http) {
        HttpSession session = http.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
        return ResponseEntity.ok(Map.of("message", "Logged out."));
    }

    // GET /api/auth/me  ->  {"loggedIn":true,"email":"...","displayName":"..."}
    @GetMapping("/me")
    public Map<String, Object> me(Authentication authentication) {
        if (authentication == null || authentication instanceof AnonymousAuthenticationToken) {
            return Map.of("loggedIn", false);
        }
        AppUser user = users.findByEmail(authentication.getName()).orElse(null);
        if (user == null) return Map.of("loggedIn", false);

        return Map.of("loggedIn", true, "email", user.getEmail(), "displayName", user.getDisplayName());
    }

    // Starts a fresh session for this user (a new session id also stops "session fixation" attacks)
    private void startSession(AppUser user, HttpServletRequest request, HttpServletResponse response) {
        HttpSession old = request.getSession(false);
        if (old != null) old.invalidate();
        request.getSession(true);

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                user.getEmail(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);   // remembers the login in the session
    }

    private Map<String, String> userInfo(AppUser user) {
        return Map.of("email", user.getEmail(), "displayName", user.getDisplayName());
    }

    private ResponseEntity<Map<String, String>> error(int status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    private String normalizeEmail(String raw) {
        return raw == null ? "" : raw.strip().toLowerCase();
    }

    // Display names end up in chat and cursors, which use | , and : as separators
    private String cleanName(String raw, String email) {
        String clean = raw == null ? "" : raw.replaceAll("[|,:\\p{Cntrl}]", "").strip();
        if (clean.isEmpty()) clean = email.substring(0, email.indexOf('@'));
        if (clean.length() > 20) clean = clean.substring(0, 20);
        return clean.isEmpty() ? "User" : clean;
    }

    // Compares two secrets without leaking, through timing, how much of the guess was right
    private boolean sameSecret(String guess, String secret) {
        if (guess == null || secret == null || secret.isEmpty()) return false;
        return MessageDigest.isEqual(guess.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8));
    }
}