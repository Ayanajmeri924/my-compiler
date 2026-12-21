package com.mycompiler.compiler_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class RoomService {

    public enum Role { OWNER, EDITOR, VIEWER }

    // What the dashboard shows (updatedAt is an ISO date text)
    public record RoomInfo(String id, String name, String updatedAt) {}
    public record SharedRoomInfo(String id, String name, String role, String updatedAt) {}

    // The two invite keys. Only the owner can ask for these.
    public record ShareKeys(String editorKey, String viewerKey) {}

    private static final String ID_CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final String KEY_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int MAX_NAME_LENGTH = 40;

    private final RoomRepository rooms;
    private final RoomMemberRepository members;
    private final RoomFileStore fileStore;
    private final int maxRoomsPerUser;

    public RoomService(RoomRepository rooms,
                       RoomMemberRepository members,
                       RoomFileStore fileStore,
                       @Value("${app.max-rooms-per-user:20}") int maxRoomsPerUser) {
        this.rooms = rooms;
        this.members = members;
        this.fileStore = fileStore;
        this.maxRoomsPerUser = maxRoomsPerUser;
    }

    public int maxRoomsPerUser() {
        return maxRoomsPerUser;
    }

    // Creates a workspace owned by this person. Returns null if they already have the maximum number.
    @Transactional
    public RoomInfo createRoom(String ownerEmail, String name) {
        if (rooms.countByOwnerEmail(ownerEmail) >= maxRoomsPerUser) return null;

        String id;
        do {
            id = randomString(6, ID_CHARS);
        } while (rooms.existsById(id));

        RoomEntity room = rooms.save(new RoomEntity(
                id, cleanName(name), ownerEmail, randomString(22, KEY_CHARS), randomString(22, KEY_CHARS)));
        return info(room);
    }

    public boolean exists(String roomId) {
        return roomId != null && rooms.existsById(roomId);
    }

    public String nameOf(String roomId) {
        return rooms.findById(roomId).map(RoomEntity::getName).orElse("");
    }

    // Who is this person in this workspace? OWNER, or the role they were invited with, or null (no access).
    public Role roleFor(String roomId, String userEmail) {
        if (roomId == null || userEmail == null) return null;

        RoomEntity room = rooms.findById(roomId).orElse(null);
        if (room == null) return null;
        if (userEmail.equals(room.getOwnerEmail())) return Role.OWNER;

        return members.findByRoomIdAndUserEmail(roomId, userEmail)
                .map(member -> toRole(member.getRole()))
                .orElse(null);
    }

    // Opening an invite link: if the key is right, the person becomes a saved member with that role.
    // Someone who already has access keeps the role they have.
    @Transactional
    public Role redeem(String roomId, String key, String userEmail) {
        Role current = roleFor(roomId, userEmail);
        if (current != null) return current;
        if (userEmail == null || key == null || key.isEmpty()) return null;

        RoomEntity room = rooms.findById(roomId).orElse(null);
        if (room == null) return null;

        String role;
        if (same(key, room.getEditorKey())) role = "editor";
        else if (same(key, room.getViewerKey())) role = "viewer";
        else return null;

        members.save(new RoomMemberEntity(roomId, userEmail, role));
        return toRole(role);
    }

    public boolean isOwner(String roomId, String userEmail) {
        return ownedBy(roomId, userEmail) != null;
    }

    // The invite keys, but only for the owner (otherwise null)
    public ShareKeys shareKeys(String roomId, String userEmail) {
        RoomEntity room = ownedBy(roomId, userEmail);
        return room == null ? null : new ShareKeys(room.getEditorKey(), room.getViewerKey());
    }

    // New invite keys: every old link stops working (owner only, otherwise null)
    @Transactional
    public ShareKeys resetShareKeys(String roomId, String userEmail) {
        RoomEntity room = ownedBy(roomId, userEmail);
        if (room == null) return null;

        room.setEditorKey(randomString(22, KEY_CHARS));
        room.setViewerKey(randomString(22, KEY_CHARS));
        rooms.save(room);
        return new ShareKeys(room.getEditorKey(), room.getViewerKey());
    }

    // Renames the workspace. Returns the cleaned name, or null if this person is not the owner.
    @Transactional
    public String rename(String roomId, String userEmail, String newName) {
        RoomEntity room = ownedBy(roomId, userEmail);
        if (room == null) return null;

        room.setName(cleanName(newName));
        rooms.save(room);
        return room.getName();
    }

    // The owner changes the role of an invited person (saved). Returns false if that is not possible.
    @Transactional
    public boolean setMemberRole(String roomId, String ownerEmail, String targetEmail, String newRole) {
        if (ownedBy(roomId, ownerEmail) == null || targetEmail == null) return false;
        if (!newRole.equals("editor") && !newRole.equals("viewer")) return false;

        RoomMemberEntity member = members.findByRoomIdAndUserEmail(roomId, targetEmail).orElse(null);
        if (member == null) return false;

        member.setRole(newRole);
        members.save(member);
        return true;
    }

    // The owner removes an invited person: they lose their access
    @Transactional
    public boolean removeMember(String roomId, String ownerEmail, String targetEmail) {
        if (ownedBy(roomId, ownerEmail) == null || targetEmail == null) return false;

        members.deleteByRoomIdAndUserEmail(roomId, targetEmail);
        return true;
    }

    // An invited person leaves a workspace by themselves
    @Transactional
    public void leave(String roomId, String userEmail) {
        if (roomId == null || userEmail == null) return;
        members.deleteByRoomIdAndUserEmail(roomId, userEmail);
    }

    // The workspaces this person owns, newest first
    public List<RoomInfo> roomsOf(String userEmail) {
        return rooms.findByOwnerEmailOrderByUpdatedAtDesc(userEmail).stream().map(this::info).toList();
    }

    // The workspaces other people invited this person to, newest first
    public List<SharedRoomInfo> sharedWith(String userEmail) {
        Map<String, String> roleByRoom = new HashMap<>();
        for (RoomMemberEntity member : members.findByUserEmail(userEmail)) {
            roleByRoom.put(member.getRoomId(), member.getRole());
        }
        if (roleByRoom.isEmpty()) return List.of();

        return rooms.findAllById(roleByRoom.keySet()).stream()
                .sorted(Comparator.comparing(RoomEntity::getUpdatedAt).reversed())
                .map(room -> new SharedRoomInfo(room.getId(), room.getName(),
                        roleByRoom.get(room.getId()), room.getUpdatedAt().toString()))
                .toList();
    }

    // Deletes the workspace, its files and its members (owner only)
    @Transactional
    public boolean delete(String roomId, String userEmail) {
        RoomEntity room = ownedBy(roomId, userEmail);
        if (room == null) return false;

        fileStore.deleteAll(roomId);
        members.deleteByRoomId(roomId);
        rooms.delete(room);
        return true;
    }

    // No control characters, at most 40 characters, never empty
    public static String cleanName(String raw) {
        String clean = raw == null ? "" : raw.replaceAll("\\p{Cntrl}", "").strip();
        if (clean.length() > MAX_NAME_LENGTH) clean = clean.substring(0, MAX_NAME_LENGTH).strip();
        return clean.isEmpty() ? "Untitled workspace" : clean;
    }

    private Role toRole(String role) {
        return "editor".equals(role) ? Role.EDITOR : Role.VIEWER;
    }

    private RoomEntity ownedBy(String roomId, String userEmail) {
        if (roomId == null || userEmail == null) return null;
        RoomEntity room = rooms.findById(roomId).orElse(null);
        return room != null && userEmail.equals(room.getOwnerEmail()) ? room : null;
    }

    private RoomInfo info(RoomEntity room) {
        return new RoomInfo(room.getId(), room.getName(), room.getUpdatedAt().toString());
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