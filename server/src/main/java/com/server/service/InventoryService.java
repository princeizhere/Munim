package com.server.service;

import com.server.dto.inventory.ProductStock;
import com.server.dto.inventory.StockAdjustRequest;
import com.server.dto.inventory.StockHistoryResponse;
import com.server.dto.inventory.StockSummary;
import com.server.dto.inventory.WarehouseStockRow;
import com.server.dto.product.ProductResponse;
import com.server.dto.product.SupplierMini;
import com.server.exception.ConflictException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Picks;
import com.server.util.Quantities;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
public class InventoryService {

    private final ProductRepository productRepository;
    private final StockHistoryRepository stockHistoryRepository;
    private final UserRepository userRepository;
    private final StockService stockService;
    private final ActivityService activity;
    private final WarehouseRepository warehouseRepository;
    private final NamedParameterJdbcTemplate named;
    private final FirmColumnsService firmColumns;

    /** Adjusts one warehouse's count; answers with the product's stock after it (as {@link WarehouseService#stockOf}). */
    @Transactional
    public ProductStock adjustStock(Long shopId, Long userId, StockAdjustRequest request) {
        // Only this firm's product is locked (another firm's id isn't found).
        Product product = productRepository.findByIdAndShopIdForUpdate(request.getProductId(), shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        User user = userRepository.findById(userId).orElseThrow();

        // Adjust one warehouse's count (the default when none is given); can't go below zero.
        Warehouse warehouse = stockService.resolve(shopId, request.getWarehouseId());
        StockService.Stock stock = stockService.hold(List.of(product));

        // The change was worked out from the stock on the screen. Under the product's lock,
        // check that is still the stock: a sale since then would make the saved count wrong.
        if (request.getExpectedQuantity() != null) {
            boolean oneWarehouse = request.getWarehouseId() != null;
            BigDecimal current = oneWarehouse
                    ? stock.available(product, warehouse)
                    : Quantities.orZero(product.getStockQuantity());
            if (current.compareTo(request.getExpectedQuantity()) != 0) {
                throw new ConflictException("Stock " + (oneWarehouse ? "in " + warehouse.getName() + " " : "")
                        + "changed to " + Quantities.format(current) + " since you opened this. Check and try again.");
            }
        }

        BigDecimal before = stock.available(product, warehouse);
        stockService.move(stock, product, warehouse, request.getQuantityChange(), StockHistory.ChangeType.ADJUSTMENT,
                request.getReason(), null, user, true);
        stockService.save(stock);
        BigDecimal change = request.getQuantityChange();
        activity.record(shopId, ActivityAction.STOCK_ADJUSTED, "PRODUCT", product.getId(),
                product.getName() + " · " + warehouse.getName() + " · " + (change.signum() > 0 ? "+" : "") + Quantities.format(change)
                        + (request.getReason() != null && !request.getReason().isBlank() ? " (" + request.getReason().trim() + ")" : ""),
                List.of(new ActivityChanges.Change("Stock in " + warehouse.getName(), Quantities.format(before),
                        Quantities.format(before.add(change)))));
        // The answer, from the stock held for the change (every godown's row of the product): no more reads.
        List<WarehouseStockRow> rows = new ArrayList<>();
        stock.byWarehouse(product).forEach((warehouseId, quantity) -> rows.add(new WarehouseStockRow(product.getId(), warehouseId, quantity)));
        return new ProductStock(product.getId(), Quantities.orZero(product.getStockQuantity()), rows);
    }

    /** The stock list's orders: each breaks ties by name, then id, so paging never skips or repeats a product. */
    public enum StockSort { NAME, STOCK, VALUE }

    /**
     * A page of the stock list, found, filtered and ordered on the server, so the page never downloads
     * the whole catalogue. Each row has when its product was last bought (cancelled purchases don't count).
     * <ul>
     *   <li>{@code q} (spaces tidied, any capitals): the name, barcode or category has it;</li>
     *   <li>{@code categoryIds}: products of any of these categories (none: every category);</li>
     *   <li>{@code warehouseIds}: stock is what these warehouses hold between them, in each row's
     *       {@code warehouseQuantity} (one they don't hold counts as 0; the default also holds the products
     *       with no warehouse row yet, as {@link WarehouseService#stockRows}); none: the product's total;</li>
     *   <li>{@code lowStock}: only those at or under their low-stock level (out of stock included);</li>
     *   <li>{@code sort}: by name, stock or value at cost, {@code descending} or not.</li>
     * </ul>
     * One statement: the page (ix_products_shop_name gives the name order), its count, and each row's
     * category, last purchase and suppliers.
     */
    @Transactional(readOnly = true)
    public Page<ProductResponse> stockPage(Long shopId, String q, List<Long> categoryIds, List<Long> warehouseIds, boolean lowStock,
                                           StockSort sort, boolean descending, Pageable pageable) {
        MapSqlParameterSource params = new MapSqlParameterSource().addValue("shopId", shopId)
                .addValue("limit", pageable.getPageSize()).addValue("offset", pageable.getOffset());
        String from = "products p";
        String qty = "COALESCE(p.stock_quantity, 0)";
        List<Long> godowns = Picks.ids(warehouseIds);
        if (godowns.size() == 1) {
            Warehouse w = warehouseRepository.findByIdAndShopId(godowns.get(0), shopId)
                    .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found"));
            params.addValue("warehouseId", w.getId());
            from += " LEFT JOIN warehouse_stock ws ON ws.product_id = p.id AND ws.warehouse_id = :warehouseId";
            qty = Boolean.TRUE.equals(w.getIsDefault())
                    ? "COALESCE(ws.quantity, CASE WHEN NOT EXISTS (SELECT 1 FROM warehouse_stock o JOIN warehouses ow ON ow.id = o.warehouse_id"
                      + " WHERE o.product_id = p.id AND ow.shop_id = :shopId) THEN COALESCE(p.stock_quantity, 0) ELSE 0 END)"
                    : "COALESCE(ws.quantity, 0)";
        } else if (godowns.size() > 1) {
            // Several godowns (19 Nov 2026): what they hold between them.
            boolean withDefault = false;
            for (Long id : godowns) {
                Warehouse w = warehouseRepository.findByIdAndShopId(id, shopId)
                        .orElseThrow(() -> new ResourceNotFoundException("Warehouse not found"));
                withDefault |= Boolean.TRUE.equals(w.getIsDefault());
            }
            params.addValue("warehouseIds", godowns);
            qty = "(COALESCE((SELECT SUM(ws.quantity) FROM warehouse_stock ws WHERE ws.product_id = p.id AND ws.warehouse_id IN (:warehouseIds)), 0)"
                    + (withDefault ? " + CASE WHEN NOT EXISTS (SELECT 1 FROM warehouse_stock o JOIN warehouses ow ON ow.id = o.warehouse_id"
                      + " WHERE o.product_id = p.id AND ow.shop_id = :shopId) THEN COALESCE(p.stock_quantity, 0) ELSE 0 END" : "")
                    + ")";
        }
        StringBuilder where = new StringBuilder("p.shop_id = :shopId AND p.is_active = true");
        List<Long> cats = Picks.ids(categoryIds);
        if (!cats.isEmpty()) {
            params.addValue("categoryIds", cats);
            where.append(" AND p.category_id IN (:categoryIds)");
        }
        String text = q == null ? "" : q.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        if (!text.isEmpty()) {
            // A typed % or _ is searched for as itself (\ escapes in Postgres).
            params.addValue("text", "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
            where.append(" AND (lower(p.name) LIKE :text OR lower(COALESCE(p.barcode, '')) LIKE :text"
                    + " OR EXISTS (SELECT 1 FROM categories k WHERE k.id = p.category_id AND lower(k.name) LIKE :text)"
                    // The firm's own columns' values (16 Nov 2026).
                    + " OR (p.extra IS NOT NULL AND EXISTS (SELECT 1 FROM jsonb_each_text(p.extra::jsonb) e WHERE lower(e.value) LIKE :text)))");
        }
        if (lowStock) where.append(" AND ").append(qty).append(" <= COALESCE(p.low_stock_threshold, 0)");
        String dir = descending ? " DESC" : "";
        // %1$s is the stock: worked out in the page's query, then read from it.
        String order = switch (sort) {
            case NAME -> "p.name" + dir + ", p.id" + dir;
            case STOCK -> "%1$s" + dir + ", p.name, p.id";
            case VALUE -> "%1$s * COALESCE(p.cost_price, 0)" + dir + ", p.name, p.id";
        };
        String suppliers = " FROM product_suppliers ps JOIN suppliers s ON s.id = ps.supplier_id WHERE ps.product_id = p.id ORDER BY s.name, s.id)";
        List<ProductResponse> rows = new ArrayList<>();
        long[] total = {0};
        named.query("SELECT p.id, p.name, p.barcode, p.company, p.selling_price, p.wholesale_price, p.cost_price, p.mrp, p.category_id,"
                + " c.name AS category_name, p.stock_quantity, p.low_stock_threshold, p.unit, p.pack_unit, p.pack_size, p.is_incomplete,"
                + " p.extra, x.qty, lp.at,"
                + " ARRAY(SELECT s.id" + suppliers + " AS supplier_ids, ARRAY(SELECT s.name" + suppliers + " AS supplier_names,"
                + " (SELECT COUNT(*) FROM " + from + " WHERE " + where + ") AS total"
                + " FROM (SELECT p.id, " + qty + " AS qty FROM " + from + " WHERE " + where
                + " ORDER BY " + String.format(order, qty) + " LIMIT :limit OFFSET :offset) x"
                + " JOIN products p ON p.id = x.id LEFT JOIN categories c ON c.id = p.category_id"
                + " LEFT JOIN LATERAL (SELECT MAX(pu.purchased_at) AS at FROM purchase_items i JOIN purchases pu ON pu.id = i.purchase_id"
                + " WHERE i.product_id = p.id AND pu.shop_id = :shopId AND pu.status <> 'CANCELLED') lp ON true"
                + " ORDER BY " + String.format(order, "x.qty"), params, rs -> {
                    rows.add(stockRow(rs, shopId, !godowns.isEmpty()));
                    total[0] = rs.getLong("total");
                });
        if (rows.isEmpty() && pageable.getOffset() > 0) {
            Long count = named.queryForObject("SELECT COUNT(*) FROM " + from + " WHERE " + where, params, Long.class);
            total[0] = count != null ? count : 0;
        }
        return new PageImpl<>(rows, pageable, total[0]);
    }

    /** The stock page's cards over every product not deleted, in one statement. */
    @Transactional(readOnly = true)
    public StockSummary summary(Long shopId) {
        return named.queryForObject("SELECT COUNT(*),"
                + " COUNT(*) FILTER (WHERE COALESCE(p.stock_quantity, 0) <= COALESCE(p.low_stock_threshold, 0)),"
                + " COALESCE(SUM(COALESCE(p.stock_quantity, 0) * COALESCE(p.cost_price, 0)), 0)"
                + " FROM products p WHERE p.shop_id = :shopId AND p.is_active = true",
                new MapSqlParameterSource("shopId", shopId),
                (rs, i) -> new StockSummary(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3)));
    }

    private ProductResponse stockRow(ResultSet rs, Long shopId, boolean oneWarehouse) throws SQLException {
        Timestamp at = rs.getTimestamp("at");
        Long[] supplierIds = (Long[]) rs.getArray("supplier_ids").getArray();
        String[] supplierNames = (String[]) rs.getArray("supplier_names").getArray();
        List<SupplierMini> suppliers = new ArrayList<>();
        for (int i = 0; i < supplierIds.length; i++) {
            suppliers.add(SupplierMini.builder().id(supplierIds[i]).name(supplierNames[i]).build());
        }
        return ProductResponse.builder()
                .id(rs.getLong("id"))
                .name(rs.getString("name"))
                .barcode(rs.getString("barcode"))
                .company(rs.getString("company"))
                .sellingPrice(rs.getBigDecimal("selling_price"))
                .wholesalePrice(rs.getBigDecimal("wholesale_price"))
                .costPrice(rs.getBigDecimal("cost_price"))
                .mrp(rs.getBigDecimal("mrp"))
                .extra(firmColumns.shown(rs.getString("extra")))
                .categoryId(rs.getObject("category_id", Long.class))
                .categoryName(rs.getString("category_name"))
                .shopId(shopId)
                .stockQuantity(rs.getBigDecimal("stock_quantity"))
                .lowStockThreshold(rs.getBigDecimal("low_stock_threshold"))
                .unit(rs.getString("unit"))
                // Its big unit (1 CART = 180), so the list shows the stock in it too (owner, 22 Nov 2026).
                .packUnit(rs.getString("pack_unit"))
                .packSize(rs.getBigDecimal("pack_size"))
                .isActive(true)
                .incomplete(rs.getBoolean("is_incomplete"))
                .suppliers(suppliers)
                .lastPurchasedAt(at != null ? at.toInstant().toString() : null)
                .warehouseQuantity(oneWarehouse ? rs.getBigDecimal("qty") : null)
                .build();
    }

    // Read-only transaction: the response reads the lazy warehouse and changedBy user (open-in-view is off).
    @Transactional(readOnly = true)
    public List<StockHistoryResponse> getHistory(Long shopId, Long productId, Pageable pageable) {
        productRepository.findByIdAndShopId(productId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        return stockHistoryRepository.findByProductIdOrderByChangedAtDescIdDesc(productId, pageable)
                .stream()
                .map(sh -> StockHistoryResponse.builder()
                        .id(sh.getId())
                        .productId(sh.getProduct().getId())
                        .productName(sh.getProduct().getName())
                        .changeType(sh.getChangeType().name())
                        .quantityChange(sh.getQuantityChange())
                        .stockBefore(sh.getStockBefore())
                        .stockAfter(sh.getStockAfter())
                        .reason(sh.getReason())
                        .warehouseName(sh.getWarehouse() != null ? sh.getWarehouse().getName() : null)
                        .referenceId(sh.getReferenceId())
                        .changedBy(sh.getChangedBy().getName())
                        .changedAt(sh.getChangedAt().toString())
                        .build())
                .toList();
    }
}
