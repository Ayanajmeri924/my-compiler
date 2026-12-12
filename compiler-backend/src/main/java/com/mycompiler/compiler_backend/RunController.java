package com.mycompiler.compiler_backend;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api")
public class RunController {

    private static final int MAX_RUNS_PER_10_MINUTES = 30;

    private final CodeExecutionService executionService;
    private final RoomService roomService;
    private final RoomSocketHandler roomHandler;
    private final RateLimiter rateLimiter;
    private final boolean allowSoloRun;
    private final boolean runEnabled;

    public RunController(CodeExecutionService executionService,
                         RoomService roomService,
                         RoomSocketHandler roomHandler,
                         RateLimiter rateLimiter,
                         @Value("${app.allow-solo-run:true}") boolean allowSoloRun,
                         @Value("${app.run-enabled:true}") boolean runEnabled) {
        this.executionService = executionService;
        this.roomService = roomService;
        this.roomHandler = roomHandler;
        this.rateLimiter = rateLimiter;
        this.allowSoloRun = allowSoloRun;
        this.runEnabled = runEnabled;
    }

    // Step 1 of a run: check the files, prepare everything, hand back a run id
    @PostMapping("/run/start")
    public StartResponse start(@RequestBody RunRequest request, HttpServletRequest http, Principal principal) {
        if (!runEnabled) {
            return new StartResponse(null, "Running code is turned off on this server.");
        }
        if (!rateLimiter.allow("run", http.getRemoteAddr(), MAX_RUNS_PER_10_MINUTES, 600_000L)) {
            return new StartResponse(null, "You are starting programs too fast. Please wait a moment.");
        }

        String roomId = null;
        String runner = null;

        if (request.roomId() != null && !request.roomId().isBlank()) {
            // A run inside a room: only the owner and editors may run, and the room gets to watch
            RoomService.Role role = roomService.roleFor(request.roomId(), request.key());
            if (role == null || role == RoomService.Role.VIEWER) {
                return new StartResponse(null, "Only the owner and editors can run code in this room.");
            }
            if (!roomHandler.hasMember(request.roomId(), request.nickname())) {
                return new StartResponse(null, "You are not connected to the room. Refresh the page and try again.");
            }
            roomId = request.roomId();
            runner = request.nickname();
        } else {
            // Outside a room: it can be switched off, and it needs a login
            if (!allowSoloRun) {
                return new StartResponse(null, "Create or join a room to run code.");
            }
            if (principal == null || principal instanceof AnonymousAuthenticationToken) {
                return new StartResponse(null, "Log in to run code outside a room.");
            }
        }

        return executionService.prepare(request.entry(), request.files(), roomId, runner);
    }
}