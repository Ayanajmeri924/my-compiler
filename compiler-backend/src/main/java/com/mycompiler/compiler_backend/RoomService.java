package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RoomService {

    private static final String CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final int ID_LENGTH = 6;

    private final SecureRandom random = new SecureRandom();

    // room id -> time it was created (kept in memory, lost on restart)
    private final Map<String, Instant> rooms = new ConcurrentHashMap<>();

    public String createRoom() {
        String id;
        do {
            id = randomId();
        } while (rooms.putIfAbsent(id, Instant.now()) != null);   // retry on the rare clash
        return id;
    }

    public boolean exists(String roomId) {
        return rooms.containsKey(roomId);
    }

    private String randomId() {
        StringBuilder sb = new StringBuilder(ID_LENGTH);
        for (int i = 0; i < ID_LENGTH; i++) {
            sb.append(CHARS.charAt(random.nextInt(CHARS.length())));
        }
        return sb.toString();
    }
}