package com.mycompiler.compiler_backend;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "*")
public class RunController {

    private final CodeExecutionService executionService;
    private final RoomService roomService;
    private final RoomSocketHandler roomHandler;

    public RunController(CodeExecutionService executionService,
                         RoomService roomService,
                         RoomSocketHandler roomHandler) {
        this.executionService = executionService;
        this.roomService = roomService;
        this.roomHandler = roomHandler;
    }

    // Step 1 of a run: check the files, prepare everything, hand back a run id
    @PostMapping("/run/start")
    public StartResponse start(@RequestBody RunRequest request) {
        String roomId = null;
        String runner = null;

        // A run inside a room: only the owner and editors may run, and the room gets to watch
        if (request.roomId() != null && !request.roomId().isBlank()) {
            RoomService.Role role = roomService.roleFor(request.roomId(), request.key());
            if (role == null || role == RoomService.Role.VIEWER) {
                return new StartResponse(null, "Only the owner and editors can run code in this room.");
            }
            if (!roomHandler.hasMember(request.roomId(), request.nickname())) {
                return new StartResponse(null, "You are not connected to the room. Refresh the page and try again.");
            }
            roomId = request.roomId();
            runner = request.nickname();
        }

        return executionService.prepare(request.entry(), request.files(), roomId, runner);
    }
}