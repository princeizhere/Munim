package com.server.util;

import com.server.exception.BadRequestException;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What a list filter has ticked (several categories, cities, customers: owner, 19 Nov 2026). A request
 * may name them in more than one parameter (the old single one and the new list): they're merged.
 * None ticked is no filter.
 */
public final class Picks {

    /** Most one filter may tick. */
    public static final int MAX = 500;

    private Picks() {}

    /** Ids ticked, each once, nulls left out; empty: no filter. */
    @SafeVarargs
    public static List<Long> ids(Collection<Long>... lists) {
        Set<Long> out = new LinkedHashSet<>();
        for (Collection<Long> list : lists) {
            if (list == null) continue;
            for (Long id : list) if (id != null) out.add(id);
        }
        return checked(new ArrayList<>(out));
    }

    /** Names ticked (cities, vehicles), trimmed, blanks left out, each once whatever its capitals; empty: no filter. */
    @SafeVarargs
    public static List<String> texts(Collection<String>... lists) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Collection<String> list : lists) {
            if (list == null) continue;
            for (String s : list) {
                String t = s == null ? "" : s.trim();
                if (!t.isEmpty()) out.putIfAbsent(t.toLowerCase(Locale.ROOT), t);
            }
        }
        return checked(new ArrayList<>(out.values()));
    }

    /** One value as a list (an old single parameter); null stays none. */
    public static <T> List<T> one(T value) {
        return value == null ? List.of() : List.of(value);
    }

    /** Lower-case copies, for an "IN" on LOWER(...). */
    public static List<String> lower(List<String> texts) {
        return texts.stream().map((t) -> t.toLowerCase(Locale.ROOT)).toList();
    }

    /**
     * A list for a query's "IN", which can't be empty: {@code none} standing for no filter (the query
     * also gets a flag saying every value is allowed).
     */
    public static <T> List<T> orNone(List<T> picks, T none) {
        return picks.isEmpty() ? List.of(none) : picks;
    }

    private static <T> List<T> checked(List<T> picks) {
        if (picks.size() > MAX) throw new BadRequestException("Pick at most " + MAX + " at a time");
        return picks;
    }
}
