package com.mycompiler.compiler_backend;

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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
public class RoomSocketHandler extends TextWebSocketHandler {

    private final RoomService roomService;

    // room id -> the live connections inside that room
    private final Map<String, Set<WebSocketSession>> rooms = new ConcurrentHashMap<>();

    public RoomSocketHandler(RoomService roomService) {
        this.roomService = roomService;
    }

    // Someone connects: ws://localhost:8080/ws?room=abc123&nick=Ayan
    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        String roomId = param(session, "room");
        String nick = cleanNick(param(session, "nick"));

        if (roomId == null || !roomService.exists(roomId)) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Room not found"));
            return;
        }

        session.getAttributes().put("roomId", roomId);
        session.getAttributes().put("nick", nick);
        rooms.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(session);

        broadcastUsers(roomId);
    }

    // A message arrives from one person, in the form  type|payload
    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String roomId = (String) session.getAttributes().get("roomId");
        if (roomId == null) return;

        String[] parts = message.getPayload().split("\\|", 2);
        if (parts[0].equals("typing")) {
            String nick = (String) session.getAttributes().get("nick");
            broadcast(roomId, "typing|" + nick, session);   // tell everyone except the sender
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
            rooms.remove(roomId);
        } else {
            broadcastUsers(roomId);
        }
    }

    private void broadcastUsers(String roomId) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        String names = members.stream()
                .map(s -> (String) s.getAttributes().get("nick"))
                .collect(Collectors.joining(","));
        broadcast(roomId, "users|" + names, null);
    }

    // Send a text to everyone in the room, except one session (pass null to include everyone)
    private void broadcast(String roomId, String text, WebSocketSession except) {
        Set<WebSocketSession> members = rooms.get(roomId);
        if (members == null) return;

        TextMessage message = new TextMessage(text);
        for (WebSocketSession s : members) {
            if (s == except || !s.isOpen()) continue;
            try {
                synchronized (s) {          // a session must not send two things at once
                    s.sendMessage(message);
                }
            } catch (IOException ignored) {}
        }
    }

    private String param(WebSocketSession session, String name) {
        URI uri = session.getUri();
        if (uri == null) return null;
        String value = UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst(name);
        return value == null ? null : UriUtils.decode(value, StandardCharsets.UTF_8);
    }

    // Our messages use "|" and "," as separators, so remove them from nicknames
    private String cleanNick(String raw) {
        String clean = raw == null ? "" : raw.replaceAll("[|,\\p{Cntrl}]", "").trim();
        if (clean.length() > 20) clean = clean.substring(0, 20);
        return clean.isEmpty() ? "Guest" : clean;
    }
}