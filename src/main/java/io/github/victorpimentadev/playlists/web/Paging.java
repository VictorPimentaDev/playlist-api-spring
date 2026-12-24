package io.github.victorpimentadev.playlists.web;

import io.github.victorpimentadev.playlists.error.ApiException;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/** Checks client-supplied paging before it reaches a query. */
public final class Paging {

    private Paging() {
    }

    /** Restricts sorting to the given keys, and breaks ties by id so pages never repeat or skip a row. */
    public static Pageable sortedBy(Pageable requested, Set<String> sortKeys) {
        for (Sort.Order order : requested.getSort()) {
            if (!sortKeys.contains(order.getProperty())) {
                throw ApiException.badRequest("Sort by one of: " + String.join(", ", new TreeSet<>(sortKeys)));
            }
        }
        return checkOffset(PageRequest.of(requested.getPageNumber(), requested.getPageSize(),
                requested.getSort().and(Sort.by("id"))));
    }

    public static Pageable unsorted(Pageable requested) {
        if (requested.getSort().isSorted()) {
            throw ApiException.badRequest("This list has a fixed order and cannot be sorted");
        }
        return checkOffset(requested);
    }

    /** Spring Data refuses offsets beyond an int, which would otherwise surface as a server error. */
    private static Pageable checkOffset(Pageable pageable) {
        if (pageable.getOffset() > Integer.MAX_VALUE) {
            throw ApiException.badRequest("Page is out of range");
        }
        return pageable;
    }
}
