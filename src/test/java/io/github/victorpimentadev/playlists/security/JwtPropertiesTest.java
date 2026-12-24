package io.github.victorpimentadev.playlists.security;

import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class JwtPropertiesTest {

    private static final String LONG_ENOUGH = "x".repeat(32);

    @Test
    void refusesMissingOrShortSecret() {
        assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(null, Duration.ofHours(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties("x".repeat(31), Duration.ofHours(1)));
    }

    @Test
    void measuresTheSecretInUtf8Bytes() {
        // 16 characters, 32 bytes.
        assertThat(new JwtProperties("é".repeat(16), Duration.ofHours(1)).key().getEncoded()).hasSize(32);
    }

    @Test
    void refusesNonPositiveTtl() {
        assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(LONG_ENOUGH, Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(LONG_ENOUGH, Duration.ofSeconds(-1)));
    }

    @Test
    void neverPrintsTheSecret() {
        assertThat(new JwtProperties(LONG_ENOUGH, Duration.ofHours(1)).toString()).doesNotContain(LONG_ENOUGH);
    }
}
