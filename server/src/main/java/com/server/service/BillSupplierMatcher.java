package com.server.service;

import com.server.importing.DocumentHeader;
import com.server.importing.rows.RowValues;
import com.server.model.Supplier;
import com.server.repository.SupplierRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which of the firm's suppliers a purchase bill is from (12 Nov 2026), before Update Inventory adds
 * its supplier as new: by the seller's GSTIN, then the seller's mobile, then the name as written
 * (case, spaces and dots aside). A supplier is picked only when exactly one matches that way.
 * <p>
 * The GSTIN and mobile come from the read's header (the seller's, as the AI read them) and, for a
 * document with text (a PDF's words, a spreadsheet), from every GSTIN and mobile in its text: the
 * buyer's are the firm's own, which no supplier has.
 */
@Component
@RequiredArgsConstructor
public class BillSupplierMatcher {

    private static final Pattern GSTIN_IN_TEXT =
            Pattern.compile("(?i)(?<![0-9A-Z])\\d{2}[A-Z]{5}\\d{4}[A-Z][1-9A-Z]Z[0-9A-Z](?![0-9A-Z])");
    private static final Pattern MOBILE_IN_TEXT =
            Pattern.compile("(?<!\\d)(?:\\+?91[\\s-]?|0)?[6-9]\\d{4}[\\s-]?\\d{5}(?!\\d)");

    /** The most of a document's text searched, as UniversalFileReader keeps it. */
    private static final int MAX_TEXT = 200_000;

    private final SupplierRepository suppliers;

    /** The header with the supplier it's from, when one matches; else the header as it was. */
    public DocumentHeader match(Long shopId, DocumentHeader header, String text) {
        if (shopId == null) return header;
        // Sets, not List.of: a supplier with no GSTIN or mobile is looked up as null.
        Set<String> readGstins = new LinkedHashSet<>();
        Set<String> readMobiles = new LinkedHashSet<>();
        if (header != null && header.gstin() != null) readGstins.add(header.gstin());
        if (header != null && header.mobile() != null) readMobiles.add(header.mobile());
        Set<String> textGstins = new LinkedHashSet<>();
        Set<String> textMobiles = new LinkedHashSet<>();
        if (text != null && !text.isBlank()) {
            String t = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;
            Matcher g = GSTIN_IN_TEXT.matcher(t);
            while (g.find()) {
                String gstin = RowValues.gstin(g.group());
                if (gstin != null) textGstins.add(gstin);
            }
            Matcher m = MOBILE_IN_TEXT.matcher(t);
            while (m.find()) {
                String mobile = RowValues.mobile(m.group());
                if (mobile != null) textMobiles.add(mobile);
            }
        }
        String party = header != null && header.party() != null && !header.party().isBlank() ? header.party() : null;
        if (readGstins.isEmpty() && readMobiles.isEmpty() && textGstins.isEmpty() && textMobiles.isEmpty() && party == null) {
            return header;
        }

        List<Supplier> all = suppliers.findByShopId(shopId);
        if (all.isEmpty()) return header;
        DocumentHeader.SupplierMatch found = only(all, s -> gstinOf(s) != null && readGstins.contains(gstinOf(s)), "GSTIN");
        if (found == null) found = only(all, s -> RowValues.mobile(s.getPhone()) != null && readMobiles.contains(RowValues.mobile(s.getPhone())), "MOBILE");
        if (found == null) found = only(all, s -> gstinOf(s) != null && textGstins.contains(gstinOf(s)), "GSTIN");
        if (found == null) found = only(all, s -> RowValues.mobile(s.getPhone()) != null && textMobiles.contains(RowValues.mobile(s.getPhone())), "MOBILE");
        if (found == null && party != null) {
            String wanted = nameKey(party);
            found = only(all, s -> !wanted.isEmpty() && wanted.equals(nameKey(s.getName())), "NAME");
        }
        if (found == null) return header;
        return (header != null ? header : new DocumentHeader(null, null, null, null, null)).withSupplier(found);
    }

    /** The one supplier that matches, or null when none or more than one does. */
    private static DocumentHeader.SupplierMatch only(List<Supplier> all, Predicate<Supplier> test, String by) {
        List<Supplier> hits = new ArrayList<>(2);
        for (Supplier s : all) {
            if (test.test(s)) {
                hits.add(s);
                if (hits.size() > 1) return null;
            }
        }
        return hits.size() == 1 ? new DocumentHeader.SupplierMatch(hits.get(0).getId(), hits.get(0).getName(), by) : null;
    }

    /** A supplier's GSTIN as typed, in capitals without spaces (a typo in its check character still matches itself). */
    private static String gstinOf(Supplier s) {
        String g = s.getGstin();
        if (g == null || g.isBlank()) return null;
        return g.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    /** A name as compared: lower case, dots and runs of spaces as one space. */
    static String nameKey(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT).replaceAll("[.\\s]+", " ").trim();
    }
}
