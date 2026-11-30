package com.server.service;

import com.server.exception.BadRequestException;
import com.server.exception.InsufficientStockException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.MultiRowInsert;
import com.server.util.Quantities;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The single place stock changes. Every movement happens in a warehouse: the
 * warehouse's row is locked and updated, the product's total ({@code stockQuantity},
 * always the sum over its warehouses) moves by the same amount, and a stock-history
 * entry records the warehouse with that warehouse's before/after quantity.
 * <p>
 * Callers lock the product rows first ({@link #lockProducts}) and then call here, so locks are
 * always taken product → warehouse row. A save holds the stock of its products ({@link #hold}),
 * moves it ({@link #move}) and writes it ({@link #save}): a few statements whatever its lines.
 */
@Service
@RequiredArgsConstructor
public class StockService {

    private final WarehouseRepository warehouseRepository;
    private final WarehouseStockRepository warehouseStockRepository;
    private final ProductRepository productRepository;
    private final ShopRepository shopRepository;
    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    /** The given active warehouse of the shop, or the shop's default when {@code warehouseId} is null. */
    @Transactional
    public Warehouse resolve(Long shopId, Long warehouseId) {
        if (warehouseId == null) return defaultWarehouse(shopId);
        Warehouse w = warehouseRepository.findByIdAndShopId(warehouseId, shopId)
                .orElseThrow(() -> new BadRequestException("Warehouse not found"));
        if (!Boolean.TRUE.equals(w.getActive())) {
            throw new BadRequestException("Warehouse '" + w.getName() + "' is inactive");
        }
        return w;
    }

    /** Warehouse a past document used, falling back to the default for pre-warehouse records. */
    @Transactional
    public Warehouse orDefault(Warehouse w, Long shopId) {
        return w != null ? w : defaultWarehouse(shopId);
    }

    /**
     * The shop's default warehouse. A new firm starts with its Shop alone, and the Shop is its default
     * (owner, 4 Nov 2026: a small shop has no godown, or keeps its stock in the shop): its stock is kept
     * and billed there, and godowns are added in Settings. Creation happens under a lock on the shop
     * row and re-checks first, so requests arriving together for a brand-new shop all get the same one.
     */
    @Transactional
    public Warehouse defaultWarehouse(Long shopId) {
        return warehouseRepository.findFirstByShopIdAndIsDefaultTrue(shopId).orElseGet(() -> {
            Shop shop = shopRepository.findByIdForUpdate(shopId)
                    .orElseThrow(() -> new ResourceNotFoundException("Shop not found"));
            return warehouseRepository.findFirstByShopIdAndIsDefaultTrue(shopId).orElseGet(() -> {
                Warehouse counter = warehouseRepository.findFirstByShopIdAndIsShopTrue(shopId).orElseGet(() -> createShop(shop));
                counter.setIsDefault(true);
                return warehouseRepository.save(counter);
            });
        });
    }

    /** The name the firm's Shop is given. */
    public static final String SHOP_NAME = "Shop";

    /** Whether this is the firm's Shop (the counter's loose stock); false for null. */
    public static boolean isShop(Warehouse w) {
        return w != null && Boolean.TRUE.equals(w.getIsShop());
    }

    /**
     * The firm's Shop: the loose stock at the counter, which bill lines ticked "packed at shop" take
     * their stock from. data.sql makes one for every firm, and {@link #defaultWarehouse} for a new
     * one; any firm still without one gets it here, under the shop row lock and re-checked first
     * (as the default godown is made). Write paths only: it may INSERT.
     */
    @Transactional
    public Warehouse shopWarehouse(Long shopId) {
        return warehouseRepository.findFirstByShopIdAndIsShopTrue(shopId).orElseGet(() -> {
            Shop shop = shopRepository.findByIdForUpdate(shopId)
                    .orElseThrow(() -> new ResourceNotFoundException("Shop not found"));
            return warehouseRepository.findFirstByShopIdAndIsShopTrue(shopId).orElseGet(() -> createShop(shop));
        });
    }

    /** "Shop", or "Shop counter" when one of the firm's godowns is already called Shop. */
    private Warehouse createShop(Shop shop) {
        String name = warehouseRepository.existsByShopIdAndNameIgnoreCase(shop.getId(), SHOP_NAME) ? "Shop counter" : SHOP_NAME;
        return warehouseRepository.save(Warehouse.builder()
                .shop(shop).name(name).isDefault(false).isShop(true).active(true).build());
    }

    /**
     * Of the firm's warehouses (the default first, then by name), the godowns a bill line's stock can
     * be picked from: the active ones, never the Shop (BillService takes it when it is the default).
     */
    private static List<Warehouse> dispatch(List<Warehouse> all) {
        return all.stream().filter(w -> Boolean.TRUE.equals(w.getActive()) && !isShop(w)).toList();
    }

    /** What a bill needs of the firm's warehouses: its default godown, its Shop (null if none yet), and the godowns to pick from. */
    public record Godowns(Warehouse defaultGodown, Warehouse shop, List<Warehouse> dispatch) {}

    /**
     * The firm's {@link Godowns}, read in one query. A firm without a default godown yet gets one
     * ({@link #defaultWarehouse}), and they're read again.
     */
    @Transactional
    public Godowns godowns(Long shopId) {
        List<Warehouse> all = warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId);
        Warehouse def = all.stream().filter(w -> Boolean.TRUE.equals(w.getIsDefault())).findFirst().orElse(null);
        if (def == null) {
            def = defaultWarehouse(shopId);
            all = warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId);
        }
        return new Godowns(def, all.stream().filter(StockService::isShop).findFirst().orElse(null), dispatch(all));
    }

    /**
     * Locks these products' rows in id order, in one statement, so two requests touching the same
     * products wait for each other instead of deadlocking. Keyed by id; a deleted product, or one
     * that isn't this firm's, is left out and never locked (the caller refuses it, or has
     * nothing to move stock on). Callers lock the customer or supplier (and then its bill
     * or purchase) before this, never after.
     */
    @Transactional
    public Map<Long, Product> lockProducts(Long shopId, Collection<Long> productIds) {
        Map<Long, Product> locked = new HashMap<>();
        Set<Long> ids = new TreeSet<>(productIds.stream().filter(Objects::nonNull).toList());
        if (ids.isEmpty()) return locked;
        for (Product p : productRepository.lockAllByIdsAndShopId(ids, shopId)) locked.put(p.getId(), p);
        return locked;
    }

    /**
     * The stock of some products a save moves: every godown's row of each, locked and read in one
     * statement. Moves ({@link #move}) change the rows and the products' totals here, each checked
     * as it comes; {@link #save} then writes them all, with their history, in a few statements.
     */
    public static final class Stock {
        /** Product id → warehouse id → that product's row in that warehouse. */
        private final Map<Long, Map<Long, WarehouseStock>> rows = new HashMap<>();
        /** Warehouses already found in use (under a share lock) for stock going into them. */
        private final Set<Long> open = new HashSet<>();
        /** History of the moves made, not written yet. */
        private final List<Entry> pending = new ArrayList<>();

        /** How much of the product each godown holds, by warehouse id (godowns without a row are left out). */
        public Map<Long, BigDecimal> byWarehouse(Product product) {
            Map<Long, BigDecimal> out = new HashMap<>();
            rowsOf(product).forEach((warehouseId, row) -> out.put(warehouseId, Quantities.orZero(row.getQuantity())));
            return out;
        }

        /** Quantity of the product in the warehouse. */
        public BigDecimal available(Product product, Warehouse warehouse) {
            WarehouseStock row = rowsOf(product).get(warehouse.getId());
            return row != null ? Quantities.orZero(row.getQuantity()) : BigDecimal.ZERO;
        }

        private Map<Long, WarehouseStock> rowsOf(Product product) {
            Map<Long, WarehouseStock> mine = rows.get(product.getId());
            if (mine == null) throw new IllegalStateException("The stock of product " + product.getId() + " isn't held");
            return mine;
        }
    }

    /** One stock-history entry of a {@link Stock}, written by {@link #save}. */
    private record Entry(Long productId, Long warehouseId, StockHistory.ChangeType type, BigDecimal change,
                         BigDecimal before, BigDecimal after, String reason, Long referenceId, Long userId, Instant at) {}

    /**
     * The stock rows of these products (locked by the caller), every godown's, locked in product then
     * godown order and read in one statement. A product never moved since warehouses came in (or
     * made before opening stock was placed in one) gets all its stock placed in the default godown first.
     */
    @Transactional
    public Stock hold(Collection<Product> products) {
        Stock stock = new Stock();
        add(stock, products);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // A save that moves stock and never writes it is a mistake: refused, not left without history.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void beforeCommit(boolean readOnly) {
                    if (!stock.pending.isEmpty()) throw new IllegalStateException("Stock moves were never saved");
                }
            });
        }
        return stock;
    }

    private void add(Stock stock, Collection<Product> products) {
        Map<Long, Product> fresh = new TreeMap<>();
        for (Product p : products) {
            if (p != null && !stock.rows.containsKey(p.getId())) fresh.put(p.getId(), p);
        }
        if (fresh.isEmpty()) return;
        fresh.keySet().forEach(id -> stock.rows.put(id, new HashMap<>()));
        for (WarehouseStock row : warehouseStockRepository.lockByProductIds(fresh.keySet())) {
            stock.rows.get(row.getProduct().getId()).put(row.getWarehouse().getId(), row);
        }
        for (Product p : fresh.values()) {
            if (!stock.rows.get(p.getId()).isEmpty()) continue;
            WarehouseStock seed = warehouseStockRepository.save(WarehouseStock.builder()
                    .warehouse(defaultWarehouse(p.getShop().getId())).product(p)
                    .quantity(Quantities.orZero(p.getStockQuantity()))
                    .build());
            stock.rows.get(p.getId()).put(seed.getWarehouse().getId(), seed);
        }
    }

    /**
     * Change a product's stock in one warehouse by {@code delta}, in {@code stock} (written by
     * {@link #save}; a product not held yet is held first). Stock never goes into a deactivated
     * warehouse (a cancel, delete, edit, return or unload putting goods back into one is refused,
     * naming it): it would be stuck there. Checked under a share lock on the warehouse's row, which
     * deactivating it waits for (WarehouseService.setActive).
     *
     * @param enforce when true, a removal larger than what the warehouse holds is
     *                rejected with an "insufficient stock" error.
     */
    public void move(Stock stock, Product product, Warehouse warehouse, BigDecimal delta, StockHistory.ChangeType type,
                     String reason, Long referenceId, User user, boolean enforce) {
        if (delta.signum() == 0) return;
        if (delta.signum() > 0 && !stock.open.contains(warehouse.getId())) {
            if (!Boolean.TRUE.equals(warehouseRepository.isActiveForShare(warehouse.getId()))) {
                throw new BadRequestException("'" + warehouse.getName() + "' is deactivated, so " + product.getName()
                        + " can't go back into it. Activate it in Settings → Warehouses first, then try again.");
            }
            stock.open.add(warehouse.getId());
        }
        add(stock, List.of(product));
        Map<Long, WarehouseStock> mine = stock.rows.get(product.getId());
        WarehouseStock row = mine.get(warehouse.getId());
        if (row == null) {
            row = warehouseStockRepository.save(WarehouseStock.builder()
                    .warehouse(warehouse).product(product).quantity(BigDecimal.ZERO).build());
            mine.put(warehouse.getId(), row);
        }

        BigDecimal before = Quantities.orZero(row.getQuantity());
        BigDecimal after = before.add(delta);
        if (after.signum() < 0 && enforce) {
            throw new InsufficientStockException("Insufficient stock for " + product.getName() + " in "
                    + warehouse.getName() + ". Available: " + Quantities.format(before)
                    + ", Requested: " + Quantities.format(delta.negate()));
        }
        row.setQuantity(after);
        product.setStockQuantity(Quantities.orZero(product.getStockQuantity()).add(delta));
        stock.pending.add(new Entry(product.getId(), warehouse.getId(), type, delta, before, after, reason, referenceId,
                user.getId(), Instant.now()));
    }

    /**
     * Writes the moves made in {@code stock}: the rows' and products' new quantities (a statement
     * batch each), then their history in one statement.
     */
    @Transactional
    public void save(Stock stock) {
        if (stock.pending.isEmpty()) return;
        entityManager.flush();
        MultiRowInsert.insert(jdbc, "stock_history", "product_id, warehouse_id, change_type, quantity_change, stock_before,"
                + " stock_after, reason, reference_id, changed_by, changed_at", stock.pending, (ps, at, e) -> {
            ps.setLong(at++, e.productId());
            ps.setLong(at++, e.warehouseId());
            ps.setString(at++, e.type().name());
            ps.setBigDecimal(at++, e.change());
            ps.setBigDecimal(at++, e.before());
            ps.setBigDecimal(at++, e.after());
            ps.setString(at++, e.reason());
            if (e.referenceId() != null) ps.setLong(at++, e.referenceId()); else ps.setNull(at++, Types.BIGINT);
            ps.setLong(at++, e.userId());
            ps.setObject(at++, e.at().atOffset(ZoneOffset.UTC));
            return at;
        });
        stock.pending.clear();
    }

    /**
     * Puts a new product's opening stock (its whole {@code stockQuantity}, even 0) in this
     * warehouse, the shop's default when the product is created. It then stays
     * there when another warehouse is made the default later.
     */
    @Transactional
    public void placeOpeningStock(Product product, Warehouse warehouse) {
        warehouseStockRepository.save(WarehouseStock.builder()
                .warehouse(warehouse).product(product)
                .quantity(Quantities.orZero(product.getStockQuantity()))
                .build());
    }
}
