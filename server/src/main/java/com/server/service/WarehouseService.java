package com.server.service;

import com.server.dto.inventory.GodownStock;
import com.server.dto.inventory.ProductStock;
import com.server.dto.inventory.StockTransferRequest;
import com.server.dto.inventory.WarehouseRequest;
import com.server.dto.inventory.WarehouseResponse;
import com.server.dto.inventory.WarehouseStockRow;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Paging;
import com.server.util.Picks;
import com.server.util.Quantities;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;

/**
 * Warehouses (godowns) of a shop: configuration, the per-warehouse stock view,
 * and stock transfers between warehouses.
 */
@Service
@RequiredArgsConstructor
public class WarehouseService {

    private final WarehouseRepository warehouseRepository;
    private final WarehouseStockRepository warehouseStockRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final ActivityService activity;
    private final ShopRepository shopRepository;
    private final StockService stockService;
    private final JdbcTemplate jdbc;

    // ------------------------------------------------------------ configuration

    /**
     * The shop's warehouses, the default first. How many products each holds only when
     * {@code withTotals} (Settings shows it): working that out reads every stock row, and the
     * pickers elsewhere need the list alone.
     */
    @Transactional
    public List<WarehouseResponse> list(Long shopId, boolean withTotals) {
        List<Warehouse> all = warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId);
        // Every shop has at least its default, and its Shop: one without them yet (a new firm, or
        // one data.sql missed) gets them here.
        if (all.stream().noneMatch(w -> Boolean.TRUE.equals(w.getIsDefault())) || all.stream().noneMatch(StockService::isShop)) {
            stockService.defaultWarehouse(shopId);
            stockService.shopWarehouse(shopId);
            all = warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId);
        }
        if (!withTotals) return all.stream().map(w -> toResponse(w, null)).toList();
        Long defaultId = all.stream().filter(w -> Boolean.TRUE.equals(w.getIsDefault())).findFirst().map(Warehouse::getId)
                .orElseGet(() -> stockService.defaultWarehouse(shopId).getId());
        Map<Long, Long> products = new HashMap<>();
        for (Object[] r : warehouseStockRepository.countProductsPerWarehouse(shopId, defaultId)) {
            products.merge(((Number) r[0]).longValue(), ((Number) r[1]).longValue(), Long::sum);
        }
        return all.stream().map(w -> toResponse(w, products.getOrDefault(w.getId(), 0L))).toList();
    }

    @Transactional
    public WarehouseResponse create(Long shopId, WarehouseRequest request) {
        Warehouse def = stockService.defaultWarehouse(shopId);
        stockService.shopWarehouse(shopId); // so no other godown takes the Shop's name
        String name = request.getName().trim();
        if (warehouseRepository.existsByShopIdAndNameIgnoreCase(shopId, name)) {
            throw new BadRequestException("A warehouse named '" + name + "' already exists");
        }
        Warehouse w = warehouseRepository.save(Warehouse.builder()
                .shop(def.getShop())
                .name(name)
                .address(blankToNull(request.getAddress()))
                .isDefault(false)
                .active(true)
                .build());
        if (Boolean.TRUE.equals(request.getMakeDefault())) makeDefault(shopId, w);
        activity.record(shopId, ActivityAction.WAREHOUSE_CREATED, "WAREHOUSE", w.getId(), w.getName(),
                ActivityChanges.created(ActivityChanges.warehouse(w)));
        return toResponse(w, 0L);
    }

    @Transactional
    public WarehouseResponse update(Long shopId, Long id, WarehouseRequest request) {
        Warehouse w = find(shopId, id);
        String name = request.getName().trim();
        if (StockService.isShop(w) && !name.equals(w.getName())) {
            throw new BadRequestException("The Shop's name can't be changed: billing calls it \"" + w.getName() + "\".");
        }
        if (!name.equalsIgnoreCase(w.getName()) && warehouseRepository.existsByShopIdAndNameIgnoreCase(shopId, name)) {
            throw new BadRequestException("A warehouse named '" + name + "' already exists");
        }
        Map<String, String> before = ActivityChanges.warehouse(w);
        w.setName(name);
        w.setAddress(blankToNull(request.getAddress()));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.warehouse(w));
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.WAREHOUSE_EDITED, "WAREHOUSE", w.getId(), w.getName(), changes);
        }
        return toResponse(warehouseRepository.save(w), productsIn(shopId, w));
    }

    @Transactional
    public WarehouseResponse setDefault(Long shopId, Long id) {
        lockShop(shopId); // before reading the warehouse: another change may be committing
        // The Shop may be the default too (owner, 4 Nov 2026): a new firm starts with it as its default.
        Warehouse w = find(shopId, id);
        if (!Boolean.TRUE.equals(w.getActive())) {
            throw new BadRequestException("Activate '" + w.getName() + "' before making it the default");
        }
        String previous = warehouseRepository.findByShopIdOrderByIsDefaultDescNameAsc(shopId).stream()
                .filter(x -> Boolean.TRUE.equals(x.getIsDefault())).map(Warehouse::getName).findFirst().orElse(null);
        makeDefault(shopId, w);
        if (!w.getName().equals(previous)) {
            activity.record(shopId, ActivityAction.WAREHOUSE_DEFAULT_CHANGED, "WAREHOUSE", w.getId(), w.getName(),
                    List.of(new ActivityChanges.Change("Default godown", previous, w.getName())));
        }
        return toResponse(w, productsIn(shopId, w));
    }

    /**
     * Deactivate (only when it holds no stock of any product and isn't the default) or reactivate a
     * warehouse. Its row is locked first: stock moving into it (StockService.move) holds a share lock
     * on it, so the two wait for each other, and nothing lands in it once it's deactivated.
     */
    @Transactional
    public WarehouseResponse setActive(Long shopId, Long id, boolean active) {
        lockShop(shopId); // so it can't be switched off while it's being made the default
        Warehouse w = warehouseRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found"));
        long held = productsIn(shopId, w);
        if (!active) {
            if (StockService.isShop(w)) {
                throw new BadRequestException("The Shop is built in, so it can't be switched off");
            }
            if (Boolean.TRUE.equals(w.getIsDefault())) {
                throw new BadRequestException("The default warehouse can't be deactivated — make another one default first");
            }
            // Any product it holds (or is short of) counts, even when its quantities add up to 0.
            if (held > 0) {
                throw new BadRequestException("'" + w.getName() + "' still holds stock of " + held
                        + (held == 1 ? " product" : " products") + " — transfer it to another warehouse first");
            }
        }
        boolean was = Boolean.TRUE.equals(w.getActive());
        w.setActive(active);
        if (was != active) {
            activity.record(shopId, ActivityAction.WAREHOUSE_ACTIVE_CHANGED, "WAREHOUSE", w.getId(), w.getName(),
                    List.of(new ActivityChanges.Change("In use", was ? "Yes" : "No", active ? "Yes" : "No")));
        }
        return toResponse(warehouseRepository.save(w), held);
    }

    // --------------------------------------------------------- stock per warehouse

    /** The most products one call asks the warehouses' quantities of: a page of the stock list. */
    public static final int MAX_PRODUCTS = Paging.MAX_PAGE_SIZE;

    /**
     * Quantity of these products (a page of the stock list) in every warehouse of the shop. Products
     * that have never moved since warehouses were introduced (and were created before opening stock
     * was placed in a warehouse) count entirely towards the default warehouse.
     */
    @Transactional
    public List<WarehouseStockRow> stockRows(Long shopId, Collection<Long> productIds) {
        if (productIds.size() > MAX_PRODUCTS) {
            throw new BadRequestException("Ask for at most " + MAX_PRODUCTS + " products at a time");
        }
        if (productIds.isEmpty()) return List.of();
        Warehouse def = stockService.defaultWarehouse(shopId);
        List<WarehouseStockRow> rows = new ArrayList<>();
        for (Object[] r : warehouseStockRepository.findRowsOfProducts(shopId, def.getId(), productIds)) {
            rows.add(new WarehouseStockRow(((Number) r[1]).longValue(), ((Number) r[0]).longValue(), (BigDecimal) r[2]));
        }
        return rows;
    }

    /**
     * One warehouse's stock list, a page at a time by product name, found by name or barcode
     * ({@code q}): what it holds, and with {@code inStock} false also what it's short of.
     */
    @Transactional(readOnly = true)
    public Page<GodownStock.Row> stockIn(Long shopId, Long warehouseId, String q, boolean inStock, Pageable pageable) {
        Warehouse w = find(shopId, warehouseId);
        String like = q == null || q.isBlank() ? "%"
                : "%" + q.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return warehouseStockRepository.findStockIn(shopId, w.getId(), Boolean.TRUE.equals(w.getIsDefault()), inStock, like, pageable)
                .map(r -> new GodownStock.Row(((Number) r[0]).longValue(), (String) r[1], (String) r[2], (BigDecimal) r[3]));
    }

    /** One warehouse's stock page cards: products at or under their low-stock level there, and the value at cost. */
    @Transactional(readOnly = true)
    public GodownStock.Summary summaryOf(Long shopId, Long warehouseId) {
        Warehouse w = find(shopId, warehouseId);
        Object[] r = warehouseStockRepository.summaryOf(shopId, w.getId(), Boolean.TRUE.equals(w.getIsDefault())).get(0);
        return new GodownStock.Summary(((Number) r[0]).longValue(), (BigDecimal) r[1]);
    }

    /** {@link #summaryOf} over several warehouses together: what they hold between them. */
    @Transactional(readOnly = true)
    public GodownStock.Summary summaryOf(Long shopId, List<Long> warehouseIds) {
        List<Long> ids = Picks.ids(warehouseIds);
        if (ids.isEmpty()) throw new BadRequestException("Pick a godown");
        if (ids.size() == 1) return summaryOf(shopId, ids.get(0));
        boolean withDefault = false;
        for (Long id : ids) withDefault |= Boolean.TRUE.equals(find(shopId, id).getIsDefault());
        Object[] r = warehouseStockRepository.summaryOfMany(shopId, ids, withDefault).get(0);
        return new GodownStock.Summary(((Number) r[0]).longValue(), (BigDecimal) r[1]);
    }

    /**
     * One product's stock as it is now: its total, and each warehouse's share (as in
     * {@link #stockRows}, a product that hasn't moved yet has it all in the default). Read
     * with queries, so it includes a change made earlier in the same transaction.
     */
    @Transactional
    public ProductStock stockOf(Long shopId, Long productId) {
        BigDecimal total = productRepository.findStockQuantity(productId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        List<WarehouseStockRow> rows = new ArrayList<>();
        for (Object[] r : warehouseStockRepository.quantitiesOfProduct(productId)) {
            rows.add(new WarehouseStockRow(productId, (Long) r[0], Quantities.orZero((BigDecimal) r[1])));
        }
        if (rows.isEmpty()) rows.add(new WarehouseStockRow(productId, stockService.defaultWarehouse(shopId).getId(), total));
        return new ProductStock(productId, total, rows);
    }

    // ------------------------------------------------------------------ transfers

    /**
     * Move stock between two warehouses in one transaction. Each line is checked
     * against what the source holds; product totals don't change, and each line
     * leaves a TRANSFER_OUT and a TRANSFER_IN history entry. Retried with the same
     * {@code clientRequestId}, nothing more is moved.
     */
    @Transactional
    public void transfer(Long shopId, Long userId, StockTransferRequest request) {
        if (request.getFromWarehouseId().equals(request.getToWarehouseId())) {
            throw new BadRequestException("Choose two different warehouses");
        }
        // Retried save (timeout, dropped reply, double tap): the id is noted with the transfer, so a
        // retry finds it and moves nothing. One sent while the first is still saving waits on the
        // note's key, then finds it (or goes ahead, if the first failed).
        String requestId = request.getClientRequestId();
        if (requestId != null && jdbc.update("INSERT INTO stock_transfer_requests (shop_id, client_request_id)"
                + " VALUES (?, ?) ON CONFLICT DO NOTHING", shopId, requestId) == 0) {
            return;
        }
        Warehouse from = stockService.resolve(shopId, request.getFromWarehouseId());
        Warehouse to = stockService.resolve(shopId, request.getToWarehouseId());
        User user = userRepository.findById(userId).orElseThrow();

        // Merge repeated products; lock in id order to avoid deadlocks.
        TreeMap<Long, BigDecimal> lines = new TreeMap<>();
        for (StockTransferRequest.Line l : request.getItems()) {
            lines.merge(l.getProductId(), l.getQuantity(), BigDecimal::add);
        }
        String note = request.getNote() != null && !request.getNote().isBlank() ? " — " + request.getNote().trim() : "";

        Map<Long, Product> locked = stockService.lockProducts(shopId, lines.keySet());
        StockService.Stock stock = stockService.hold(locked.values());
        StringBuilder summary = new StringBuilder();
        for (Map.Entry<Long, BigDecimal> e : lines.entrySet()) {
            Product product = locked.get(e.getKey());
            if (product == null) throw new ResourceNotFoundException("Product not found: " + e.getKey());
            BigDecimal qty = e.getValue();
            stockService.move(stock, product, from, qty.negate(), StockHistory.ChangeType.TRANSFER_OUT,
                    trim("Transfer to " + to.getName() + note), null, user, true);
            stockService.move(stock, product, to, qty, StockHistory.ChangeType.TRANSFER_IN,
                    trim("Transfer from " + from.getName() + note), null, user, false);
            if (summary.length() > 0) summary.append(", ");
            summary.append(product.getName()).append(" x").append(Quantities.format(qty));
        }
        stockService.save(stock);

        activity.record(shopId, ActivityAction.STOCK_TRANSFER, "WAREHOUSE", from.getId(),
                from.getName() + " → " + to.getName() + ": " + summary + note);
    }

    // -------------------------------------------------------------------- helpers

    /**
     * Makes {@code next} the shop's default. Default changes take turns on the shop's row
     * lock and read the current default only once it's held: two changes that both read the
     * old default first would each clear it and leave two defaults (data.sql also allows
     * only one per shop).
     * <p>
     * Stock never placed in a warehouse counts towards whichever warehouse is the default
     * ({@link #stockRows}); it's placed in the old default first, so it stays where it was
     * instead of moving to the new one.
     */
    private void makeDefault(Long shopId, Warehouse next) {
        lockShop(shopId);
        Warehouse current = stockService.defaultWarehouse(shopId);
        if (current.getId().equals(next.getId())) return;
        warehouseStockRepository.placeUnplacedStock(shopId, current.getId());
        current.setIsDefault(false);
        warehouseRepository.saveAndFlush(current);
        next.setIsDefault(true);
        warehouseRepository.save(next);
    }

    /** Row lock on the shop: default changes, and switching a warehouse off, take turns. */
    private void lockShop(Long shopId) {
        shopRepository.findByIdForUpdate(shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Shop not found"));
    }

    private Warehouse find(Long shopId, Long id) {
        return warehouseRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found"));
    }

    /**
     * How many products a warehouse holds stock of (or is short of). Products, not a quantity:
     * products in different units (kg, Box) don't add up. Counted as {@link #stockRows} lists them
     * (the default also has the products that haven't moved yet), in one count for this warehouse.
     */
    private long productsIn(Long shopId, Warehouse w) {
        return warehouseStockRepository.countProductsIn(shopId, w.getId(), Boolean.TRUE.equals(w.getIsDefault()));
    }

    /** {@code products}: how many products it holds, or null when not asked for. */
    private static WarehouseResponse toResponse(Warehouse w, Long products) {
        return WarehouseResponse.builder()
                .id(w.getId())
                .name(w.getName())
                .address(w.getAddress())
                .isDefault(Boolean.TRUE.equals(w.getIsDefault()))
                .active(Boolean.TRUE.equals(w.getActive()))
                .isShop(StockService.isShop(w))
                .productCount(products)
                .build();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trim(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200);
    }
}
