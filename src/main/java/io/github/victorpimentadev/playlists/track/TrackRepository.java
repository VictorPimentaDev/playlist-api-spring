package io.github.victorpimentadev.playlists.track;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TrackRepository extends JpaRepository<Track, UUID> {

    Optional<Track> findByIdAndOwnerId(UUID id, UUID ownerId);

    Page<Track> findByOwnerId(UUID ownerId, Pageable pageable);

    @Query(value = "select exists (select 1 from playlist_tracks where track_id = :trackId)", nativeQuery = true)
    boolean isInAnyPlaylist(@Param("trackId") UUID trackId);

    @Query(value = """
            select t.* from tracks t
            join playlist_tracks pt on pt.track_id = t.id
            where pt.playlist_id = :playlistId
            order by pt.id
            """,
            countQuery = "select count(*) from playlist_tracks where playlist_id = :playlistId",
            nativeQuery = true)
    Page<Track> findInPlaylist(@Param("playlistId") UUID playlistId, Pageable pageable);
}
