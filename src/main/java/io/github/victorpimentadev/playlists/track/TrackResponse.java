package io.github.victorpimentadev.playlists.track;

import java.time.Instant;
import java.util.UUID;

public record TrackResponse(
        UUID id,
        String title,
        String artist,
        String album,
        Integer durationSeconds,
        String genre,
        long version,
        Instant createdAt,
        Instant updatedAt) {

    public static TrackResponse from(Track track) {
        return new TrackResponse(track.getId(), track.getTitle(), track.getArtist(), track.getAlbum(),
                track.getDurationSeconds(), track.getGenre(), track.getVersion(), track.getCreatedAt(),
                track.getUpdatedAt());
    }
}
