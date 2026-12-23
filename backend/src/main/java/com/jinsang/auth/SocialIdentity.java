package com.jinsang.auth;

import jakarta.persistence.*;

@Entity
@Table(name = "social_identity")
class SocialIdentity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false, length = 16)
    private String provider;
    @Column(nullable = false, length = 255)
    private String subject;
    @Column(name = "member_id", nullable = false)
    private long memberId;

    protected SocialIdentity() {}

    SocialIdentity(String provider, String subject, long memberId) {
        this.provider = provider;
        this.subject = subject;
        this.memberId = memberId;
    }

    long ownerId() { return memberId; }
    String provider() { return provider; }
    String subject() { return subject; }
}
