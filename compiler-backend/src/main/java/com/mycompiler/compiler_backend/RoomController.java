package com.mycompiler.compiler_backend;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class RoomController {

    private static final int MAX_ROOMS_PER_HOUR = 10;
    private static final int MAX_CHECKS_PER_MINUTE = 60;

    public record CreateRequest(String name) {}
    public record EmailInviteRequest(String email, String role) {}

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

    // POST /api/rooms  with {"name":"My project"}  ->  {"roomId":"x7k2m9","name":"My project"}
    @PostMapping("/rooms")
    public ResponseEntity<Map<String, String>> create(@RequestBody(required = false) CreateRequest request,
                                                      HttpServletRequest http,
                                                      Principal principal) {
        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        if (!rateLimiter.allow("create-room", http.getRemoteAddr(), MAX_ROOMS_PER_HOUR, 3_600_000L)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }

        RoomService.RoomInfo room = roomService.createRoom(email, request == null ? null : request.name());
        if (room == null) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error",
                    "You already have " + roomService.maxRoomsPerUser() + " workspaces. Delete one first."));
        }
        return ResponseEntity.ok(Map.of("roomId", room.id(), "name", room.name()));
    }

    // GET /api/rooms/x7k2m9?key=...   (the key is only needed the first time, from an invite link)
    //   200 {"role":"owner","name":"..."}  |  401 not logged in  |  403 no access  |  404 no such workspace  |  409 full
    @GetMapping("/rooms/{roomId}")
    public ResponseEntity<Map<String, String>> check(@PathVariable String roomId,
                                                     @RequestParam(required = false) String key,
                                                     HttpServletRequest http,
                                                     Principal principal) {
        // Also makes guessing keys useless: only a few attempts per minute
        if (!rateLimiter.allow("check-room", http.getRemoteAddr(), MAX_CHECKS_PER_MINUTE, 60_000L)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }

        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        // The owner and saved members get in. A valid invite key turns a new person into a saved member.
        RoomService.Role role = roomService.redeem(roomId, key, email);
        if (role == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        // a full workspace turns visitors away (the owner can always come in)
        if (role != RoomService.Role.OWNER && roomHandler.isFull(roomId)) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        return ResponseEntity.ok(Map.of("role", role.name().toLowerCase(), "name", roomService.nameOf(roomId)));
    }

    // GET /api/my-rooms  ->  the workspaces this person owns
    @GetMapping("/my-rooms")
    public ResponseEntity<List<RoomService.RoomInfo>> myRooms(Principal principal) {
        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        return ResponseEntity.ok(roomService.roomsOf(email));
    }

    // GET /api/shared-rooms  ->  the workspaces other people invited this person to
    @GetMapping("/shared-rooms")
    public ResponseEntity<List<RoomService.SharedRoomInfo>> sharedRooms(Principal principal) {
        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        return ResponseEntity.ok(roomService.sharedWith(email));
    }

    // POST /api/rooms/x7k2m9/leave  ->  an invited person leaves the workspace
    @PostMapping("/rooms/{roomId}/leave")
    public ResponseEntity<Void> leave(@PathVariable String roomId, Principal principal) {
        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();

        roomService.leave(roomId, email);
        return ResponseEntity.ok().build();
    }

    // DELETE /api/rooms/x7k2m9  ->  deletes the workspace, its files and its members (owner only)
    @DeleteMapping("/rooms/{roomId}")
    public ResponseEntity<Void> delete(@PathVariable String roomId, Principal principal) {
        String email = Identity.emailOf(principal);
        if (email == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();
        if (!roomService.isOwner(roomId, email)) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        roomHandler.closeRoom(roomId);        // sends everyone out and forgets unsaved changes
        roomService.delete(roomId, email);    // then removes it from the database
        return ResponseEntity.ok().build();
    }

    // POST /api/rooms/x7k2m9/links  ->  the editor and viewer keys (owner only)
    @PostMapping("/rooms/{roomId}/links")
    public ResponseEntity<RoomService.ShareKeys> links(@PathVariable String roomId, Principal principal) {
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.ShareKeys keys = roomService.shareKeys(roomId, Identity.emailOf(principal));
        if (keys == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        return ResponseEntity.ok(keys);
    }

    // POST /api/rooms/x7k2m9/links/reset  ->  new keys, old links stop working (owner only)
    @PostMapping("/rooms/{roomId}/links/reset")
    public ResponseEntity<RoomService.ShareKeys> resetLinks(@PathVariable String roomId, Principal principal) {
        if (!roomService.exists(roomId)) return ResponseEntity.notFound().build();

        RoomService.ShareKeys keys = roomService.resetShareKeys(roomId, Identity.emailOf(principal));
        if (keys == null) return ResponseEntity.status(HttpStatus.FORBIDDEN).build();

        return ResponseEntity.ok(keys);
    }

    // POST /api/rooms/x7k2m9/invite-email  with {"email":"...","role":"editor"}  (owner only)
    @PostMapping("/rooms/{roomId}/invite-email")
    public ResponseEntity<Map<String, String>> inviteByEmail(@PathVariable String roomId,
                                                             @RequestBody EmailInviteRequest request,
                                                             Principal principal) {
        // the second value is the owner's email (EmailInviteService hands it on to shareKeys)
        EmailInviteService.Result result =
                emailInviteService.send(roomId, Identity.emailOf(principal), request.email(), request.role());
        return ResponseEntity.status(result.status()).body(Map.of("message", result.message()));
    }
}