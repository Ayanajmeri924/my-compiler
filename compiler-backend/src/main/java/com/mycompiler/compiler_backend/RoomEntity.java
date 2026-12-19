package com.mycompiler.compiler_backend;

import jakarta.persistence.*;

import java.time.Instant;

// One saved workspace (the table is called "room")
@Entity
@Table(name = "room")
public class RoomEntity {

    @Id
    @Column(length = 12)
    private String id;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(nullable = false, length = 254)
    private String ownerEmail;

    @Column(nullable = false, length = 40)
    private String editorKey;

    @Column(nullable = false, length = 40)
    private String viewerKey;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    protected RoomEntity() {}   // needed by JPA

    public RoomEntity(String id, String name, String ownerEmail, String editorKey, String viewerKey) {
        this.id = id;
        this.name = name;
        this.ownerEmail = ownerEmail;
        this.editorKey = editorKey;
        this.viewerKey = viewerKey;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getOwnerEmail() { return ownerEmail; }
    public String getEditorKey() { return editorKey; }
    public String getViewerKey() { return viewerKey; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void setName(String name) { this.name = name; }
    public void setEditorKey(String editorKey) { this.editorKey = editorKey; }
    public void setViewerKey(String viewerKey) { this.viewerKey = viewerKey; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}