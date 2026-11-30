package com.server.util;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A record's own-column values as kept in its {@code extra} column (a JSON object, column key to value),
 * read where no service is at hand (a list row made in a query). FirmColumnsService checks and writes them.
 */
public final class ExtraValues {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<LinkedHashMap<String, String>> VALUES = new TypeReference<>() {};

    private ExtraValues() {
    }

    /** The values, or null when there are none (or they can't be read). */
    public static Map<String, String> parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            LinkedHashMap<String, String> m = JSON.readValue(json, VALUES);
            return m == null || m.isEmpty() ? null : m;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
