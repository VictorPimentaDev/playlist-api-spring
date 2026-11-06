package io.github.victorpimentadev.playlists.auth;

import io.github.victorpimentadev.playlists.error.ApiException;
import io.github.victorpimentadev.playlists.security.JwtProperties;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

/** Deliberately not transactional: no database connection is held while BCrypt runs. */
@Service
class AuthService {

    static final int BCRYPT_MAX_BYTES = 72;

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final JwtProperties jwt;
    private final String unknownEmailHash;

    AuthService(UserRepository users, PasswordEncoder passwords, JwtEncoder tokens, JwtProperties jwt) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.jwt = jwt;
        this.unknownEmailHash = passwords.encode(UUID.randomUUID().toString());
    }

    UserResponse register(RegisterRequest request) {
        User user = new User(request.email(), passwords.encode(request.password()));
        try {
            return UserResponse.from(users.saveAndFlush(user));
        } catch (DataIntegrityViolationException alreadyRegistered) {
            throw new ApiException(HttpStatus.CONFLICT, "email_taken", "This email is already registered");
        }
    }

    TokenResponse login(LoginRequest request) {
        Optional<User> user = users.findByEmail(request.email());
        // Hash even for an unknown email, so response time does not reveal which emails are registered.
        boolean matches = passwords.matches(request.password(), user.map(User::getPasswordHash).orElse(unknownEmailHash));
        // BCrypt ignores everything past 72 bytes, so a longer password would match on its prefix alone.
        boolean fits = request.password().getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_BYTES;
        if (user.isEmpty() || !matches || !fits) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Invalid email or password");
        }
        return new TokenResponse(issueToken(user.get().getId()), "Bearer", jwt.ttl().toSeconds());
    }

    UserResponse current(UUID userId) {
        return users.findById(userId).map(UserResponse::from).orElseThrow(() -> new ApiException(
                HttpStatus.UNAUTHORIZED, "unauthorized", "A valid access token is required"));
    }

    private String issueToken(UUID userId) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(JwtProperties.ISSUER)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(now.plus(jwt.ttl()))
                .build();
        return tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }
}
