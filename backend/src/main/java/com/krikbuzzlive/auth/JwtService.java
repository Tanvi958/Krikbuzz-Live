package com.krikbuzzlive.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    private final ObjectMapper objectMapper;
    private final byte[] secretBytes;
    private final long ttlSeconds;
    private final String headerB64;

    public JwtService(
            ObjectMapper objectMapper,
            @Value("${krikbuzz.auth.jwt-secret:}") String configuredSecret,
            @Value("${krikbuzz.auth.jwt-ttl-seconds:86400}") long ttlSeconds
    ) {
        this.objectMapper = objectMapper;
        this.ttlSeconds = ttlSeconds;
        if (configuredSecret == null || configuredSecret.isBlank()) {
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secretBytes = random;
            log.warn("JWT_SECRET is not set; generated an ephemeral in-memory signing key. Set JWT_SECRET in production.");
        } else {
            this.secretBytes = configuredSecret.getBytes(StandardCharsets.UTF_8);
        }
        this.headerB64 = B64_ENC.encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes(StandardCharsets.UTF_8));
    }

    public String issueToken(UserView user) {
        long now = Instant.now().getEpochSecond();
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sub", String.valueOf(user.id()));
        claims.put("email", user.email());
        claims.put("displayName", user.displayName());
        claims.put("role", user.role());
        claims.put("iat", now);
        claims.put("exp", now + ttlSeconds);

        try {
            String payloadB64 = B64_ENC.encodeToString(objectMapper.writeValueAsBytes(claims));
            String signingInput = headerB64 + "." + payloadB64;
            String signatureB64 = B64_ENC.encodeToString(sign(signingInput));
            return signingInput + "." + signatureB64;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to sign JWT", ex);
        }
    }

    public Optional<UserView> verifyToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length != 3) {
            return Optional.empty();
        }
        try {
            String signingInput = parts[0] + "." + parts[1];
            byte[] expectedSig = sign(signingInput);
            byte[] actualSig = B64_DEC.decode(parts[2]);
            if (!MessageDigest.isEqual(expectedSig, actualSig)) {
                return Optional.empty();
            }

            byte[] headerBytes = B64_DEC.decode(parts[0]);
            JsonNode header = objectMapper.readTree(headerBytes);
            if (!"HS256".equals(header.path("alg").asText())) {
                return Optional.empty();
            }

            byte[] payloadBytes = B64_DEC.decode(parts[1]);
            JsonNode claims = objectMapper.readTree(payloadBytes);
            long exp = claims.path("exp").asLong(0);
            if (exp <= Instant.now().getEpochSecond()) {
                return Optional.empty();
            }

            long userId = Long.parseLong(claims.path("sub").asText());
            String email = claims.path("email").asText();
            String displayName = claims.path("displayName").asText();
            String role = claims.path("role").asText();
            if (!"fan".equals(role) && !"admin".equals(role)) {
                return Optional.empty();
            }
            return Optional.of(new UserView(userId, email, displayName, role));
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    private byte[] sign(String input) throws Exception {
        Mac mac = Mac.getInstance(HMAC_ALGORITHM);
        mac.init(new SecretKeySpec(secretBytes, HMAC_ALGORITHM));
        return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
    }
}
