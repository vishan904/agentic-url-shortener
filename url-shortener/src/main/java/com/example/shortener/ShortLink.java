package com.example.shortener;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import java.time.Instant;

@Entity
class ShortLink {
    @Id
    @Column(length = 11)
    private String code;

    @Column(nullable = false, length = 2048)
    private String destination;

    @Column(nullable = false)
    private long redirectCount;

    private Instant expiresAt;
    private Instant createdAt;
    private Instant lastAccessedAt;

    protected ShortLink() {
    }

    String destination() {
        return destination;
    }

    long redirectCount() {
        return redirectCount;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    Instant createdAt() {
        return createdAt;
    }

    Instant lastAccessedAt() {
        return lastAccessedAt;
    }
}
