package com.mycompiler.compiler_backend;

import jakarta.persistence.*;

import java.time.Instant;

// One saved file of a workspace
@Entity
@Table(name = "room_file", uniqueConstraints = @UniqueConstraint(columnNames = {"room_id", "name"}))
public class RoomFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "room_id", nullable = false, length = 12)
    private String roomId;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(nullable = false, columnDefinition = "text")
    private String content = "";

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    protected RoomFileEntity() {}   // needed by JPA

    public RoomFileEntity(String roomId, String name) {
        this.roomId = roomId;
        this.name = name;
    }

    public String getName() { return name; }
    public String getContent() { return content; }

    public void setContent(String content) { this.content = content; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}