package io.github.victorpimentadev.playlists.playlist;

import java.time.Instant;
import java.util.UUID;

public record PlaylistResponse(
        UUID id,
        String name,
        String description,
        long trackCount,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    static PlaylistResponse from(Playlist playlist) {
        return new PlaylistResponse(playlist.getId(), playlist.getName(), playlist.getDescription(),
                playlist.getTrackCount(), playlist.getVersion(), playlist.getCreatedAt(), playlist.getUpdatedAt());
    }
}
