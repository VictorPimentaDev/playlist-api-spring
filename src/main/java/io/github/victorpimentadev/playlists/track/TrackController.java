package io.github.victorpimentadev.playlists.track;

import io.github.victorpimentadev.playlists.security.CurrentUserId;
import io.github.victorpimentadev.playlists.web.Paging;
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

@Tag(name = "Tracks")
@RestController
@RequestMapping("/api/v1/tracks")
class TrackController {

    private static final Set<String> SORT_KEYS =
            Set.of("title", "artist", "album", "durationSeconds", "genre", "createdAt", "updatedAt");

    private final TrackService tracks;

    TrackController(TrackService tracks) {
        this.tracks = tracks;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    ResponseEntity<TrackResponse> create(@CurrentUserId UUID userId, @Valid @RequestBody TrackRequest request) {
        TrackResponse track = tracks.create(userId, request);
        return ResponseEntity.created(URI.create("/api/v1/tracks/" + track.id())).body(track);
    }

    @GetMapping
    PagedModel<TrackResponse> list(@CurrentUserId UUID userId,
            @ParameterObject @SortDefault(sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return new PagedModel<>(tracks.list(userId, Paging.sortedBy(pageable, SORT_KEYS)));
    }

    @GetMapping("/{id}")
    TrackResponse get(@CurrentUserId UUID userId, @PathVariable UUID id) {
        return tracks.get(userId, id);
    }

    @PutMapping("/{id}")
    TrackResponse update(@CurrentUserId UUID userId, @PathVariable UUID id,
            @Valid @RequestBody TrackUpdateRequest request) {
        return tracks.update(userId, id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@CurrentUserId UUID userId, @PathVariable UUID id) {
        tracks.delete(userId, id);
    }
}
