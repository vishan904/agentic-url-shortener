package com.example.shortener;

import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ShortLinkRepository extends JpaRepository<ShortLink, String> {
    @Modifying
    @Query(value = """
            INSERT INTO short_link (code, destination, expires_at) VALUES (:code, :destination, :expiresAt)
            ON CONFLICT (code) DO NOTHING
            """, nativeQuery = true)
    int insert(@Param("code") String code, @Param("destination") String destination,
               @Param("expiresAt") Instant expiresAt);

    @Modifying
    @Query("""
            UPDATE ShortLink link SET link.redirectCount = link.redirectCount + 1,
              link.lastAccessedAt = CURRENT_TIMESTAMP WHERE link.code = :code
              AND (link.expiresAt IS NULL OR link.expiresAt > CURRENT_TIMESTAMP)
            """)
    int countRedirect(@Param("code") String code);
}
