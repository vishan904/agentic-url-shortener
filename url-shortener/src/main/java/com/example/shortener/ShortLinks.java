package com.example.shortener;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class ShortLinks {
    private final ShortLinkRepository repository;
    private final SecureRandom random = new SecureRandom();

    ShortLinks(ShortLinkRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public String create(String destination, String alias, Instant expiresAt) {
        URI uri = validate(destination);
        if (expiresAt != null && !expiresAt.isAfter(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expiration must be in the future");
        }
        if (alias != null) {
            if (!alias.matches("[A-Za-z0-9_-]{4,32}") || alias.equals("actuator") || alias.equals("swagger-ui")
                    || alias.equals("error") || alias.equals("favicon")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or reserved alias");
            }
            if (repository.insert(alias, uri.toString(), expiresAt) == 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Alias is already in use");
            }
            return alias;
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            String code = nextCode();
            if (repository.insert(code, uri.toString(), expiresAt) == 1) {
                return code;
            }
        }
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to allocate a short code");
    }

    @Transactional
    public URI redirect(String code) {
        if (repository.countRedirect(code) == 0) {
            find(code);
            throw new ResponseStatusException(HttpStatus.GONE, "Short URL has expired");
        }
        return URI.create(find(code).destination());
    }

    public ShortLink analytics(String code) {
        return find(code);
    }

    String nextCode() {
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private ShortLink find(String code) {
        return repository.findById(code).orElseThrow(ShortLinks::missingLink);
    }

    private static ResponseStatusException missingLink() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found");
    }

    private static URI validate(String destination) {
        if (destination != null && destination.length() <= 2048) {
            try {
                URI uri = new URI(destination);
                if (uri.getHost() != null && uri.getUserInfo() == null
                        && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                    return uri;
                }
            } catch (URISyntaxException exception) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid destination URL");
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An HTTP or HTTPS destination URL is required");
    }
}
