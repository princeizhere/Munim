package com.server.service;

import com.server.exception.BadRequestException;
import com.server.model.Bill;
import com.server.model.BillItem;
import com.server.model.BillLoad;
import com.server.model.User;
import com.server.model.Warehouse;
import com.server.repository.BillLoadRepository;
import com.server.util.BusinessZone;
import com.server.util.MultiRowInsert;
import com.server.util.Quantities;
import com.server.util.Units;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A bill's loads: the record of which godown each part of a line's goods went out from, kept by
 * billing for its stock (the Loading &amp; Delivery page that also made them is not in this build):
 * the lines an edit has to keep, and the godown each part went out from, for cancelling, deleting and
 * returns. It changes no bill itself, so BillService and SaleReturnService can use it.
 * <p>
 * For each line: quantity − returned = what's still loaded (each load from its own godown) + what's
 * left to load, which went out of the line's own godown when the bill was saved ({@link #godownOf}:
 * since 30 Oct 2026 each line keeps its godown; older lines took the bill's).
 * <p>
 * Packed at the shop (30 Oct 2026): a line ticked so takes its stock from the firm's Shop and is
 * loaded at billing, by whoever saves the bill ({@link #loadAtShop}). Those loads (from the Shop, onto
 * no vehicle, not delivered) are the bill's own: an edit keeps them in step with the line
 * ({@link #packedIds}, {@link #keepPackedInStep}); any other load follows the rules below.
 */
@Component
@RequiredArgsConstructor
public class BillLoads {

    /** data.sql writes this marker the first time the server starts with Loading &amp; Delivery. */
    static final String MARKER = "delivery_tracking";

    private final BillLoadRepository repository;
    private final JdbcTemplate jdbc;

    /** Read once: the marker never changes. */
    private volatile Instant trackedFrom;

    /** Part of a line's goods and the godown it went out from (null for a typed-in line). */
    public record Part(Warehouse warehouse, BigDecimal quantity) {}

    /**
     * Bills made from this moment on are delivered through the page: the start of the day Loading
     * &amp; Delivery went live (in the business's time zone). Older bills count as delivered.
     */
    public Instant trackedFrom() {
        Instant from = trackedFrom;
        if (from != null) return from;
        List<Timestamp> at = jdbc.queryForList("SELECT done_at FROM app_migrations WHERE name = ?", Timestamp.class, MARKER);
        // Not written yet (data.sql didn't run): from today, and read again next time.
        if (at.isEmpty()) return startOfDay(Instant.now());
        from = startOfDay(at.get(0).toInstant());
        trackedFrom = from;
        return from;
    }

    private static Instant startOfDay(Instant at) {
        return at.atZone(BusinessZone.ZONE).toLocalDate().atStartOfDay(BusinessZone.ZONE).toInstant();
    }

    /** Whether the bill is delivered through the page: active, for a named customer (never walk-in), made since {@link #trackedFrom}. */
    public boolean tracked(Bill bill) {
        return bill.getStatus() == Bill.BillStatus.ACTIVE && bill.getCustomer() != null
                && bill.getCreatedAt() != null && !bill.getCreatedAt().isBefore(trackedFrom());
    }

    /** The bill's loads, oldest first. */
    public List<BillLoad> of(Bill bill) {
        return repository.findByBillIdOrderByLoadedAtAscIdAsc(bill.getId());
    }

    /** The loads of these bills, by bill id, oldest first. */
    public Map<Long, List<BillLoad>> of(Collection<Long> billIds) {
        Map<Long, List<BillLoad>> out = new LinkedHashMap<>();
        if (billIds.isEmpty()) return out;
        for (BillLoad l : repository.findByBillIdInOrderByLoadedAtAscIdAsc(billIds)) {
            out.computeIfAbsent(l.getBill().getId(), k -> new ArrayList<>()).add(l);
        }
        return out;
    }

    /**
     * Where the line's goods went out from at billing, and what's left to load of it sits: its own
     * godown, else (a line saved before lines kept one) the bill's. A typed-in line has no stock.
     */
    public static Warehouse godownOf(BillItem item, Warehouse billGodown) {
        return item.getWarehouse() != null ? item.getWarehouse() : billGodown;
    }

    /** Units of this line still loaded (on a vehicle or delivered), less anything given back. */
    public static BigDecimal loaded(BillItem item, List<BillLoad> loads) {
        BigDecimal sum = BigDecimal.ZERO;
        for (BillLoad l : loads) if (sameLine(l, item)) sum = sum.add(l.net());
        return sum;
    }

    /** Units of this line left to load: quantity − returned − loaded. */
    public static BigDecimal leftToLoad(BillItem item, List<BillLoad> loads) {
        return item.remainingQuantity().subtract(loaded(item, loads)).max(BigDecimal.ZERO);
    }

    private static boolean sameLine(BillLoad l, BillItem item) {
        return l.getBillItem() == item || Objects.equals(l.getBillItem().getId(), item.getId());
    }

    // ------------------------------------------------------------------- shown

    /** "2 bag Atta": a load's quantity, unit and item, for messages and the activity log. */
    public static String what(BillItem item, BigDecimal quantity) {
        return Units.withQuantity(quantity, item.getUnit()) + " " + item.getProductName();
    }

    // ------------------------------------------------------------------- edits

    /**
     * A bill edit's new lines, with each loaded line kept as the same row (its loads point at it),
     * given the new line's product, quantity, price and godown (null: picked after this). A loaded line
     * has to stay on the bill, at least as much as is loaded; otherwise the edit is refused. A new line
     * is the loaded one when it has the same product (a typed-in line: the same name), packed at the
     * shop or not as it was first, then the same price.
     * <p>
     * Loads in {@code packed} (the line's goods packed at the shop: {@link #packedIds}) don't hold the
     * line: the edit may lower or untick it, and {@link #keepPackedInStep} then takes them off. A line
     * that goes, with nothing but those, takes them with it (deleted here, before its row goes, and
     * taken out of {@code loads}: the bill's loads, read once by the edit and kept up to date).
     */
    public List<BillItem> keepLoadedLines(Bill bill, List<BillItem> newItems, Set<Long> packed, List<BillLoad> loads) {
        if (loads.isEmpty()) return newItems;
        // Loaded per line, and how much of it holds the line (an edit is refused once the bill has
        // returns, so nothing is given back yet).
        Map<BillItem, BigDecimal> loaded = new IdentityHashMap<>();
        Map<BillItem, BigDecimal> held = new IdentityHashMap<>();
        Map<BillItem, List<BillLoad>> packedOn = new IdentityHashMap<>();
        List<BillItem> order = new ArrayList<>();
        for (BillLoad l : loads) {
            BillItem item = bill.getItems().stream().filter(i -> sameLine(l, i)).findFirst().orElse(l.getBillItem());
            if (l.net().signum() <= 0) continue;
            if (!loaded.containsKey(item)) order.add(item);
            loaded.merge(item, l.net(), BigDecimal::add);
            if (packed.contains(l.getId())) {
                packedOn.computeIfAbsent(item, k -> new ArrayList<>()).add(l);
            } else {
                held.merge(item, l.net(), BigDecimal::add);
            }
        }
        List<BillItem> out = new ArrayList<>(newItems);
        Set<Integer> taken = new HashSet<>();
        List<BillLoad> gone = new ArrayList<>();
        for (BillItem old : order) {
            BigDecimal qty = held.getOrDefault(old, BigDecimal.ZERO);
            int at = match(old, out, taken);
            if (at < 0) {
                if (qty.signum() > 0) {
                    throw new BadRequestException(what(old, qty) + " has been loaded for delivery, so it can't be taken off"
                            + " the bill. Unload it on Loading & Delivery first.");
                }
                gone.addAll(packedOn.getOrDefault(old, List.of()));   // packed at the shop: goes with the line
                continue;
            }
            BillItem line = out.get(at);
            if (line.getQuantity().compareTo(qty) < 0) {
                throw new BadRequestException(what(old, qty) + " has been loaded for delivery, so the bill needs at least "
                        + Units.withQuantity(qty, old.getUnit()) + " of it. Unload some on Loading & Delivery first.");
            }
            old.setProduct(line.getProduct());
            old.setProductName(line.getProductName());
            old.setQuantity(line.getQuantity());
            old.setUnit(line.getUnit());
            old.setUnitPrice(line.getUnitPrice());
            old.setTotalPrice(line.getTotalPrice());
            old.setCostPrice(line.getCostPrice());
            old.setWarehouse(line.getWarehouse());
            out.set(at, old);
            taken.add(at);
        }
        if (!gone.isEmpty()) {
            repository.deleteAll(gone);
            repository.flush();
            loads.removeAll(gone);
        }
        return out;
    }

    /**
     * The new line that is {@code old}: same product (or typed-in name), packed at the shop or not as
     * {@code old} was first, then the same price; -1 if none.
     */
    private static int match(BillItem old, List<BillItem> lines, Set<Integer> taken) {
        int best = -1, bestScore = -1;
        boolean oldShop = StockService.isShop(old.getWarehouse());
        for (int i = 0; i < lines.size(); i++) {
            if (taken.contains(i)) continue;
            BillItem line = lines.get(i);
            boolean same = old.getProduct() != null
                    ? line.getProduct() != null && Objects.equals(line.getProduct().getId(), old.getProduct().getId())
                    : line.getProduct() == null && line.getProductName().equalsIgnoreCase(old.getProductName());
            // A load of boxes stays on a box line of the same box, a load of pieces on a piece line.
            if (!same || line.inPacks() != old.inPacks()
                    || (old.inPacks() && line.getPackSize().compareTo(old.getPackSize()) != 0)) continue;
            int score = (StockService.isShop(line.getWarehouse()) == oldShop ? 2 : 0)
                    + (line.getUnitPrice() != null && old.getUnitPrice() != null
                       && line.getUnitPrice().compareTo(old.getUnitPrice()) == 0 ? 1 : 0);
            if (score > bestScore) {
                best = i;
                bestScore = score;
            }
        }
        return best;
    }

    // ------------------------------------------------------------- packed at shop

    /**
     * Whether a load is the line's goods packed at the shop: the line's stock came out of the Shop,
     * and so did the load's, onto no vehicle, not delivered yet. Billing makes these; an edit keeps
     * them in step with the line. Anything else loaded is the Loading &amp; Delivery page's.
     */
    private static boolean packed(BillLoad l, BillItem line) {
        return StockService.isShop(line.getWarehouse()) && StockService.isShop(l.getWarehouse())
                && l.getVehicle() == null && !l.isDelivered() && l.net().signum() > 0;
    }

    /** The ids of the bill's loads that are its lines' goods packed at the shop (read before an edit changes them). */
    public static Set<Long> packedIds(Bill bill, List<BillLoad> loads) {
        Set<Long> ids = new HashSet<>();
        for (BillLoad l : loads) {
            BillItem line = bill.getItems().stream().filter(i -> sameLine(l, i)).findFirst().orElse(l.getBillItem());
            if (packed(l, line)) ids.add(l.getId());
        }
        return ids;
    }

    /**
     * Loads the lines packed at the shop (taken out of the Shop at billing), all of each, by
     * {@code user} now, onto no vehicle: what's ticked is loaded the moment the bill is saved. Only for
     * a bill delivered through the page ({@link #tracked}); none for a walk-in bill.
     */
    public List<BillLoad> loadAtShop(Bill bill, Map<BillItem, BigDecimal> lines, User user) {
        if (!tracked(bill) || lines.isEmpty()) return List.of();
        Instant now = Instant.now();
        List<BillLoad> made = new ArrayList<>();
        lines.forEach((item, qty) -> {
            if (qty.signum() <= 0) return;
            made.add(BillLoad.builder().shop(bill.getShop()).bill(bill).billItem(item).warehouse(item.getWarehouse())
                    .quantity(qty).loadedBy(user).loadedAt(now).build());
        });
        return insert(made);
    }

    /**
     * Saves new loads in one statement (through JPA each would take a round trip of its own: their
     * ids are made by the database) and reads them back, in the order given (rows of one INSERT get
     * their ids in the order they're listed).
     */
    public List<BillLoad> insert(Collection<BillLoad> made) {
        if (made.isEmpty()) return List.of();
        List<Long> ids = MultiRowInsert.insertReturning(jdbc, "bill_loads", "shop_id, bill_id, bill_item_id, warehouse_id,"
                + " quantity, returned_quantity, vehicle, loaded_by, loaded_at, client_request_id", List.copyOf(made), (ps, at, l) -> {
            ps.setLong(at++, l.getShop().getId());
            ps.setLong(at++, l.getBill().getId());
            ps.setLong(at++, l.getBillItem().getId());
            if (l.getWarehouse() != null) ps.setLong(at++, l.getWarehouse().getId()); else ps.setNull(at++, Types.BIGINT);
            ps.setBigDecimal(at++, l.getQuantity());
            ps.setBigDecimal(at++, Quantities.orZero(l.getReturnedQuantity()));
            ps.setString(at++, l.getVehicle());
            ps.setLong(at++, l.getLoadedBy().getId());
            ps.setObject(at++, l.getLoadedAt().atOffset(ZoneOffset.UTC));
            ps.setString(at++, l.getClientRequestId());
            return at;
        }, "id", (rs, n) -> rs.getLong(1));
        return repository.findAllById(ids).stream().sorted(Comparator.comparing(BillLoad::getId)).toList();
    }

    /** What a bill edit did to the goods packed at the shop: loaded now, and taken off (each line and how much). */
    public record PackedChange(Map<BillItem, BigDecimal> loaded, Map<BillItem, BigDecimal> takenOff) {
        public boolean isEmpty() {
            return loaded.isEmpty() && takenOff.isEmpty();
        }
    }

    /**
     * After a bill edit (its lines saved): each line's goods packed at the shop ({@code packed}, read
     * before the edit) in step with the line. Only what the edit adds to the lines packed at the shop
     * is loaded now, by {@code user}: per product, what they come to beyond {@code packedBefore} (what
     * they came to before the edit). Goods unloaded on Loading &amp; Delivery stay unloaded. A line
     * never holds more than it has room for, less what other loads hold: more is taken off its newest
     * such loads. A line no longer packed at the shop has them taken off (its stock goes back to the
     * Shop and out of its godown with the edit's stock moves), and so does a bill no longer delivered
     * through the page (made a walk-in bill). {@code loads} (the bill's loads, as {@link #keepLoadedLines}
     * left them) is kept up to date: loads taken off go, loads made now are added.
     */
    public PackedChange keepPackedInStep(Bill bill, Set<Long> packed, Map<Long, BigDecimal> packedBefore, User user,
                                         List<BillLoad> loads) {
        boolean tracked = tracked(bill);
        Map<BillItem, BigDecimal> more = new LinkedHashMap<>(), less = new LinkedHashMap<>();
        List<BillLoad> changed = new ArrayList<>(), gone = new ArrayList<>(), made = new ArrayList<>();
        Instant now = Instant.now();
        // Per product: what the edit added to the lines packed at the shop (negative: it took some off), in
        // pieces, so a product's box line and piece line add up ({@code packedBefore} is in pieces too).
        Map<Long, BigDecimal> added = new java.util.HashMap<>();
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() != null && StockService.isShop(item.getWarehouse())) {
                added.merge(item.getProduct().getId(), item.pieces(item.remainingQuantity()), BigDecimal::add);
            }
        }
        packedBefore.forEach((productId, quantity) -> added.merge(productId, quantity.negate(), BigDecimal::add));
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() == null) continue;
            List<BillLoad> mine = new ArrayList<>();
            BigDecimal others = BigDecimal.ZERO, current = BigDecimal.ZERO;
            for (BillLoad l : loads) {
                if (!sameLine(l, item) || l.net().signum() <= 0) continue;
                if (packed.contains(l.getId())) {
                    mine.add(l);
                    current = current.add(l.net());
                } else {
                    others = others.add(l.net());
                }
            }
            boolean atShop = StockService.isShop(item.getWarehouse());
            BigDecimal room = item.remainingQuantity().subtract(others).max(BigDecimal.ZERO);
            BigDecimal target = BigDecimal.ZERO;
            if (atShop && tracked) {
                Long productId = item.getProduct().getId();
                BigDecimal load = item.ofPieces(added.getOrDefault(productId, BigDecimal.ZERO).max(BigDecimal.ZERO))
                        .min(room.subtract(current).max(BigDecimal.ZERO));
                added.merge(productId, item.pieces(load).negate(), BigDecimal::add);
                target = current.add(load).min(room);
            }
            if (target.compareTo(current) > 0) {
                BigDecimal add = target.subtract(current);
                made.add(BillLoad.builder().shop(bill.getShop()).bill(bill).billItem(item).warehouse(item.getWarehouse())
                        .quantity(add).loadedBy(user).loadedAt(now).build());
                more.put(item, add);
            } else if (target.compareTo(current) < 0) {
                BigDecimal off = current.subtract(target);
                less.put(item, off);
                // The newest first.
                mine.sort(Comparator.comparing(BillLoad::getLoadedAt, Comparator.reverseOrder())
                        .thenComparing(BillLoad::getId, Comparator.nullsLast(Comparator.reverseOrder())));
                for (BillLoad l : mine) {
                    if (off.signum() <= 0) break;
                    BigDecimal take = l.net().min(off);
                    if (take.compareTo(l.getQuantity()) >= 0) {
                        gone.add(l);
                    } else {
                        l.setQuantity(l.getQuantity().subtract(take));
                        changed.add(l);
                    }
                    off = off.subtract(take);
                }
            }
        }
        if (!gone.isEmpty()) repository.deleteAll(gone);
        changed.addAll(made);
        if (!changed.isEmpty()) repository.saveAll(changed);
        repository.flush();
        loads.removeAll(gone);
        loads.addAll(made);
        return new PackedChange(more, less);
    }

    // ------------------------------------------------------------------- stock

    /**
     * Where each unit of the line not given back went out from, for cancelling, deleting or editing
     * the bill: each load's godown, and the line's own godown ({@code billGodown}: {@link #godownOf})
     * for what was never loaded.
     */
    public static List<Part> stillOut(BillItem item, Warehouse billGodown, List<BillLoad> loads) {
        List<Part> parts = new ArrayList<>();
        BigDecimal onLoads = BigDecimal.ZERO;
        for (BillLoad l : loads) {
            if (!sameLine(l, item) || l.net().signum() <= 0) continue;
            parts.add(new Part(l.getWarehouse() != null ? l.getWarehouse() : billGodown, l.net()));
            onLoads = onLoads.add(l.net());
        }
        BigDecimal notLoaded = item.remainingQuantity().subtract(onLoads);
        if (notLoaded.signum() > 0) parts.add(0, new Part(billGodown, notLoaded));
        return merged(parts);
    }

    /**
     * {@code quantity} of the line came back (a sale return; the line's returned quantity already
     * counts it): where it goes back to. What was never loaded is taken first, back into the line's
     * own godown ({@code billGodown}: {@link #godownOf}); anything more comes off the line's loads, delivered ones first and the newest first,
     * each back into the godown it went out from. Those loads record it ({@code returnedQuantity}),
     * so what's left to load never goes below zero.
     */
    public List<Part> takeBack(BillItem item, BigDecimal quantity, Warehouse billGodown, List<BillLoad> loads) {
        List<BillLoad> mine = loads.stream().filter(l -> sameLine(l, item) && l.net().signum() > 0)
                .sorted(Comparator.comparing(BillLoad::isDelivered).reversed()
                        .thenComparing(BillLoad::getLoadedAt, Comparator.reverseOrder())
                        .thenComparing(BillLoad::getId, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        BigDecimal onLoads = mine.stream().map(BillLoad::net).reduce(BigDecimal.ZERO, BigDecimal::add);
        // Negative once the return reaches past what was never loaded: that much comes off the loads.
        BigDecimal notLoaded = item.remainingQuantity().subtract(onLoads);
        BigDecimal fromLoads = notLoaded.signum() < 0 ? notLoaded.negate().min(quantity) : BigDecimal.ZERO;
        List<Part> parts = new ArrayList<>();
        if (quantity.compareTo(fromLoads) > 0) parts.add(new Part(billGodown, quantity.subtract(fromLoads)));
        for (BillLoad l : mine) {
            if (fromLoads.signum() <= 0) break;
            BigDecimal take = l.net().min(fromLoads);
            l.setReturnedQuantity(Quantities.orZero(l.getReturnedQuantity()).add(take));
            repository.save(l);
            parts.add(new Part(l.getWarehouse() != null ? l.getWarehouse() : billGodown, take));
            fromLoads = fromLoads.subtract(take);
        }
        return merged(parts);
    }

    /** Removes the bill's loads (it's being deleted; its stock was put back first). */
    public void deleteFor(Bill bill) {
        repository.deleteAll(of(bill));
        repository.flush();
    }

    /** Parts in the same godown added together, in the order first met. */
    private static List<Part> merged(List<Part> parts) {
        Map<Long, Part> byGodown = new LinkedHashMap<>();
        for (Part p : parts) {
            Long key = p.warehouse() != null ? p.warehouse().getId() : null;
            Part had = byGodown.get(key);
            byGodown.put(key, had == null ? p : new Part(had.warehouse(), had.quantity().add(p.quantity())));
        }
        return new ArrayList<>(byGodown.values());
    }
}
