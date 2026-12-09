package com.example.shortener;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ShortLinkRepository extends JpaRepository<ShortLink, String> {
    @Modifying
    @Query(value = """
            INSERT INTO short_link (code, destination) VALUES (:code, :destination)
            ON CONFLICT (code) DO NOTHING
            """, nativeQuery = true)
    int insert(@Param("code") String code, @Param("destination") String destination);

    @Modifying
    @Query("UPDATE ShortLink link SET link.redirectCount = link.redirectCount + 1 WHERE link.code = :code")
    int countRedirect(@Param("code") String code);
}
