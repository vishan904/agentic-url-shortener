package com.example.engineering;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:postgresql://127.0.0.1:55432/engineering_test",
        "engineering.jwt-secret=integration-fixture-key-0123456789",
        "engineering.fixtures=../demo/fixtures"
})
class OrchestrationIT {
    private static final String KEY = "integration-fixture-key-0123456789";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TempDir
    static java.nio.file.Path scratch;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void paths(DynamicPropertyRegistry registry) {
        registry.add("engineering.workspace", () -> scratch.resolve("work").toString());
        registry.add("engineering.build-queue", () -> scratch.resolve("queue").toString());
    }

    @Test
    void enforcesRolesAndRejectsStaleReviewAfterSelectiveReplanning() throws Exception {
        String base = "/api/workflows";
        String author = token("test-author", "ENGINEER");
        String reviewer = token("test-reviewer", "REVIEWER");
        String admin = token("test-admin", "ADMIN");
        assertThat(call(base, null, null).statusCode()).isEqualTo(401);
        assertThat(call(base, "invalid.jwt.token", null).statusCode()).isEqualTo(401);
        var created = call(base, author, Map.of("scenario", "GREENFIELD", "mode", "DETERMINISTIC",
                "requirement", "Create and test a URL shortener"));
        assertThat(created.statusCode()).isEqualTo(201);
        String run = base + "/" + JsonPath.<String>read(created.body(), "$.id");
        String artifact = run + "/artifacts/CHANGE_REVIEW";
        String endpoint = run + "/tasks/CHANGE_REVIEW/approval";
        String first = waitFor(artifact, reviewer, "$[0].version", 1);
        String digest = JsonPath.read(first, "$[0].sha256");
        String content = JsonPath.read(first, "$[0].content");
        var approval = Map.of("version", 1, "hash", digest,
                "baseline", content.lines().findFirst().orElseThrow().substring("Baseline: ".length()),
                "approved", true, "reason", "Test identity verified this version");
        assertThat(call(endpoint, author, approval).statusCode()).isEqualTo(403);
        assertThat(call(run + "/revisions", author, Map.of("upstream", "ARCHITECTURE",
                "text", "Keep the database increment atomic", "reason", "Test revision")).statusCode()).isEqualTo(204);
        waitFor(artifact, reviewer, "$[1].version", 2);
        assertThat(call(endpoint, reviewer, approval).statusCode()).isEqualTo(409);
        String state = call(run, author, null).body();
        assertThat(JsonPath.<List<Integer>>read(state, "$.tasks[?(@.kind == 'IMPACT')].version")).containsExactly(1);
        assertThat(JsonPath.<List<Integer>>read(state, "$.tasks[?(@.kind == 'ARCHITECTURE')].version")).containsExactly(2);
        assertThat(call(run + "/cancel", admin, Map.of()).statusCode()).isEqualTo(202);
        waitFor(run, author, "$.workflow.status", "CANCELLED");
        assertThat(call(run + "/audit", author, null).body()).contains("ROLLBACK_VERIFIED", "REPLANNED");
    }

    private String waitFor(String path, String token, String expression, Object expected) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        String body = "";
        while (System.nanoTime() < end) {
            body = call(path, token, null).body();
            try {
                if (expected.equals(JsonPath.read(body, expression))) return body;
            } catch (com.jayway.jsonpath.PathNotFoundException ignored) {}
            Thread.sleep(200);
        }
        throw new AssertionError("Did not observe " + expected + " from " + path + ": " + body);
    }

    private HttpResponse<String> call(String path, String token, Map<String, ?> body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String token(String subject, String role) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), new JWTClaimsSet.Builder()
                .subject(subject).claim("roles", List.of(role))
                .expirationTime(Date.from(Instant.now().plusSeconds(600))).build());
        jwt.sign(new MACSigner(KEY.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }
}
