package com.jinsang.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "app_user")
class AppUser {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 254)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 16)
    private String status;

    protected AppUser() {}

    AppUser(String email, String passwordHash) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.status = "ACTIVE";
    }

    Long id() { return id; }
    String email() { return email; }
    String passwordHash() { return passwordHash; }
    void replacePasswordHash(String hash) { this.passwordHash = hash; }
    boolean active() { return "ACTIVE".equals(status); }
}
