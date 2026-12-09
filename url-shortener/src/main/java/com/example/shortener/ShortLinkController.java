package com.example.shortener;

import java.net.URI;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ShortLinkController {
    private final ShortLinks links;
    private final String baseUrl;

    ShortLinkController(ShortLinks links, @Value("${shortener.base-url}") String baseUrl) {
        this.links = links;
        this.baseUrl = baseUrl.replaceFirst("/+$", "");
    }

    @PostMapping("/api/urls")
    ResponseEntity<Created> create(@RequestBody Create request) {
        String code = links.create(request.destination(), request.alias(), request.expiresAt());
        URI shortUrl = URI.create(baseUrl + "/" + code);
        return ResponseEntity.created(shortUrl).body(new Created(code, shortUrl));
    }

    @GetMapping("/{code:[A-Za-z0-9_-]{4,32}}")
    ResponseEntity<Void> redirect(@PathVariable String code) {
        return ResponseEntity.status(HttpStatus.FOUND).location(links.redirect(code)).build();
    }

    @GetMapping("/api/urls/{code}/analytics")
    Analytics analytics(@PathVariable String code) {
        ShortLink link = links.analytics(code);
        return new Analytics(code, link.redirectCount(), link.createdAt(), link.lastAccessedAt(), link.expiresAt());
    }

    record Create(String destination, String alias, Instant expiresAt) {}
    record Created(String code, URI shortUrl) {}
    record Analytics(String code, long redirectCount, Instant createdAt, Instant lastAccessedAt, Instant expiresAt) {}
}
