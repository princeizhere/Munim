package com.server.service;

import com.server.importing.AlreadyImported;
import com.server.importing.DocumentHeader;
import com.server.importing.ImportTarget;
import com.server.model.ImportHistory;
import com.server.model.ImportUpload;
import com.server.repository.ImportHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Whether a file read for import was imported before (owner, 3 Nov 2026: a bill imported twice adds
 * its stock twice; the review asks "Already imported, continue or go back?" first). Three checks,
 * the strongest first:
 * <ol>
 *   <li>the same file: its fingerprint as picked (before the browser shrinks a photo), or the bytes
 *       kept, in import_history. Sure.</li>
 *   <li>the same bill number, from the same supplier when both name one, in import_history or a
 *       purchase's supplier bill number (Update Inventory, Purchases). Sure.</li>
 *   <li>the same supplier and the same bill total within 7 days of the bill's date, in either. Only
 *       a maybe: the same amount can come twice.</li>
 * </ol>
 * A cancelled purchase doesn't count. Each import that runs is kept ({@link #record}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImportHistoryService {

    /** The window for the same supplier and total (owner, 3 Nov 2026: 7 days). */
    static final int SAME_TOTAL_DAYS = 7;

    private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

    /**
     * The bill's supplier ({@code :supplier}) matched to a name column loosely, closing the bracket
     * the query opens: the same letters and digits without case, spaces or punctuation ("Plasto
     * Traders" = "PLASTO-TRADERS"), or one inside the other ("Plasto" in "Plasto Traders Pvt Ltd"),
     * at least 4 of them.
     */
    private static final String SAME_SUPPLIER = """
            regexp_replace(lower(%1$s), '[^a-z0-9]', '', 'g') = regexp_replace(lower(CAST(:supplier AS text)), '[^a-z0-9]', '', 'g')
              OR (length(regexp_replace(lower(CAST(:supplier AS text)), '[^a-z0-9]', '', 'g')) >= 4
                  AND length(regexp_replace(lower(%1$s), '[^a-z0-9]', '', 'g')) >= 4
                  AND (strpos(regexp_replace(lower(%1$s), '[^a-z0-9]', '', 'g'), regexp_replace(lower(CAST(:supplier AS text)), '[^a-z0-9]', '', 'g')) > 0
                    OR strpos(regexp_replace(lower(CAST(:supplier AS text)), '[^a-z0-9]', '', 'g'), regexp_replace(lower(%1$s), '[^a-z0-9]', '', 'g')) > 0)))
            """;

    private final ImportHistoryRepository history;
    private final NamedParameterJdbcTemplate jdbc;

    /** The import or purchase this file or bill matches, the strongest check first; null for none. */
    public AlreadyImported find(long shopId, String fileHash, String contentHash, DocumentHeader header) {
        return find(shopId, fileHash, contentHash, header, null);
    }

    /**
     * As above, in one section only (owner, 15 Nov 2026): a file imported on Products warns on
     * Products again, never on Inventory, Customers or Suppliers. {@code section} is {@link
     * #section}'s: PRODUCTS for the Products page, PURCHASE_LINES for the Inventory page (a stock
     * list, or a bill saved as a purchase, whose purchases are looked at too), else the target's
     * own. Null: every section, as before.
     */
    public AlreadyImported find(long shopId, String fileHash, String contentHash, DocumentHeader header, ImportTarget section) {
        try {
            AlreadyImported file = sameFile(shopId, fileHash, contentHash, section);
            if (file != null) return file;
            if (header == null) return null;
            String number = clean(header.invoiceNumber());
            String supplier = clean(header.party());
            boolean purchases = section == null || section == ImportTarget.PURCHASE_LINES;
            if (number != null) {
                AlreadyImported seen = sameNumber(shopId, number, supplier, section, purchases);
                if (seen != null) return seen;
            }
            if (supplier != null && header.total() != null && header.total().signum() > 0) {
                return sameTotal(shopId, supplier, header.total(), header.date() != null ? header.date() : LocalDate.now(INDIA),
                        section, purchases);
            }
            return null;
        } catch (RuntimeException e) {
            // The check only warns: a failed lookup never stops a file being read.
            log.warn("[Import] Already-imported check failed: {}", e.toString());
            return null;
        }
    }

    /** Keeps an import that ran: its fingerprints and its bill's header. Never fails the import. */
    public void record(ImportUpload upload, Long userId, DocumentHeader header) {
        record(upload, userId, header, upload.getTarget());
    }

    /**
     * The section a file is imported in, as kept in {@code import_history.target}: the Products
     * page's import (details only) is PRODUCTS; the Inventory page's (a stock list) is PURCHASE_LINES,
     * as a bill saved there as a purchase is; any other, its target.
     */
    public static ImportTarget section(ImportTarget target, boolean productsPage) {
        return target == ImportTarget.PRODUCTS && !productsPage ? ImportTarget.PURCHASE_LINES : target;
    }

    /** As above, kept under {@code section} ({@link #section}). */
    public void record(ImportUpload upload, Long userId, DocumentHeader header, ImportTarget section) {
        try {
            history.save(ImportHistory.builder()
                    .shopId(upload.getShopId())
                    .userId(userId)
                    .target(section != null ? section : upload.getTarget())
                    .fileName(upload.getFileName())
                    .fileHash(upload.getFileHash())
                    .contentHash(upload.getSha256())
                    .supplier(cut(header == null ? null : clean(header.party()), 150))
                    .invoiceNumber(cut(header == null ? null : clean(header.invoiceNumber()), 64))
                    .billDate(header == null ? null : header.date())
                    .billTotal(header == null ? null : header.total())
                    .importedAt(Instant.now())
                    .build());
        } catch (RuntimeException e) {
            log.warn("[Import] Import not kept in import_history: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ the checks

    /** {@code import_history} rows of one section only; any when it's null. */
    private static final String IN_SECTION = " AND (CAST(:section AS text) IS NULL OR h.target = :section)";

    private AlreadyImported sameFile(long shopId, String fileHash, String contentHash, ImportTarget section) {
        List<AlreadyImported> found = jdbc.query("""
                SELECT h.imported_at, u.name AS by_name, h.file_name, h.supplier, h.invoice_number, h.bill_total
                  FROM import_history h LEFT JOIN users u ON u.id = h.user_id
                 WHERE h.shop_id = :shop AND ((CAST(:fileHash AS text) IS NOT NULL AND h.file_hash = :fileHash) OR h.content_hash = :contentHash)"""
                + IN_SECTION + """

                 ORDER BY h.imported_at DESC LIMIT 1""",
                new MapSqlParameterSource().addValue("shop", shopId).addValue("fileHash", fileHash).addValue("contentHash", contentHash)
                        .addValue("section", section == null ? null : section.name()),
                (rs, i) -> imported(rs, "FILE", true));
        return found.isEmpty() ? null : found.get(0);
    }

    private AlreadyImported sameNumber(long shopId, String number, String supplier, ImportTarget section, boolean purchases) {
        MapSqlParameterSource args = new MapSqlParameterSource()
                .addValue("shop", shopId).addValue("number", number).addValue("supplier", supplier)
                .addValue("section", section == null ? null : section.name());
        List<AlreadyImported> imported = jdbc.query("""
                SELECT h.imported_at, u.name AS by_name, h.file_name, h.supplier, h.invoice_number, h.bill_total
                  FROM import_history h LEFT JOIN users u ON u.id = h.user_id
                 WHERE h.shop_id = :shop AND lower(h.invoice_number) = lower(:number)
                   AND (CAST(:supplier AS text) IS NULL OR h.supplier IS NULL OR\s""" + SAME_SUPPLIER.formatted("h.supplier") + IN_SECTION + """

                 ORDER BY h.imported_at DESC LIMIT 1""",
                args, (rs, i) -> imported(rs, "BILL_NUMBER", true));
        if (!imported.isEmpty()) return imported.get(0);
        if (!purchases) return null;
        List<AlreadyImported> bought = jdbc.query("""
                SELECT p.purchased_at, u.name AS by_name, s.name AS supplier, p.supplier_reference, p.total_amount, p.purchase_number
                  FROM purchases p JOIN suppliers s ON s.id = p.supplier_id LEFT JOIN users u ON u.id = p.created_by
                 WHERE p.shop_id = :shop AND p.status <> 'CANCELLED' AND lower(p.supplier_reference) = lower(:number)
                   AND (CAST(:supplier AS text) IS NULL OR\s""" + SAME_SUPPLIER.formatted("s.name") + """
                 ORDER BY p.purchased_at DESC NULLS LAST LIMIT 1""",
                args, (rs, i) -> purchase(rs, "BILL_NUMBER", true));
        return bought.isEmpty() ? null : bought.get(0);
    }

    private AlreadyImported sameTotal(long shopId, String supplier, BigDecimal total, LocalDate billDate, ImportTarget section,
                                      boolean purchases) {
        MapSqlParameterSource args = new MapSqlParameterSource()
                .addValue("shop", shopId).addValue("supplier", supplier).addValue("total", total)
                .addValue("section", section == null ? null : section.name())
                .addValue("from", Timestamp.from(billDate.minusDays(SAME_TOTAL_DAYS).atStartOfDay(INDIA).toInstant()))
                .addValue("to", Timestamp.from(billDate.plusDays(SAME_TOTAL_DAYS + 1L).atStartOfDay(INDIA).toInstant()))
                .addValue("fromDay", java.sql.Date.valueOf(billDate.minusDays(SAME_TOTAL_DAYS)))
                .addValue("toDay", java.sql.Date.valueOf(billDate.plusDays(SAME_TOTAL_DAYS)));
        List<AlreadyImported> bought = !purchases ? List.of() : jdbc.query("""
                SELECT p.purchased_at, u.name AS by_name, s.name AS supplier, p.supplier_reference, p.total_amount, p.purchase_number
                  FROM purchases p JOIN suppliers s ON s.id = p.supplier_id LEFT JOIN users u ON u.id = p.created_by
                 WHERE p.shop_id = :shop AND p.status <> 'CANCELLED' AND p.total_amount = :total
                   AND p.purchased_at >= :from AND p.purchased_at < :to AND (""" + SAME_SUPPLIER.formatted("s.name") + """
                 ORDER BY p.purchased_at DESC LIMIT 1""",
                args, (rs, i) -> purchase(rs, "SAME_TOTAL", false));
        if (!bought.isEmpty()) return bought.get(0);
        List<AlreadyImported> imported = jdbc.query("""
                SELECT h.imported_at, u.name AS by_name, h.file_name, h.supplier, h.invoice_number, h.bill_total
                  FROM import_history h LEFT JOIN users u ON u.id = h.user_id
                 WHERE h.shop_id = :shop AND h.bill_total = :total
                   AND COALESCE(h.bill_date, CAST(h.imported_at AT TIME ZONE 'Asia/Kolkata' AS date)) BETWEEN :fromDay AND :toDay
                   AND (""" + SAME_SUPPLIER.formatted("h.supplier") + IN_SECTION + """

                 ORDER BY h.imported_at DESC LIMIT 1""",
                args, (rs, i) -> imported(rs, "SAME_TOTAL", false));
        return imported.isEmpty() ? null : imported.get(0);
    }

    // ------------------------------------------------------------------ rows

    private static AlreadyImported imported(ResultSet rs, String how, boolean sure) throws SQLException {
        Timestamp at = rs.getTimestamp("imported_at");
        return new AlreadyImported(how, sure, "IMPORT", at == null ? null : at.toInstant(), rs.getString("by_name"), rs.getString("file_name"),
                rs.getString("supplier"), rs.getString("invoice_number"), rs.getBigDecimal("bill_total"), null);
    }

    private static AlreadyImported purchase(ResultSet rs, String how, boolean sure) throws SQLException {
        Timestamp at = rs.getTimestamp("purchased_at");
        return new AlreadyImported(how, sure, "PURCHASE", at == null ? null : at.toInstant(), rs.getString("by_name"), null,
                rs.getString("supplier"), rs.getString("supplier_reference"), rs.getBigDecimal("total_amount"),
                rs.getString("purchase_number"));
    }

    private static String clean(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.isEmpty() ? null : t;
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max).strip();
    }
}
