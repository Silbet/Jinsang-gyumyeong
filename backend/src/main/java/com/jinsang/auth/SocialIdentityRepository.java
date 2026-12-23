package com.jinsang.auth;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface SocialIdentityRepository extends JpaRepository<SocialIdentity, Long> {
    Optional<SocialIdentity> findByProviderAndSubject(String provider, String subject);
    Optional<SocialIdentity> findByMemberIdAndProvider(long memberId, String provider);
    List<SocialIdentity> findByMemberId(long memberId);
}
