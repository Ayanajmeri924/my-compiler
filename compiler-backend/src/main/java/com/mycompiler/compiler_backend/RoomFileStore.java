package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;

// Reads and writes the files of workspaces in the database
@Service
public class RoomFileStore {

    private final RoomFileRepository files;
    private final RoomRepository rooms;

    public RoomFileStore(RoomFileRepository files, RoomRepository rooms) {
        this.files = files;
        this.rooms = rooms;
    }

    // All files of a workspace, in the order they were created: name -> text
    @Transactional(readOnly = true)
    public LinkedHashMap<String, String> load(String roomId) {
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        for (RoomFileEntity file : files.findByRoomIdOrderByIdAsc(roomId)) {
            result.put(file.getName(), file.getContent());
        }
        return result;
    }

    // Creates the file, or updates its text
    @Transactional
    public void save(String roomId, String name, String content) {
        RoomEntity room = rooms.findById(roomId).orElse(null);
        if (room == null) return;   // the workspace was deleted in the meantime

        RoomFileEntity file = files.findByRoomIdAndName(roomId, name)
                .orElseGet(() -> new RoomFileEntity(roomId, name));
        file.setContent(content);
        file.setUpdatedAt(Instant.now());
        files.save(file);

        room.setUpdatedAt(Instant.now());   // so "My workspaces" can show the last edited time
        rooms.save(room);
    }

    @Transactional
    public void delete(String roomId, String name) {
        files.deleteByRoomIdAndName(roomId, name);
    }

    @Transactional
    public void deleteAll(String roomId) {
        files.deleteByRoomId(roomId);
    }
}