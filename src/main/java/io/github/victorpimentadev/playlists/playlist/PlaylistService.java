package io.github.victorpimentadev.playlists.playlist;

import io.github.victorpimentadev.playlists.error.ApiException;
import io.github.victorpimentadev.playlists.track.TrackRepository;
import io.github.victorpimentadev.playlists.track.TrackResponse;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Every lookup is scoped to the owner, so another user's playlist is indistinguishable from an unknown one. */
@Service
@Transactional
class PlaylistService {

    private final PlaylistRepository playlists;
    private final TrackRepository tracks;

    PlaylistService(PlaylistRepository playlists, TrackRepository tracks) {
        this.playlists = playlists;
        this.tracks = tracks;
    }

    PlaylistResponse create(UUID ownerId, PlaylistRequest request) {
        return PlaylistResponse.from(
                playlists.saveAndFlush(new Playlist(ownerId, request.name(), request.description())));
    }

    @Transactional(readOnly = true)
    Page<PlaylistResponse> list(UUID ownerId, Pageable pageable) {
        return playlists.findByOwnerId(ownerId, pageable).map(PlaylistResponse::from);
    }

    @Transactional(readOnly = true)
    PlaylistResponse get(UUID ownerId, UUID id) {
        return PlaylistResponse.from(owned(ownerId, id));
    }

    PlaylistResponse update(UUID ownerId, UUID id, PlaylistUpdateRequest request) {
        Playlist playlist = owned(ownerId, id);
        if (playlist.getVersion() != request.version()) {
            throw ApiException.staleVersion();
        }
        playlist.update(request.name(), request.description());
        playlists.flush(); // the response must carry the new version and timestamp
        return PlaylistResponse.from(playlist);
    }

    void delete(UUID ownerId, UUID id) {
        Playlist playlist = owned(ownerId, id);
        if (playlist.getTrackCount() > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "playlist_not_empty", "Remove this playlist's tracks first");
        }
        playlists.delete(playlist);
    }

    @Transactional(readOnly = true)
    Page<TrackResponse> tracks(UUID ownerId, UUID id, Pageable pageable) {
        owned(ownerId, id);
        return tracks.findInPlaylist(id, pageable).map(TrackResponse::from);
    }

    void addTrack(UUID ownerId, UUID id, UUID trackId) {
        owned(ownerId, id);
        tracks.findByIdAndOwnerId(trackId, ownerId).orElseThrow(() -> ApiException.notFound("Track"));
        playlists.addTrack(id, trackId);
    }

    void removeTrack(UUID ownerId, UUID id, UUID trackId) {
        owned(ownerId, id);
        playlists.removeTrack(id, trackId);
    }

    private Playlist owned(UUID ownerId, UUID id) {
        return playlists.findByIdAndOwnerId(id, ownerId).orElseThrow(() -> ApiException.notFound("Playlist"));
    }
}
