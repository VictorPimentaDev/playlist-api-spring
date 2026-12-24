package io.github.victorpimentadev.playlists.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

/** Only presence is checked: a password outside the policy is simply a wrong password. */
public record LoginRequest(
        @NotBlank @Schema(example = "ana@example.com") String email,
        @NotBlank String password) {

    public LoginRequest {
        email = User.normalizeEmail(email);
    }

    @Override
    public String toString() {
        return "LoginRequest[email=" + email + "]";
    }
}
