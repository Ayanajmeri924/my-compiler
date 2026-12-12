package com.mycompiler.compiler_backend;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/rooms")
public class RoomController {

    private static final int MAX_ROOMS_PER_HOUR = 10;
    private static final int MAX_CHECKS_PER_MINUTE = 60;

    public record OwnerRequest(String ownerKey) {}
    public record EmailInviteRequest(String ownerKey, String email, String role) {}

    private final RoomService roomService;
    private final EmailInviteService emailInviteService;
    private final RateLimiter rateLimiter;
    private final RoomSocketHandler roomHandler;

    public RoomController(RoomService roomService,
                          EmailInviteService emailInviteService,
                          RateLimiter rateLimiter,
                          RoomSocketHandler roomHandler) {
        this.roomService = roomService;
        this.emailInviteService = emailInviteService;
        this.rateLimiter = rateLimiter;
        this.roomHandler = roomHandler;
    }

    // POST /api/rooms  ->  {"roomId":"x7k2m9","ownerKey":"..."}   (429 if this visitor creates too many)
    @PostMapping
    public ResponseEntity<RoomService.RoomKeys> create(HttpServletRequest http) {
        if (!rateLimiter.allow("create-room", http.getRemoteAddr(), MAX_ROOMS_PER_HOUR, 3_600_000L)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        return ResponseEntity.ok(roomService.createRoom());
    }

    // GET /api/rooms/x7k2m9?key=...
    //   200 {"role":"owner"}  |  403 wrong or missing key  |  404 no such room  |  409 room is full
    @GetMapping("/{roomId}")
    public ResponseEntity<Map<String, String>> check(@PathVariable String roomId,
                                                     @RequestParam(required = false) String key,
                                                     HttpServletRequest http) {
        // Also makes guessing keys useless: only a few attempts per minute
        if (!rateLimiter.allow("check-room", http.getRemoteAddr(), MAX_CHECKS_PER_MINUTE, 60_000L)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.Role role = roomService.roleFor(roomId, key);
        if (role == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        // NEW: a full room turns visitors away (the owner can always come in)
        if (role != RoomService.Role.OWNER && roomHandler.isFull(roomId)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        return ResponseEntity.ok(Map.of("role", role.name().toLowerCase()));
    }

    // POST /api/rooms/x7k2m9/links  with {"ownerKey":"..."}  ->  the editor and viewer keys (owner only)
    @PostMapping("/{roomId}/links")
    public ResponseEntity<RoomService.ShareKeys> links(@PathVariable String roomId,
                                                       @RequestBody OwnerRequest request) {
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.ShareKeys keys = roomService.shareKeys(roomId, request.ownerKey());
        if (keys == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        return ResponseEntity.ok(keys);
    }

    // NEW: POST /api/rooms/x7k2m9/links/reset  with {"ownerKey":"..."}  ->  new keys, old links stop working
    @PostMapping("/{roomId}/links/reset")
    public ResponseEntity<RoomService.ShareKeys> resetLinks(@PathVariable String roomId,
                                                            @RequestBody OwnerRequest request) {
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.ShareKeys keys = roomService.resetShareKeys(roomId, request.ownerKey());
        if (keys == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        return ResponseEntity.ok(keys);
    }

    // POST /api/rooms/x7k2m9/invite-email  with {"ownerKey":"...","email":"...","role":"editor"}
    @PostMapping("/{roomId}/invite-email")
    public ResponseEntity<Map<String, String>> inviteByEmail(@PathVariable String roomId,
                                                             @RequestBody EmailInviteRequest request) {
        EmailInviteService.Result result =
                emailInviteService.send(roomId, request.ownerKey(), request.email(), request.role());
        return ResponseEntity.status(result.status()).body(Map.of("message", result.message()));
    }
}