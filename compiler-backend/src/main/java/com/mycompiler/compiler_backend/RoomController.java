package com.mycompiler.compiler_backend;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/rooms")
@CrossOrigin(origins = "*")
public class RoomController {

    private final RoomService roomService;

    public RoomController(RoomService roomService) {
        this.roomService = roomService;
    }

    // POST /api/rooms  ->  {"roomId":"x7k2m9"}
    @PostMapping
    public Map<String, String> create() {
        return Map.of("roomId", roomService.createRoom());
    }

    // GET /api/rooms/x7k2m9  ->  200 if it exists, 404 if not
    @GetMapping("/{roomId}")
    public ResponseEntity<Void> check(@PathVariable String roomId) {
        return roomService.exists(roomId)
                ? ResponseEntity.ok().build()
                : ResponseEntity.notFound().build();
    }
}