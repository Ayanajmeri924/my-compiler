package com.mycompiler.compiler_backend;

import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RoomService {

    public enum Role { OWNER, EDITOR, VIEWER }

    // Returned to the person who creates a room. The ownerKey is a secret that only they get.
    public record RoomKeys(String roomId, String ownerKey) {}

    // The two invite keys. Only the owner can ask for these.
    public record ShareKeys(String editorKey, String viewerKey) {}

    // Everything the server knows about one room
    private static class Room {
        final String ownerKey = randomString(22, KEY_CHARS);
        volatile String editorKey = randomString(22, KEY_CHARS);   // can be reset by the owner
        volatile String viewerKey = randomString(22, KEY_CHARS);   // can be reset by the owner
        final Instant createdAt = Instant.now();
    }

    private static final String ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final String KEY_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    // room id -> room (kept in memory, lost on restart)
    private final Map<String, Room> rooms = new ConcurrentHashMap<>();

    public RoomKeys createRoom() {
        Room room = new Room();
        String id;
        do {
            id = randomString(6, ID_CHARS);
        } while (rooms.putIfAbsent(id, room) != null);   // retry on the rare clash
        return new RoomKeys(id, room.ownerKey);
    }

    public boolean exists(String roomId) {
        return roomId != null && rooms.containsKey(roomId);
    }

    // Which role does this key give in this room? null means the key is wrong, or there is no such room.
    public Role roleFor(String roomId, String key) {
        Room room = roomId == null ? null : rooms.get(roomId);
        if (room == null || key == null || key.isEmpty()) return null;

        if (same(key, room.ownerKey)) return Role.OWNER;
        if (same(key, room.editorKey)) return Role.EDITOR;
        if (same(key, room.viewerKey)) return Role.VIEWER;
        return null;
    }

    // The invite keys, but only for someone who holds the owner key (otherwise null)
    public ShareKeys shareKeys(String roomId, String ownerKey) {
        if (roleFor(roomId, ownerKey) != Role.OWNER) return null;
        Room room = rooms.get(roomId);
        return new ShareKeys(room.editorKey, room.viewerKey);
    }

    // NEW: creates fresh invite keys, so every old link stops working (owner only, otherwise null)
    public ShareKeys resetShareKeys(String roomId, String ownerKey) {
        if (roleFor(roomId, ownerKey) != Role.OWNER) return null;
        Room room = rooms.get(roomId);
        room.editorKey = randomString(22, KEY_CHARS);
        room.viewerKey = randomString(22, KEY_CHARS);
        return new ShareKeys(room.editorKey, room.viewerKey);
    }

    // Compares two secrets in a way that does not leak, through timing, how much of the guess was right
    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String randomString(int length, String chars) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(chars.charAt(RANDOM.nextInt(chars.length())));
        }
        return sb.toString();
    }
}