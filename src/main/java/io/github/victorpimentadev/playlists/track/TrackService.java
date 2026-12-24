package io.github.victorpimentadev.playlists.track;

import io.github.victorpimentadev.playlists.error.ApiException;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Every lookup is scoped to the owner, so another user's track is indistinguishable from an unknown one. */
@Service
@Transactional
class TrackService {

    private final TrackRepository tracks;

    TrackService(TrackRepository tracks) {
        this.tracks = tracks;
    }

    TrackResponse create(UUID ownerId, TrackRequest request) {
        return TrackResponse.from(tracks.saveAndFlush(new Track(ownerId, request.title(), request.artist(),
                request.album(), request.durationSeconds(), request.genre())));
    }

    @Transactional(readOnly = true)
    Page<TrackResponse> list(UUID ownerId, Pageable pageable) {
        return tracks.findByOwnerId(ownerId, pageable).map(TrackResponse::from);
    }

    @Transactional(readOnly = true)
    TrackResponse get(UUID ownerId, UUID id) {
        return TrackResponse.from(owned(ownerId, id));
    }

    TrackResponse update(UUID ownerId, UUID id, TrackUpdateRequest request) {
        Track track = owned(ownerId, id);
        if (track.getVersion() != request.version()) {
            throw ApiException.staleVersion();
        }
        track.update(request.title(), request.artist(), request.album(), request.durationSeconds(), request.genre());
        tracks.flush(); // the response must carry the new version and timestamp
        return TrackResponse.from(track);
    }

    void delete(UUID ownerId, UUID id) {
        Track track = owned(ownerId, id);
        if (tracks.isInAnyPlaylist(id)) {
            throw new ApiException(HttpStatus.CONFLICT, "track_in_use", "Remove this track from its playlists first");
        }
        tracks.delete(track);
    }

    private Track owned(UUID ownerId, UUID id) {
        return tracks.findByIdAndOwnerId(id, ownerId).orElseThrow(() -> ApiException.notFound("Track"));
    }
}
