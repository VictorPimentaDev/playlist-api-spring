package io.github.victorpimentadev.playlists.playlist;

import io.github.victorpimentadev.playlists.security.CurrentUserId;
import io.github.victorpimentadev.playlists.track.TrackResponse;
import io.github.victorpimentadev.playlists.web.Paging;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.Set;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PagedModel;
import org.springframework.data.web.SortDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Playlists")
@RestController
@RequestMapping("/api/v1/playlists")
class PlaylistController {

    private static final Set<String> SORT_KEYS = Set.of("name", "createdAt", "updatedAt");

    private final PlaylistService playlists;

    PlaylistController(PlaylistService playlists) {
        this.playlists = playlists;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<PlaylistResponse> create(@CurrentUserId UUID userId, @Valid @RequestBody PlaylistRequest request) {
        PlaylistResponse playlist = playlists.create(userId, request);
        return ResponseEntity.created(URI.create("/api/v1/playlists/" + playlist.id())).body(playlist);
    }

    @GetMapping
    PagedModel<PlaylistResponse> list(@CurrentUserId UUID userId,
            @ParameterObject @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return new PagedModel<>(playlists.list(userId, Paging.sortedBy(pageable, SORT_KEYS)));
    }

    @GetMapping("/{id}")
    PlaylistResponse get(@CurrentUserId UUID userId, @PathVariable UUID id) {
        return playlists.get(userId, id);
    }

    @PutMapping("/{id}")
    PlaylistResponse update(@CurrentUserId UUID userId, @PathVariable UUID id,
            @Valid @RequestBody PlaylistUpdateRequest request) {
        return playlists.update(userId, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@CurrentUserId UUID userId, @PathVariable UUID id) {
        playlists.delete(userId, id);
    }

    @Operation(summary = "List a playlist's tracks in the order they were added; cannot be sorted")
    @GetMapping("/{id}/tracks")
    PagedModel<TrackResponse> tracks(@CurrentUserId UUID userId, @PathVariable UUID id,
            @ParameterObject Pageable pageable) {
        return new PagedModel<>(playlists.tracks(userId, id, Paging.unsorted(pageable)));
    }

    @Operation(summary = "Add a track; adding one that is already there changes nothing")
    @PutMapping("/{id}/tracks/{trackId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void addTrack(@CurrentUserId UUID userId, @PathVariable UUID id, @PathVariable UUID trackId) {
        playlists.addTrack(userId, id, trackId);
    }

    @Operation(summary = "Remove a track; removing one that is not there changes nothing")
    @DeleteMapping("/{id}/tracks/{trackId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void removeTrack(@CurrentUserId UUID userId, @PathVariable UUID id, @PathVariable UUID trackId) {
        playlists.removeTrack(userId, id, trackId);
    }
}
