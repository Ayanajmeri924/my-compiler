package com.mycompiler.compiler_backend;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "app_user")
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 254)
    private String email;

    @Column(nullable = false, length = 20)
    private String displayName;

    @Column(nullable = false, length = 100)
    private String passwordHash;   // a BCrypt hash, never the password itself

    @Column(length = 20)
    private String provider;       // "google" when the account is signed in through Google, otherwise empty

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected AppUser() {}   // needed by JPA

    public AppUser(String email, String displayName, String passwordHash) {
        this.email = email;
        this.displayName = displayName;
        this.passwordHash = passwordHash;
    }

    // From now on this account signs in with Google. The old password is replaced by an unusable one.
    public void useGoogle(String unusablePasswordHash) {
        this.provider = "google";
        this.passwordHash = unusablePasswordHash;
    }

    public Long getId() { return id; }
    public String getEmail() { return email; }
    public String getDisplayName() { return displayName; }
    public String getPasswordHash() { return passwordHash; }
    public String getProvider() { return provider; }
    public Instant getCreatedAt() { return createdAt; }
}