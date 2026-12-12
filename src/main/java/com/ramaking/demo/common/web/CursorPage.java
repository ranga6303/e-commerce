package com.ramaking.demo.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

public record CursorPage<T>(
        List<T> items,
        @JsonInclude(JsonInclude.Include.NON_NULL) String nextCursor,
        boolean hasNext
) {
    public CursorPage {
        items = List.copyOf(items);
    }
}
