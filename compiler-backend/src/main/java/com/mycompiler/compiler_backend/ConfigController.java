package com.mycompiler.compiler_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ConfigController {

    private final boolean runEnabled;
    private final String registrationMode;
    private final boolean googleLogin;

    public ConfigController(@Value("${app.run-enabled:true}") boolean runEnabled,
                            @Value("${app.registration-mode:open}") String registrationMode,
                            @Value("${GOOGLE_CLIENT_ID:}") String googleClientId) {
        this.runEnabled = runEnabled;
        this.registrationMode = registrationMode;
        this.googleLogin = !googleClientId.isBlank();
    }

    // GET /api/config  ->  what the pages need to know about this server
    @GetMapping("/api/config")
    public Map<String, Object> config() {
        return Map.of(
                "runEnabled", runEnabled,
                "registrationMode", registrationMode,
                "googleLogin", googleLogin);
    }
}