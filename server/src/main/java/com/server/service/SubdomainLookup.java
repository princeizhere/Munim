package com.server.service;

import com.server.model.Shop;
import com.server.repository.ShopRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Which firm a web address belongs to. Reads the database only (no cache, no other
 * services), so the host resolver can use it without depending on SubdomainService.
 */
@Component
@RequiredArgsConstructor
public class SubdomainLookup {

    private final ShopRepository shopRepository;
    /** A field, so tests can still build a fake lookup by hand. */
    @Autowired private JdbcTemplate jdbc;

    /** A firm as its own web address shows it to anyone: who it is, and whether it's running. */
    public record Firm(Long id, String subdomain, String name, String logoUrl, String phone, String address,
                       Shop.Status status) {}

    /** The firm with this web address, unless it was removed. */
    public Optional<Shop> firmFor(String subdomain) {
        // Null would read as "subdomain IS NULL" and match every firm without one.
        if (subdomain == null || subdomain.isBlank()) return Optional.empty();
        return shopRepository.findBySubdomain(subdomain)
                .filter(s -> s.getStatus() != Shop.Status.CLOSED);
    }

    /** As {@link #firmFor}, in one query and no transaction. */
    public Optional<Firm> firm(String subdomain) {
        if (subdomain == null || subdomain.isBlank()) return Optional.empty();
        return jdbc.query("""
                SELECT s.id, s.subdomain, s.name, s.logo_url, s.phone, s.address, s.status
                  FROM shops s
                 WHERE s.subdomain = ? AND s.status IS DISTINCT FROM 'CLOSED'
                """, SubdomainLookup::firm, subdomain).stream().findFirst();
    }

    private static Firm firm(ResultSet rs, int i) throws SQLException {
        return new Firm(rs.getLong("id"), rs.getString("subdomain"), rs.getString("name"), rs.getString("logo_url"),
                rs.getString("phone"), rs.getString("address"), parse(Shop.Status.class, rs.getString("status")));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
