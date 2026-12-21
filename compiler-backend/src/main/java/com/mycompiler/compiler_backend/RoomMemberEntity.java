package com.mycompiler.compiler_backend;

import jakarta.persistence.*;

import java.time.Instant;

// One invited person in one workspace, with the role they were given
@Entity
@Table(name = "room_member", uniqueConstraints = @UniqueConstraint(columnNames = {"room_id", "user_email"}))
public class RoomMemberEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false, length = 12)
    private String roomId;

    @Column(name = "user_email", nullable = false, length = 254)
    private String userEmail;

    @Column(nullable = false, length = 10)
    private String role;   // "editor" or "viewer"

    @Column(nullable = false)
    private Instant joinedAt = Instant.now();

    protected RoomMemberEntity() {}   // needed by JPA

    public RoomMemberEntity(String roomId, String userEmail, String role) {
        this.roomId = roomId;
        this.userEmail = userEmail;
        this.role = role;
    }

    public String getRoomId() { return roomId; }
    public String getUserEmail() { return userEmail; }
    public String getRole() { return role; }

    public void setRole(String role) { this.role = role; }
}