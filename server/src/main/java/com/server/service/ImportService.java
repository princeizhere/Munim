package com.server.service;

import com.server.dto.importer.*;
import com.server.exception.BadRequestException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.MultiRowInsert;
import com.server.util.Quantities;
import com.server.util.Units;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Moving a trader's data in from Tally or Busy (import only: nothing is ever exported to them),
 * through the import button on the Customers, Suppliers and Products pages, in the background
 * ({@link ImportJobs}: the page follows how many records are dealt with).
 * <p>
 * {@link #readFile} reads a Tally file (a Master.xml, zipped or not) and {@link #importRead} adds
 * that page's records, the universal import's rows too:
 * <ul>
 *   <li>products' godowns and categories first;</li>
 *   <li>a record already in Munim (same name, or a customer's mobile number) is skipped, so
 *       importing the same file twice adds nothing twice;</li>
 *   <li>records are saved 500 to a transaction for speed; if one fails, that batch is saved again
 *       in halves, down to the record that fails, so <b>a bad record is reported and every other
 *       record still goes in</b>;</li>
 *   <li>each record added gets its own "added" entry in the activity log, saved with it, naming
 *       who imported it and from what ("a Tally XML import"), so the record says who added it;</li>
 *   <li>one more entry says what the whole file brought in.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ImportService {

    private static final int BATCH = 500;
    private static final int MAX_LISTED = 500;
    /** The most notes an import's answer lists; it counts them all. */
    private static final int MAX_NOTES = 50;
    /**
     * The most an uploaded zip may expand to: every file in it counted, read or not. A Tally XML
     * this size already takes several times it in memory to read (the server has about 358 MB),
     * and a direct upload is capped at 10 MB, so 25 MiB leaves room for any real export.
     */
    private static final long MAX_UNZIPPED = 25L * 1024 * 1024;
    /** The most files (and folders) an uploaded zip may hold. */
    private static final int MAX_ZIP_ENTRIES = 1000;

    private final TallyXmlReader tallyReader;
    private final SpreadsheetImportReader spreadsheetReader;
    private final CategoryRepository categoryRepository;
    private final WarehouseRepository warehouseRepository;
    private final StockService stockService;
    private final ActivityService activity;
    private final EntityManager entityManager;
    private final PlatformTransactionManager transactionManager;
    private final JdbcTemplate jdbc;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final PriceHistoryRepository priceHistoryRepository;

    /** Which page's list a file is imported into. */
    public enum Section { CUSTOMERS, SUPPLIERS, PRODUCTS }

    /**
     * What an import added, in the import buttons' terms.
     *
     * @param skippedNames records already in Munim, left as they are
     * @param errors       records left out, one message each: unreadable in the file, or not saved
     * @param notes        what was changed on the way in, a few words each (see {@link #notes}): the
     *                     first {@value #MAX_NOTES}
     * @param noteCount    all the notes, listed or not
     */
    public record ListImport(int imported, List<String> skippedNames, List<String> errors,
                             List<String> notes, int noteCount) {}

    /**
     * A product's values the Tally and Busy readers never give, read by the universal import
     * (UniversalImportService) from a column: saved with the product when it's added.
     */
    /**
     * A product's identity in an import: its name and its MRP (15 Nov 2026, short names: "Kit Kat" at
     * 10 and at 50 are two products, told apart by the MRP as traders do: "10 wala, 50 wala").
     */
    public static String productKey(String name, BigDecimal mrp) {
        return ImportValues.key(name) + "|" + (mrp != null && mrp.signum() > 0 ? mrp.stripTrailingZeros().toPlainString() : "");
    }

    public record ProductExtras(BigDecimal wholesalePrice, String barcode, BigDecimal mrp, String packUnit, BigDecimal packSize) {
        public ProductExtras(BigDecimal wholesalePrice, String barcode, BigDecimal mrp) {
            this(wholesalePrice, barcode, mrp, null, null);
        }
    }

    /**
     * Imports records already read (the universal import's rows, or a Tally file's masters), exactly
     * with the same skips, batches, notes and activity entries for every source.
     * {@code extras} are keyed by {@link #productKey}: the product's name and its MRP.
     */
    public ListImport importRead(Section section, Long shopId, ImportPreview read, Map<String, ProductExtras> extras,
                                 boolean mayAddGodowns, ImportJobs.Progress progress) {
        List<ImportParty> parties = switch (section) {
            case CUSTOMERS -> read.customers();
            case SUPPLIERS -> read.suppliers();
            case PRODUCTS -> List.of();
        };
        List<ImportProduct> products = section == Section.PRODUCTS ? read.products() : List.of();
        if (parties.isEmpty() && products.isEmpty()) throw new BadRequestException(nothingFor(section, read));

        progress.total(parties.size() + products.size());
        Outcome out = new Outcome(progress);
        // Worked out once: each record added is logged as theirs.
        Importer by = new Importer(activity.currentActor(shopId), ActivityChanges.imported(read.source()));
        switch (section) {
            case CUSTOMERS -> customers(shopId, parties, by, out);
            case SUPPLIERS -> suppliers(shopId, parties, by, out);
            case PRODUCTS -> {
                Long defaultWarehouse = new TransactionTemplate(transactionManager)
                        .execute(s -> stockService.defaultWarehouse(shopId).getId());
                // Godowns and categories only for the products that will be added, never for a skipped one.
                List<ImportProduct> fresh = newProducts(shopId, products, out);
                Map<String, Warehouse> warehouses = warehouses(shopId, fresh, mayAddGodowns, out);
                Map<String, Long> categories = categories(shopId, fresh);
                products(shopId, fresh, warehouses, defaultWarehouse, categories, extras, by, out);
            }
        }
        record(section, shopId, read, out);

        List<String> errors = new ArrayList<>();
        read.problems().stream().filter(p -> p.skipped() && concerns(p, section))
                .forEach(p -> errors.add(p.where() + ": " + p.message()));
        errors.addAll(out.failed);
        List<String> notes = notes(section, read, out);
        return new ListImport(out.added, out.skipped, errors.subList(0, Math.min(errors.size(), MAX_LISTED)),
                notes.subList(0, Math.min(notes.size(), MAX_NOTES)), notes.size());
    }

    /**
     * What was changed on the way in (a part of the stock or a rate left out, a name shortened), a
     * few words each with the record it's on: "6 loose Nos left out (Parle-G)". Only the records
     * added and the file as a whole: a record skipped (already in Munim) or on another page isn't
     * mentioned.
     */
    private static List<String> notes(Section section, ImportPreview read, Outcome out) {
        int maxName = section == Section.PRODUCTS ? 200 : 150; // as the records are saved
        Set<String> added = new HashSet<>();
        out.addedNames.forEach(n -> added.add(ImportValues.key(n)));
        List<String> notes = new ArrayList<>(out.notes);
        for (ImportProblem p : read.problems()) {
            if (p.skipped() || !concerns(p, section)) continue;
            String name = recordName(p.where());
            if (name != null && !added.contains(ImportValues.key(ImportValues.fit(name, maxName)))) continue;
            String on = name != null ? name : "File".equals(p.where()) ? null : p.where();
            notes.add(clip(brief(p.message()), 60) + (on != null ? " (" + clip(on, 30) + ")" : ""));
        }
        return notes;
    }

    /** The record named in a problem's place: "Stock item 'Parle-G'" and "Row 12 ('Parle-G') in Back Store" give Parle-G. */
    private static final Pattern RECORD_NAME = Pattern.compile("'(.*?)'(?=\\)|$| in )");
    /** "…, so the 6 loose Nos are left out.", "…, so the selling rate is left out." */
    private static final Pattern PART_LEFT_OUT = Pattern.compile("so the (.+?) (?:is|are) left out");
    /** "Opening stock '6 Nos' is in Nos, but the item is kept in Box …" */
    private static final Pattern OTHER_UNIT = Pattern.compile("^Opening stock '.*?' is in (\\S+?), but");
    private static final Pattern ADVANCE = Pattern.compile("advance of (Rs [\\d,]+(?:\\.\\d+)?)");

    private static String recordName(String where) {
        Matcher m = RECORD_NAME.matcher(where);
        return m.find() ? m.group(1) : null;
    }

    /**
     * A reader's note in a few words: "6 loose Nos left out", "phone left out", "balance set to 0".
     * One worded any other way is cut to its first clause ("only the first sheet is read").
     */
    private static String brief(String message) {
        Matcher m;
        if ((m = PART_LEFT_OUT.matcher(message)).find()) return m.group(1) + " left out";
        if ((m = OTHER_UNIT.matcher(message)).find()) return "stock in " + m.group(1) + " left out";
        if ((m = ADVANCE.matcher(message)).find()) return "advance of " + m.group(1) + " left out";
        String what = message.startsWith("Phone") ? "phone"
                : message.startsWith("The name") ? "name"
                : message.startsWith("The unit") ? "unit"
                : message.contains("balance") ? "balance"
                : message.startsWith("Stock") || message.startsWith("Opening stock") ? "stock" : null;
        String how = message.contains("shortened") ? "shortened"
                : message.endsWith("starts at 0.") ? "set to 0"
                : message.endsWith("left out.") ? "left out" : null;
        if (what != null && how != null) return what + " " + how;
        String first = message.replaceAll("\\s*\\([^)]*\\)", "").split("[.;:](?:\\s|$)|,\\s", 2)[0].trim();
        if (first.isEmpty()) return message;
        return Character.toLowerCase(first.charAt(0)) + first.substring(1);
    }

    /** At most {@code max} characters, with "…" when cut. */
    private static String clip(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1).trim() + "…";
    }

    /** Why a file gave nothing for {@code section}: it couldn't be read, or what it holds instead. */
    private static String nothingFor(Section section, ImportPreview read) {
        Optional<ImportProblem> unreadable = read.problems().stream()
                .filter(p -> "File".equals(p.where()) && p.skipped()).findFirst();
        if (unreadable.isPresent()) return unreadable.get().message();
        List<String> instead = new ArrayList<>();
        if (section != Section.CUSTOMERS && !read.customers().isEmpty()) {
            instead.add(count(read.customers().size(), "customer") + " (import it on the Customers page)");
        }
        if (section != Section.SUPPLIERS && !read.suppliers().isEmpty()) {
            instead.add(count(read.suppliers().size(), "supplier") + " (import it on the Suppliers page)");
        }
        if (section == Section.PRODUCTS && !read.unsorted().isEmpty()) {
            instead.add(count(read.unsorted().size(), "account") + " (import it on the Customers or Suppliers page)");
        }
        if (section != Section.PRODUCTS && !read.products().isEmpty()) {
            instead.add(count(read.products().size(), "product") + " (import it on the Products page)");
        }
        return "This file has no " + section.name().toLowerCase(Locale.ROOT) + "."
                + (instead.isEmpty() ? "" : " It has " + String.join(" and ", instead) + ".");
    }

    private static String count(int n, String noun) {
        return n + " " + noun + (n == 1 ? "" : "s");
    }

    /** Whether a problem the reader found is about this list: "Stock item …" is the products', "Ledger …" the accounts'. */
    private static boolean concerns(ImportProblem p, Section section) {
        String where = p.where();
        boolean product = where.startsWith("Stock item") || where.startsWith("Stock group")
                || where.startsWith("Godown") || where.startsWith("Unit");
        boolean account = where.startsWith("Ledger") || where.startsWith("Group");
        return section == Section.PRODUCTS ? !account : !product;
    }

    /** One entry in the activity log, like the page's other imports. */
    private void record(Section section, Long shopId, ImportPreview read, Outcome out) {
        if (out.added == 0) return;
        ActivityAction action;
        String type, label;
        switch (section) {
            case CUSTOMERS -> { action = ActivityAction.CUSTOMERS_IMPORTED; type = "CUSTOMER"; label = "Customers"; }
            case SUPPLIERS -> { action = ActivityAction.SUPPLIERS_IMPORTED; type = "SUPPLIER"; label = "Suppliers"; }
            default -> { action = ActivityAction.PRODUCTS_IMPORTED; type = "PRODUCT"; label = "Products"; }
        }
        String source = read.source() != null && !read.source().isBlank() ? read.source() : "file";
        int listed = Math.min(out.addedNames.size(), 50);
        String names = String.join(", ", out.addedNames.subList(0, listed))
                + (out.addedNames.size() > listed ? " and " + (out.addedNames.size() - listed) + " more" : "");
        List<ActivityChanges.Change> changes = new ArrayList<>();
        changes.add(new ActivityChanges.Change("File", null, ImportValues.fit(read.fileName(), 200) + " (" + source + ")"));
        changes.add(new ActivityChanges.Change(label, null, names));
        if (out.godowns > 0) changes.add(new ActivityChanges.Change("Godowns added", null, String.valueOf(out.godowns)));
        String summary = out.added + " " + label.toLowerCase(Locale.ROOT)
                + (out.skipped.isEmpty() ? "" : ", " + out.skipped.size() + " skipped") + " · from " + source;
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                    activity.record(shopId, action, type, null, summary, changes));
        } catch (RuntimeException e) {
            log.warn("Import activity entry not saved: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ reading

    /**
     * A Tally file (XML, or a .zip of it) or a Busy/Tally report read for {@code section}, saved
     * nowhere: the universal import's preview of a Tally file, and what its start imports. Never
     * fails on the file's content: problems are listed.
     */
    public ImportPreview readFile(byte[] bytes, String name, Section section) {
        String n = name == null || name.isBlank() ? "upload" : name;
        try {
            return read(bytes, n, 0, section);
        } catch (IOException | RuntimeException e) {
            log.warn("Import preview failed for {}: {}", n, e.toString());
            return failed(n, "The file couldn't be read. Check it's a Tally .xml (or a .zip of it), or a Busy "
                    + "or Tally report saved as .xlsx, .xls or .csv.");
        }
    }

    /** Why a file read by {@link #readFile} gives nothing for {@code section}, as an import of it would say. */
    public static String nothingIn(Section section, ImportPreview read) {
        return nothingFor(section, read);
    }

    /**
     * The firm's records an import would skip, by today's rules: products (listed, not deleted) and
     * suppliers by name, customers by name; and customers' mobiles, which a new customer can't take.
     * Names only, never a record each (a firm may have 20,000).
     *
     * @param byName  {@link ImportValues#key} of the name → the record's id and name
     * @param byPhone a customer's mobile (10 digits) → the customer's id and name; empty for the others
     */
    public record Existing(Map<String, Map.Entry<Long, String>> byName, Map<String, Map.Entry<Long, String>> byPhone) {}

    public Existing existing(Section section, Long shopId) {
        Map<String, Map.Entry<Long, String>> byName = new HashMap<>();
        Map<String, Map.Entry<Long, String>> byPhone = new HashMap<>();
        switch (section) {
            case PRODUCTS -> jdbc.query("SELECT id, name FROM products WHERE shop_id = ? AND is_active = true", rs -> {
                byName.putIfAbsent(ImportValues.key(rs.getString(2)), Map.entry(rs.getLong(1), rs.getString(2)));
            }, shopId);
            case SUPPLIERS -> jdbc.query("SELECT id, name FROM suppliers WHERE shop_id = ?", rs -> {
                byName.putIfAbsent(ImportValues.key(rs.getString(2)), Map.entry(rs.getLong(1), rs.getString(2)));
            }, shopId);
            case CUSTOMERS -> jdbc.query("SELECT id, name, phone FROM customers WHERE shop_id = ?", rs -> {
                Map.Entry<Long, String> c = Map.entry(rs.getLong(1), rs.getString(2));
                byName.putIfAbsent(ImportValues.key(rs.getString(2)), c);
                String m = ImportValues.mobile(rs.getString(3));
                if (m != null) byPhone.putIfAbsent(m, c);
            }, shopId);
        }
        return new Existing(byName, byPhone);
    }

    private ImportPreview read(byte[] bytes, String name, int depth, Section section) throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        if (bytes.length == 0) return failed(name, "The file is empty.");
        if (lower.endsWith(".zip") && depth == 0) {
            Unzipped inner;
            try {
                inner = unzip(bytes);
            } catch (ZipRefused e) {
                return failed(name, e.getMessage());
            }
            if (inner == null) return failed(name, "The zip has no .xml, .xlsx, .xls or .csv file in it.");
            return read(inner.bytes(), inner.name(), 1, section);
        }
        if (lower.endsWith(".xml") || (!SpreadsheetRows.isExcel(bytes) && !lower.endsWith(".csv") && TallyXmlReader.looksLikeXml(bytes))) {
            return tallyReader.read(bytes, name);
        }
        if (lower.endsWith(".xlsx") || lower.endsWith(".xls") || SpreadsheetRows.isExcel(bytes)) {
            SpreadsheetRows.Sheet sheet = SpreadsheetRows.excel(bytes);
            return spreadsheetReader.read(sheet.rows(), sheet.problems(), "Excel", name, section);
        }
        if (lower.endsWith(".csv") || lower.endsWith(".txt")) {
            SpreadsheetRows.Sheet sheet = SpreadsheetRows.csv(bytes);
            return spreadsheetReader.read(sheet.rows(), sheet.problems(), "CSV", name, section);
        }
        return failed(name, "This kind of file can't be imported. Upload a Tally .xml (or a .zip of it), "
                + "or a Busy or Tally report saved as .xlsx, .xls or .csv.");
    }

    private record Unzipped(String name, byte[] bytes) {}

    /** A zip refused before it's unpacked any further, with the reason in words. */
    private static final class ZipRefused extends IOException {
        ZipRefused(String message) {
            super(message);
        }
    }

    /**
     * The first importable file in a zip. Every file before it is unpacked too (a zip can only be
     * read in order), so each counts towards MAX_UNZIPPED: one running total, which stops the
     * unpacking as soon as it passes the cap, whichever file it is in.
     */
    private static Unzipped unzip(byte[] zip) throws IOException {
        long[] total = {0};
        int entries = 0;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES) {
                    throw new ZipRefused("The zip has more than " + MAX_ZIP_ENTRIES + " files in it. Zip only the Tally or Busy file.");
                }
                String n = entry.getName();
                String lower = n.toLowerCase(Locale.ROOT);
                boolean wanted = !entry.isDirectory() && !lower.contains("__macosx")
                        && (lower.endsWith(".xml") || lower.endsWith(".xlsx") || lower.endsWith(".xls") || lower.endsWith(".csv"));
                if (!wanted) {
                    readCapped(in, total, null); // counted while it's skipped (getNextEntry would unpack it uncounted)
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                readCapped(in, total, out);
                return new Unzipped(n.substring(n.lastIndexOf('/') + 1), out.toByteArray());
            }
        }
        return null;
    }

    /** Reads the current zip entry to its end into {@code out} (null: drops it), adding to {@code total}. */
    private static void readCapped(InputStream in, long[] total, ByteArrayOutputStream out) throws IOException {
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            total[0] += n;
            if (total[0] > MAX_UNZIPPED) {
                throw new ZipRefused("The zip is too large once unpacked (over " + (MAX_UNZIPPED / (1024 * 1024))
                        + " MB). Zip only the Tally or Busy file.");
            }
            if (out != null) out.write(buf, 0, n);
        }
    }

    private static ImportPreview failed(String name, String message) {
        return new ImportPreview("", name, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(new ImportProblem("File", message, true)), 0);
    }

    // ------------------------------------------------------------------ importing

    /**
     * Godowns the products' stock names, found by name, or added when {@code mayAdd} (the Owner).
     * Otherwise a godown not in Munim gets a note, and its stock goes to the default godown (see
     * {@link #products}).
     */
    private Map<String, Warehouse> warehouses(Long shopId, List<ImportProduct> products, boolean mayAdd, Outcome out) {
        Set<String> wanted = new LinkedHashSet<>();
        for (ImportProduct p : products) {
            if (p.stock() == null) continue;
            for (ImportStock s : p.stock()) {
                String n = ImportValues.clean(s.warehouse());
                if (n != null) wanted.add(ImportValues.fit(n, 100));
            }
        }
        return godowns(shopId, wanted, mayAdd, out::note, () -> out.godowns++);
    }

    /**
     * The firm's godowns by key, with the {@code wanted} names it doesn't have added when {@code mayAdd}
     * (the Owner); otherwise each such name gets a note, and its stock goes to the default godown.
     */
    private Map<String, Warehouse> godowns(Long shopId, Set<String> wanted, boolean mayAdd, Consumer<String> note,
                                           Runnable added) {
        Map<String, Warehouse> byKey = new HashMap<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId)
                        .forEach(w -> byKey.putIfAbsent(ImportValues.key(w.getName()), w)));
        for (String name : wanted) {
            if (byKey.containsKey(ImportValues.key(name))) continue;
            if (!mayAdd) {
                // Not a record left out: its stock is imported, into the default godown.
                note.accept("stock put in the default godown (" + clip(name, 30) + ")");
                continue;
            }
            try {
                Warehouse w = new TransactionTemplate(transactionManager).execute(s -> warehouseRepository.save(Warehouse.builder()
                        .shop(entityManager.getReference(Shop.class, shopId)).name(name).isDefault(false).active(true).build()));
                byKey.put(ImportValues.key(name), w);
                added.run();
            } catch (RuntimeException e) {
                log.warn("Import: godown '{}' not added ({}); its stock goes to the default godown", name, e.toString());
            }
        }
        return byKey;
    }

    /** Categories the products name, found by name or added. */
    private Map<String, Long> categories(Long shopId, List<ImportProduct> products) {
        Map<String, Long> byKey = new HashMap<>();
        new TransactionTemplate(transactionManager).executeWithoutResult(s ->
                categoryRepository.findByShopId(shopId).forEach(c -> byKey.putIfAbsent(ImportValues.key(c.getName()), c.getId())));
        for (ImportProduct p : products) {
            String name = ImportValues.fit(ImportValues.clean(p.category()), 100);
            if (name == null || byKey.containsKey(ImportValues.key(name))) continue;
            try {
                Long id = new TransactionTemplate(transactionManager).execute(s -> categoryRepository.save(Category.builder()
                        .name(name).shop(entityManager.getReference(Shop.class, shopId)).build()).getId());
                byKey.put(ImportValues.key(name), id);
            } catch (RuntimeException e) {
                log.warn("Import: category '{}' not added ({}); its products have no category", name, e.toString());
                byKey.put(ImportValues.key(name), null);
            }
        }
        return byKey;
    }

    /** Who is importing, and from what ("a Tally XML import"): the "added" entry of each record added. */
    private record Importer(ActivityService.Actor actor, List<ActivityChanges.Change> from) {}

    private void customers(Long shopId, List<ImportParty> parties, Importer by, Outcome out) {
        Set<String> names = new HashSet<>();
        Set<String> phones = new HashSet<>();
        // Only the names and numbers (a firm may have 20,000 customers): never a record each.
        jdbc.query("SELECT name, phone FROM customers WHERE shop_id = ?", rs -> {
            names.add(ImportValues.key(rs.getString(1)));
            String m = ImportValues.mobile(rs.getString(2));
            if (m != null) phones.add(m);
        }, shopId);
        // Decided before anything is saved, so a retried batch can't take its own records for duplicates.
        List<ImportParty> toAdd = new ArrayList<>();
        for (ImportParty p : parties) {
            String name = ImportValues.fit(ImportValues.clean(p.name()), 150);
            if (name == null) { out.fail("(no name)", "It has no name."); continue; }
            if (!names.add(ImportValues.key(name))) { out.skip(name); continue; }
            String phone = ImportValues.mobile(p.phone());
            // A mobile number another customer has is left off this one.
            if (phone != null && !phones.add(phone)) phone = null;
            // Details only: the file's balance isn't carried over (customers' dues come in separately).
            toAdd.add(new ImportParty(name, phone, ImportValues.fit(ImportValues.clean(p.city()), 100), null,
                    ImportValues.fit(p.notes(), 1000), BigDecimal.ZERO, p.from()));
        }
        inBatches(toAdd, batch -> {
                    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                    return MultiRowInsert.insertReturning(jdbc, "customers", "shop_id, name, phone, city, notes, total_due, created_at",
                            batch, (ps, at, p) -> {
                                ps.setLong(at++, shopId);
                                ps.setString(at++, p.name());
                                ps.setString(at++, p.phone());
                                ps.setString(at++, p.city());
                                ps.setString(at++, p.notes());
                                ps.setBigDecimal(at++, BigDecimal.ZERO);
                                ps.setObject(at++, now);
                                return at;
                            }, "id, name", (rs, n) -> new ActivityService.Entry(rs.getLong(1), rs.getString(2)));
                },
                added -> activity.recordEach(by.actor(), shopId, ActivityAction.CUSTOMER_CREATED, "CUSTOMER", added, by.from()),
                p -> out.add(p.name()),
                (p, e) -> out.fail(p.name(), reason(e)));
    }

    private void suppliers(Long shopId, List<ImportParty> parties, Importer by, Outcome out) {
        Set<String> names = new HashSet<>();
        jdbc.query("SELECT name FROM suppliers WHERE shop_id = ?", rs -> {
            names.add(ImportValues.key(rs.getString(1)));
        }, shopId);
        List<ImportParty> toAdd = new ArrayList<>();
        for (ImportParty p : parties) {
            String name = ImportValues.fit(ImportValues.clean(p.name()), 150);
            if (name == null) { out.fail("(no name)", "It has no name."); continue; }
            if (!names.add(ImportValues.key(name))) { out.skip(name); continue; }
            String gstin = ImportValues.fit(ImportValues.clean(p.gstin()), 20);
            toAdd.add(new ImportParty(name, ImportValues.mobile(p.phone()), null, gstin, null, due(p.openingDue()), p.from()));
        }
        inBatches(toAdd, batch -> {
                    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                    return MultiRowInsert.insertReturning(jdbc, "suppliers", "shop_id, name, phone, gstin, total_due, created_at",
                            batch, (ps, at, p) -> {
                                ps.setLong(at++, shopId);
                                ps.setString(at++, p.name());
                                ps.setString(at++, p.phone());
                                ps.setString(at++, p.gstin());
                                ps.setBigDecimal(at++, p.openingDue());
                                ps.setObject(at++, now);
                                return at;
                            }, "id, name", (rs, n) -> new ActivityService.Entry(rs.getLong(1), rs.getString(2)));
                },
                added -> activity.recordEach(by.actor(), shopId, ActivityAction.SUPPLIER_CREATED, "SUPPLIER", added, by.from()),
                p -> out.add(p.name()),
                (p, e) -> out.fail(p.name(), reason(e)));
    }

    private record PlannedProduct(ImportProduct source, String name, Long categoryId, Map<Long, BigDecimal> stock, BigDecimal total) {}

    /**
     * The file's products that will be added: those with a name not in Munim (nor earlier in the
     * file). The rest are listed as skipped, or as failed with no name. Decided before anything
     * is saved, so a retried batch can't take its own records for duplicates.
     */
    private List<ImportProduct> newProducts(Long shopId, List<ImportProduct> products, Outcome out) {
        // The firm's products as listed (not deleted ones), by name and MRP: the same name at another
        // MRP is another product (15 Nov 2026). One with no MRP stands for its name at any MRP.
        Set<String> keys = new HashSet<>();
        Set<String> anyMrp = new HashSet<>();
        jdbc.query("SELECT name, mrp FROM products WHERE shop_id = ? AND is_active = true", rs -> {
            BigDecimal mrp = rs.getBigDecimal(2);
            keys.add(productKey(rs.getString(1), mrp));
            if (mrp == null || mrp.signum() <= 0) anyMrp.add(ImportValues.key(rs.getString(1)));
        }, shopId);
        List<ImportProduct> fresh = new ArrayList<>();
        for (ImportProduct p : products) {
            String name = ImportValues.fit(ImportValues.clean(p.name()), 200);
            if (name == null) { out.fail("(no name)", "It has no name."); continue; }
            if (anyMrp.contains(ImportValues.key(name)) || !keys.add(productKey(name, p.mrp()))) { out.skip(name); continue; }
            fresh.add(p);
        }
        return fresh;
    }

    /** Adds the new products ({@link #newProducts}) with their stock per godown. */
    private void products(Long shopId, List<ImportProduct> products, Map<String, Warehouse> warehouses, Long defaultWarehouse,
                          Map<String, Long> categories, Map<String, ProductExtras> extras, Importer by, Outcome out) {
        List<PlannedProduct> toAdd = new ArrayList<>();
        for (ImportProduct p : products) {
            String name = ImportValues.fit(ImportValues.clean(p.name()), 200);
            Map<Long, BigDecimal> stock = new LinkedHashMap<>();
            BigDecimal total = BigDecimal.ZERO;
            if (p.stock() != null) {
                for (ImportStock s : p.stock()) {
                    if (s.quantity() == null) continue;
                    BigDecimal qty = s.quantity().max(BigDecimal.ZERO).min(ImportValues.MAX_QUANTITY)
                            .setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
                    if (qty.signum() == 0) continue;
                    String godown = ImportValues.clean(s.warehouse());
                    Warehouse w = godown != null ? warehouses.get(ImportValues.key(ImportValues.fit(godown, 100))) : null;
                    // A godown not in Munim (or turned off) puts its stock in the default godown.
                    if (godown != null && (w == null || !Boolean.TRUE.equals(w.getActive()))) w = null;
                    stock.merge(w != null ? w.getId() : defaultWarehouse, qty, BigDecimal::add);
                    total = total.add(qty);
                }
            }
            if (total.compareTo(Quantities.MAX_STOCK) > 0) {
                out.fail(name, "Its stock is too large.");
                continue;
            }
            String category = ImportValues.fit(ImportValues.clean(p.category()), 100);
            toAdd.add(new PlannedProduct(p, name, category != null ? categories.get(ImportValues.key(category)) : null, stock, total));
        }
        inBatches(toAdd, batch -> {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            List<ActivityService.Entry> added = MultiRowInsert.insertReturning(jdbc, "products",
                    "shop_id, name, category_id, unit, selling_price, is_incomplete, cost_price, company,"
                            + " low_stock_threshold, stock_quantity, is_active, version, created_at, updated_at,"
                            + " wholesale_price, barcode, mrp, pack_unit, pack_size",
                    batch, (ps, at, plan) -> {
                        ImportProduct p = plan.source();
                        ProductExtras extra = extras.get(productKey(plan.name(), p.mrp()));
                        BigDecimal selling = positive(p.sellingPrice());
                        ps.setLong(at++, shopId);
                        ps.setString(at++, plan.name());
                        if (plan.categoryId() != null) ps.setLong(at++, plan.categoryId()); else ps.setNull(at++, Types.BIGINT);
                        ps.setString(at++, Units.fitProduct(ImportValues.clean(p.unit())));
                        ps.setBigDecimal(at++, selling != null ? selling : BigDecimal.ZERO);
                        ps.setBoolean(at++, selling == null);
                        ps.setBigDecimal(at++, positive(p.costPrice()));
                        ps.setString(at++, ImportValues.fit(ImportValues.clean(p.company()), 100));
                        ps.setBigDecimal(at++, BigDecimal.TEN);
                        ps.setBigDecimal(at++, plan.total());
                        ps.setBoolean(at++, true);
                        ps.setLong(at++, 0);
                        ps.setObject(at++, now);
                        ps.setObject(at++, now);
                        ps.setBigDecimal(at++, extra != null ? positive(extra.wholesalePrice()) : null);
                        ps.setString(at++, extra != null ? ImportValues.fit(ImportValues.clean(extra.barcode()), 50) : null);
                        ps.setBigDecimal(at++, extra != null ? positive(extra.mrp()) : null);
                        // The big unit a bill's line came in ("CART" of 180, 15 Nov 2026): both or neither.
                        boolean pack = extra != null && extra.packUnit() != null && extra.packSize() != null
                                && extra.packSize().compareTo(BigDecimal.valueOf(2)) >= 0;
                        ps.setString(at++, pack ? ImportValues.fit(extra.packUnit(), 20) : null);
                        ps.setBigDecimal(at++, pack ? extra.packSize() : null);
                        return at;
                    }, "id, name", (rs, n) -> new ActivityService.Entry(rs.getLong(1), rs.getString(2)));
            // Each one's opening stock, per godown (none given: all of it, even 0, in the default godown).
            // Names are unique in an import (newProducts), so they tell the new ids apart.
            Map<String, Long> ids = new HashMap<>();
            added.forEach(e -> ids.put(e.summary(), e.entityId()));
            List<Object[]> rows = new ArrayList<>();
            for (PlannedProduct plan : batch) {
                Long id = ids.get(plan.name());
                if (plan.stock().isEmpty()) rows.add(new Object[] {defaultWarehouse, id, plan.total()});
                else plan.stock().forEach((warehouse, qty) -> rows.add(new Object[] {warehouse, id, qty}));
            }
            MultiRowInsert.insert(jdbc, "warehouse_stock", "warehouse_id, product_id, quantity", rows, (ps, at, r) -> {
                ps.setLong(at++, (Long) r[0]);
                ps.setLong(at++, (Long) r[1]);
                ps.setBigDecimal(at++, (BigDecimal) r[2]);
                return at;
            });
            return added;
        }, added -> activity.recordEach(by.actor(), shopId, ActivityAction.PRODUCT_CREATED, "PRODUCT", added, by.from()),
                plan -> out.add(plan.name()), (plan, e) -> out.fail(plan.name(), reason(e)));
    }

    /**
     * A product already in Munim that an import updates (owner, 3 Nov 2026) instead of skipping:
     * {@code stock} is the qty to add per godown name ("" for the default godown, owner 4 Nov 2026);
     * a price given replaces its price.
     */
    public record ProductUpdate(Long productId, String name, Map<String, BigDecimal> stock, BigDecimal costPrice,
                                BigDecimal sellingPrice, BigDecimal wholesalePrice, BigDecimal mrp) {}

    /** What updating products already in Munim did: their names, the ones that failed (with why), notes. */
    public record Updated(List<String> names, List<String> errors, List<String> notes) {}

    /**
     * Updates products already in Munim from an import, each in a transaction of its own: the file's
     * qty added to its stock in the godown picked for it (a stock adjustment, "Import (CSV)" in its stock
     * history and the activity log), and its cost, sale and wholesale prices set from the file when
     * given, as a manual edit sets them (price history and an "edited" entry). A godown not in Munim is
     * added for the Owner ({@code mayAddGodowns}), as for new products; otherwise its stock goes to the
     * default godown. Prices are the Owner's and a Manager's alone ({@code mayChangePrices}): anyone
     * else's import leaves them as they are and says so. A product that fails is listed with the
     * reason; the others still go in.
     */
    public Updated updateExisting(Long shopId, Long userId, List<ProductUpdate> updates, boolean mayChangePrices,
                                  boolean mayAddGodowns, String source) {
        List<String> names = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (updates.isEmpty()) return new Updated(names, errors, notes);
        ActivityService.Actor actor = activity.currentActor(shopId);
        String reason = "Import" + (source != null ? " (" + source + ")" : "");
        Set<String> wanted = new LinkedHashSet<>();
        for (ProductUpdate u : updates) {
            u.stock().keySet().forEach(n -> {
                String name = ImportValues.fit(ImportValues.clean(n), 100);
                if (name != null) wanted.add(name);
            });
        }
        int[] godownsAdded = {0};
        Map<String, Warehouse> godowns = godowns(shopId, wanted, mayAddGodowns, notes::add, () -> godownsAdded[0]++);
        if (godownsAdded[0] > 0) notes.add(count(godownsAdded[0], "godown") + " added");
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        int pricesKept = 0;
        for (ProductUpdate u : updates) {
            try {
                Boolean kept = tx.execute(s -> updateOne(shopId, userId, u, godowns, mayChangePrices, reason, actor));
                if (Boolean.TRUE.equals(kept)) pricesKept++;
                names.add(u.name());
            } catch (RuntimeException e) {
                errors.add(u.name() + ": " + (e instanceof BadRequestException ? e.getMessage() : reason(e)));
            }
        }
        if (pricesKept > 0) {
            notes.add("Prices left unchanged on " + count(pricesKept, "product") + ": only the Owner or a Manager can change prices");
        }
        return new Updated(names, errors, notes);
    }

    /** One product's update ({@link #updateExisting}); true when the file's prices were left out for want of permission. */
    private boolean updateOne(Long shopId, Long userId, ProductUpdate u, Map<String, Warehouse> godowns,
                              boolean mayChangePrices, String reason, ActivityService.Actor actor) {
        Product product = productRepository.findByIdAndShopIdForUpdate(u.productId(), shopId)
                .filter(p -> !Boolean.FALSE.equals(p.getIsActive()))
                .orElseThrow(() -> new BadRequestException("It isn't in Munim any more."));
        User user = userRepository.findById(userId).orElseThrow();
        // The qty per godown: a name not in Munim (or a godown turned off) puts its stock in the default one.
        Map<Long, Warehouse> into = new LinkedHashMap<>();
        Map<Long, BigDecimal> adds = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> e : u.stock().entrySet()) {
            BigDecimal qty = e.getValue() == null ? null : e.getValue().max(BigDecimal.ZERO).min(ImportValues.MAX_QUANTITY)
                    .setScale(Quantities.MAX_SCALE, RoundingMode.HALF_UP);
            if (qty == null || qty.signum() <= 0) continue;
            String name = ImportValues.fit(ImportValues.clean(e.getKey()), 100);
            Warehouse found = name != null ? godowns.get(ImportValues.key(name)) : null;
            Warehouse godown = found != null && Boolean.TRUE.equals(found.getActive())
                    ? warehouseRepository.findByIdAndShopId(found.getId(), shopId)
                            .filter(w -> Boolean.TRUE.equals(w.getActive()))
                            .orElseGet(() -> stockService.defaultWarehouse(shopId))
                    : stockService.defaultWarehouse(shopId);
            into.putIfAbsent(godown.getId(), godown);
            adds.merge(godown.getId(), qty, BigDecimal::add);
        }
        BigDecimal total = adds.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() > 0) {
            if (Quantities.orZero(product.getStockQuantity()).add(total).compareTo(Quantities.MAX_STOCK) > 0) {
                throw new BadRequestException("Its stock would be too large.");
            }
            StockService.Stock stock = stockService.hold(List.of(product));
            for (Map.Entry<Long, BigDecimal> e : adds.entrySet()) {
                Warehouse godown = into.get(e.getKey());
                BigDecimal qty = e.getValue();
                BigDecimal before = stock.available(product, godown);
                stockService.move(stock, product, godown, qty, StockHistory.ChangeType.ADJUSTMENT, reason, null, user, true);
                activity.recordAs(actor, shopId, ActivityAction.STOCK_ADJUSTED, "PRODUCT", product.getId(),
                        product.getName() + " · " + godown.getName() + " · +" + Quantities.format(qty) + " (" + reason + ")",
                        List.of(new ActivityChanges.Change("Stock in " + godown.getName(), Quantities.format(before),
                                Quantities.format(before.add(qty)))));
            }
            stockService.save(stock);
        }
        BigDecimal cost = positive(u.costPrice());
        BigDecimal selling = positive(u.sellingPrice());
        BigDecimal wholesale = positive(u.wholesalePrice());
        BigDecimal mrp = positive(u.mrp());
        boolean newPrice = differs(cost, product.getCostPrice()) || differs(selling, product.getSellingPrice())
                || differs(wholesale, product.getWholesalePrice()) || differs(mrp, product.getMrp());
        if (!newPrice) return false;
        if (!mayChangePrices) return true;
        Map<String, String> before = ActivityChanges.product(product);
        if (differs(selling, product.getSellingPrice())) {
            priceHistoryRepository.save(PriceHistory.builder().product(product)
                    .oldPrice(product.getSellingPrice() != null ? product.getSellingPrice() : BigDecimal.ZERO)
                    .newPrice(selling).changedBy(user).build());
            product.setSellingPrice(selling);
            if (Boolean.TRUE.equals(product.getIncomplete())) product.setIncomplete(false);
        }
        if (cost != null) product.setCostPrice(cost);
        if (wholesale != null) product.setWholesalePrice(wholesale);
        if (mrp != null) product.setMrp(mrp);
        productRepository.save(product);
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.product(product));
        if (!changes.isEmpty()) {
            activity.recordAs(actor, shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(),
                    changes);
        }
        return false;
    }

    /** A price from the file that isn't the one in Munim (none given: no change). */
    private static boolean differs(BigDecimal given, BigDecimal now) {
        return given != null && (now == null || given.compareTo(now) != 0);
    }

    /**
     * Saves {@code items} {@value #BATCH} to a transaction ({@code saveAll}: a few statements for the
     * lot, answering an entry for each one saved), and in the same transaction logs each one saved as
     * added ({@code logAdded}: one statement for the lot). A batch that fails is saved again in
     * halves, and a half that fails in halves again, so only the bad item fails (a few transactions,
     * not one per item), and it leaves no entry; {@code ok} or {@code failed} hears about every item.
     */
    private <T> void inBatches(List<T> items, Function<List<T>, List<ActivityService.Entry>> saveAll,
                               Consumer<List<ActivityService.Entry>> logAdded,
                               Consumer<T> ok, java.util.function.BiConsumer<T, Exception> failed) {
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        for (int i = 0; i < items.size(); i += BATCH) {
            save(tx, items.subList(i, Math.min(items.size(), i + BATCH)), saveAll, logAdded, ok, failed);
        }
    }

    private <T> void save(TransactionTemplate tx, List<T> batch, Function<List<T>, List<ActivityService.Entry>> saveAll,
                          Consumer<List<ActivityService.Entry>> logAdded,
                          Consumer<T> ok, java.util.function.BiConsumer<T, Exception> failed) {
        try {
            tx.executeWithoutResult(s -> logAdded.accept(saveAll.apply(batch)));
            batch.forEach(ok);
        } catch (RuntimeException e) {
            if (batch.size() == 1) {
                failed.accept(batch.get(0), e);
                return;
            }
            int half = batch.size() / 2;
            save(tx, batch.subList(0, half), saveAll, logAdded, ok, failed);
            save(tx, batch.subList(half, batch.size()), saveAll, logAdded, ok, failed);
        }
    }

    private static BigDecimal due(BigDecimal value) {
        if (value == null || value.signum() <= 0) return BigDecimal.ZERO;
        return value.compareTo(ImportValues.MAX_AMOUNT) > 0 ? BigDecimal.ZERO : value.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static BigDecimal positive(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.compareTo(ImportValues.MAX_AMOUNT) > 0) return null;
        return value.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    /** Why a record couldn't be saved, in words. */
    private static String reason(Exception e) {
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        String m = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
        if (m.contains("uk_customers_shop_phone")) return "Its mobile number already belongs to another customer.";
        if (m.contains("unique") || m.contains("duplicate")) return "Something with the same details is already in Munim.";
        if (m.contains("too long") || m.contains("value too long")) return "A value is too long.";
        log.warn("Import record failed: {}", e.toString());
        return "It couldn't be saved.";
    }

    /** What an import did; {@code progress} hears each record dealt with. */
    private static final class Outcome {
        int added, godowns;
        final List<String> addedNames = new ArrayList<>();
        final List<String> skipped = new ArrayList<>();
        final List<String> failed = new ArrayList<>();
        /** Changes the import itself made, worded as {@link ImportService#notes} words the readers'. */
        final List<String> notes = new ArrayList<>();
        private final ImportJobs.Progress progress;

        Outcome(ImportJobs.Progress progress) {
            this.progress = progress;
        }

        void add(String name) {
            added++;
            addedNames.add(name);
            dealt();
        }

        void skip(String name) {
            skipped.add(name);
            dealt();
        }

        void fail(String name, String reason) {
            failed.add(name + ": " + reason);
            dealt();
        }

        private void dealt() {
            progress.done(added + skipped.size() + failed.size());
        }

        void note(String text) {
            notes.add(text);
        }
    }
}
