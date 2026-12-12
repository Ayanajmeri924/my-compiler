package com.mycompiler.compiler_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class ConfigController {

    private final boolean runEnabled;
    private final String registrationMode;

    public ConfigController(@Value("${app.run-enabled:true}") boolean runEnabled,
                            @Value("${app.registration-mode:open}") String registrationMode) {
        this.runEnabled = runEnabled;
        this.registrationMode = registrationMode;
    }

    // GET /api/config  ->  what the page needs to know about this server
    @GetMapping("/api/config")
    public Map<String, Object> config() {
        return Map.of("runEnabled", runEnabled, "registrationMode", registrationMode);
    }
}