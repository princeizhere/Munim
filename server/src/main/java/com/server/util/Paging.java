package com.server.util;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

/**
 * One limit for every paged list: a request may ask for at most {@link #MAX_PAGE_SIZE} rows,
 * whatever size it sends, so no single call can load a firm's whole history.
 */
public final class Paging {

    public static final int MAX_PAGE_SIZE = 100;

    private Paging() {
    }

    /** Page {@code page} (from 0) of {@code size} rows, held to 1–{@link #MAX_PAGE_SIZE}. */
    public static PageRequest of(int page, int size, Sort sort) {
        return PageRequest.of(Math.max(0, page), Math.min(Math.max(1, size), MAX_PAGE_SIZE), sort);
    }

    public static PageRequest of(int page, int size) {
        return of(page, size, Sort.unsorted());
    }
}
