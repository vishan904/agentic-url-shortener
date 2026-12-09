package com.example.shortener;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;

import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:postgresql://127.0.0.1:55432/shortener_test}",
        "shortener.base-url=http://short.example",
        "shortener.jwt-secret=integration-fixture-key-0123456789"
})
class ShortLinksIT {
    private static final String DESTINATION = "https://example.com/path?q=1";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private static final String TOKEN = testToken();

    @LocalServerPort
    int port;

    @MockitoSpyBean
    ShortLinks links;

    @org.springframework.beans.factory.annotation.Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void expiredLinksReturnGoneWithoutIncreasingCount() throws Exception {
        String code = code(create(DESTINATION));
        jdbc.update("UPDATE short_link SET expires_at = now() - interval '1 second' WHERE code=?", code);
        assertThat(get("/" + code).statusCode()).isEqualTo(410);
        assertCount(code, 0);
    }

    @Test
    void customAliasIsUnique() throws Exception {
        String alias = "demo-" + java.util.UUID.randomUUID().toString().substring(0, 12);
        String payload = "{\"destination\":\"https://example.com\",\"alias\":\"" + alias + "\"}";
        var first = HTTP.send(request("/api/urls").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(code(first)).isEqualTo(alias);
        var duplicate = HTTP.send(request("/api/urls").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(duplicate.statusCode()).isEqualTo(409);
    }

    @Test
    void createsShortUrlWithZeroRedirects() throws Exception {
        var response = create("http://example.com/path");
        assertThat(response.statusCode()).isEqualTo(201);
        String code = code(response);
        assertThat(code).matches("[A-Za-z0-9_-]{11}");
        assertThat(response.headers().firstValue("Location")).contains("http://short.example/" + code);
        assertThat(JsonPath.<String>read(response.body(), "$.shortUrl")).isEqualTo("http://short.example/" + code);
        assertCount(code, 0);
    }

    @Test
    void redirectsAndCountsEachRequest() throws Exception {
        String code = code(create(DESTINATION));
        for (int i = 0; i < 2; i++) {
            var response = get("/" + code);
            assertThat(response.statusCode()).isEqualTo(302);
            assertThat(response.headers().firstValue("Location")).contains(DESTINATION);
        }
        assertCount(code, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "file:///etc/passwd", "data:text/plain,sample",
            "https:///missing-host", "https://example.com/invalid space", "//example.com"})
    void rejectsInvalidDestinations(String destination) throws Exception {
        var response = create(destination);
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
    }

    @Test
    void missingCodeReturnsNotFound() throws Exception {
        assertThat(get("/NotFound123").statusCode()).isEqualTo(404);
        assertThat(get("/api/urls/NotFound123/analytics").statusCode()).isEqualTo(404);
    }

    @Test
    void retriesDatabaseCollisionWithoutReplacingExistingLink() throws Exception {
        String existing = code(create(DESTINATION));
        String replacement = links.nextCode();
        doReturn(existing, replacement).when(links).nextCode();

        var response = create("https://example.org");
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(code(response)).isEqualTo(replacement);
        assertThat(get("/" + existing).headers().firstValue("Location")).contains(DESTINATION);
        assertThat(get("/" + replacement).headers().firstValue("Location")).contains("https://example.org");
    }

    @ParameterizedTest
    @ValueSource(ints = {32, 64})
    void countsConcurrentRedirectsWithoutLosingUpdates(int parallelRequests) throws Exception {
        String code = code(create(DESTINATION));
        assertCount(code, 0);
        var start = new CompletableFuture<Void>();
        var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < parallelRequests; i++) {
            requests.add(start.thenCompose(ignored ->
                    HTTP.sendAsync(request("/" + code).GET().build(), HttpResponse.BodyHandlers.ofString())));
        }
        start.complete(null);
        CompletableFuture.allOf(requests.toArray(CompletableFuture[]::new)).get(30, TimeUnit.SECONDS);
        for (var request : requests) {
            assertThat(request.join().statusCode()).isEqualTo(302);
        }
        assertCount(code, parallelRequests);
    }

    private HttpResponse<String> create(String destination) throws IOException, InterruptedException {
        return HTTP.send(request("/api/urls").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"destination\":\"" + destination + "\"}")).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        return HTTP.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + TOKEN)
                .timeout(Duration.ofSeconds(15));
    }

    private static String testToken() {
        try {
            var header = new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.HS256);
            var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder().subject("test-engineer")
                    .claim("roles", java.util.List.of("ENGINEER"))
                    .expirationTime(java.util.Date.from(java.time.Instant.now().plusSeconds(600))).build();
            var jwt = new com.nimbusds.jwt.SignedJWT(header, claims);
            jwt.sign(new com.nimbusds.jose.crypto.MACSigner("integration-fixture-key-0123456789"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (com.nimbusds.jose.JOSEException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String code(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(201);
        return JsonPath.read(response.body(), "$.code");
    }

    private void assertCount(String code, int count) throws Exception {
        var response = get("/api/urls/" + code + "/analytics");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<Integer>read(response.body(), "$.redirectCount")).isEqualTo(count);
    }
}
