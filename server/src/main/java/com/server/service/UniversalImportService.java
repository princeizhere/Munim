package com.server.service;

import com.server.dto.customer.DuesPhotoReadResponse;
import com.server.dto.customer.OpeningDuesImportRequest;
import com.server.dto.customer.OpeningDuesImportResponse;
import com.server.dto.importer.ImportParty;
import com.server.dto.importer.ImportPreview;
import com.server.dto.importer.ImportProblem;
import com.server.dto.importer.ImportProduct;
import com.server.dto.importer.ImportStock;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ForbiddenException;
import com.server.importing.ColumnMapping;
import com.server.importing.DocKind;
import com.server.importing.DocumentHeader;
import com.server.importing.DocumentVision;
import com.server.importing.FixedRow;
import com.server.importing.AlreadyImported;
import com.server.importing.ImportFileException;
import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.InterpretedRows;
import com.server.importing.rows.LineRows;
import com.server.importing.rows.NameMatch;
import com.server.importing.MappingChoice;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.ReadResponse;
import com.server.importing.ReadResult;
import com.server.importing.RowInterpreter;
import com.server.importing.StartRequest;
import com.server.importing.TargetField;
import com.server.importing.VisionRead;
import com.server.importing.rows.DocShapes;
import com.server.model.ImportUpload;
import com.server.model.User;
import com.server.security.UserPrincipal;
import com.server.service.SarvamLlmParserService.ParsedItem;
import com.server.util.Units;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The universal import's orchestrator (plan §4; contract: docs/reports/universal-import-contract.md,
 * Task D). One pipeline for every import button and photo flow:
 * <pre>
 * file → FileReader (A) → RawDocument
 *   TEXT          → DocumentVision#readText (the AI, in chunks) → RowInterpreter (C)
 *   SCANNED/IMAGE → DocumentVision#read → RowInterpreter (C)
 *   TALLY_XML     → ImportService's Tally path, as today
 * → duplicates and matches marked here (today's rules in ImportService) → ReadResult (the preview)
 * → /start: the existing savers (ImportService, OpeningDueService) inside ImportJobs
 * </pre>
 * Nothing is saved until {@link #start}. The file is kept 30 minutes for the preview and start
 * ({@link ImportUploads}); the preview never calls a model again (an AI read is cached by the reader).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UniversalImportService {

    /** Every product a products import brings in needs an MRP (owner, 13 Nov 2026). Off only for older tests' fixtures. */
    @org.springframework.beans.factory.annotation.Value("${munim.mrp-required:true}")
    private boolean mrpRequired = true;

    private final com.server.importing.FileReader reader;
    private final List<RowInterpreter> interpreters;
    private final DocumentVision vision;
    private final ImportService importService;
    private final ImportUploads uploads;
    private final ImportJobs importJobs;
    private final OpeningDueService openingDues;
    private final CommandParserService commandParser;
    private final ImportHistoryService history;
    private final BillSupplierMatcher billSuppliers;
    private final JdbcTemplate jdbc;
    private final FirmColumnsService firmColumns;
    private final ActivityService activity;

    /** Rows matched against the catalogue in one go at most (a purchase or sale document's lines). */
    private static final int MAX_MATCHED_LINES = 500;
    /** Opening dues saved in one transaction (OpeningDueService#save). */
    private static final int DUES_BATCH = 500;
    // =================================================================================== the API

    /**
     * Who may import into a target: who may add to that list today. Products: PRODUCTS_MANAGE (the
     * Products and Purchases buttons); customers and their dues: CUSTOMERS_MANAGE (also Import Dues);
     * suppliers: SUPPLIERS_MANAGE; a purchase's lines: PURCHASES_MANAGE (Update Inventory saves a
     * purchase); a bill's lines: BILLING_CREATE (Add Bill).
     */
    public static String permission(ImportTarget target) {
        return switch (target) {
            case PRODUCTS -> "PRODUCTS_MANAGE";
            case CUSTOMERS, DUES -> "CUSTOMERS_MANAGE";
            case SUPPLIERS -> "SUPPLIERS_MANAGE";
            case PURCHASE_LINES -> "PURCHASES_MANAGE";
            case SALE_LINES -> "BILLING_CREATE";
        };
    }

    /** 403 unless the signed-in person may import into {@code target} ({@link #permission}). */
    private static void allowed(ImportTarget target) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String needed = permission(target);
        boolean may = auth != null && auth.getAuthorities().stream().anyMatch(a -> needed.equals(a.getAuthority()));
        if (!may) throw new ForbiddenException("You don't have permission to do this");
    }

    /** {@code POST /imports/read}: reads the file, keeps it, and answers its first preview. Saves nothing else. */
    /**
     * {@code POST /imports/read} with several files: photos only, up to {@link RawDocument#MAX_PHOTOS},
     * kept as one upload (a zip of them, in the order picked) and read as one file, a page a photo
     * (owner, 3 Nov 2026). One file reads as before.
     */
    public ReadResponse read(UserPrincipal principal, ImportTarget target, List<MultipartFile> files, String fileHash) {
        return read(principal, target, files, fileHash, false, null);
    }

    /**
     * As above; {@code fresh} (the review's Read again): the AI reads the file anew, not a kept
     * reading. {@code section}: the page it's imported on ({@link ImportHistoryService#section}), whose
     * imports alone tell it was imported before; null for any.
     */
    public ReadResponse read(UserPrincipal principal, ImportTarget target, List<MultipartFile> files, String fileHash,
                             boolean fresh, ImportTarget section) {
        if (files == null || files.isEmpty()) throw new BadRequestException("File is required");
        if (files.size() == 1) return read(principal, target, files.get(0), fileHash, fresh, section);
        allowed(target);
        if (files.size() > RawDocument.MAX_PHOTOS) {
            throw new ImportFileException("Up to " + RawDocument.MAX_PHOTOS + " photos can be read at a time.");
        }
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(packed)) {
            int n = 0;
            for (MultipartFile f : files) {
                String ext = photoExtension(f);
                if (ext == null) {
                    throw new ImportFileException("Only photos can be read together. Choose one Excel, CSV or PDF file at a time.");
                }
                zip.putNextEntry(new ZipEntry(String.format("photo-%02d.%s", ++n, ext)));
                zip.write(bytes(f));
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new BadRequestException("The photos couldn't be read. Please try again.");
        }
        byte[] bytes = packed.toByteArray();
        ImportUploads.checkSize(bytes.length);
        String name = files.size() + " photos";
        Read read = read(bytes, name, "application/zip", target, principal.getShopId(), fresh);
        ImportUpload upload = uploads.keep(principal.getShopId(), principal.getUserId(), target, name, "application/zip", bytes, fileHash);
        return answer(upload, target, read, section);
    }

    /** A picked photo's extension (jpg, png, webp), by its type or name; null for anything else. */
    private static String photoExtension(MultipartFile f) {
        String type = f.getContentType() == null ? "" : f.getContentType().toLowerCase(Locale.ROOT);
        String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (type.equals("image/png") || name.endsWith(".png")) return "png";
        if (type.equals("image/webp") || name.endsWith(".webp")) return "webp";
        if (type.equals("image/jpeg") || type.equals("image/jpg") || name.endsWith(".jpg") || name.endsWith(".jpeg")) return "jpg";
        return null;
    }

    public ReadResponse read(UserPrincipal principal, ImportTarget target, MultipartFile file, String fileHash) {
        return read(principal, target, file, fileHash, false, null);
    }

    public ReadResponse read(UserPrincipal principal, ImportTarget target, MultipartFile file, String fileHash, boolean fresh,
                             ImportTarget section) {
        allowed(target);
        byte[] bytes = bytes(file);
        String name = file.getOriginalFilename();
        Read read = read(bytes, name, file.getContentType(), target, principal.getShopId(), fresh);
        ImportUpload upload = uploads.keep(principal.getShopId(), principal.getUserId(), target, name, file.getContentType(), bytes, fileHash);
        return answer(upload, target, read, section);
    }

    /**
     * The read's answer: its preview, and whether it was imported before (owner, 3 Nov 2026; the same
     * file, bill number, or supplier and total within 7 days; ImportHistoryService).
     */
    private ReadResponse answer(ImportUpload upload, ImportTarget target, Read read, ImportTarget section) {
        ReadResult preview = preview(target, read, upload.getShopId());
        // Imported before in this section only (owner, 15 Nov 2026: Products, then Inventory, isn't a repeat).
        AlreadyImported seen = history.find(upload.getShopId(), upload.getFileHash(), upload.getSha256(), read.header(),
                section != null ? section : target);
        return new ReadResponse(upload.getId(), preview, seen);
    }

    /**
     * {@code POST /imports/{id}/preview}: the preview again. Never a model call for the same target
     * (the reader's cache, ai_reads). {@code target} (null: as uploaded) reads the same upload for
     * another list, as Update Inventory does with an invoice (suggestedTarget PURCHASE_LINES): no
     * second upload; the file is read once more by the AI for the new target's fields, then cached.
     * {@code choice} is no longer used: the review is a fixed table with no columns to pick.
     */
    public ReadResult preview(UserPrincipal principal, UUID id, MappingChoice choice, ImportTarget target) {
        ImportUpload upload = uploads.get(principal.getShopId(), id);
        allowed(upload.getTarget());
        if (target != null && target != upload.getTarget()) {
            allowed(target);
            upload = uploads.retarget(upload, target);
        }
        Read read = read(upload);
        return preview(upload.getTarget(), read, principal.getShopId());
    }

    /**
     * {@code POST /imports/{id}/start}: imports the file as the owner accepted it, through the same
     * savers as the import buttons, in the background ({@link ImportJobs}: 201 with what was
     * imported, or 202 with the job). The upload is forgotten once the job has read it.
     */
    public ResponseEntity<Object> start(UserPrincipal principal, UUID id, StartRequest request, int wait, boolean mayAddGodowns) {
        return start(principal, id, request, wait, mayAddGodowns, mayChangePrices(principal));
    }

    /**
     * Prices are the Owner's and a Manager's alone (RolePermissions), and an own role's the owner ticked
     * product edits for (16 Nov 2026): anyone else's import leaves them as they are.
     */
    public static boolean mayChangePrices(UserPrincipal principal) {
        String role = principal.getRole();
        if (User.Role.OWNER.name().equals(role) || User.Role.MANAGER.name().equals(role)) return true;
        if (!User.Role.CUSTOM.name().equals(role)) return false;
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> com.server.security.Permission.PRODUCTS_MANAGE.name().equals(a.getAuthority()));
    }

    /**
     * As {@link #start(UserPrincipal, UUID, StartRequest, int, boolean)}; a product already in Munim
     * is updated (its qty added to stock, its prices set when {@code mayChangePrices}) unless the
     * request skips it. The upload is claimed once: starting the same upload again (a double tap, a
     * retry) is refused, so its stock is never added twice; choosing the file again is a new import.
     */
    public ResponseEntity<Object> start(UserPrincipal principal, UUID id, StartRequest request, int wait, boolean mayAddGodowns,
                                        boolean mayChangePrices) {
        ImportUpload upload = uploads.get(principal.getShopId(), id);
        ImportTarget target = upload.getTarget();
        allowed(target);
        ImportJobs.Kind kind = switch (target) {
            case PRODUCTS -> ImportJobs.Kind.PRODUCTS;
            case CUSTOMERS -> ImportJobs.Kind.CUSTOMERS;
            case SUPPLIERS -> ImportJobs.Kind.SUPPLIERS;
            case DUES -> ImportJobs.Kind.DUES;
            case PURCHASE_LINES -> throw new BadRequestException(
                    "A purchase is saved from the Update Inventory review: open these lines there.");
            case SALE_LINES -> throw new BadRequestException("A bill is saved from Add Bill: open these lines there.");
        };
        if (request.alsoDues() && target != ImportTarget.CUSTOMERS) {
            throw new BadRequestException("Only a customer list's balances can be added as opening dues.");
        }
        Long shopId = principal.getShopId();
        Long userId = principal.getUserId();
        return importJobs.run(principal, kind, wait, progress -> {
            Read read = read(upload);
            List<ImportRow> rows = accepted(target, shopId, read, request.excludedRows(), request.fixedRows());
            if (target == ImportTarget.PRODUCTS) {
                // The Products page's import (detailsOnly, owner 8 Nov 2026) never takes a qty or godown, whatever
                // the file has; the Inventory page's stock list does. Both need PRODUCTS_MANAGE, which only the
                // Owner and a Manager have, and they also hold INVENTORY_MANAGE, so the flag isn't a permission.
                rows = forAllRows(request.noStock() ? withoutStock(rows) : inGodowns(rows, request), request);
                // Refused before the upload is claimed, so the same file can be started again with the MRPs typed.
                if (mrpRequired && read.tally() == null) requireMrps(shopId, rows, request);
                if (read.tally() == null) requirePrices(shopId, rows, request);
            }
            if (!uploads.claim(id)) {
                throw new BadRequestException("This file's import has already started. Choose the file again to import it again.");
            }
            Started done = target != ImportTarget.PRODUCTS
                    ? save(target, shopId, userId, upload.getFileName(), read, rows, request.alsoDues(), null, mayAddGodowns, progress)
                    : saveProducts(shopId, userId, upload.getFileName(), read, rows, request, mayAddGodowns, mayChangePrices, progress);
            // The firm's own columns' values the file had, on the records just added or updated (owner, 22 Nov 2026).
            fillOwn(target, shopId, rows, request);
            // Kept to tell this file or bill again (ImportHistoryService).
            history.record(upload, userId, read.header(), ImportHistoryService.section(target, request.noStock()));
            return done;
        });
    }

    /**
     * Every product a products import brings in ends up with an MRP (owner, 13 Nov 2026): a new one
     * needs its row's (any of its rows, when named twice); one already in Munim being updated needs
     * its row's or its own. Excluded rows, unread ones and products left as they are don't count.
     * A Tally/Busy master carries no MRP, so those reads aren't held to it.
     */
    private void requireMrps(Long shopId, List<ImportRow> rows, StartRequest request) {
        Map<String, String> missing = new LinkedHashMap<>();
        Set<String> priced = new HashSet<>();
        Map<String, Long> existingIds = new HashMap<>();
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.UNREAD || r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            String name = text(r, "name");
            if (name == null) continue;
            String key;
            if (r.status() == ImportRow.Status.DUPLICATE) {
                if (r.match() == null || request.actionFor(r.row()) != StartRequest.DuplicateAction.UPDATE) continue;
                key = "id:" + r.match().id();
                existingIds.put(key, r.match().id());
                name = r.match().name();
            } else {
                key = ImportValues.key(name);
            }
            BigDecimal mrp = money(r, "mrp");
            if (mrp != null && mrp.signum() > 0) priced.add(key);
            else missing.putIfAbsent(key, name);
        }
        missing.keySet().removeAll(priced);
        List<Long> ids = missing.keySet().stream().filter(existingIds::containsKey).map(existingIds::get).toList();
        if (!ids.isEmpty()) {
            String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
            List<Object> args = new ArrayList<>(ids);
            args.add(0, shopId);
            jdbc.queryForList("SELECT id FROM products WHERE shop_id = ? AND id IN (" + in + ") AND mrp > 0", Long.class,
                    args.toArray()).forEach(id -> missing.remove("id:" + id));
        }
        if (!missing.isEmpty()) throw new BadRequestException(ImportValues.typeTheMrp(missing.values()));
    }

    /**
     * Owner, 14 Nov 2026: a products import never leaves a product without a selling price (a new one
     * needs its row's, one already in Munim being updated its row's or its own), and no row's sale or
     * cost price is above its MRP per piece (the row's MRP, else the product's own; times the row's pack
     * when an invoice line is in cases). Counted as {@link #requireMrps} counts; a Tally/Busy master
     * isn't held to it either.
     */
    private void requirePrices(Long shopId, List<ImportRow> rows, StartRequest request) {
        record Known(BigDecimal selling, BigDecimal mrp) {}
        Map<Long, Known> known = new HashMap<>();
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.DUPLICATE && r.match() != null
                    && request.actionFor(r.row()) == StartRequest.DuplicateAction.UPDATE) known.put(r.match().id(), null);
        }
        if (!known.isEmpty()) {
            List<Long> ids = new ArrayList<>(known.keySet());
            String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
            List<Object> args = new ArrayList<>(ids);
            args.add(0, shopId);
            jdbc.query("SELECT id, selling_price, mrp FROM products WHERE shop_id = ? AND id IN (" + in + ")",
                    rs -> { known.put(rs.getLong("id"), new Known(rs.getBigDecimal("selling_price"), rs.getBigDecimal("mrp"))); },
                    args.toArray());
        }
        Map<String, String> missing = new LinkedHashMap<>();
        Set<String> priced = new HashSet<>();
        Set<String> saleAbove = new java.util.LinkedHashSet<>(), costAbove = new java.util.LinkedHashSet<>();
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.UNREAD || r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            String name = text(r, "name");
            if (name == null) continue;
            String key;
            Known own = null;
            if (r.status() == ImportRow.Status.DUPLICATE) {
                if (r.match() == null || request.actionFor(r.row()) != StartRequest.DuplicateAction.UPDATE) continue;
                key = "id:" + r.match().id();
                name = r.match().name();
                own = known.get(r.match().id());
            } else {
                key = ImportValues.key(name);
            }
            BigDecimal sale = money(r, "sale_price");
            if ((sale != null && sale.signum() > 0) || (own != null && own.selling() != null && own.selling().signum() > 0)) priced.add(key);
            else missing.putIfAbsent(key, name);
            BigDecimal mrp = money(r, "mrp");
            if ((mrp == null || mrp.signum() <= 0) && own != null) mrp = own.mrp();
            BigDecimal limit = ImportValues.priceLimit(mrp, money(r, LineRows.PACK));
            if (ImportValues.above(sale, limit)) saleAbove.add(name);
            if (ImportValues.above(money(r, "cost_price"), limit)) costAbove.add(name);
        }
        missing.keySet().removeAll(priced);
        if (!missing.isEmpty()) throw new BadRequestException(ImportValues.typeTheSalePrice(missing.values()));
        if (!saleAbove.isEmpty()) throw new BadRequestException(ImportValues.salePriceAboveMrp(saleAbove));
        if (!costAbove.isEmpty()) throw new BadRequestException(ImportValues.costPriceAboveMrp(costAbove));
    }

    /**
     * A supplier's invoice on the Products import: its lines become the products, each with its cost
     * = what was paid per unit (amount ÷ qty after a discount) and its MRP, no selling price (marked
     * incomplete).
     */
    private Read invoiceAsProducts(Read lines, Read products, Long shopId) {
        List<ImportRow> rows = new ArrayList<>();
        for (ImportRow r : lines.rows()) {
            if (r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            // A heading fragment or an unread line isn't a product; it's listed as an error by the saver.
            if (r.status() == ImportRow.Status.UNREAD && text(r, "name") == null) continue;
            Map<String, Object> v = new LinkedHashMap<>();
            // Its short name too ("Kit Kat"): the review's name box starts with it, as on Update Inventory.
            for (String k : List.of("name", "short_name", "qty", "unit", "cost_price", "mrp", LineRows.CASE_SIZE, LineRows.CASE_UNIT)) {
                put(v, k, r.values().get(k));
            }
            // No cells: the purchase line's are in its own column order, not the products table's, so
            // the review shows these values instead.
            rows.add(new ImportRow(r.row(), r.page(), r.status(), v, List.of(), r.notes(), null));
        }
        rows = mark(ImportTarget.PRODUCTS, rows, shopId);
        return new Read(lines.doc(), products.mapping(), rows, lines.header(), DocKind.INVOICE, null, products.headingsSeen(),
                lines.pagesRead(), lines.notes(), null);
    }

    /**
     * {@code /bills/parse-image} for a file that isn't a photo (a PDF, scanned or not, an Excel or
     * CSV bill): its lines as the photo reader gives them, for the same catalogue matching.
     * {@code target} is PURCHASE_LINES (Update Inventory) or SALE_LINES (Add Bill).
     */
    public List<ParsedItem> billLines(MultipartFile file, ImportTarget target, Long shopId) {
        Read read = read(bytes(file), file.getOriginalFilename(), file.getContentType(), target, shopId);
        List<ParsedItem> items = new ArrayList<>();
        for (ImportRow r : read.rows()) {
            if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) continue;
            items.add(item(target, r));
        }
        return items;
    }

    /**
     * Import Dues' read ({@code /customers/opening-dues/read}) for a file that isn't a photo: a PDF
     * (text or scanned), Excel or CSV list of dues, as the dues photo reader's lines. Each line has the
     * firm's own Customers columns' values the file has, by column name, as a photo's (owner, 22 Nov 2026).
     */
    public List<DuesPhotoReader.Line> duesLines(byte[] bytes, String fileName, String contentType, Long shopId) {
        Read read = read(bytes, fileName, contentType, ImportTarget.DUES, shopId);
        List<com.server.dto.columns.ColumnDef> mine = null;
        List<DuesPhotoReader.Line> lines = new ArrayList<>();
        for (ImportRow r : read.rows()) {
            if (r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            DuesPhotoReader.Line line = duesLine(r);
            if (r.values().get("extra") instanceof Map<?, ?> extra && !extra.isEmpty()) {
                if (mine == null) mine = firmColumns.mine(shopId, "customers");
                Map<String, String> named = new LinkedHashMap<>();
                for (com.server.dto.columns.ColumnDef c : mine) {
                    if (extra.get(c.key()) != null) named.put(c.name(), extra.get(c.key()).toString());
                }
                line = new DuesPhotoReader.Line(line.name(), line.nameInEnglish(), line.mobile(), line.writtenRef(), line.date(),
                        line.dateText(), line.amount(), line.readable(), line.text(), line.markedPaid(), named);
            }
            lines.add(line);
        }
        return lines;
    }

    // ================================================================================= reading

    /**
     * One file read for a target: its document, the mapping in use, every row (duplicates and
     * matches marked), and what the preview shows of it. {@code tally} is set for a Tally file.
     */
    private record Read(RawDocument doc, ColumnMapping mapping, List<ImportRow> rows, DocumentHeader header,
                        DocKind docKind, ImportTarget suggested, List<String> headingsSeen, int pagesRead,
                        List<String> notes, ImportPreview tally) {}

    private Read read(ImportUpload upload) {
        return read(upload.getBytes(), upload.getFileName(), upload.getContentType(), upload.getTarget(), upload.getShopId());
    }

    /**
     * Reads {@code bytes} for {@code target}. A Tally file by its exact reader; every other file by
     * the AI into the target's fields (owner, 8 Nov 2026): a photo or scan as an image, a text PDF,
     * Excel or CSV as its text. One fixed review table, no column mapping.
     */
    private Read read(byte[] bytes, String name, String contentType, ImportTarget target, Long shopId) {
        return read(bytes, name, contentType, target, shopId, false);
    }

    /**
     * As above. A file's AI reading is kept and used again, on Products and Update Inventory alike
     * (one reading of a bill for both, owner 15 Nov 2026); {@code fresh} (Read again) reads it anew,
     * and the new reading is the one kept.
     */
    private Read read(byte[] bytes, String name, String contentType, ImportTarget target, Long shopId, boolean fresh) {
        RawDocument doc = reader.read(bytes, name, contentType);
        if (doc.format() == RawDocument.Format.TALLY_XML) return tally(bytes, name, target, shopId, doc);
        if (doc.kind() == RawDocument.Kind.TEXT
                && (doc.tables().isEmpty() || doc.tables().stream().allMatch(t -> t.cells().isEmpty())) && doc.text().isBlank()) {
            throw new ImportFileException("Nothing to import was found in this file.");
        }
        Read read = vision(doc, target, shopId, fresh);
        // A supplier's bill on Products, a file or a photo alike: its lines read as a purchase's, as
        // Update Inventory reads them (cached, one more call), so each product's cost is what one unit
        // came to after the bill's discount; its MRP only from the bill's MRP column, never guessed.
        if (target == ImportTarget.PRODUCTS && read.suggested() == ImportTarget.PURCHASE_LINES) {
            try {
                Read lines = vision(doc, ImportTarget.PURCHASE_LINES, shopId, fresh);
                Read products = invoiceAsProducts(lines, read, shopId);
                return new Read(products.doc(), products.mapping(), products.rows(), products.header(), DocKind.INVOICE,
                        ImportTarget.PURCHASE_LINES, products.headingsSeen(), products.pagesRead(), read.notes(), null);
            } catch (ImportFileException e) {
                return read;
            }
        }
        return read;
    }

    /** A photo or a scanned PDF: read by the vision model straight into the target's fields (one-to-one mapping). */
    private Read vision(RawDocument doc, ImportTarget target, Long shopId, boolean fresh) {
        boolean text = doc.kind() == RawDocument.Kind.TEXT;
        VisionRead vr = text ? vision.readText(doc, target, shopId, fresh) : vision.read(doc, target, shopId, fresh);
        RawTable table = vr.table();
        InterpretedRows interpreted = interpreter(target).rows(table, vr.mapping());
        List<ImportRow> rows = visionRows(target, interpreted, vr, shopId);
        DocumentHeader header = interpreted.header() != null ? interpreted.header() : vr.header();
        DocShapes.Shape shape = DocShapes.of(table, vr.mapping(), new InterpretedRows(rows, header, interpreted.notes()));
        DocKind docKind = vr.docKind() == DocKind.INVOICE || shape.docKind() == DocKind.INVOICE ? DocKind.INVOICE
                : vr.docKind() != null ? vr.docKind() : shape.docKind();
        ImportTarget suggested = shape.suggestedTarget() != null ? shape.suggestedTarget()
                : target == ImportTarget.PRODUCTS && docKind == DocKind.INVOICE ? ImportTarget.PURCHASE_LINES : null;
        // A supplier's bill on Products, however it was found to be one (the model's doc_kind, its
        // lines' shape) and whichever reading it came from (a kept one too): its rate is the cost
        // price, never the selling price (VisionDocuments#rateAsCost does the same for the model's word).
        if (target == ImportTarget.PRODUCTS && (docKind == DocKind.INVOICE || suggested == ImportTarget.PURCHASE_LINES)) {
            RawTable costed = rateAsCost(table, vr.mapping());
            if (costed != table) {
                table = costed;
                interpreted = interpreter(target).rows(table, vr.mapping());
                rows = visionRows(target, interpreted, vr, shopId);
                if (interpreted.header() != null) header = interpreted.header();
            }
        }
        // Photos picked together are pages too (up to 10); a scanned PDF's, up to 5.
        int cap = doc.kind() == RawDocument.Kind.IMAGE ? RawDocument.MAX_PHOTOS : RawDocument.MAX_VISION_PAGES;
        int pagesRead = text ? Math.max(1, doc.pages()) : Math.max(1, Math.min(doc.images().size(), cap));
        List<String> notes = new ArrayList<>(doc.notes());
        notes.addAll(vr.notes());
        notes.addAll(interpreted.notes());
        return new Read(doc, vr.mapping(), rows, header, docKind, suggested, vr.headingsSeen(), pagesRead, notes, null);
    }

    /**
     * The godowns the owner picked in the review (owner, 3 Nov 2026): a row's own pick, else the one
     * for all rows, over the file's godown; a row with neither keeps the file's (none: the main
     * godown). A name no godown has is handled as a file's unknown godown is.
     */
    private static List<ImportRow> inGodowns(List<ImportRow> rows, StartRequest request) {
        if (request.godown() == null && request.rowGodowns().isEmpty()) return rows;
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            String godown = request.godownFor(r.row());
            if (godown == null) {
                out.add(r);
                continue;
            }
            String name = godown.length() > 100 ? godown.substring(0, 100).trim() : godown;
            Map<String, Object> values = new LinkedHashMap<>(r.values());
            values.put("godown", name);
            out.add(new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), r.notes(), r.match()));
        }
        return out;
    }

    /**
     * The company and category picked in the review for all rows (owner, 3 Nov 2026: a bill's
     * products are nearly always one company's), over the file's; a row the owner filled in or
     * added with its own value keeps it.
     */
    private static List<ImportRow> forAllRows(List<ImportRow> rows, StartRequest request) {
        if (request.company() == null && request.category() == null) return rows;
        Map<Integer, Map<String, String>> typed = new HashMap<>();
        for (FixedRow f : request.fixedRows()) typed.put(f.row(), f.values());
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            Map<String, String> own = typed.getOrDefault(r.row(), Map.of());
            Map<String, Object> values = new LinkedHashMap<>(r.values());
            if (request.company() != null && !own.containsKey("company")) values.put("company", ImportValues.fit(request.company(), 100));
            if (request.category() != null && !own.containsKey("category")) values.put("category", ImportValues.fit(request.category(), 100));
            out.add(new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), r.notes(), r.match()));
        }
        return out;
    }

    /** A photo's interpreted rows on their pages, marked against what the firm has. */
    private List<ImportRow> visionRows(ImportTarget target, InterpretedRows interpreted, VisionRead vr, Long shopId) {
        List<ImportRow> rows = new ArrayList<>();
        for (ImportRow r : interpreted.rows()) {
            int page = r.row() >= 0 && r.row() < vr.pages().size() ? vr.pages().get(r.row()) : r.page();
            List<String> check = vr.rowChecks().get(r.row());
            if (check != null && (r.status() == ImportRow.Status.OK || r.status() == ImportRow.Status.CHECK)) {
                // A text read's number that isn't in the file (VisionDocuments#checked): the owner checks it.
                List<String> notes = new ArrayList<>(r.notes());
                notes.addAll(check);
                rows.add(new ImportRow(r.row(), page, ImportRow.Status.CHECK, r.values(), r.raw(), notes, r.match()));
                continue;
            }
            rows.add(page == r.page() ? r : new ImportRow(r.row(), page, r.status(), r.values(), r.raw(), r.notes(), r.match()));
        }
        // A supplier bill's lines get their short names ("Kit Kat"), checked against their own words (owner, 15 Nov 2026).
        if (target == ImportTarget.PURCHASE_LINES || (target == ImportTarget.PRODUCTS && vr.docKind() == DocKind.INVOICE)) {
            rows = LineRows.shortNames(rows, vr.shortNames());
        }
        // The firm's own columns' values read from the bill or the file (owner, 22 Nov 2026): Products for a
        // bill's lines and a products file, Customers or Suppliers for theirs.
        String ownPage = com.server.importing.vision.VisionDocuments.ownPage(target);
        if (ownPage != null && !vr.own().isEmpty()) {
            rows = withOwnColumns(rows, vr.own(), firmColumns.mine(shopId, ownPage));
        }
        return mark(target, rows, shopId);
    }

    /** A photo's table with each line's lone sale price moved to its cost price; the same table when none moved. */
    private static RawTable rateAsCost(RawTable table, ColumnMapping mapping) {
        int sale = mapping.columnOf("sale_price"), cost = mapping.columnOf("cost_price");
        if (sale < 0 || cost < 0) return table;
        List<List<String>> cells = new ArrayList<>(table.cells().size());
        boolean moved = false;
        for (List<String> row : table.cells()) {
            String s = sale < row.size() ? row.get(sale) : null, c = cost < row.size() ? row.get(cost) : null;
            if (s != null && !s.isBlank() && (c == null || c.isBlank())) {
                List<String> copy = new ArrayList<>(row);
                copy.set(cost, s);
                copy.set(sale, "");
                cells.add(copy);
                moved = true;
            } else {
                cells.add(row);
            }
        }
        return moved ? new RawTable(table.name(), table.page(), cells, table.x(), table.merged(), table.titles()) : table;
    }

    /**
     * A Tally file (XML, or a .zip of it) on the Products, Customers or Suppliers import: its masters,
     * read by today's Tally reader, one row each (nothing to map: the masters say what each value is).
     */
    private Read tally(byte[] bytes, String name, ImportTarget target, Long shopId, RawDocument doc) {
        ImportService.Section section = section(target);
        if (section == null) {
            throw new ImportFileException("A Tally file holds masters (items, customers, suppliers): import it on the "
                    + "Products, Customers or Suppliers page.");
        }
        ImportPreview read = importService.readFile(bytes, name, section);
        for (ImportProblem p : read.problems()) {
            if ("File".equals(p.where()) && p.skipped()) throw new ImportFileException(p.message());
        }
        List<ImportRow> rows = new ArrayList<>();
        int i = 0;
        switch (target) {
            case PRODUCTS -> {
                for (ImportProduct p : read.products()) rows.add(tallyRow(i++, product(p), p.from()));
            }
            case CUSTOMERS -> {
                for (ImportParty p : read.customers()) rows.add(tallyRow(i++, party(p, false), p.from()));
            }
            default -> {
                for (ImportParty p : read.suppliers()) rows.add(tallyRow(i++, party(p, true), p.from()));
            }
        }
        if (rows.isEmpty()) throw new ImportFileException(ImportService.nothingIn(section, read));
        rows = mark(target, rows, shopId);
        RawDocument document = doc != null ? doc : new RawDocument(name, ImportUploads.sha256(bytes), RawDocument.Format.TALLY_XML,
                RawDocument.Kind.TEXT, 1, List.of(), "", List.of(), List.of());
        ColumnMapping mapping = new ColumnMapping(target, 0, -1, 0, 0, rows.size(), List.of(), 1.0, ColumnMapping.Level.OK,
                ColumnMapping.Source.DICTIONARY, null, List.of(), List.of());
        List<String> notes = new ArrayList<>();
        for (ImportProblem p : read.problems()) if (!p.skipped() && "File".equals(p.where())) notes.add(p.message());
        DocKind kind = target == ImportTarget.PRODUCTS ? DocKind.STOCK_LIST : DocKind.PARTY_LIST;
        return new Read(document, mapping, rows, null, kind, null, List.of(), 1, notes, read);
    }

    private static ImportRow tallyRow(int index, Map<String, Object> values, String from) {
        return new ImportRow(index, 0, ImportRow.Status.OK, values, from != null ? List.of(from) : List.of(), List.of(), null);
    }

    private static Map<String, Object> product(ImportProduct p) {
        Map<String, Object> v = new LinkedHashMap<>();
        put(v, "name", p.name());
        put(v, "category", p.category());
        put(v, "company", p.company());
        put(v, "unit", p.unit());
        BigDecimal qty = null;
        Set<String> godowns = new LinkedHashSet<>();
        if (p.stock() != null) {
            for (ImportStock s : p.stock()) {
                if (s.quantity() != null) qty = qty == null ? s.quantity() : qty.add(s.quantity());
                if (s.warehouse() != null) godowns.add(s.warehouse());
            }
        }
        put(v, "qty", qty);
        put(v, "sale_price", p.sellingPrice());
        put(v, "cost_price", p.costPrice());
        put(v, "godown", godowns.isEmpty() ? null : String.join(", ", godowns));
        return v;
    }

    private static Map<String, Object> party(ImportParty p, boolean supplier) {
        Map<String, Object> v = new LinkedHashMap<>();
        put(v, "name", p.name());
        put(v, "mobile", ImportValues.mobile(p.phone()));
        put(v, "city", p.city());
        if (supplier) put(v, "gstin", p.gstin());
        put(v, "balance", p.openingDue() != null && p.openingDue().signum() > 0 ? p.openingDue() : null);
        return v;
    }

    private static void put(Map<String, Object> values, String key, Object value) {
        if (value != null && !(value instanceof String s && s.isBlank())) values.put(key, value);
    }

    private RowInterpreter interpreter(ImportTarget target) {
        for (RowInterpreter i : interpreters) if (i.targets().contains(target)) return i;
        throw new IllegalStateException("No row reader for " + target);
    }

    // ===================================================================== duplicates and matches

    /**
     * Today's rules (ImportService), shown before anything is saved: a product, customer or supplier
     * with a name already in Munim is DUPLICATE ("already in Munim", with the record); a customer or
     * supplier named twice in the file is too (a product named twice has its stock joined, as a
     * Busy list by godown); a customer's mobile another customer has is left off it. A purchase or
     * sale line gets the catalogue product it matches; a due line the customer it matches, and is
     * DUPLICATE when an earlier import saved it.
     */
    /**
     * A bill's lines with the firm's own Products columns' values the AI read (owner, 22 Nov 2026), in
     * {@code values.extra} by column key: a name matched in any capitals and spaces, a value checked
     * against its column's kind (one that doesn't fit is left out, never guessed). Only {@code mine}, the
     * signed-in firm's own Products columns.
     */
    public static List<ImportRow> withOwnColumns(List<ImportRow> rows, Map<Integer, Map<String, String>> own,
                                                 List<com.server.dto.columns.ColumnDef> mine) {
        if (mine.isEmpty() || own.isEmpty()) return rows;
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            Map<String, String> extra = FirmColumnsService.byName(mine, own.get(r.row()));
            if (extra.isEmpty()) {
                out.add(r);
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>(r.values());
            values.put("extra", extra);
            out.add(new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), r.notes(), r.match()));
        }
        return out;
    }

    /** A fixed row's own columns' values typed in the review, by {@code own.<column key>}. */
    public static final String OWN_TYPED = "own.";

    /**
     * A row fixed in the review keeps the own columns' values read from the file (a fix reads the target's
     * fields only), with those typed in the review ({@code own.c1}) over them; one typed empty is dropped.
     */
    public static ImportRow withTypedOwn(ImportRow fixed, Object read, Map<String, String> typed) {
        Map<String, String> extra = new LinkedHashMap<>();
        if (read instanceof Map<?, ?> m) m.forEach((k, v) -> {
            if (k != null && v != null) extra.put(k.toString(), v.toString());
        });
        if (typed != null) typed.forEach((k, v) -> {
            if (k == null || !k.startsWith(OWN_TYPED)) return;
            String key = k.substring(OWN_TYPED.length());
            String t = v == null ? null : v.strip();
            if (t == null || t.isEmpty()) extra.remove(key);
            else extra.put(key, t.length() > FirmColumnsService.MAX_VALUE ? t.substring(0, FirmColumnsService.MAX_VALUE) : t);
        });
        Object had = fixed.values().get("extra");
        if (extra.isEmpty() && had == null) return fixed;
        Map<String, Object> values = new LinkedHashMap<>(fixed.values());
        if (extra.isEmpty()) values.remove("extra");
        else values.put("extra", extra);
        return new ImportRow(fixed.row(), fixed.page(), fixed.status(), values, fixed.raw(), fixed.notes(), fixed.match());
    }

    /**
     * The firm's own columns' values a products, customers or suppliers file had (owner, 22 Nov 2026), put
     * on the records its rows added or updated: a value the row has is set (the latest file wins), a column
     * it has none for keeps the record's, one that doesn't fit its column is dropped (FirmColumnsService#fill).
     * A row left as it is (Skip), not read or not saved changes nothing; only the signed-in firm's records.
     */
    void fillOwn(ImportTarget target, Long shopId, List<ImportRow> rows, StartRequest request) {
        String page = com.server.importing.vision.VisionDocuments.ownPage(target);
        String table = switch (target) {
            case PRODUCTS -> "products";
            case CUSTOMERS -> "customers";
            case SUPPLIERS -> "suppliers";
            default -> null;
        };
        if (page == null || table == null) return;
        List<com.server.dto.columns.ColumnDef> mine = null;
        for (ImportRow r : rows) {
            if (!(r.values().get("extra") instanceof Map<?, ?> m) || m.isEmpty()) continue;
            if (r.status() == ImportRow.Status.UNREAD || r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            Long id = null;
            if (r.status() == ImportRow.Status.DUPLICATE && r.match() != null) {
                if (request != null && request.actionFor(r.row()) == StartRequest.DuplicateAction.SKIP) continue;
                id = r.match().id();
            } else {
                String name = text(r, "name");
                if (name == null) continue;
                name = ImportValues.fit(ImportValues.clean(name), 200);
                BigDecimal mrp = target == ImportTarget.PRODUCTS ? money(r, "mrp") : null;
                if (mrp != null) {
                    id = jdbc.query("select id from products where shop_id = ? and lower(name) = lower(?) and mrp = ?"
                            + " order by id desc limit 1", rs -> rs.next() ? rs.getLong(1) : null, shopId, name, mrp);
                }
                if (id == null) {
                    id = jdbc.query("select id from " + table + " where shop_id = ? and lower(name) = lower(?) order by id desc limit 1",
                            rs -> rs.next() ? rs.getLong(1) : null, shopId, name);
                }
            }
            if (id == null) continue;
            if (mine == null) mine = firmColumns.mine(shopId, page);
            if (mine.isEmpty()) return;
            Map<String, String> read = new LinkedHashMap<>();
            m.forEach((k, v) -> {
                if (k != null && v != null) read.put(k.toString(), v.toString());
            });
            String[] had = jdbc.query("select extra, name from " + table + " where id = ? and shop_id = ?",
                    rs -> rs.next() ? new String[] {rs.getString(1), rs.getString(2)} : null, id, shopId);
            if (had == null) continue;
            String extra = firmColumns.fill(mine, had[0], read);
            if (!java.util.Objects.equals(extra, had[0])) {
                jdbc.update("update " + table + " set extra = ? where id = ? and shop_id = ?", extra, id, shopId);
                // In the record's history like any other edit (owner, 22 Nov 2026): a record the file added has
                // its "added" entry already, so only one that was there before gets an "edited" entry.
                if (r.status() == ImportRow.Status.DUPLICATE) {
                    List<ActivityChanges.Change> changes = ActivityChanges.diff(
                            new LinkedHashMap<>(firmColumns.named(shopId, page, had[0])),
                            new LinkedHashMap<>(firmColumns.named(shopId, page, extra)));
                    if (!changes.isEmpty()) {
                        activity.record(shopId, edited(target), target.name().substring(0, target.name().length() - 1),
                                id, had[1], changes);
                    }
                }
            }
        }
    }

    /** The activity log's "edited" action for a products, customers or suppliers import's records. */
    private static com.server.model.ActivityAction edited(ImportTarget target) {
        return switch (target) {
            case CUSTOMERS -> com.server.model.ActivityAction.CUSTOMER_EDITED;
            case SUPPLIERS -> com.server.model.ActivityAction.SUPPLIER_EDITED;
            default -> com.server.model.ActivityAction.PRODUCT_EDITED;
        };
    }

    private List<ImportRow> mark(ImportTarget target, List<ImportRow> rows, Long shopId) {
        return switch (target) {
            case PRODUCTS, CUSTOMERS, SUPPLIERS -> markExisting(target, rows, shopId);
            case PURCHASE_LINES, SALE_LINES -> matchProducts(target, rows, shopId);
            case DUES -> matchCustomers(rows, shopId);
        };
    }

    /** Products, customers and suppliers: duplicates of the firm's records (and of earlier rows) marked. */
    private List<ImportRow> markExisting(ImportTarget target, List<ImportRow> rows, Long shopId) {
        ImportService.Section section = section(target);
        if (section == null) return rows;
        ImportService.Existing existing = importService.existing(section, shopId);
        int maxName = section == ImportService.Section.PRODUCTS ? 200 : 150;
        Map<String, Integer> seen = new HashMap<>();
        Set<String> phones = new HashSet<>(existing.byPhone().keySet());
        java.util.function.Supplier<List<Known>> known = knownOnce(shopId);
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) {
                out.add(r);
                continue;
            }
            String name = ImportValues.fit(ImportValues.clean(text(r, "name")), maxName);
            if (name == null) {
                out.add(r);
                continue;
            }
            String key = ImportValues.key(name);
            if (section == ImportService.Section.PRODUCTS) {
                // A product is its name, trimmed to the short one ("Kit Kat"), and its MRP (owner, 15 Nov 2026).
                ImportRow.Match same = sameProduct(r, known.get());
                if (same != null) {
                    out.add(r.with(ImportRow.Status.DUPLICATE, same));
                    continue;
                }
                key = ImportService.productKey(shortOrName(r, maxName), money(r, "mrp"));
            }
            Map.Entry<Long, String> there = section == ImportService.Section.PRODUCTS ? null : existing.byName().get(key);
            if (there != null) {
                out.add(r.with(ImportRow.Status.DUPLICATE, new ImportRow.Match(there.getKey(), there.getValue(), 1.0)));
                continue;
            }
            Integer first = seen.putIfAbsent(key, r.row());
            if (first != null) {
                if (section == ImportService.Section.PRODUCTS) {
                    out.add(withNote(r, "Same item as row " + (first + 1) + ": its stock is added to it"));
                } else {
                    out.add(withNote(r.with(ImportRow.Status.DUPLICATE, null), "Repeated in the file (row " + (first + 1) + ")"));
                }
                continue;
            }
            if (section == ImportService.Section.CUSTOMERS) {
                String mobile = ImportValues.mobile(text(r, "mobile"));
                if (mobile != null && !phones.add(mobile)) {
                    out.add(withNote(r, "Mobile left off: another customer has it"));
                    continue;
                }
            }
            out.add(r);
        }
        return out;
    }

    private static ImportRow withNote(ImportRow r, String note) {
        List<String> notes = new ArrayList<>(r.notes());
        notes.add(note);
        return new ImportRow(r.row(), r.page(), r.status(), r.values(), r.raw(), notes, r.match());
    }

    /** Purchase or sale lines: each one's catalogue product, matched as a bill photo's lines are. */
    private List<ImportRow> matchProducts(ImportTarget target, List<ImportRow> rows, Long shopId) {
        List<Integer> at = new ArrayList<>();
        List<ParsedItem> items = new ArrayList<>();
        List<ImportRow> out = new ArrayList<>(rows);
        java.util.function.Supplier<List<Known>> known = knownOnce(shopId);
        List<List<NameMatch.Product>> catalogue = new ArrayList<>(1);
        for (int i = 0; i < rows.size() && items.size() < MAX_MATCHED_LINES; i++) {
            ImportRow r = rows.get(i);
            if ((r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) || text(r, "name") == null) continue;
            if (target == ImportTarget.PURCHASE_LINES) {
                // First the firm's own names, all of a product's words on the bill's line at its MRP
                // (owner, 22 Nov 2026: "MAGGI MASALA-AE-MAGIC" at 5 is "Maggi Masala", not "Maggi"); two
                // that could be it are the owner's to pick, never guessed by the steps below.
                if (catalogue.isEmpty()) catalogue.add(known.get().stream().map(k -> NameMatch.Product.of(k.id(), k.name(), k.mrp())).toList());
                NameMatch.Result own = NameMatch.find(text(r, "name"), money(r, "mrp"), catalogue.get(0));
                // The AI's short name naming another product that fits ("Maggi" for a noodles line the
                // words make "Maggi Masala"): the two disagree, so the owner picks (owner, 22 Nov 2026).
                NameMatch.Product said = own.product() == null ? null : saidOther(r, own);
                if (said != null) {
                    List<NameMatch.Product> both = new ArrayList<>(List.of(own.product(), said));
                    both.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
                    out.set(i, withChoices(r, both));
                    continue;
                }
                if (own.product() != null) {
                    out.set(i, ownProduct(r, own));
                    continue;
                }
                if (!own.choices().isEmpty()) {
                    out.set(i, withChoices(r, own.choices()));
                    continue;
                }
            }
            // Then the line's name trimmed to the short one at its MRP ("Kit Kat", MRP 50), then by
            // name as before, never to a product of another MRP (owner, 15 Nov 2026).
            ImportRow.Match same = target == ImportTarget.PURCHASE_LINES ? sameProduct(r, known.get()) : null;
            if (same != null) {
                out.set(i, r.with(r.status(), same));
                continue;
            }
            at.add(i);
            items.add(item(target, r));
        }
        if (items.isEmpty()) return out;
        List<VoiceCommandResponse> matches = commandParser.matchPhotoLines(items, shopId);
        for (int j = 0; j < at.size() && j < matches.size(); j++) {
            VoiceCommandResponse m = matches.get(j);
            if (m == null || !m.isMatched() || m.getProductId() == null) continue;
            ImportRow r = out.get(at.get(j));
            if (target == ImportTarget.PURCHASE_LINES && otherMrp(r, m.getProductId(), known.get())) continue;
            out.set(at.get(j), r.with(r.status(), new ImportRow.Match(m.getProductId(), m.getMatchedName(), 1.0)));
        }
        return out;
    }

    /**
     * A line matched to the firm's product by its own name ({@link NameMatch}): the line's short name
     * becomes the product's ("LACTOGEN PRO1" is "Lactogen 1", as the firm calls it), so the review and
     * the save join it with the product's other lines. It's marked {@code check_match} for the owner to
     * check when the AI's short name says another kind of item ("Maggi Ketchup" for the firm's "Maggi"),
     * or, with no short name, when the product covers few of the line's words.
     */
    private static ImportRow ownProduct(ImportRow r, NameMatch.Result own) {
        Map<String, Object> values = new java.util.LinkedHashMap<>(r.values());
        // The AI's short name saying another kind of item ("Maggi Ketchup" for the firm's "Maggi"): checked too.
        String said = aiShortName(r);
        boolean saysMore = NameMatch.saysMore(said, own.product(), text(r, "name"));
        if (said != null) values.put("ai_short_name", said); // kept: short_name becomes the product's
        values.put("short_name", own.product().name());
        values.remove("choices");
        List<String> notes = new ArrayList<>(r.notes());
        // A match on part of the line's words is checked only with no AI short name to go by: when the AI
        // names the same product ("Lux" for "LUX SOFT TOUCH SOAP"), its other words are a variant, not
        // another item (owner, 22 Nov 2026: most of the firm's names are the brand alone).
        boolean partOnly = own.weak() && said == null;
        if (partOnly || saysMore) {
            values.put("check_match", true);
            String note = saysMore
                    ? "The bill's item reads as " + said + ", matched to " + own.product().name() + ": check it's this item"
                    : "Matched to " + own.product().name() + " by part of its name: check it's this item";
            if (!notes.contains(note)) notes.add(note);
        } else {
            values.remove("check_match");
        }
        return new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), notes,
                new ImportRow.Match(own.product().id(), own.product().name(), 1.0));
    }

    /**
     * The product the AI's short name names, when it fits the line too but isn't the one its words
     * found: the noodles line "MAGGI 2MIN MASALA NOODLES" at 5 is "Maggi" to the AI and "Maggi Masala"
     * by its words. Null when they agree, or the short name names none of those that fit.
     */
    private static NameMatch.Product saidOther(ImportRow r, NameMatch.Result own) {
        String said = aiShortName(r);
        if (said == null) return null;
        String key = ImportValues.key(said);
        if (key.equals(ImportValues.key(own.product().name()))) return null;
        for (NameMatch.Product p : own.fit()) {
            if (p != own.product() && key.equals(ImportValues.key(p.name()))) return p;
        }
        return null;
    }

    /** The AI's own short name for a line: kept as {@code ai_short_name} once a match renamed it. */
    private static String aiShortName(ImportRow r) {
        String kept = ImportValues.clean(text(r, "ai_short_name"));
        return kept != null ? kept : ImportValues.clean(text(r, "short_name"));
    }

    /** A line two or more of the firm's products could be: no match, the owner picks one ({@code choices}). */
    private static ImportRow withChoices(ImportRow r, List<NameMatch.Product> choices) {
        Map<String, Object> values = new java.util.LinkedHashMap<>(r.values());
        List<Map<String, Object>> list = new ArrayList<>();
        for (NameMatch.Product p : choices) list.add(Map.of("id", p.id(), "name", p.name()));
        values.put("choices", list);
        values.remove("check_match");
        List<String> notes = new ArrayList<>(r.notes());
        String note = "Could be " + String.join(" or ", choices.stream().map(NameMatch.Product::name).toList()) + ": pick one";
        if (!notes.contains(note)) notes.add(note);
        return new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), notes, null);
    }

    /** A firm's product as a line is matched to it: its name's key and its MRP. */
    private record Known(long id, String name, String nameKey, BigDecimal mrp) {}

    /** The firm's active products, read once on first use. */
    private java.util.function.Supplier<List<Known>> knownOnce(Long shopId) {
        List<List<Known>> once = new ArrayList<>(1);
        return () -> {
            if (once.isEmpty()) {
                once.add(jdbc.query("SELECT id, name, mrp FROM products WHERE shop_id = ? AND is_active = true",
                        (rs, n) -> new Known(rs.getLong(1), rs.getString(2), ImportValues.key(rs.getString(2)), rs.getBigDecimal(3)),
                        shopId));
            }
            return once.get(0);
        };
    }

    /** A line's name as a product's: its short name ("Kit Kat") when one was read, else its name. */
    private static String shortOrName(ImportRow r, int max) {
        String shortName = ImportValues.fit(ImportValues.clean(text(r, "short_name")), max);
        return shortName != null ? shortName : ImportValues.fit(ImportValues.clean(text(r, "name")), max);
    }

    /**
     * A line's product in Munim by its name, trimmed to the short one, and its MRP: "KIT KAT 2F 24F
     * 18(1+2X22.5g) Festive IN" at MRP 50 is "Kit Kat" at MRP 50 (owner, 15 Nov 2026: a bill's long
     * line changes, the name and MRP don't). The one at the same MRP first, else one with no MRP
     * yet; a line with no MRP, the only product of that name. Null when none.
     */
    private static ImportRow.Match sameProduct(ImportRow r, List<Known> known) {
        if (known.isEmpty()) return null;
        BigDecimal mrp = money(r, "mrp");
        if (mrp != null && mrp.signum() <= 0) mrp = null;
        String shortName = ImportValues.fit(ImportValues.clean(text(r, "short_name")), 200);
        String name = ImportValues.fit(ImportValues.clean(text(r, "name")), 200);
        for (String n : new String[] {shortName, name}) {
            if (n == null) continue;
            String key = ImportValues.key(n);
            List<Known> named = known.stream().filter(k -> key.equals(k.nameKey())).toList();
            if (named.isEmpty()) continue;
            Known pick = null;
            if (mrp == null) {
                if (named.size() == 1) pick = named.get(0);
            } else {
                for (Known k : named) if (k.mrp() != null && k.mrp().compareTo(mrp) == 0) { pick = k; break; }
                if (pick == null) for (Known k : named) if (k.mrp() == null || k.mrp().signum() <= 0) { pick = k; break; }
            }
            if (pick != null) return new ImportRow.Match(pick.id(), pick.name(), 1.0);
        }
        return null;
    }

    /** A product matched by name whose MRP isn't the line's: another product ("Kit Kat" 10 isn't "Kit Kat" 50). */
    private static boolean otherMrp(ImportRow r, long productId, List<Known> known) {
        BigDecimal mrp = money(r, "mrp");
        if (mrp == null || mrp.signum() <= 0) return false;
        for (Known k : known) {
            if (k.id() == productId) return k.mrp() != null && k.mrp().signum() > 0 && k.mrp().compareTo(mrp) != 0;
        }
        return false;
    }

    /** Due lines: each one's customer (by mobile, else the exact name), and DUPLICATE when an earlier import saved it. */
    private List<ImportRow> matchCustomers(List<ImportRow> rows, Long shopId) {
        List<Integer> at = new ArrayList<>();
        List<DuesPhotoReader.Line> lines = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            ImportRow r = rows.get(i);
            if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) continue;
            at.add(i);
            lines.add(duesLine(r));
        }
        List<DuesPhotoReadResponse.Line> matched = openingDues.matchLines(shopId, lines);
        List<ImportRow> out = new ArrayList<>(rows);
        for (int j = 0; j < at.size() && j < matched.size(); j++) {
            DuesPhotoReadResponse.Line m = matched.get(j);
            if (m.customerId() == null) continue;
            ImportRow r = out.get(at.get(j));
            ImportRow.Match match = new ImportRow.Match(m.customerId(), m.customerName(), 1.0);
            out.set(at.get(j), m.alreadyThere()
                    ? withNote(r.with(ImportRow.Status.DUPLICATE, match), "Already in Munim as " + m.alreadyAs())
                    : r.with(r.status(), match));
        }
        return out;
    }

    // ====================================================================================== preview

    private ReadResult preview(ImportTarget target, Read read, Long shopId) {
        List<ImportRow> rows = read.rows();
        List<ImportRow> shownRows = new ArrayList<>();
        // A purchase's or a bill's lines all go: the Update Inventory and Add Bill reviews are filled from them.
        boolean lines = target == ImportTarget.PURCHASE_LINES || target == ImportTarget.SALE_LINES;
        // Products: every new product needs an MRP (owner, 13 Nov 2026). Rows without one are sent like rows
        // to fix, so it can be typed in the review, and all of them are counted (mrpMissing): past what the
        // review can list, the page asks for the file with an MRP column instead.
        boolean mrpRule = mrpRequired && target == ImportTarget.PRODUCTS && read.tally() == null;
        int mrpMissing = 0;
        for (ImportRow r : rows) if (mrpRule && needsMrp(r)) mrpMissing++;
        // Every row up to MAX_FIX_ROWS, so the review's pages show the whole file (owner, 16 Nov 2026; it sent
        // only the first 20 and the rows to fix): the rows to check or fix first, then the rest, in file order.
        boolean[] take = new boolean[rows.size()];
        int taken = 0;
        for (int i = 0; i < rows.size() && (lines || taken < ReadResult.MAX_FIX_ROWS); i++) {
            ImportRow r = rows.get(i);
            if (lines || r.status() == ImportRow.Status.CHECK || r.status() == ImportRow.Status.UNREAD || (mrpRule && needsMrp(r))) {
                take[i] = true;
                taken++;
            }
        }
        for (int i = 0; i < rows.size() && taken < ReadResult.MAX_FIX_ROWS; i++) {
            if (!take[i]) {
                take[i] = true;
                taken++;
            }
        }
        for (int i = 0; i < rows.size(); i++) if (take[i]) shownRows.add(rows.get(i));
        RawDocument doc = read.doc();
        // A purchase bill: which of the firm's suppliers it's from (GSTIN, mobile, then name), so Update
        // Inventory picks them instead of adding the supplier again (12 Nov 2026).
        DocumentHeader header = target == ImportTarget.PURCHASE_LINES
                ? billSuppliers.match(shopId, read.header(), doc.text()) : read.header();
        return new ReadResult(target, read.suggested(), doc.fileName(), doc.format(), doc.kind(), read.docKind(), doc.pages(),
                read.pagesRead(), target.fields(), read.mapping(), read.headingsSeen(), read.mapping().titles(), header,
                shownRows, ReadResult.Counts.of(rows), read.mapping().missing().isEmpty(), new ArrayList<>(new LinkedHashSet<>(read.notes())),
                mrpMissing);
    }

    /** A new product's row (not one already in Munim) with no MRP read: the review asks for one. */
    private static boolean needsMrp(ImportRow r) {
        if (r.status() != ImportRow.Status.OK && r.status() != ImportRow.Status.CHECK) return false;
        if (text(r, "name") == null) return false;
        BigDecimal mrp = money(r, "mrp");
        return mrp == null || mrp.signum() <= 0;
    }

    // ====================================================================================== saving

    /**
     * What a start answers: the import button's answer (imported, skipped and their names, errors,
     * notes), and for "Also add balances as opening dues" or a dues import, what was added as
     * opening dues ({@code dues}; null otherwise).
     */
    public record Started(int imported, int skipped, List<String> skippedNames, List<String> errors, List<String> notes,
                          int noteCount, OpeningDuesImportResponse dues, int updated, List<String> updatedNames) {

        public Started(int imported, int skipped, List<String> skippedNames, List<String> errors, List<String> notes,
                       int noteCount, OpeningDuesImportResponse dues) {
            this(imported, skipped, skippedNames, errors, notes, noteCount, dues, 0, List.of());
        }
    }

    /**
     * The rows that go to the saver: every row but the owner's excluded ones and the skipped totals;
     * an unread row only once the owner fixed it (read again by the row reader, never as typed). A
     * row the owner filled in, and one they added by hand, are read the same way.
     * Duplicates go along: the saver skips them itself and lists them, as the buttons did.
     */
    private List<ImportRow> accepted(ImportTarget target, Long shopId, Read read, List<Integer> excluded, List<FixedRow> fixed) {
        Set<Integer> out = new HashSet<>(excluded);
        Map<Integer, FixedRow> fixes = new HashMap<>();
        for (FixedRow f : fixed) fixes.put(f.row(), f);
        RowInterpreter interpreter = read.tally() == null ? interpreter(target) : null;
        List<ImportRow> rows = new ArrayList<>();
        boolean refixed = false;
        for (ImportRow r : read.rows()) {
            FixedRow f = fixes.remove(r.row());
            if (out.contains(r.row()) || r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            // An unread row fixed, or any row filled in by the owner in the review (its prices, category…).
            if (f != null && interpreter != null) {
                r = withTypedOwn(interpreter.fix(target, r, f.values()), r.values().get("extra"), f.values());
                refixed = true;
            }
            rows.add(r);
        }
        // Rows the owner added in the review (a product the reading missed): read as typed, as a fix is.
        if (interpreter != null) {
            for (FixedRow f : fixed) {
                if (!fixes.containsKey(f.row())) continue;
                ImportRow blank = new ImportRow(f.row(), 0, ImportRow.Status.UNREAD, Map.of(), List.of(), List.of(), null);
                rows.add(withTypedOwn(interpreter.fix(target, blank, f.values()), null, f.values()));
                refixed = true;
            }
        }
        // A fixed row may now repeat a record (or an earlier row): marked again, as the preview would.
        return refixed ? mark(target, rows, shopId) : rows;
    }

    private Started save(ImportTarget target, Long shopId, Long userId, String fileName, Read read, List<ImportRow> rows,
                         boolean alsoDues, StartRequest request, boolean mayAddGodowns, ImportJobs.Progress progress) {
        if (target == ImportTarget.DUES) return saveDues(shopId, userId, read, rows, progress);
        ImportService.Section section = section(target);
        ImportService.ListImport done;
        if (read.tally() != null) {
            ImportPreview kept = kept(read.tally(), target, rows, request);
            int known = read.tally().problems().size();
            if (target == ImportTarget.PRODUCTS && kept.products().isEmpty() && kept.problems().size() > known) {
                // Every product left was rejected (its stock over one godown's limit): listed, not "no products".
                List<String> rejected = kept.problems().subList(known, kept.problems().size()).stream()
                        .map(p -> p.where() + ": " + p.message()).toList();
                return new Started(0, 0, List.of(), rejected, List.of(), 0, null);
            }
            done = importService.importRead(section, shopId, kept, Map.of(), mayAddGodowns, progress);
        } else {
            Map<String, ImportService.ProductExtras> extras = new HashMap<>();
            ImportPreview records = records(target, source(read.doc()), fileName, rows, extras);
            done = importService.importRead(section, shopId, records, extras, mayAddGodowns, progress);
        }
        List<String> notMatched = new ArrayList<>();
        OpeningDuesImportResponse dues = alsoDues ? balancesAsDues(shopId, userId, rows, notMatched) : null;
        List<String> notes = new ArrayList<>(done.notes());
        notes.addAll(notMatched);
        if (dues != null && dues.added() > 0) {
            notes.add(0, dues.added() + (dues.added() == 1 ? " balance" : " balances") + " added as opening dues ("
                    + ActivityChanges.rupees(dues.amount()) + ")");
        }
        return new Started(done.imported(), done.skippedNames().size(), done.skippedNames(), done.errors(), notes,
                done.noteCount() + (notes.size() - done.notes().size()), dues);
    }

    /**
     * A products start: rows already in Munim the owner left on UPDATE update their product
     * (ImportService#updateExisting: qty added to stock, prices set), the rest go to the saver as
     * before (new ones added, skipped ones listed). A product named on several rows gets all their qty.
     */
    private Started saveProducts(Long shopId, Long userId, String fileName, Read read, List<ImportRow> rows, StartRequest request,
                                 boolean mayAddGodowns, boolean mayChangePrices, ImportJobs.Progress progress) {
        Map<Long, ImportService.ProductUpdate> updates = new LinkedHashMap<>();
        List<ImportRow> rest = new ArrayList<>();
        List<String> unitErrors = new ArrayList<>();
        Map<Long, String> units = null;
        for (ImportRow r : rows) {
            if (r.status() != ImportRow.Status.DUPLICATE || r.match() == null
                    || request.actionFor(r.row()) != StartRequest.DuplicateAction.UPDATE) {
                rest.add(r);
                continue;
            }
            // Sugar kept in KG is never updated from a row in G: its qty and prices would be read as KG.
            String unit = unitKey(text(r, "unit"));
            if (unit != null) {
                if (units == null) units = units(shopId);
                String theirs = units.get(r.match().id());
                String theirKey = unitKey(theirs);
                if (theirKey != null && !Units.DEFAULT.equals(theirKey) && !unit.equals(theirKey)) {
                    unitErrors.add(r.match().name() + ": not updated: its unit in the file (" + text(r, "unit")
                            + ") isn't its unit in Munim (" + theirs + ")");
                    continue;
                }
            }
            // Its qty goes into the row's godown (picked in the review, else the file's; none: the default one).
            BigDecimal qty = money(r, "qty");
            String godown = text(r, "godown");
            Map<String, BigDecimal> stock = new LinkedHashMap<>();
            ImportProduct master = tallyMaster(read, r);
            if (request.noStock()) {
                // Details and prices only: its stock is left as it is.
            } else if (master != null) {
                // A Tally master's stock stays in its own godowns (10 in A, 20 in B) unless one was picked.
                List<ImportStock> own = tallyStock(master, r, request);
                ImportStock over = tooLarge(own);
                if (over != null) {
                    unitErrors.add(r.match().name() + ": not updated: " + tooLargeMessage(over));
                    continue;
                }
                for (ImportStock s : own) {
                    if (s.quantity() != null) stock.merge(s.warehouse() != null ? s.warehouse() : "", s.quantity(), BigDecimal::add);
                }
            } else if (qty != null) {
                stock.put(godown != null ? godown : "", qty);
            }
            updates.merge(r.match().id(),
                    new ImportService.ProductUpdate(r.match().id(), r.match().name(), stock, money(r, "cost_price"),
                            money(r, "sale_price"), money(r, "wholesale_price"), money(r, "mrp")),
                    (a, b) -> {
                        Map<String, BigDecimal> both = new LinkedHashMap<>(a.stock());
                        b.stock().forEach((g, q) -> both.merge(g, q, BigDecimal::add));
                        return new ImportService.ProductUpdate(a.productId(), a.name(), both,
                                a.costPrice(), a.sellingPrice(), a.wholesalePrice(), a.mrp());
                    });
        }
        Started added = null;
        boolean anyLeft = rest.stream().anyMatch(r -> r.status() != ImportRow.Status.UNREAD
                && r.status() != ImportRow.Status.SKIPPED_TOTAL) || (updates.isEmpty() && unitErrors.isEmpty());
        if (anyLeft) added = save(ImportTarget.PRODUCTS, shopId, userId, fileName, read, rest, false, request, mayAddGodowns, progress);
        ImportService.Updated updated = importService.updateExisting(shopId, userId, List.copyOf(updates.values()),
                mayChangePrices, mayAddGodowns, source(read.doc()));
        List<String> errors = new ArrayList<>(added != null ? added.errors() : List.of());
        if (added == null) {
            // Every row was an update: the unread ones are listed as the saver would list them.
            for (ImportRow r : rest) {
                if (r.status() == ImportRow.Status.UNREAD) {
                    String name = text(r, "name");
                    errors.add(place(r) + (name != null ? " ('" + name + "')" : "") + ": Not read"
                            + (r.notes().isEmpty() ? "" : ": " + r.notes().get(0)));
                }
            }
        }
        errors.addAll(unitErrors);
        errors.addAll(updated.errors());
        List<String> notes = new ArrayList<>(updated.notes());
        if (added != null) notes.addAll(added.notes());
        int noteCount = (added != null ? added.noteCount() : 0) + updated.notes().size();
        List<String> skipped = added != null ? added.skippedNames() : List.of();
        return new Started(added != null ? added.imported() : 0, skipped.size(), skipped, errors, notes, noteCount, null,
                updated.names().size(), updated.names());
    }

    /**
     * A Tally file's masters as read, less the rows the owner excluded (rows are the masters in order);
     * a product's stock in the godown picked for it in the review, if one was.
     */
    private static ImportPreview kept(ImportPreview read, ImportTarget target, List<ImportRow> rows, StartRequest request) {
        Set<Integer> keep = new HashSet<>();
        Map<Integer, ImportRow> byRow = new HashMap<>();
        for (ImportRow r : rows) {
            keep.add(r.row());
            byRow.putIfAbsent(r.row(), r);
        }
        List<ImportProduct> products = new ArrayList<>();
        List<ImportProblem> problems = new ArrayList<>(read.problems());
        if (target == ImportTarget.PRODUCTS) {
            for (int i = 0; i < read.products().size(); i++) {
                ImportProduct p = read.products().get(i);
                ImportRow r = byRow.get(i);
                if (r == null) continue;
                List<ImportStock> stock = request != null && request.noStock() ? List.of() : tallyStock(p, r, request);
                ImportStock over = tooLarge(stock);
                if (over != null) {
                    // Never passed on to be cut to the limit: the row is left out, listed as an error.
                    problems.add(new ImportProblem("Stock item '" + p.name() + "'", "Not added: " + tooLargeMessage(over), true));
                    continue;
                }
                products.add(new ImportProduct(p.name(), p.category(), p.unit(), p.sellingPrice(), p.costPrice(), p.company(),
                        stock, p.from()));
            }
        }
        List<ImportParty> customers = target == ImportTarget.CUSTOMERS ? pick(read.customers(), keep) : List.of();
        List<ImportParty> suppliers = target == ImportTarget.SUPPLIERS ? pick(read.suppliers(), keep) : List.of();
        // The Products page's import adds no godowns either (a Tally file's godown masters).
        boolean noStock = request != null && request.noStock();
        return new ImportPreview(read.source(), read.fileName(), customers, suppliers, read.unsorted(), products,
                noStock ? List.of() : read.warehouses(), problems, read.ignored());
    }

    /** The firm's products' units: product id → unit as kept. */
    private Map<Long, String> units(Long shopId) {
        Map<Long, String> out = new HashMap<>();
        jdbc.query("SELECT id, unit FROM products WHERE shop_id = ? AND is_active = true",
                rs -> { out.put(rs.getLong(1), rs.getString(2)); }, shopId);
        return out;
    }

    /** Units that are the same measure written differently ("Kgs." and "kg", "Pcs" and "piece"). */
    private static final Map<String, String> UNIT_ALIASES = Map.ofEntries(
            Map.entry("PCS", "PC"), Map.entry("PIECE", "PC"), Map.entry("PIECES", "PC"), Map.entry("NOS", "PC"), Map.entry("NO", "PC"),
            Map.entry("KGS", "KG"), Map.entry("KILO", "KG"), Map.entry("KILOS", "KG"), Map.entry("KILOGRAM", "KG"), Map.entry("KILOGRAMS", "KG"),
            Map.entry("GM", "G"), Map.entry("GMS", "G"), Map.entry("GRM", "G"), Map.entry("GRAM", "G"), Map.entry("GRAMS", "G"),
            Map.entry("LT", "L"), Map.entry("LTR", "L"), Map.entry("LTRS", "L"), Map.entry("LITRE", "L"), Map.entry("LITRES", "L"),
            Map.entry("LITER", "L"), Map.entry("LITERS", "L"), Map.entry("MLS", "ML"));

    /** A unit as compared: one of the measures above (KG, G, L, ML, PC); null for none or any other unit (never compared). */
    private static String unitKey(String unit) {
        String u = ImportValues.clean(unit);
        if (u == null) return null;
        u = u.toUpperCase(Locale.ROOT).replace(".", "").trim();
        u = UNIT_ALIASES.getOrDefault(u, u);
        return Set.of("PC", "KG", "G", "L", "ML").contains(u) ? u : null;
    }

    /** A Tally file's master behind a product row (rows are the masters in order); null for any other file. */
    private static ImportProduct tallyMaster(Read read, ImportRow r) {
        if (read.tally() == null || r.row() < 0 || r.row() >= read.tally().products().size()) return null;
        return read.tally().products().get(r.row());
    }

    /**
     * A Tally product's stock per godown: the master's own allocations unless the owner picked the
     * row's godown in the review, then all its qty in that godown.
     */
    private static List<ImportStock> tallyStock(ImportProduct p, ImportRow r, StartRequest request) {
        List<ImportStock> own = p.stock() == null ? List.of() : p.stock();
        Object picked = r.values().get("godown");
        if (picked == null || !godownPicked(p, r, request)) return own;
        BigDecimal qty = null;
        for (ImportStock s : own) if (s.quantity() != null) qty = qty == null ? s.quantity() : qty.add(s.quantity());
        return qty == null ? own : List.of(new ImportStock(picked.toString(), qty));
    }

    /** The rows with no qty or godown: the Products page's import saves product details only. */
    static List<ImportRow> withoutStock(List<ImportRow> rows) {
        List<ImportRow> out = new ArrayList<>(rows.size());
        for (ImportRow r : rows) {
            if (!r.values().containsKey("qty") && !r.values().containsKey("godown")) {
                out.add(r);
                continue;
            }
            Map<String, Object> values = new LinkedHashMap<>(r.values());
            values.remove("qty");
            values.remove("godown");
            out.add(new ImportRow(r.row(), r.page(), r.status(), values, r.raw(), r.notes(), r.match()));
        }
        return out;
    }

    /** A godown's stock over what one godown may hold (its godowns put in one by a pick); null: none. */
    private static ImportStock tooLarge(List<ImportStock> stock) {
        for (ImportStock s : stock) {
            if (s.quantity() != null && s.quantity().compareTo(ImportValues.MAX_QUANTITY) > 0) return s;
        }
        return null;
    }

    private static String tooLargeMessage(ImportStock s) {
        return "its stock of " + s.quantity().stripTrailingZeros().toPlainString() + " in " + s.warehouse()
                + " is over " + ImportValues.MAX_QUANTITY.toPlainString() + ", the most one godown can hold";
    }

    /**
     * The owner picked a Tally row's godown in the review (its own, or the one for all rows), not just
     * left the file's as shown: as the app says (a godown shown, "A, B" too, may equal the one picked);
     * an older app that doesn't say: a godown other than the file's (as inGodowns cut it). None for a
     * file with no review (the old import buttons).
     */
    private static boolean godownPicked(ImportProduct p, ImportRow r, StartRequest request) {
        if (request == null) return false;
        Boolean said = request.godownPicked(r.row());
        if (said != null) return said;
        Object godown = r.values().get("godown");
        if (godown == null || !(product(p).get("godown") instanceof String file)) return godown != null;
        return !godown.equals(file) && !godown.equals(file.length() > 100 ? file.substring(0, 100).trim() : file);
    }

    private static <T> List<T> pick(List<T> all, Set<Integer> keep) {
        List<T> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) if (keep.contains(i)) out.add(all.get(i));
        return out;
    }

    /** "Excel", "CSV", "PDF", "scanned PDF" or "photo": the activity log's "from …". */
    private static String source(RawDocument doc) {
        if (doc.kind() == RawDocument.Kind.IMAGE) return "photo";
        if (doc.kind() == RawDocument.Kind.SCANNED) return "scanned PDF";
        return switch (doc.format()) {
            case XLSX, XLS -> "Excel";
            case CSV -> "CSV";
            case PDF -> "PDF";
            case TALLY_XML -> "Tally XML";
            default -> "photo";
        };
    }

    /**
     * The rows as the savers' records (ImportService's ImportPreview): products with their stock per
     * godown (a name repeated joins the first), customers and suppliers with their details. An unread
     * row is an error ("Row 12: …"); a row's notes are the import's notes.
     */
    private static ImportPreview records(ImportTarget target, String source, String fileName, List<ImportRow> rows,
                                         Map<String, ImportService.ProductExtras> extras) {
        List<ImportProblem> problems = new ArrayList<>();
        Map<String, ProductDraft> products = new LinkedHashMap<>();
        List<ImportParty> parties = new ArrayList<>();
        for (ImportRow r : rows) {
            String name = text(r, "name");
            String where = place(r) + (name != null ? " ('" + name + "')" : "");
            if (r.status() == ImportRow.Status.UNREAD || name == null) {
                problems.add(new ImportProblem(where, "Not read" + (r.notes().isEmpty() ? "" : ": " + r.notes().get(0)), true));
                continue;
            }
            for (String note : r.notes()) problems.add(new ImportProblem(where, note, false));
            if (target == ImportTarget.PRODUCTS) {
                // Name and MRP: "Kit Kat" at 10 and at 50 are two products (15 Nov 2026).
                String key = ImportService.productKey(ImportValues.fit(ImportValues.clean(name), 200), money(r, "mrp"));
                ProductDraft d = products.computeIfAbsent(key, k -> new ProductDraft(r, where));
                BigDecimal qty = money(r, "qty");
                if (qty != null) d.stock.add(new ImportStock(text(r, "godown"), qty));
                if (d.first == r && (money(r, "wholesale_price") != null || text(r, "barcode") != null || money(r, "mrp") != null
                        || text(r, LineRows.CASE_UNIT) != null)) {
                    extras.put(key, new ImportService.ProductExtras(money(r, "wholesale_price"), text(r, "barcode"), money(r, "mrp"),
                            text(r, LineRows.CASE_UNIT), money(r, LineRows.CASE_SIZE)));
                }
            } else {
                parties.add(partyOf(target, r, source, where));
            }
        }
        List<ImportProduct> productList = new ArrayList<>();
        for (ProductDraft d : products.values()) {
            ImportRow r = d.first;
            productList.add(new ImportProduct(text(r, "name"), text(r, "category"), text(r, "unit"), money(r, "sale_price"),
                    money(r, "cost_price"), text(r, "company"), d.stock, ImportValues.fit(d.where, 200), money(r, "mrp")));
        }
        return new ImportPreview(source, fileName == null ? "upload" : fileName,
                target == ImportTarget.CUSTOMERS ? parties : List.of(),
                target == ImportTarget.SUPPLIERS ? parties : List.of(),
                List.of(), productList, List.of(), problems, 0);
    }

    private static final class ProductDraft {
        final ImportRow first;
        final String where;
        final List<ImportStock> stock = new ArrayList<>();

        ProductDraft(ImportRow first, String where) {
            this.first = first;
            this.where = where;
        }
    }

    /** A customer or supplier row as the savers take it: details in the notes as the Busy reader puts them. */
    private static ImportParty partyOf(ImportTarget target, ImportRow r, String source, String where) {
        boolean supplier = target == ImportTarget.SUPPLIERS;
        String address = join(text(r, "address"), text(r, "address2"));
        String state = text(r, "state");
        String pin = text(r, "pin");
        String gstin = text(r, "gstin");
        StringBuilder notes = new StringBuilder();
        if (address != null || state != null || pin != null) {
            notes.append("Address: ").append(address != null ? address : "");
            if (state != null) notes.append(address != null ? ", " : "").append(state);
            if (pin != null) notes.append(" ").append(pin);
        }
        if (gstin != null && !supplier) notes.append(notes.isEmpty() ? "" : ". ").append("GSTIN: ").append(gstin);
        notes.append(notes.isEmpty() ? "" : ". ").append("From ").append(source).append(" import.");
        String city = text(r, "city") != null ? text(r, "city") : state;
        BigDecimal balance = money(r, "balance");
        return new ImportParty(text(r, "name"), text(r, "mobile"), ImportValues.fit(city, 100),
                supplier ? ImportValues.fit(gstin != null ? gstin.toUpperCase(Locale.ROOT) : null, 20) : null,
                ImportValues.fit(notes.toString(), 1000), balance != null ? balance : BigDecimal.ZERO, ImportValues.fit(where, 200));
    }

    /**
     * "Also add balances as opening dues" (owner, 3 Nov 2026): each imported row's balance above 0
     * becomes an opening due of the customer of that name (just added, or already in Munim), through
     * Import Dues' own save: numbered by Munim, the customer's due raised, and a balance already
     * added by an earlier import (same customer and amount, no number or date) adds nothing.
     */
    private OpeningDuesImportResponse balancesAsDues(Long shopId, Long userId, List<ImportRow> rows, List<String> notes) {
        // Every customer of each name (two Rameshes in two cities), and who has each mobile.
        Map<String, List<Long>> byName = new HashMap<>();
        Map<String, Map.Entry<Long, String>> byPhone = new HashMap<>();
        jdbc.query("SELECT id, name, phone FROM customers WHERE shop_id = ?", rs -> {
            byName.computeIfAbsent(ImportValues.key(rs.getString(2)), k -> new ArrayList<>()).add(rs.getLong(1));
            String m = ImportValues.mobile(rs.getString(3));
            if (m != null) byPhone.putIfAbsent(m, Map.entry(rs.getLong(1), ImportValues.key(rs.getString(2))));
        }, shopId);
        List<OpeningDuesImportRequest.Line> lines = new ArrayList<>();
        for (ImportRow r : rows) {
            if (r.status() == ImportRow.Status.UNREAD || r.status() == ImportRow.Status.SKIPPED_TOTAL) continue;
            BigDecimal balance = money(r, "balance");
            String name = ImportValues.fit(ImportValues.clean(text(r, "name")), 150);
            if (balance == null || balance.signum() <= 0 || name == null) continue;
            String key = ImportValues.key(name);
            // The customer of this name with the row's mobile, else the only customer of this name.
            String mobile = ImportValues.mobile(text(r, "mobile"));
            Map.Entry<Long, String> byMobile = mobile != null ? byPhone.get(mobile) : null;
            Long id = byMobile != null && key.equals(byMobile.getValue()) ? byMobile.getKey() : null;
            List<Long> named = byName.getOrDefault(key, List.of());
            if (id == null && named.size() == 1) id = named.get(0);
            if (id == null && named.size() > 1) {
                notes.add(name + ": balance not added as an opening due: " + named.size()
                        + " customers have this name. Add it in Import Dues.");
            }
            if (id == null) continue; // not added (listed among the errors already)
            lines.add(dueLine(id, null, null, balance));
        }
        return saveDueLines(shopId, userId, lines);
    }

    /** A dues import: each matched line an opening due, through Import Dues' own save. */
    private Started saveDues(Long shopId, Long userId, Read read, List<ImportRow> rows, ImportJobs.Progress progress) {
        progress.total(rows.size());
        List<OpeningDuesImportRequest.Line> lines = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        boolean photo = read.doc().kind() != RawDocument.Kind.TEXT;
        for (ImportRow r : rows) {
            String name = text(r, "customer_name");
            String where = place(r) + (name != null ? " (" + name + ")" : "");
            BigDecimal amount = money(r, "amount");
            if (r.status() == ImportRow.Status.UNREAD || amount == null || amount.signum() <= 0) {
                errors.add(where + ": not read");
            } else if (r.status() == ImportRow.Status.DUPLICATE) {
                skipped.add(name);
            } else if (r.match() == null) {
                errors.add(where + ": no customer of this name or mobile in Munim. Add the customer, or pick them in Import Dues.");
            } else if (Boolean.TRUE.equals(r.values().get("paid"))) {
                errors.add(where + ": marked paid on the paper. Check what's still owed in Import Dues.");
            } else {
                Object date = r.values().get("date");
                OpeningDuesImportRequest.Line line = dueLine(r.match().id(), text(r, "reference"),
                        date instanceof LocalDate d ? d : null, amount);
                line.setSource(photo ? "PHOTO" : "TYPED");
                // The firm's own Customers columns' values the file had, by column key (OpeningDueService saves them).
                if (r.values().get("extra") instanceof Map<?, ?> extra && !extra.isEmpty()) {
                    Map<String, String> own = new LinkedHashMap<>();
                    extra.forEach((k, v) -> {
                        if (k != null && v != null) own.put(k.toString(), v.toString());
                    });
                    line.setOwn(own);
                }
                lines.add(line);
            }
        }
        OpeningDuesImportResponse dues = saveDueLines(shopId, userId, lines);
        progress.done(rows.size());
        dues.alreadyThere().forEach(a -> skipped.add(a.customerName()));
        return new Started(dues.added(), skipped.size(), skipped, errors, List.of(), 0, dues);
    }

    private static OpeningDuesImportRequest.Line dueLine(Long customerId, String reference, LocalDate date, BigDecimal amount) {
        OpeningDuesImportRequest.Line line = new OpeningDuesImportRequest.Line();
        line.setCustomerId(customerId);
        line.setWrittenRef(reference != null && reference.length() > 60 ? reference.substring(0, 60) : reference);
        line.setBillDate(date != null && !date.isAfter(LocalDate.now(OpenDues.zone())) ? date : null);
        line.setAmount(amount.setScale(2, RoundingMode.HALF_UP));
        line.setSource("TYPED");
        return line;
    }

    private OpeningDuesImportResponse saveDueLines(Long shopId, Long userId, List<OpeningDuesImportRequest.Line> lines) {
        int added = 0;
        BigDecimal amount = BigDecimal.ZERO;
        List<OpeningDuesImportResponse.Updated> customers = new ArrayList<>();
        List<OpeningDuesImportResponse.AlreadyThere> already = new ArrayList<>();
        for (int i = 0; i < lines.size(); i += DUES_BATCH) {
            OpeningDuesImportRequest request = new OpeningDuesImportRequest();
            request.setLines(new ArrayList<>(lines.subList(i, Math.min(lines.size(), i + DUES_BATCH))));
            OpeningDuesImportResponse r = openingDues.save(shopId, userId, request);
            added += r.added();
            amount = amount.add(r.amount());
            customers.addAll(r.customers());
            already.addAll(r.alreadyThere());
        }
        return new OpeningDuesImportResponse(added, amount, customers, already);
    }

    // ======================================================================================= helpers

    private static byte[] bytes(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BadRequestException("File is required");
        ImportUploads.checkSize(file.getSize());
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new BadRequestException("The file couldn't be read. Please try again.");
        }
    }

    static ImportService.Section section(ImportTarget target) {
        return switch (target) {
            case PRODUCTS -> ImportService.Section.PRODUCTS;
            case CUSTOMERS -> ImportService.Section.CUSTOMERS;
            case SUPPLIERS -> ImportService.Section.SUPPLIERS;
            default -> null;
        };
    }

    /** "Item name and Amount due": the labels of these field keys. */
    private static String labels(ImportTarget target, List<String> keys) {
        List<String> labels = new ArrayList<>();
        for (String k : keys) labels.add(target.field(k).map(TargetField::label).orElse(k));
        return String.join(" and ", labels);
    }

    /** "Row 12" (a file's row, counted from 1) or "Line 3" (a photo's). */
    private static String place(ImportRow r) {
        return (r.page() > 0 ? "Page " + r.page() + ", row " : "Row ") + (r.row() + 1);
    }

    private static String text(ImportRow r, String key) {
        Object v = r.values().get(key);
        if (v == null) return null;
        String s = v instanceof BigDecimal b ? b.toPlainString() : v.toString().trim();
        return s.isEmpty() ? null : s;
    }

    /** A number field as read (the stand-in row reader gives text: read here as the old CSV reader did). */
    private static BigDecimal money(ImportRow r, String key) {
        Object v = r.values().get(key);
        if (v instanceof BigDecimal b) return b;
        if (v instanceof Number n) return new BigDecimal(n.toString());
        if (v instanceof String s && !s.isBlank()) {
            try {
                return new BigDecimal(s.replaceAll("[₹,\\s]|Rs\\.?", ""));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static String join(String a, String b) {
        if (a == null) return b;
        return b == null ? a : a + ", " + b;
    }

    /** A purchase or sale line as the bill photo reader's line: name, qty and the price per unit. */
    private static ParsedItem item(ImportTarget target, ImportRow r) {
        ParsedItem item = new ParsedItem();
        item.setProduct(text(r, "name"));
        BigDecimal qty = money(r, "qty");
        item.setQuantity(qty);
        // A purchase line's cost is the net price paid per unit (LineRows: amount ÷ qty after a discount).
        BigDecimal price = target == ImportTarget.SALE_LINES ? money(r, "unit_price")
                : money(r, "cost_price") != null ? money(r, "cost_price") : money(r, "rate");
        BigDecimal amount = money(r, "amount");
        if ((price == null || price.signum() <= 0) && amount != null && qty != null && qty.signum() > 0) {
            price = amount.divide(qty, 2, RoundingMode.HALF_UP);
        }
        item.setPrice(price);
        item.tidyQuantity();
        item.tidyPrice();
        return item;
    }

    /** A due row as the dues photo reader's line. */
    private static DuesPhotoReader.Line duesLine(ImportRow r) {
        Object date = r.values().get("date");
        String name = text(r, "customer_name");
        return new DuesPhotoReader.Line(name, name, ImportValues.mobile(text(r, "mobile")), text(r, "reference"),
                date instanceof LocalDate d ? d : null, date != null ? date.toString() : null, money(r, "amount"),
                r.status() != ImportRow.Status.UNREAD && name != null && money(r, "amount") != null,
                String.join(" | ", r.raw()), Boolean.TRUE.equals(r.values().get("paid")));
    }
}
