package com.server.service;

import com.server.ai.AiUsage;
import com.server.ai.VisionModel;
import com.server.dto.columns.ColumnDef;
import com.server.dto.customer.DuesPhotoReadResponse;
import com.server.importing.vision.VisionDocuments;
import com.server.dto.customer.OpenDueResponse;
import com.server.dto.customer.OpeningDueAddRequest;
import com.server.dto.customer.OpeningDueRequest;
import com.server.dto.customer.OpeningDueResponse;
import com.server.dto.customer.OpeningDuesImportRequest;
import com.server.dto.customer.OpeningDuesImportResponse;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.CustomerOpeningDueRepository;
import com.server.repository.CustomerRepository;
import com.server.repository.OpeningDuePaymentRepository;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.util.FileBytes;
import com.server.util.Hinglish;
import com.server.util.MultiRowInsert;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Import Dues on the Customers page: dues from photos of the paper dues register, bill by bill.
 * <ol>
 *   <li>{@link #readPhotos}: each photo is read ({@link DuesPhotoReader}) and each line matched to a
 *       customer of the firm, by mobile when one is written, otherwise by name (case, spaces and
 *       punctuation ignored; as written, as read in English letters, or Hindi spelt in English
 *       letters). Close spellings come back as suggestions only, never picked. Lines
 *       already saved by an earlier import are marked, and so are lines the paper shows paid
 *       (for the owner to check). Nothing is saved.</li>
 *   <li>{@link #save}: the lines the person checked become opening dues ({@link CustomerOpeningDue})
 *       and their customers' dues go up. Munim numbers each one ({@link OpeningDueNumberGenerator}:
 *       OD-02-09-26-0001); nobody types a number (decided 28 Oct 2026). A line already there adds
 *       nothing (see {@link Pool}), so importing a photo again is safe.</li>
 *   <li>{@link #update} and {@link #delete}: the Owner or a Manager corrects one that was read or
 *       typed wrong (decided 27 Oct 2026): its date and amount, never its number. One with anything
 *       paid on it can be edited, down to what's paid, but not deleted.</li>
 * </ol>
 * Opening dues aren't sales: stock, sales, profit, the day book and bill numbers don't change.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OpeningDueService {

    static final int MAX_PHOTOS = 10;
    /**
     * Lines one read matches at most, from all its photos: each is compared with the firm's
     * customers. The app sends one photo at a time (at most DuesPhotoReader.MAX_LINES lines).
     */
    static final int MAX_READ_LINES = 500;
    private static final String TOO_MANY_LINES = "too many lines for one go. Read this photo again on its own.";
    static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;
    /**
     * No photo of a read is started after this: one takes up to a minute (the vision model's
     * limit), and the app stops waiting at two, so none is still being paid for after that. The
     * app sends one photo at a time; this is for a request with several.
     */
    static final java.time.Duration READ_BUDGET = java.time.Duration.ofSeconds(45);
    private static final LocalDate EARLIEST = LocalDate.of(1990, 1, 1);

    private final CustomerRepository customerRepository;
    private final CustomerOpeningDueRepository openingDueRepository;
    private final OpeningDuePaymentRepository openingDuePaymentRepository;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final DuesPhotoReader reader;
    /** The firm's paid photo readings for today, and how many run at once. */
    private final AiUsage usage;
    private final OpeningDueNumberGenerator numbers;
    private final AdvisoryLocks advisoryLocks;
    private final ActivityService activity;
    private final CustomerPaymentShares customerPaymentShares;
    private final JdbcTemplate jdbc;
    /** The firm's own Customers columns, read from the photos and saved on the customers (owner, 22 Nov 2026). */
    private final FirmColumnsService firmColumns;

    @PersistenceContext
    private EntityManager entityManager;

    // ═══════════════════════════════════════════════════════════════ Reading photos

    /** Reads the photos and matches their lines; saves nothing. A photo that can't be read is listed with why. */
    public DuesPhotoReadResponse readPhotos(Long shopId, List<MultipartFile> photos) {
        return readPhotos(shopId, photos, null);
    }

    /**
     * Reads the lines of a file that isn't a photo: a PDF (text or scanned), Excel or CSV list of
     * dues, through the universal import (UniversalImportService#duesLines). Throws a
     * BadRequestException with a message for the owner when it can't be read.
     */
    @FunctionalInterface
    public interface FileLines {
        List<DuesPhotoReader.Line> read(byte[] bytes, String fileName, String contentType);
    }

    /**
     * As {@link #readPhotos(Long, List)}, and any other file is read by {@code files} (null: refused
     * as before), its lines matched exactly as a photo's (universal import, 3 Nov 2026). The vision
     * model is needed only when a photo is among them.
     */
    public DuesPhotoReadResponse readPhotos(Long shopId, List<MultipartFile> photos, FileLines files) {
        if (photos == null || photos.isEmpty()) throw new BadRequestException("Choose at least one photo");
        if (photos.size() > MAX_PHOTOS) throw new BadRequestException("Choose at most " + MAX_PHOTOS + " photos at a time");
        if (!reader.available() && (files == null || photos.stream().anyMatch(OpeningDueService::isPhoto))) {
            throw new BadRequestException(VisionModel.NOT_SET_UP);
        }
        Matcher matcher = new Matcher(customerRepository.findByShopId(shopId));
        // The firm's own Customers columns, asked for by name and kind with each photo (owner, 22 Nov 2026).
        List<ColumnDef> mine = firmColumns.mine(shopId, CUSTOMERS);
        String ownNote = VisionDocuments.ownColumnsNote(mine, CUSTOMERS);
        List<DuesPhotoReadResponse.Photo> photoResults = new ArrayList<>();
        List<ReadLine> read = new ArrayList<>();
        long started = System.nanoTime();
        for (int i = 0; i < photos.size(); i++) {
            MultipartFile photo = photos.get(i);
            String name = photo.getOriginalFilename() == null ? "Photo " + (i + 1) : photo.getOriginalFilename();
            if (photo.isEmpty()) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, "The file is empty."));
                continue;
            }
            if (photo.getSize() > MAX_PHOTO_BYTES) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, "The photo is over 10 MB."));
                continue;
            }
            // What the photo is comes from its bytes, never the type the browser declared.
            byte[] bytes;
            try {
                bytes = photo.getBytes();
            } catch (java.io.IOException e) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, "The photo couldn't be read. Choose it again."));
                continue;
            }
            FileBytes.Photo kind = FileBytes.photo(bytes);
            if (kind == null && files == null) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, FileBytes.photoRefusal(bytes)));
                continue;
            }
            if (i > 0 && System.nanoTime() - started > READ_BUDGET.toNanos()) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0,
                        "Not read: reading took too long. Read this photo again on its own."));
                continue;
            }
            if (read.size() >= MAX_READ_LINES) {
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, "Not read: " + TOO_MANY_LINES));
                continue;
            }
            List<DuesPhotoReader.Line> lines;
            try {
                lines = kind == null ? files.read(bytes, name, photo.getContentType()) : usage.call(() -> reader.read(bytes, kind.type, ownNote));
            } catch (BadRequestException e) {
                // A file the universal import can't read (or its scanned pages, no model set up): its own words.
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, e.getMessage()));
                continue;
            } catch (ResponseStatusException e) {
                // No free place among the paid readings running at once (AiUsage): its own words.
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, e.getReason()));
                continue;
            } catch (Exception e) {
                log.warn("[ImportDues] Photo {} couldn't be read: {}", i + 1, e.getMessage());
                // Plain words only: the reader's or a library's own text stays in the log (owner, 4 Nov 2026).
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0, e instanceof IllegalArgumentException
                        ? "The photo couldn't be read. Take it again, flat and in good light."
                        : "The photo couldn't be read just now. Try again in a minute."));
                continue;
            }
            if (lines.isEmpty()) {
                // Read, but no list of dues in it (a blank page, a file of something else): say so.
                photoResults.add(new DuesPhotoReadResponse.Photo(i, name, 0,
                        "No dues were found in it. Choose a page or file that lists customers and what they owe."));
                continue;
            }
            String cut = null;
            if (read.size() + lines.size() > MAX_READ_LINES) {
                lines = lines.subList(0, MAX_READ_LINES - read.size());
                cut = "Only its first " + lines.size() + " lines were read: " + TOO_MANY_LINES;
                log.warn("[ImportDues] Photo {} cut to {} lines: {} lines in one read at most", i + 1, lines.size(), MAX_READ_LINES);
            }
            photoResults.add(new DuesPhotoReadResponse.Photo(i, name, lines.size(), cut));
            int n = 0;
            for (DuesPhotoReader.Line l : lines) read.add(new ReadLine(i, ++n, l, found(matcher, l)));
        }
        return new DuesPhotoReadResponse(photoResults, lines(read, mine));
    }

    /** Whether an upload is a photo by its bytes (an unreadable one counts as one: it's refused as before). */
    private static boolean isPhoto(MultipartFile file) {
        try {
            return FileBytes.photo(file.getBytes()) != null;
        } catch (java.io.IOException | RuntimeException e) {
            return true;
        }
    }

    /** Each line's customer and whether an earlier import saved it already: what the review shows. */
    private List<DuesPhotoReadResponse.Line> lines(List<ReadLine> read, List<ColumnDef> mine) {
        // What the matched customers have already, in one query for all the lines.
        Set<Long> matched = new TreeSet<>();
        for (ReadLine r : read) if (r.found().customer() != null && r.line().readable()) matched.add(r.found().customer().getId());
        Pool pool = new Pool(matched.isEmpty() ? List.of() : openingDueRepository.findByCustomerIdIn(matched));
        List<DuesPhotoReadResponse.Line> out = new ArrayList<>();
        for (ReadLine r : read) out.add(line(pool, r, mine));
        return out;
    }

    /**
     * Lines read some other way (the universal import's DUES rows, in order) matched to the firm's
     * customers as a photo's are: by mobile, else by the exact name; close spellings only suggested;
     * a line an earlier import saved is marked. Saves nothing. Each answer's {@code line} is its
     * index + 1.
     */
    public List<DuesPhotoReadResponse.Line> matchLines(Long shopId, List<DuesPhotoReader.Line> lines) {
        if (lines.isEmpty()) return List.of();
        Matcher matcher = new Matcher(customerRepository.findByShopId(shopId));
        List<ReadLine> read = new ArrayList<>();
        int n = 0;
        for (DuesPhotoReader.Line l : lines) read.add(new ReadLine(0, ++n, l, found(matcher, l)));
        return lines(read, List.of());
    }

    /** A line read off photo {@code photo} (its {@code lineNo}-th), and the customer it was matched to. */
    private record ReadLine(int photo, int lineNo, DuesPhotoReader.Line line, Found found) {}

    /** The customer a line is (and how it was matched), else the ones suggested. */
    private record Found(Customer customer, String by, List<Customer> suggestions) {}

    private static Found found(Matcher matcher, DuesPhotoReader.Line l) {
        Customer customer = null;
        String by = null;
        List<Customer> suggestions = List.of();
        if (l.mobile() != null) {
            customer = matcher.byPhone.get(l.mobile());
            if (customer != null) by = "MOBILE";
        }
        if (customer == null) {
            List<Customer> sameName = matcher.named(l.name(), l.nameInEnglish());
            // A mobile that's written but no customer has: never matched on the name alone.
            if (l.mobile() == null && sameName.size() == 1 && l.readable()) {
                customer = sameName.get(0);
                by = "NAME";
            } else {
                suggestions = matcher.suggest(l.name(), l.nameInEnglish());
            }
        }
        return new Found(customer, by, suggestions);
    }

    private static DuesPhotoReadResponse.Line line(Pool pool, ReadLine r, List<ColumnDef> mine) {
        DuesPhotoReader.Line l = r.line();
        Customer customer = r.found().customer();
        String by = r.found().by();
        List<Customer> suggestions = r.found().suggestions();
        String written = written(l.writtenRef());
        CustomerOpeningDue already = customer != null && l.readable()
                ? pool.take(customer.getId(), written, l.date(), l.amount())
                : null;
        return new DuesPhotoReadResponse.Line(r.photo(), r.lineNo(), l.name(), l.nameInEnglish(), l.mobile(), written,
                l.date() != null ? l.date().toString() : null, l.dateText(), l.amount(), l.readable(), l.text(),
                customer != null ? customer.getId() : null, customer != null ? customer.getName() : null,
                customer != null ? customer.getPhone() : null, by,
                already != null, already != null ? already.getReference() : null,
                already != null ? already.getAmount() : null,
                suggestions.stream().map(c -> new DuesPhotoReadResponse.Suggestion(c.getId(), c.getName(), c.getPhone(), c.getCity())).toList(),
                l.markedPaid(),
                // Only the signed-in firm's columns, each value as it fits its column (a word in a number is dropped).
                FirmColumnsService.byName(mine, l.own()));
    }

    /**
     * The firm's customers by mobile and by name, and close spellings of a name. A name counts as
     * written and in English letters (Hindi spelt out by Hinglish#toRoman), for the customer and
     * for the line alike.
     */
    private static final class Matcher {
        /** How alike a name must be (Names#similarity) to be suggested. */
        static final double CLOSE = 0.6;

        final Map<String, Customer> byPhone = new HashMap<>();
        final Map<String, List<Customer>> byName = new HashMap<>();
        final List<Customer> all;
        /** Each customer's name keys, and the same without "ji" ({@link #close}), in the order of {@link #all}. */
        final List<List<Names.Sketch>> keysOf = new ArrayList<>();
        /** The suggestions for each line's spellings so far: a khata page has one name on every line. */
        final Map<Set<String>, List<Customer>> suggested = new HashMap<>();

        Matcher(List<Customer> customers) {
            all = customers;
            for (Customer c : customers) {
                String phone = DuesPhotoReader.digits(c.getPhone());
                if (phone != null) byPhone.putIfAbsent(phone, c);
                Set<String> keys = spellings(c.getName(), null);
                keysOf.add(close(keys).stream().map(Names.Sketch::of).toList());
                for (String k : keys) byName.computeIfAbsent(k, x -> new ArrayList<>()).add(c);
            }
        }

        /**
         * The keys and each without the honorific "ji" (Names#plain), for close spellings only:
         * "जीवनलालजी पीपलकोठी देवपुरा" is close to the customer Jivanlal Pipalkothi.
         */
        static Set<String> close(Set<String> keys) {
            Set<String> out = new LinkedHashSet<>(keys);
            for (String k : keys) out.add(Names.plain(k));
            return out;
        }

        /** A name's keys: as written, as the photo reader put it in English, and in English letters from Hindi. */
        static Set<String> spellings(String name, String english) {
            Set<String> keys = new LinkedHashSet<>();
            for (String spelling : new String[]{name, english, Hinglish.toRoman(name)}) {
                String k = Names.key(spelling);
                if (!k.isEmpty()) keys.add(k);
            }
            return keys;
        }

        /**
         * The customers whose name is exactly the line's (case, spaces and punctuation ignored) in
         * any of its spellings: "शर्मा किराना स्टोर", read as "Sharma Kirana Store", is the customer
         * Sharma Kirana Store. A close spelling is never one of them (see {@link #suggest}).
         */
        List<Customer> named(String name, String english) {
            Map<Long, Customer> found = new LinkedHashMap<>();
            for (String k : spellings(name, english)) {
                for (Customer c : byName.getOrDefault(k, List.of())) found.putIfAbsent(c.getId(), c);
            }
            return new ArrayList<>(found.values());
        }

        /**
         * Up to 3 customers whose name is close to any spelling of the line's (with or without "ji"),
         * closest first. A quick test (Names#mayBeClose) leaves out the many names nowhere near
         * before any is compared letter by letter.
         */
        List<Customer> suggest(String name, String english) {
            Set<String> spelt = close(spellings(name, english));
            if (spelt.isEmpty()) return List.of();
            return suggested.computeIfAbsent(spelt, keys -> {
                List<Names.Sketch> line = keys.stream().map(Names.Sketch::of).toList();
                record Scored(Customer c, double score) {}
                List<Scored> scored = new ArrayList<>();
                for (int i = 0; i < all.size(); i++) {
                    double s = 0;
                    for (Names.Sketch k : keysOf.get(i)) {
                        for (Names.Sketch a : line) {
                            if (Names.mayBeClose(a, k, CLOSE)) s = Math.max(s, Names.similarity(a.key(), k.key()));
                        }
                    }
                    if (s >= CLOSE) scored.add(new Scored(all.get(i), s));
                }
                scored.sort(Comparator.comparingDouble(Scored::score).reversed().thenComparing(x -> x.c().getName()));
                return scored.stream().limit(3).map(Scored::c).toList();
            });
        }
    }

    // ═══════════════════════════════════════════════════════════════ Saving

    /**
     * Saves the checked lines as opening dues and raises each customer's due by what was added.
     * Each new one is numbered by its date (none: today), in the order of the lines. One import at
     * a time per firm, and the customers are locked (in id order) before their dues change, as
     * payments and bills lock them.
     */
    @Transactional
    public OpeningDuesImportResponse save(Long shopId, Long userId, OpeningDuesImportRequest request) {
        advisoryLocks.lock("opening-dues-import:" + shopId);
        LocalDate today = LocalDate.now(OpenDues.zone());
        Map<Long, Customer> customers = new LinkedHashMap<>();
        Set<Long> customerIds = new TreeSet<>(request.getLines().stream().map(OpeningDuesImportRequest.Line::getCustomerId).toList());
        for (Customer c : customerRepository.lockAllByIdsAndShopId(customerIds, shopId)) customers.put(c.getId(), c);
        if (customers.size() < customerIds.size()) throw new ResourceNotFoundException("Customer not found");
        Shop shop = shopRepository.getReferenceById(shopId);
        User user = userRepository.findById(userId).orElseThrow();
        Pool pool = new Pool(openingDueRepository.findByCustomerIdIn(customers.keySet()));

        Map<Long, BigDecimal> addedTo = new LinkedHashMap<>();
        Map<Long, List<CustomerOpeningDue>> newOf = new HashMap<>();
        Map<Long, BigDecimal> dueBefore = new HashMap<>();
        List<CustomerOpeningDue> toSave = new ArrayList<>();
        record Repeat(Customer customer, String written, LocalDate date, BigDecimal amount, CustomerOpeningDue as) {}
        List<Repeat> repeats = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (OpeningDuesImportRequest.Line line : request.getLines()) {
            Customer customer = customers.get(line.getCustomerId());
            BigDecimal amount = line.getAmount().setScale(2, RoundingMode.HALF_UP);
            if (amount.compareTo(DuesPhotoReader.MAX_AMOUNT) > 0) {
                throw new BadRequestException(ActivityChanges.rupees(amount) + " for " + customer.getName()
                        + " is more than Rs 10 crore. Check the amount.");
            }
            if (amount.signum() <= 0) throw new BadRequestException("The amount for " + customer.getName() + " must be more than 0");
            LocalDate date = line.getBillDate();
            if (date != null && date.isAfter(today)) {
                throw new BadRequestException("The date " + ActivityChanges.day(date) + " for " + customer.getName() + " is in the future");
            }
            if (date != null && date.isBefore(EARLIEST)) {
                throw new BadRequestException("The date " + ActivityChanges.day(date) + " for " + customer.getName() + " is too old");
            }
            String written = written(line.getWrittenRef());
            CustomerOpeningDue match = pool.take(customer.getId(), written, date, amount);
            if (match != null) {
                repeats.add(new Repeat(customer, written, date, amount, match));
                continue;
            }
            CustomerOpeningDue due = CustomerOpeningDue.builder()
                    .shop(shop).customer(customer).writtenRef(written).billDate(date)
                    .amount(amount).dueAmount(amount)
                    .source("TYPED".equals(line.getSource()) ? CustomerOpeningDue.Source.TYPED : CustomerOpeningDue.Source.PHOTO)
                    .createdBy(user)
                    .build();
            toSave.add(due);
            // A bill number seen twice in this import is one bill (two photos of one page); two
            // lines with no number may well be two bills of the same amount.
            if (written != null) pool.add(due);
            dueBefore.putIfAbsent(customer.getId(), customer.getTotalDue());
            addedTo.merge(customer.getId(), amount, BigDecimal::add);
            newOf.computeIfAbsent(customer.getId(), id -> new ArrayList<>()).add(due);
            total = total.add(amount);
        }

        // Numbers by day, every day's taken in one go (one statement for all the days), in the order of the lines.
        Map<LocalDate, List<CustomerOpeningDue>> byDay = new LinkedHashMap<>();
        for (CustomerOpeningDue d : toSave) {
            byDay.computeIfAbsent(d.getBillDate() != null ? d.getBillDate() : today, k -> new ArrayList<>()).add(d);
        }
        java.util.SortedMap<LocalDate, Integer> counts = new java.util.TreeMap<>();
        byDay.forEach((day, dues) -> counts.put(day, dues.size()));
        Map<LocalDate, List<String>> given = numbers.generate(shopId, counts);
        byDay.forEach((day, dues) -> {
            List<String> mine = given.get(day);
            for (int i = 0; i < dues.size(); i++) dues.get(i).setReference(mine.get(i));
        });
        insertAll(toSave);
        int added = toSave.size();
        List<OpeningDuesImportResponse.AlreadyThere> already = repeats.stream()
                .map(r -> new OpeningDuesImportResponse.AlreadyThere(r.customer().getId(), r.customer().getName(),
                        r.as().getReference(), r.written(), r.date() != null ? r.date().toString() : null,
                        r.as().getAmount()))
                .toList();

        List<OpeningDuesImportResponse.Updated> updated = new ArrayList<>();
        List<ActivityChanges.Change> changes = new ArrayList<>();
        Map<Long, BigDecimal> dueAfter = new LinkedHashMap<>();
        for (Map.Entry<Long, BigDecimal> e : addedTo.entrySet()) {
            Customer c = customers.get(e.getKey());
            BigDecimal after = c.getTotalDue().add(e.getValue());
            dueAfter.put(c.getId(), after);
            List<CustomerOpeningDue> mine = newOf.get(c.getId());
            updated.add(new OpeningDuesImportResponse.Updated(c.getId(), c.getName(), mine.size(), e.getValue(),
                    mine.stream().map(CustomerOpeningDue::getReference).toList()));
            changes.add(new ActivityChanges.Change(c.getName(), ActivityChanges.rupees(dueBefore.get(c.getId())),
                    ActivityChanges.rupees(after)));
        }
        setDues(dueAfter);
        // A customer holding an advance (money of a bill moved, deleted or cancelled) pays their new dues from it.
        for (Map.Entry<Long, BigDecimal> e : addedTo.entrySet()) {
            if (dueBefore.get(e.getKey()).signum() >= 0) continue;
            Customer c = customers.get(e.getKey());
            String used = customerPaymentShares.useAdvance(c);
            if (used != null) changes.add(new ActivityChanges.Change(c.getName() + ", from advance", null, used));
        }
        if (added > 0) {
            activity.record(shopId, ActivityAction.CUSTOMER_DUES_IMPORTED, "CUSTOMER",
                    updated.size() == 1 ? updated.get(0).id() : null,
                    added + (added == 1 ? " bill" : " bills") + " · " + updated.size()
                            + (updated.size() == 1 ? " customer" : " customers") + " · " + ActivityChanges.rupees(total)
                            + (already.isEmpty() ? "" : " · " + already.size() + " already there"),
                    changes);
        }
        fillOwn(shopId, request, customers);
        return new OpeningDuesImportResponse(added, total, updated, already);
    }

    /** The list page whose own columns Import Dues reads and saves. */
    private static final String CUSTOMERS = "customers";

    /**
     * The firm's own Customers columns from the saved lines onto their customers (owner, 22 Nov 2026), a
     * bill already there or not: a value that fits its column is saved, a later line's over an earlier one's
     * (the latest wins); a column no line has keeps the customer's own; a value that doesn't fit, or a key
     * that isn't one of the signed-in firm's columns, is dropped. Each customer changed gets an "edited"
     * entry in its history.
     */
    private void fillOwn(Long shopId, OpeningDuesImportRequest request, Map<Long, Customer> customers) {
        if (request.getLines().stream().allMatch(l -> l.getOwn() == null || l.getOwn().isEmpty())) return;
        List<ColumnDef> mine = firmColumns.mine(shopId, CUSTOMERS);
        if (mine.isEmpty()) return;
        Map<String, ColumnDef> byKey = new HashMap<>();
        for (ColumnDef c : mine) byKey.put(c.key(), c);
        Map<Long, Map<String, String>> readOf = new LinkedHashMap<>();
        for (OpeningDuesImportRequest.Line line : request.getLines()) {
            if (line.getOwn() == null) continue;
            line.getOwn().forEach((key, raw) -> {
                ColumnDef c = key == null ? null : byKey.get(key);
                String v = c == null || raw == null ? null : FirmColumnsService.normalize(c, raw.trim());
                if (v != null) readOf.computeIfAbsent(line.getCustomerId(), k -> new LinkedHashMap<>()).put(key, v);
            });
        }
        for (Map.Entry<Long, Map<String, String>> e : readOf.entrySet()) {
            Customer c = customers.get(e.getKey());
            String had = c.getExtra();
            String extra = firmColumns.fill(mine, had, e.getValue());
            if (Objects.equals(extra, had)) continue;
            jdbc.update("UPDATE customers SET extra = ? WHERE id = ? AND shop_id = ?", extra, c.getId(), shopId);
            List<ActivityChanges.Change> changes = ActivityChanges.diff(
                    new LinkedHashMap<>(firmColumns.named(shopId, CUSTOMERS, had)),
                    new LinkedHashMap<>(firmColumns.named(shopId, CUSTOMERS, extra)));
            if (!changes.isEmpty()) {
                activity.record(shopId, ActivityAction.CUSTOMER_EDITED, "CUSTOMER", c.getId(), c.getName(), changes);
            }
        }
    }

    /**
     * Each customer's new due (they're locked), in one statement: an entity with dynamic updates
     * (Customer) isn't batched, so through JPA each would take a round trip of its own.
     */
    private void setDues(Map<Long, BigDecimal> dueOf) {
        if (dueOf.isEmpty()) return;
        String values = String.join(", ", java.util.Collections.nCopies(dueOf.size(), "(CAST(? AS bigint), CAST(? AS numeric))"));
        jdbc.update("UPDATE customers c SET total_due = v.due FROM (VALUES " + values + ") AS v(id, due) WHERE c.id = v.id", ps -> {
            int at = 1;
            for (Map.Entry<Long, BigDecimal> e : dueOf.entrySet()) {
                ps.setLong(at++, e.getKey());
                ps.setBigDecimal(at++, e.getValue());
            }
        });
    }

    /**
     * New opening dues, saved in one statement (through JPA each would take a round trip of its own:
     * their ids are made by the database). Nothing reads them back in the same request.
     */
    private void insertAll(List<CustomerOpeningDue> dues) {
        MultiRowInsert.insert(jdbc, "customer_opening_dues", "shop_id, customer_id, reference, written_ref, bill_date,"
                + " amount, due_amount, source, created_by, created_at", dues, (ps, at, d) -> {
            ps.setLong(at++, d.getShop().getId());
            ps.setLong(at++, d.getCustomer().getId());
            ps.setString(at++, d.getReference());
            ps.setString(at++, d.getWrittenRef());
            if (d.getBillDate() != null) ps.setObject(at++, d.getBillDate()); else ps.setNull(at++, Types.DATE);
            ps.setBigDecimal(at++, d.getAmount());
            ps.setBigDecimal(at++, d.getDueAmount());
            ps.setString(at++, d.getSource().name());
            if (d.getCreatedBy() != null) ps.setLong(at++, d.getCreatedBy().getId()); else ps.setNull(at++, Types.BIGINT);
            ps.setObject(at++, d.getCreatedAt().atOffset(ZoneOffset.UTC));
            return at;
        });
    }

    /**
     * Opening dues already saved ("Already in Munim"). A line with a bill number takes the first one
     * of the same customer, however many lines took it before; one with none, the first untaken one
     * (each stands for one such line). Either:
     * <ul>
     *   <li>with a bill number written on the paper: the same written number (case, spaces,
     *       punctuation and words like "Bill" ignored, {@link Names#refKey}), and the same date
     *       when both have one (an undated one taken for a dated line has that date from then on:
     *       two dates are two bills). The same amount first; else one with another amount, as a
     *       handwritten digit read another way the second time (१२,००० as 22,000) is still that
     *       bill (30 Oct 2026), and adding it again would count it twice;</li>
     *   <li>with none: none written either, the same amount, and the same date, or both undated.</li>
     * </ul>
     * Munim's own numbers (OD-…) never count: a line from a photo can't carry one.
     */
    private static final class Pool {
        private final List<CustomerOpeningDue> dues;
        private final Set<CustomerOpeningDue> taken = Collections.newSetFromMap(new IdentityHashMap<>());
        /** The date an undated numbered one was taken for: it's that day's bill from then on, not any day's. */
        private final Map<CustomerOpeningDue, LocalDate> takenFor = new IdentityHashMap<>();

        Pool(List<CustomerOpeningDue> existing) {
            dues = new ArrayList<>(existing);
        }

        /** The opening due this line repeats (now taken), or null when it's a new one. */
        CustomerOpeningDue take(Long customerId, String writtenRef, LocalDate date, BigDecimal amount) {
            String ref = Names.refKey(writtenRef);
            CustomerOpeningDue otherAmount = null;
            for (CustomerOpeningDue d : dues) {
                // A numbered bill is that bill however often it's seen (overlapping photos, a retried
                // save): only a line with no number takes one for itself.
                if ((ref.isEmpty() && taken.contains(d)) || !d.getCustomer().getId().equals(customerId)) continue;
                if (!Names.refKey(d.getWrittenRef()).equals(ref)) continue;
                boolean sameAmount = d.getAmount().compareTo(amount) == 0;
                LocalDate known = d.getBillDate() != null ? d.getBillDate() : takenFor.get(d);
                if (ref.isEmpty()) {
                    if (!sameAmount || !Objects.equals(d.getBillDate(), date)) continue;
                } else if (known != null && date != null && !known.equals(date)) {
                    continue;
                } else if (!sameAmount) {
                    if (otherAmount == null) otherAmount = d;
                    continue;
                }
                return take(d, date);
            }
            return otherAmount == null ? null : take(otherAmount, date);
        }

        private CustomerOpeningDue take(CustomerOpeningDue d, LocalDate date) {
            taken.add(d);
            if (d.getBillDate() == null && date != null) takenFor.putIfAbsent(d, date);
            return d;
        }

        /** One just added: a repeat of it later in the same import takes it. */
        void add(CustomerOpeningDue d) {
            dues.add(d);
        }
    }

    // ═══════════════════════════════════════════════════════════════ Adding one by hand

    /**
     * Add Due on the Customers page (owner, 25 Nov 2026): one due the customer owed from before Munim,
     * typed in. Saved as an opening due, as a typed line of Import Dues is: numbered by its date (none:
     * today), counted as the oldest when it has no date, and the customer's due goes up by it. A bill
     * number already saved for this customer (Import Dues' rule: the same number, and the same date
     * when both have one) is refused, naming the one there, so the same paper bill isn't counted
     * twice; with no number, every add is a new due. A customer holding an advance pays it from that.
     * One import or add at a time per firm (the numbers), and the customer is locked, as payments lock it.
     */
    @Transactional
    public OpeningDueResponse add(Long shopId, Long userId, Long customerId, OpeningDueAddRequest request) {
        advisoryLocks.lock("opening-dues-import:" + shopId);
        Customer customer = lockCustomer(shopId, customerId);
        BigDecimal amount = request.getAmount().setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0) throw new BadRequestException("The amount must be more than 0");
        if (amount.compareTo(DuesPhotoReader.MAX_AMOUNT) > 0) {
            throw new BadRequestException(ActivityChanges.rupees(amount) + " is more than Rs 10 crore. Check the amount.");
        }
        LocalDate today = LocalDate.now(OpenDues.zone());
        LocalDate date = request.getBillDate();
        if (date != null && date.isAfter(today)) {
            throw new BadRequestException("The date " + ActivityChanges.day(date) + " is in the future");
        }
        if (date != null && date.isBefore(EARLIEST)) {
            throw new BadRequestException("The date " + ActivityChanges.day(date) + " is too old");
        }
        String written = written(request.getWrittenRef());
        if (written != null) {
            CustomerOpeningDue there = new Pool(openingDueRepository.findByCustomerIdIn(Set.of(customer.getId())))
                    .take(customer.getId(), written, date, amount);
            if (there != null) {
                throw new BadRequestException("Bill no. " + written + " is already added for " + customer.getName()
                        + (there.getReference() != null ? " as " + there.getReference() : "")
                        + " (" + ActivityChanges.rupees(there.getAmount()) + "). Edit it in Bill History.");
            }
        }

        LocalDate day = date != null ? date : today;
        String number = numbers.generate(shopId, new java.util.TreeMap<>(Map.of(day, 1))).get(day).get(0);
        CustomerOpeningDue due = openingDueRepository.save(CustomerOpeningDue.builder()
                .shop(shopRepository.getReferenceById(shopId)).customer(customer)
                .reference(number).writtenRef(written).billDate(date)
                .amount(amount).dueAmount(amount)
                .source(CustomerOpeningDue.Source.TYPED)
                .createdBy(userRepository.findById(userId).orElseThrow())
                .build());

        BigDecimal before = customer.getTotalDue();
        customer.setTotalDue(before.add(amount));
        customerRepository.save(customer);
        List<ActivityChanges.Change> changes = new ArrayList<>(ActivityChanges.created(ActivityChanges.openingDue(due)));
        changes.add(new ActivityChanges.Change("Customer's total due", ActivityChanges.rupees(before),
                ActivityChanges.rupees(customer.getTotalDue())));
        // A customer holding an advance (money of a bill moved, deleted or cancelled) pays the new due from it.
        String used = before.signum() < 0 ? customerPaymentShares.useAdvance(customer) : null;
        if (used != null) changes.add(new ActivityChanges.Change("From advance", null, used));
        activity.record(shopId, ActivityAction.OPENING_DUE_ADDED, "CUSTOMER", customer.getId(), line(due, customer), changes);
        return toResponse(due);
    }

    // ═══════════════════════════════════════════════════════════════ Correcting one

    /**
     * Corrects an opening due that was read or typed wrong (Owner and Manager: DUES_CORRECT): its
     * date (or none) and its amount. Its number stays (Munim's, given when it was saved), and so
     * does the number written on the paper. The amount can't go below what payments have
     * already paid on it. What's still due on it and the customer's due move by the difference, so
     * lowering it to exactly what's paid clears it. Lump sums, the Record Payment list and the Dues
     * report read the new date and amount from it. The customer is locked first, as payments and
     * imports lock it. Saving with nothing changed logs nothing.
     */
    @Transactional
    public OpeningDueResponse update(Long shopId, Long customerId, Long id, OpeningDueRequest request) {
        Customer customer = lockCustomer(shopId, customerId);
        CustomerOpeningDue due = findDue(shopId, customerId, id);
        BigDecimal amount = request.getAmount().setScale(2, RoundingMode.HALF_UP);
        if (amount.signum() <= 0) throw new BadRequestException("The amount must be more than 0");
        if (amount.compareTo(DuesPhotoReader.MAX_AMOUNT) > 0) {
            throw new BadRequestException(ActivityChanges.rupees(amount) + " is more than Rs 10 crore. Check the amount.");
        }
        BigDecimal paid = due.getAmount().subtract(due.getDueAmount());
        if (amount.compareTo(paid) < 0) {
            throw new BadRequestException(ActivityChanges.rupees(paid) + " is already paid on it, so the amount can't be less.");
        }
        LocalDate date = request.getBillDate();
        LocalDate today = LocalDate.now(OpenDues.zone());
        if (date != null && date.isAfter(today)) {
            throw new BadRequestException("The date " + ActivityChanges.day(date) + " is in the future");
        }
        if (date != null && date.isBefore(EARLIEST)) {
            throw new BadRequestException("The date " + ActivityChanges.day(date) + " is too old");
        }

        Map<String, String> before = ActivityChanges.openingDue(due);
        String totalBefore = ActivityChanges.rupees(customer.getTotalDue());
        BigDecimal difference = amount.subtract(due.getAmount());
        due.setBillDate(date);
        due.setAmount(amount);
        due.setDueAmount(amount.subtract(paid));
        List<ActivityChanges.Change> changes = new ArrayList<>(ActivityChanges.diff(before, ActivityChanges.openingDue(due)));
        if (changes.isEmpty()) return toResponse(due);
        openingDueRepository.save(due);
        if (difference.signum() != 0) {
            boolean advanceHeld = customer.getTotalDue().signum() < 0;
            customer.setTotalDue(customer.getTotalDue().add(difference));
            customerRepository.save(customer);
            changes.add(new ActivityChanges.Change("Customer's total due", totalBefore,
                    ActivityChanges.rupees(customer.getTotalDue())));
            // Raised for a customer holding an advance (money of a bill moved, deleted or cancelled): paid from it.
            String used = advanceHeld && difference.signum() > 0 ? customerPaymentShares.useAdvance(customer) : null;
            if (used != null) changes.add(new ActivityChanges.Change("From advance", null, used));
        }
        activity.record(shopId, ActivityAction.OPENING_DUE_EDITED, "CUSTOMER", customer.getId(), line(due, customer), changes);
        return toResponse(due);
    }

    /**
     * Deletes an opening due that shouldn't be there (Owner and Manager: DUES_CORRECT); the
     * customer's due goes down by its amount. One with anything paid on it is refused: the payments
     * would be left pointing at nothing, so its amount is edited instead. The log keeps all of it.
     */
    @Transactional
    public void delete(Long shopId, Long customerId, Long id) {
        Customer customer = lockCustomer(shopId, customerId);
        CustomerOpeningDue due = findDue(shopId, customerId, id);
        BigDecimal paid = due.getAmount().subtract(due.getDueAmount());
        if (paid.signum() > 0 || openingDuePaymentRepository.existsByOpeningDueId(due.getId())) {
            throw new BadRequestException((paid.signum() > 0 ? ActivityChanges.rupees(paid) + " is already paid on it"
                    : "A payment is recorded on it") + ", so it can't be deleted. Edit the amount instead.");
        }
        String totalBefore = ActivityChanges.rupees(customer.getTotalDue());
        customer.setTotalDue(customer.getTotalDue().subtract(due.getDueAmount()));
        customerRepository.save(customer);
        List<ActivityChanges.Change> changes = new ArrayList<>(ActivityChanges.deleted(ActivityChanges.openingDue(due)));
        changes.add(new ActivityChanges.Change("Customer's total due", totalBefore, ActivityChanges.rupees(customer.getTotalDue())));
        activity.record(shopId, ActivityAction.OPENING_DUE_DELETED, "CUSTOMER", customer.getId(), line(due, customer), changes);
        openingDueRepository.delete(due);
    }

    private Customer lockCustomer(Long shopId, Long customerId) {
        return customerRepository.findByIdAndShopIdForUpdate(customerId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
    }

    private CustomerOpeningDue findDue(Long shopId, Long customerId, Long id) {
        return openingDueRepository.findForUpdate(id, customerId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Opening due not found"));
    }

    /**
     * "No. OD-02-09-26-0001, 2 Sep 2026 · Sharma Kirana": the opening due, then whose it is. The
     * customer's Changes list shows the part before " · ".
     */
    private static String line(CustomerOpeningDue d, Customer c) {
        return (d.getReference() != null ? "No. " + d.getReference() : "No number") + ", "
                + (d.getBillDate() != null ? ActivityChanges.day(d.getBillDate()) : "no date") + " · " + c.getName();
    }

    // ═══════════════════════════════════════════════════════════════ Reading what's saved

    /** A customer's opening dues, oldest first, cleared ones too (Bill History on the Customers page). */
    @Transactional(readOnly = true)
    public List<OpeningDueResponse> list(Long shopId, Long customerId) {
        findCustomer(shopId, customerId);
        return openingDueRepository.findByCustomerOldestFirst(customerId).stream()
                .map(OpeningDueService::toResponse)
                .toList();
    }

    private static OpeningDueResponse toResponse(CustomerOpeningDue d) {
        return new OpeningDueResponse(d.getId(), d.getReference(), d.getWrittenRef(),
                d.getBillDate() != null ? d.getBillDate().toString() : null, d.getAmount(), d.getDueAmount(),
                d.getSource().name(), d.getCreatedBy() != null ? d.getCreatedBy().getName() : null,
                d.getCreatedAt().toString());
    }

    /** What the customer still owes on, bills and opening dues, in the order a lump sum clears them. */
    @Transactional(readOnly = true)
    public List<OpenDueResponse> openDues(Long shopId, Long customerId) {
        findCustomer(shopId, customerId);
        List<Bill> bills = entityManager.createQuery("SELECT b FROM Bill b WHERE b.customer.id = :c"
                        + " AND b.status = com.server.model.Bill.BillStatus.ACTIVE AND b.dueAmount > 0", Bill.class)
                .setParameter("c", customerId).getResultList();
        List<CustomerOpeningDue> dues = openingDueRepository.findByCustomerOldestFirst(customerId);
        return OpenDues.queue(bills, dues).stream()
                .map(i -> new OpenDueResponse(i.kind(), i.id(), i.reference(),
                        i.date() != null ? i.date().toString() : null, i.amount(), i.due()))
                .toList();
    }

    private Customer findCustomer(Long shopId, Long id) {
        return customerRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Customer not found"));
    }

    /**
     * A bill number written on the paper, as kept: spaces collapsed, Hindi digits as 0-9; null for
     * none, or for one with no letter or digit in it ("-").
     */
    private static String written(String v) {
        if (v == null) return null;
        String t = Names.asciiDigits(v.trim().replaceAll("\\s+", " "));
        return Names.refKey(t).isEmpty() ? null : t;
    }
}
