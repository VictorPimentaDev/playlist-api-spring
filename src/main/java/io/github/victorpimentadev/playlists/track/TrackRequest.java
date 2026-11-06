package io.github.victorpimentadev.playlists.track;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TrackRequest(
        @NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 150) String artist,
        @Size(max = 150) String album,
        @Min(1) @Max(86400) Integer durationSeconds,
        @Size(max = 50) String genre) {
}
