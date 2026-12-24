package io.github.victorpimentadev.playlists.track;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record TrackUpdateRequest(
        @NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 150) String artist,
        @Size(max = 150) String album,
        @Min(1) @Max(86400) Integer durationSeconds,
        @Size(max = 50) String genre,
        @NotNull @Schema(description = "The version last read. A stale one gets 409 stale_version.") Long version) {
}
