package com.mycompiler.compiler_backend;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/rooms")
@CrossOrigin(origins = "*")
public class RoomController {

    public record OwnerRequest(String ownerKey) {}
    public record EmailInviteRequest(String ownerKey, String email, String role) {}

    private final RoomService roomService;
    private final EmailInviteService emailInviteService;

    public RoomController(RoomService roomService, EmailInviteService emailInviteService) {
        this.roomService = roomService;
        this.emailInviteService = emailInviteService;
    }

    // POST /api/rooms  ->  {"roomId":"x7k2m9","ownerKey":"..."}
    @PostMapping
    public RoomService.RoomKeys create() {
        return roomService.createRoom();
    }

    // GET /api/rooms/x7k2m9?key=...  ->  200 {"role":"owner"}, 403 wrong or missing key, 404 no such room
    @GetMapping("/{roomId}")
    public ResponseEntity<Map<String, String>> check(@PathVariable String roomId,
                                                     @RequestParam(required = false) String key) {
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.Role role = roomService.roleFor(roomId, key);
        if (role == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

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

    // NEW: POST /api/rooms/x7k2m9/invite-email  with {"ownerKey":"...","email":"...","role":"editor"}
    @PostMapping("/{roomId}/invite-email")
    public ResponseEntity<Map<String, String>> inviteByEmail(@PathVariable String roomId,
                                                             @RequestBody EmailInviteRequest request) {
        EmailInviteService.Result result =
                emailInviteService.send(roomId, request.ownerKey(), request.email(), request.role());
        return ResponseEntity.status(result.status()).body(Map.of("message", result.message()));
    }
}