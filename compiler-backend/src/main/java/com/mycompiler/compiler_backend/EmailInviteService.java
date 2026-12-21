package com.mycompiler.compiler_backend;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Service
public class EmailInviteService {

    private static final Logger log = LoggerFactory.getLogger(EmailInviteService.class);

    // The answer sent back to the browser: an HTTP status and a message to show
    public record Result(int status, String message) {}

    // Simple address check. It also rejects spaces and line breaks, which blocks email header tricks.
    private static final Pattern EMAIL = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$");

    private static final int MAX_PER_ROOM_PER_HOUR = 10;
    private static final int MAX_TOTAL_PER_HOUR = 50;
    private static final long HOUR_MS = 3_600_000L;

    private final RoomService roomService;
    private final ObjectProvider<JavaMailSender> mailSender;
    private final String mailHost;
    private final String from;
    private final String publicUrl;

    // when invitations were sent (used for the limits)
    private final Map<String, Deque<Long>> sentByRoom = new ConcurrentHashMap<>();
    private final Deque<Long> sentTotal = new ArrayDeque<>();

    public EmailInviteService(RoomService roomService,
                              ObjectProvider<JavaMailSender> mailSender,
                              @Value("${spring.mail.host:}") String mailHost,
                              @Value("${app.mail.from:}") String from,
                              @Value("${app.public-url:http://localhost:8080}") String publicUrl) {
        this.roomService = roomService;
        this.mailSender = mailSender;
        this.mailHost = mailHost;
        this.from = from;
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
    }

    public Result send(String roomId, String ownerKey, String email, String role) {
        if (!roomService.exists(roomId)) {
            return new Result(404, "Room not found.");
        }

        // Only someone who holds the owner key gets the invite keys
        RoomService.ShareKeys keys = roomService.shareKeys(roomId, ownerKey);
        if (keys == null) {
            return new Result(403, "Only the room owner can invite people.");
        }

        String address = email == null ? "" : email.strip();
        if (address.length() > 254 || !EMAIL.matcher(address).matches()) {
            return new Result(400, "That does not look like a valid email address.");
        }

        boolean editor = "editor".equals(role);
        if (!editor && !"viewer".equals(role)) {
            return new Result(400, "Choose editor or viewer.");
        }

        JavaMailSender sender = mailSender.getIfAvailable();
        if (sender == null || mailHost.isBlank() || from.isBlank()) {
            return new Result(503, "Email is not set up on this server yet.");
        }

        if (!allowSending(roomId)) {
            return new Result(429, "Too many invitations were sent. Please try again later.");
        }

        // The link is built here on the server, from our own setting
        String link = publicUrl + "/workspace.html?room=" + roomId + "&key=" + (editor ? keys.editorKey() : keys.viewerKey());
        String roleText = editor
                ? "an editor (you can edit the code, create files and run it)"
                : "a viewer (you can read the code, chat and talk, but not edit it)";

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(address);
        message.setSubject("You are invited to a coding room");
        message.setText("You have been invited to join a shared coding room as " + roleText + ".\n\n"
                + "Open this link to join:\n" + link + "\n\n"
                + "The link works like a key, so please do not share it with anyone else.\n"
                + "If you were not expecting this email, you can ignore it.\n");

        try {
            sender.send(message);
        } catch (Exception e) {
            // Details go to the server log only (never the link or keys)
            log.warn("Could not send an invitation email: {}", e.getMessage());
            return new Result(502, "The email could not be sent. Check the server's email settings.");
        }
        return new Result(200, "Invitation sent to " + address + ".");
    }

    // At most a few invitations per room and in total per hour
    private synchronized boolean allowSending(String roomId) {
        long now = System.currentTimeMillis();
        Deque<Long> room = sentByRoom.computeIfAbsent(roomId, k -> new ArrayDeque<>());
        removeOld(sentTotal, now);
        removeOld(room, now);

        if (room.size() >= MAX_PER_ROOM_PER_HOUR || sentTotal.size() >= MAX_TOTAL_PER_HOUR) {
            return false;
        }
        room.addLast(now);
        sentTotal.addLast(now);
        return true;
    }

    private void removeOld(Deque<Long> times, long now) {
        while (!times.isEmpty() && now - times.peekFirst() > HOUR_MS) {
            times.removeFirst();
        }
    }
}