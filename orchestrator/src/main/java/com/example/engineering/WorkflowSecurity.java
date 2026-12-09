package com.example.engineering;

import java.nio.charset.StandardCharsets;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class WorkflowSecurity {
    @Bean
    JwtDecoder decoder(@Value("${engineering.jwt-secret}") String secret,
                       @Value("${engineering.oidc-issuer}") String issuer) {
        if (!issuer.isBlank()) return JwtDecoders.fromIssuerLocation(issuer);
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32) return token -> { throw new JwtException("Configure authentication"); };
        return NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256")).macAlgorithm(MacAlgorithm.HS256).build();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http) {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("ROLE_");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                    .requestMatchers("/actuator/health", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/workflows/*/tasks/*/approval").hasRole("REVIEWER")
                    .requestMatchers(HttpMethod.POST, "/api/workflows/*/cancel").hasRole("ADMIN")
                    .requestMatchers(HttpMethod.POST, "/api/workflows", "/api/workflows/*/clarifications",
                            "/api/workflows/*/revisions").hasAnyRole("ENGINEER", "ADMIN")
                    .requestMatchers("/api/workflows/**", "/actuator/metrics/**").hasAnyRole("ENGINEER", "REVIEWER", "ADMIN")
                    .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.jwtAuthenticationConverter(converter))).build();
    }
}
