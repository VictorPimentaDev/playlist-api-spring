package io.github.victorpimentadev.playlists.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank @Email @Size(max = 254) @Schema(example = "ana@example.com") String email,
        @NotBlank
        @Size(min = 12, message = "must be at least 12 characters")
        @MaxUtf8Bytes(AuthService.BCRYPT_MAX_BYTES)
        @Schema(minLength = 12, description = "At least 12 characters and at most 72 bytes in UTF-8")
        String password) {

    public RegisterRequest {
        email = User.normalizeEmail(email);
    }

    @Override
    public String toString() {
        return "RegisterRequest[email=" + email + "]";
    }
}
