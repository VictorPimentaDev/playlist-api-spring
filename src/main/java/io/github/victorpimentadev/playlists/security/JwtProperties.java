package io.github.victorpimentadev.playlists.security;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Bound from APP_JWT_SECRET and APP_JWT_TTL. There is no default secret: the app refuses to start without one. */
@ConfigurationProperties("app.jwt")
public record JwtProperties(String secret, @DefaultValue("PT1H") Duration ttl) {

    public static final String ISSUER = "playlist-api";

    private static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalArgumentException(
                    "APP_JWT_SECRET must be set and at least " + MIN_SECRET_BYTES + " bytes long");
        }
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("APP_JWT_TTL must be positive");
        }
    }

    public SecretKey key() {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Override
    public String toString() {
        return "JwtProperties[ttl=" + ttl + "]";
    }
}
