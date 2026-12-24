package io.github.victorpimentadev.playlists.playlist;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface PlaylistRepository extends JpaRepository<Playlist, UUID> {

    Optional<Playlist> findByIdAndOwnerId(UUID id, UUID ownerId);

    Page<Playlist> findByOwnerId(UUID ownerId, Pageable pageable);

    /** ON CONFLICT is what makes concurrent adds of the same track safe, not a check before the insert. */
    @Modifying
    @Query(value = """
            insert into playlist_tracks (playlist_id, track_id)
            values (:playlistId, :trackId)
            on conflict (playlist_id, track_id) do nothing
            """, nativeQuery = true)
    void addTrack(@Param("playlistId") UUID playlistId, @Param("trackId") UUID trackId);

    @Modifying
    @Query(value = "delete from playlist_tracks where playlist_id = :playlistId and track_id = :trackId",
            nativeQuery = true)
    void removeTrack(@Param("playlistId") UUID playlistId, @Param("trackId") UUID trackId);
}
