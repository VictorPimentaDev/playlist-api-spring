package io.github.victorpimentadev.playlists;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Test-only endpoint that fails unexpectedly, to prove a 500 reveals no internals. */
@RestController
class FaultController {

    static final String INTERNAL_DETAIL = "jdbc:postgresql://internal-host/secret-table";

    @GetMapping("/test/fault")
    void fault() {
        throw new IllegalStateException(INTERNAL_DETAIL);
    }
}
