package com.mycompiler.compiler_backend;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class RoomSocketHandler extends TextWebSocketHandler {

    private static final int MAX_FILES = 20;
    private static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]{0,40}\\.(java|py)$");

    private static final int MAX_CHAT_HISTORY = 100;
    private static final int MAX_CHAT_LENGTH = 1000;
    private static final int MAX_SIGNAL_LENGTH = 50_000;

    // NEW (2b): more messages than this in one second means something is wrong
    private static final int MAX_MESSAGES_PER_SECOND = 150;

    private final RoomService roomService;
    private final int maxPeople;   // NEW (2b)

    // room id -> the live connections inside that room
    private final Map<String, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();

    // room id -> its files (file name -> text), kept so people who join late get them
    private final Map<String, Map<String, String>> roomFiles = new ConcurrentHashMap<>();

    // room id -> the latest chat messages, each stored as  nickname|time|text
    private final Map<String, Deque<String>> roomChat = new ConcurrentHashMap<>();

    // Makes sure two people who join at the same moment get different names and colours
    private final Object joinLock = new Object();

    // Counts voice joins, so the list of people in voice is in the order they joined
    private final AtomicLong voiceCounter = new AtomicLong();

    public RoomSocketHandler(RoomService roomService,
                             @Value("${app.max-people-per-room:15}") int maxPeople) {
        this.roomService = roomService;
        this.maxPeople = maxPeople;
    }

    // Someone connects: ws://localhost:8080/ws?room=abc123&nick=Ayan&key=...
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String roomId = param(session, "room");

        if (roomId == null || !roomService.exists(roomId)) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Room not found"));
            return;
        }

        // The key decides who you are. A wrong or missing key means no entry.
        RoomService.Role role = roomService.roleFor(roomId, param(session, "key"));
        if (role == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("No access"));
            return;
        }

        String nick = null;
        synchronized (joinLock) {
            // NEW (2b): a full room turns visitors away (the owner can always come in)
            if (role != RoomService.Role.OWNER && isFull(roomId)) {
                // nick stays null, we close below
            } else {
                // If the name is already taken in this room, a number is added (Ayan -> Ayan2)
                nick = uniqueNick(roomId, cleanNick(param(session, "nick")));
                session.getAttributes().put("roomId", roomId);
                session.getAttributes().put("nick", nick);
                session.getAttributes().put("role", role);
                session.getAttributes().put("color", pickColor(roomId));
                rooms.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(session);
            }
        }
        if (nick == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Room is full"));
            return;
        }

        // Tell the person their final nickname and their role
        send(session, "you|" + nick + "|" + role.name().toLowerCase());

        // Send the newcomer the list of files, then the text of each one
        Map<String, String> files = roomFiles.computeIfAbsent(roomId,
                k -> Collections.synchronizedMap(new LinkedHashMap<>()));
        Map<String, String> snapshot;
        synchronized (files) {
            snapshot = new LinkedHashMap<>(files);
        }
        send(session, "files|" + String.join(",", snapshot.keySet()));
        snapshot.forEach((name, text) -> send(session, "code|" + name + "|" + text));

        // Send the newcomer the recent chat messages ("chathist" = old messages, no pop-up or sound)
        Deque<String> chat = roomChat.get(roomId);
        if (chat != null) {
            List<String> history;
            synchronized (chat) {
                history = new ArrayList<>(chat);
            }
            for (String entry : history) {
                send(session, "chathist|" + entry);
            }
        }

        // Who is in voice right now
        send(session, "voicelist|" + voiceNames(roomId));

        broadcastUsers(roomId);
    }

    // A message arrives from one person, in the form  type|payload
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String roomId = (String) session.getAttributes().get("roomId");
        if (roomId == null) return;

        // NEW (2b): flood guard
        if (isFlooding(session)) {
            closeQuietly(session, "Too many messages");
            return;
        }

        // Viewers can read, chat and talk, but their edits are ignored
        RoomService.Role role = (RoomService.Role) session.getAttributes().get("role");
        boolean canEdit = role == RoomService.Role.OWNER || role == RoomService.Role.EDITOR;

        String[] parts = message.getPayload().split("\\|", 2);
        String type = parts[0];
        String payload = parts.length > 1 ? parts[1] : "";

        switch (type) {
            case "typing" -> {
                if (!canEdit) return;
                String nick = (String) session.getAttributes().get("nick");
                broadcast(roomId, "typing|" + nick, session);
            }
            case "cursor" -> {
                String nick = (String) session.getAttributes().get("nick");
                broadcast(roomId, "cursor|" + nick + "|" + payload, session);
            }
            case "code" -> {
                if (!canEdit) return;

                // payload = fileName|text   (a new file name creates the file)
                int bar = payload.indexOf('|');
                if (bar < 0) return;
                String name = payload.substring(0, bar);
                String text = payload.substring(bar + 1);
                if (!FILE_NAME.matcher(name).matches()) return;

                Map<String, String> files = roomFiles.computeIfAbsent(roomId,
                        k -> Collections.synchronizedMap(new LinkedHashMap<>()));
                if (!files.containsKey(name) && files.size() >= MAX_FILES) return;

                files.put(name, text);
                broadcast(roomId, "code|" + name + "|" + text, session);
            }
            case "delfile" -> {
                if (!canEdit) return;

                Map<String, String> files = roomFiles.get(roomId);
                // a room always keeps at least one file
                if (files != null && files.size() > 1 && files.remove(payload) != null) {
                    broadcast(roomId, "delfile|" + payload, session);
                }
            }
            case "chat" -> {
                String text = payload.strip();
                if (text.isEmpty()) return;
                if (text.length() > MAX_CHAT_LENGTH) text = text.substring(0, MAX_CHAT_LENGTH);

                String nick = (String) session.getAttributes().get("nick");
                String entry = nick + "|" + System.currentTimeMillis() + "|" + text;

                Deque<String> chat = roomChat.computeIfAbsent(roomId, k -> new ArrayDeque<>());
                synchronized (chat) {
                    chat.addLast(entry);
                    while (chat.size() > MAX_CHAT_HISTORY) chat.removeFirst();
                }
                broadcast(roomId, "chat|" + entry, null);   // to everyone, including the sender
            }
            // Someone joins or leaves the voice call
            case "voice" -> {
                if (payload.equals("join")) {
                    session.getAttributes().put("voiceOrder", voiceCounter.incrementAndGet());
                } else if (payload.equals("leave")) {
                    session.getAttributes().remove("voiceOrder");
                } else {
                    return;
                }
                broadcast(roomId, "voicelist|" + voiceNames(roomId), null);
            }
            // A private message for one person (used to set up voice connections).
            // payload = toNickname|data   ->   the target receives  signal|fromNickname|data
            case "signal" -> {
                int bar = payload.indexOf('|');
                if (bar < 0 || payload.length() > MAX_SIGNAL_LENGTH) return;

                String to = payload.substring(0, bar);
                String data = payload.substring(bar + 1);
                String from = (String) session.getAttributes().get("nick");

                WebSocketSession target = findByNick(roomId, to);
                if (target != null) send(target, "signal|" + from + "|" + data);
            }
            // NEW (2b): the owner changes someone's role while they are in the room.
            // payload = nickname|editor   or   nickname|viewer
            case "setrole" -> {
                if (role != RoomService.Role.OWNER) return;   // only the owner can do this

                int bar = payload.indexOf('|');
                if (bar < 0) return;
                String targetNick = payload.substring(0, bar);
                String newRole = payload.substring(bar + 1);
                if (!newRole.equals("editor") && !newRole.equals("viewer")) return;

                WebSocketSession target = findByNick(roomId, targetNick);
                if (target == null || target.getAttributes().get("role") == RoomService.Role.OWNER) return;

                target.getAttributes().put("role",
                        newRole.equals("editor") ? RoomService.Role.EDITOR : RoomService.Role.VIEWER);
                send(target, "role|" + newRole);   // their page switches to read-only or editable
                broadcastUsers(roomId);            // everyone's people list shows the new role
            }
            // NEW (2b): the owner removes someone from the room. payload = nickname
            case "kick" -> {
                if (role != RoomService.Role.OWNER) return;

                WebSocketSession target = findByNick(roomId, payload);
                if (target == null || target.getAttributes().get("role") == RoomService.Role.OWNER) return;

                send(target, "kicked|");
                closeQuietly(target, "Removed by the owner");
            }
            default -> { }   // ignore unknown messages
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        String roomId = (String) session.getAttributes().get("roomId");
        if (roomId == null) return;

        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        members.remove(session);
        if (members.isEmpty()) {
            rooms.remove(roomId);   // the room's files and chat are kept, in case people come back
        } else {
            broadcastUsers(roomId);
            broadcast(roomId, "voicelist|" + voiceNames(roomId), null);
        }
    }

    // NEW (2b): is the room at its limit?
    public boolean isFull(String roomId) {
        Set<WebSocketSession> members = rooms.get(roomId);
        return members != null && members.size() >= maxPeople;
    }

    // Is there a connected person with this nickname in this room?
    public boolean hasMember(String roomId, String nick) {
        return roomId != null && nick != null && findByNick(roomId, nick) != null;
    }

    // Send a text to everyone in the room except the person with this nickname
    public void broadcastExceptNick(String roomId, String text, String exceptNick) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        for (WebSocketSession s : members) {
            if (exceptNick == null || !exceptNick.equals(s.getAttributes().get("nick"))) {
                send(s, text);
            }
        }
    }

    // NEW (2b): the connection of the person with this nickname (or null)
    private WebSocketSession findByNick(String roomId, String nick) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null || nick == null) return null;

        for (WebSocketSession s : members) {
            if (nick.equals(s.getAttributes().get("nick"))) return s;
        }
        return null;
    }

    // NEW (2b): counts messages in one-second windows
    private boolean isFlooding(WebSocketSession session) {
        long now = System.currentTimeMillis();
        Map<String, Object> attributes = session.getAttributes();

        Long windowStart = (Long) attributes.get("windowStart");
        if (windowStart == null || now - windowStart >= 1000) {
            attributes.put("windowStart", now);
            attributes.put("messageCount", 1);
            return false;
        }

        int count = (Integer) attributes.get("messageCount") + 1;
        attributes.put("messageCount", count);
        return count > MAX_MESSAGES_PER_SECOND;
    }

    // The nickname, or the nickname with a number added if someone in the room already has it
    private String uniqueNick(String roomId, String nick) {
        Set<String> taken = new HashSet<>();
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members != null) {
            for (WebSocketSession s : members) {
                taken.add((String) s.getAttributes().get("nick"));
            }
        }
        if (!taken.contains(nick)) return nick;

        String base = nick.length() > 17 ? nick.substring(0, 17) : nick;
        int number = 2;
        while (taken.contains(base + number)) number++;
        return base + number;
    }

    // The smallest colour number (0, 1, 2, ...) that nobody in the room is using
    private int pickColor(String roomId) {
        Set<Integer> used = new HashSet<>();
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members != null) {
            for (WebSocketSession s : members) {
                Object color = s.getAttributes().get("color");
                if (color instanceof Integer number) used.add(number);
            }
        }
        int color = 0;
        while (used.contains(color)) color++;
        return color;
    }

    // Nicknames of everyone in voice, in the order they joined:  Ayan,Sam
    private String voiceNames(String roomId) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return "";

        return members.stream()
                .filter(s -> s.getAttributes().get("voiceOrder") instanceof Long)
                .sorted(Comparator.comparingLong((WebSocketSession s) -> (Long) s.getAttributes().get("voiceOrder")))
                .map(s -> (String) s.getAttributes().get("nick"))
                .collect(Collectors.joining(","));
    }

    // Each entry carries the colour number and the role:  users|Ayan:0:owner,Sam:1:viewer
    private void broadcastUsers(String roomId) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        String entries = members.stream()
                .map(s -> s.getAttributes().get("nick") + ":" + s.getAttributes().get("color") + ":"
                        + ((RoomService.Role) s.getAttributes().get("role")).name().toLowerCase())
                .collect(Collectors.joining(","));
        broadcast(roomId, "users|" + entries, null);
    }

    // Send a text to everyone in the room, except one session (pass null to include everyone)
    private void broadcast(String roomId, String text, WebSocketSession except) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        for (WebSocketSession s : members) {
            if (s != except) send(s, text);
        }
    }

    private void send(WebSocketSession session, String text) {
        if (!session.isOpen()) return;
        try {
            synchronized (session) {   // a session must not send two things at once
                session.sendMessage(new TextMessage(text));
            }
        } catch (IOException ignored) { }
    }

    // NEW (2b): close a connection with a reason
    private void closeQuietly(WebSocketSession session, String reason) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION.withReason(reason));
        } catch (IOException ignored) { }
    }

    private String param(WebSocketSession session, String name) {
        URI uri = session.getUri();
        if (uri == null) return null;
        String value = UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst(name);
        return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);
    }

    // Our messages use "|", "," and ":" as separators, so remove them from nicknames
    private String cleanNick(String raw) {
        String clean = raw == null ? "" : raw.replaceAll("[|,:\\p{Cntrl}]", "").trim();
        if (clean.length() > 20) clean = clean.substring(0, 20);
        return clean.isEmpty() ? "Guest" : clean;
    }
}