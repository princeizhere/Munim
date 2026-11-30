package com.server.service;

import com.server.dto.activity.RecordHistory;
import com.server.dto.product.OpenBoxRequest;
import com.server.dto.product.ProductRequest;
import com.server.dto.product.ProductResponse;
import com.server.dto.product.ProductStatsResponse;
import com.server.dto.product.SupplierMini;
import com.server.exception.BadRequestException;
import com.server.exception.ForbiddenException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.CategoryRepository;
import com.server.repository.PriceHistoryRepository;
import com.server.repository.ProductRepository;
import com.server.repository.SupplierRepository;
import com.server.repository.WarehouseRepository;
import com.server.util.MultiRowInsert;
import com.server.util.Paging;
import com.server.util.Picks;
import com.server.util.Quantities;
import com.server.util.Units;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProductService {

    /** Suppliers one product can be linked to. */
    public static final int MAX_SUPPLIERS = 50;

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final SupplierRepository supplierRepository;
    private final StockService stockService;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final JdbcTemplate jdbc;
    private final FirmColumnsService firmColumns;
    private final WarehouseRepository warehouseRepository;

    /** What a product's history lists besides its adding: changes to the product itself (stock moves are on Inventory). */
    private static final List<ActivityAction> CHANGES = List.of(
            ActivityAction.PRODUCT_EDITED, ActivityAction.PRODUCT_SUPPLIER_LINKED, ActivityAction.PRODUCT_SUPPLIER_UNLINKED);

    /**
     * A page of the firm's products in {@code pageable}'s order: these ones ({@code ids}, a lookup by id, at
     * most a page), or those of any of these categories ({@code categoryIds}; none: every category) whose
     * name, barcode or category has {@code q} (spaces tidied, any capitals).
     */
    public Page<ProductResponse> getAll(Long shopId, List<Long> categoryIds, String q, List<Long> ids, Pageable pageable) {
        return getAll(shopId, categoryIds, q, ids, null, pageable);
    }

    /** Companies one list may be kept to. */
    public static final int MAX_COMPANIES = 500;

    /**
     * {@link #getAll(Long, List, String, List, Pageable)}, kept to products of any of {@code companies}
     * (trimmed, any capitals; none or only blanks: every company). A lookup by {@code ids} ignores it.
     */
    public Page<ProductResponse> getAll(Long shopId, List<Long> categoryIds, String q, List<Long> ids,
                                        List<String> companies, Pageable pageable) {
        Page<Product> products;
        String text = q == null ? "" : q.trim().replaceAll("\\s+", " ");
        Set<String> wanted = companyKeys(companies);
        List<Long> cats = Picks.ids(categoryIds);
        boolean anyCategory = cats.isEmpty();
        List<Long> catsIn = Picks.orNone(cats, 0L);
        if (ids != null && !ids.isEmpty()) {
            if (ids.size() > Paging.MAX_PAGE_SIZE) {
                throw new BadRequestException("Ask for at most " + Paging.MAX_PAGE_SIZE + " products at a time");
            }
            products = productRepository.findByShopIdAndIdIn(shopId, ids, pageable);
        } else if (!wanted.isEmpty()) {
            products = productRepository.findForListByCompanies(shopId, anyCategory, catsIn,
                    text.isEmpty() ? "%" : contains(text), wanted, pageable);
        } else if (!text.isEmpty()) {
            products = productRepository.findForList(shopId, anyCategory, catsIn, contains(text), pageable);
        } else if (!anyCategory) {
            products = productRepository.findByShopIdAndCategoryIdIn(shopId, cats, pageable);
        } else {
            products = productRepository.findByShopId(shopId, pageable);
        }
        return products.map(this::toResponse);
    }

    /** Companies asked for as the list compares them: trimmed, lower case, no blanks, each once. */
    private static Set<String> companyKeys(List<String> companies) {
        Set<String> keys = new java.util.LinkedHashSet<>();
        if (companies != null) {
            for (String c : companies) {
                String key = c == null ? "" : c.trim().toLowerCase(java.util.Locale.ROOT);
                if (!key.isEmpty()) keys.add(key);
            }
        }
        if (keys.size() > MAX_COMPANIES) {
            throw new BadRequestException("Pick at most " + MAX_COMPANIES + " companies at a time");
        }
        return keys;
    }

    /** The firm's company names: trimmed, no blanks, capitals-only differences as one, by name (any capitals). */
    public List<String> companies(Long shopId) {
        List<String> names = new ArrayList<>(productRepository.findCompanyNames(shopId));
        names.sort(String.CASE_INSENSITIVE_ORDER.thenComparing(java.util.Comparator.naturalOrder()));
        return names;
    }

    /**
     * The units the firm's products use (their own and their big unit), each once whatever its capitals
     * (spelled as most products spell it), the most used first: the product form's unit list (19 Nov 2026).
     */
    public List<String> units(Long shopId) {
        record Unit(String spelling, long spellingCount, long total) {}
        Map<String, Unit> byKey = new HashMap<>();
        for (Object[] row : productRepository.findUnitCounts(shopId)) {
            String unit = (String) row[0];
            long n = ((Number) row[1]).longValue();
            byKey.merge(unit.toLowerCase(Locale.ROOT), new Unit(unit, n, n), (a, b) -> new Unit(
                    b.spellingCount() > a.spellingCount() ? b.spelling() : a.spelling(),
                    Math.max(a.spellingCount(), b.spellingCount()), a.total() + b.total()));
        }
        return byKey.values().stream()
                .sorted(java.util.Comparator.comparingLong(Unit::total).reversed()
                        .thenComparing(Unit::spelling, String.CASE_INSENSITIVE_ORDER))
                .map(Unit::spelling).toList();
    }

    public List<ProductResponse> search(Long shopId, String query, Pageable pageable) {
        return productRepository.searchByName(shopId, contains(query), pageable)
                .stream().map(this::toResponse).toList();
    }

    /** LIKE's lower-case pattern for text anywhere: any capitals, a typed % or _ searched for as itself. */
    private static String contains(String text) {
        return "%" + text.toLowerCase(java.util.Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    public ProductResponse getById(Long shopId, Long id) {
        return toResponse(findProduct(shopId, id));
    }

    /** Who added the product, who changed it last, and every change to it: shown on the product. */
    public RecordHistory getHistory(Long shopId, Long id) {
        Product product = findProduct(shopId, id);
        return activityQueryService.forRecord(shopId, "PRODUCT", id, product.getCreatedAt(),
                ActivityAction.PRODUCT_CREATED, CHANGES);
    }

    /**
     * Header-card counters computed as SQL aggregates. The client previously
     * pulled the whole catalogue twice (all products for the value sum, all
     * low-stock rows for a count) to derive these three numbers.
     */
    public ProductStatsResponse getStats(Long shopId) {
        ProductRepository.ProductStatsView v = productRepository.fetchStats(shopId);
        return ProductStatsResponse.builder()
                .totalInventoryValue(v.getTotalInventoryValue())
                .lowStockCount(v.getLowStockCount())
                .totalProducts(v.getTotalProducts())
                .build();
    }

    @Transactional
    public ProductResponse create(Long shopId, ProductRequest request, Shop shop) {
        Product product = Product.builder()
                .name(request.getName())
                .barcode(ProductRequest.valueOf(request.getBarcode()))
                .company(ProductRequest.valueOf(request.getCompany()))
                .sellingPrice(request.getSellingPrice())
                .wholesalePrice(ProductRequest.valueOf(request.getWholesalePrice()))
                .costPrice(ProductRequest.valueOf(request.getCostPrice()))
                .mrp(ProductRequest.valueOf(request.getMrp()))
                .packUnit(packUnit(ProductRequest.valueOf(request.getPackUnit()), ProductRequest.valueOf(request.getPackSize())))
                .packSize(packSize(ProductRequest.valueOf(request.getPackUnit()), ProductRequest.valueOf(request.getPackSize())))
                .packPrice(ProductRequest.valueOf(request.getPackSize()) != null ? ProductRequest.valueOf(request.getPackPrice()) : null)
                .shop(shop)
                .stockQuantity(request.getStockQuantity() != null ? request.getStockQuantity() : BigDecimal.ZERO)
                .lowStockThreshold(request.getLowStockThreshold() != null ? request.getLowStockThreshold() : BigDecimal.TEN)
                .unit(unit(request.getUnit()))
                .build();

        Long categoryId = ProductRequest.valueOf(request.getCategoryId());
        if (categoryId != null) {
            product.setCategory(category(shopId, categoryId));
        }

        if (request.getSupplierIds() != null) {
            product.setSuppliers(resolveSuppliers(shopId, request.getSupplierIds()));
        }
        product.setExtra(firmColumns.merge(shopId, "products", null, request.getExtra()));

        product = productRepository.save(product);
        // The opening stock is in today's default warehouse, and stays there if another
        // warehouse is made the default later.
        stockService.placeOpeningStock(product, stockService.defaultWarehouse(shopId));
        Map<String, String> made = ActivityChanges.product(product);
        made.putAll(firmColumns.named(shopId, "products", product.getExtra()));
        made.put("Opening stock", Quantities.format(product.getStockQuantity()));
        activity.record(shopId, ActivityAction.PRODUCT_CREATED, "PRODUCT", product.getId(), product.getName(),
                ActivityChanges.created(made));
        return toResponse(product);
    }

    /**
     * Saves an edit. Fields the request leaves out keep their value; optional fields sent
     * as null are cleared (see {@link ProductRequest}).
     */
    @Transactional
    public ProductResponse update(Long shopId, Long id, ProductRequest request, User currentUser) {
        Product product = lockProduct(shopId, id);

        // Stock changes go through Adjust stock (a warehouse and a history entry). The edit
        // form may send the stock it shows, unchanged; a new value here would be dropped.
        BigDecimal stock = Quantities.orZero(product.getStockQuantity());
        if (request.getStockQuantity() != null && request.getStockQuantity().compareTo(stock) != 0) {
            throw new BadRequestException("Stock can't be changed here. Change stock with Adjust stock "
                    + "(Quick Adjust on the Inventory page).");
        }

        Map<String, String> before = ActivityChanges.product(product);
        before.putAll(firmColumns.named(shopId, "products", product.getExtra()));

        // Track price change
        if (request.getSellingPrice() != null && product.getSellingPrice().compareTo(request.getSellingPrice()) != 0) {
            PriceHistory history = PriceHistory.builder()
                    .product(product)
                    .oldPrice(product.getSellingPrice())
                    .newPrice(request.getSellingPrice())
                    .changedBy(currentUser)
                    .build();
            priceHistoryRepository.save(history);
        }

        product.setName(request.getName());
        product.setSellingPrice(request.getSellingPrice());
        // Left out (null) = keep; sent as null (empty) = clear; a value = set.
        if (request.getBarcode() != null) product.setBarcode(request.getBarcode().orElse(null));
        if (request.getCompany() != null) product.setCompany(request.getCompany().orElse(null));
        if (request.getWholesalePrice() != null) product.setWholesalePrice(request.getWholesalePrice().orElse(null));
        if (request.getCostPrice() != null) product.setCostPrice(request.getCostPrice().orElse(null));
        if (request.getMrp() != null) product.setMrp(request.getMrp().orElse(null));
        if (request.getPackUnit() != null || request.getPackSize() != null) {
            String packUnit = request.getPackUnit() != null ? request.getPackUnit().orElse(null) : product.getPackUnit();
            BigDecimal packSize = request.getPackSize() != null ? request.getPackSize().orElse(null) : product.getPackSize();
            product.setPackUnit(packUnit(packUnit, packSize));
            product.setPackSize(packSize(packUnit, packSize));
        }
        if (request.getPackPrice() != null) product.setPackPrice(request.getPackPrice().orElse(null));
        if (product.getPackSize() == null) product.setPackPrice(null);
        if (request.getLowStockThreshold() != null) product.setLowStockThreshold(request.getLowStockThreshold());
        if (request.getUnit() != null) product.setUnit(unit(request.getUnit()));

        // Auto-clear incomplete flag when a valid selling price is set (NULL, from rows
        // inserted outside the app, counts as not incomplete)
        if (Boolean.TRUE.equals(product.getIncomplete()) && request.getSellingPrice() != null
                && request.getSellingPrice().compareTo(BigDecimal.ZERO) > 0) {
            product.setIncomplete(false);
        }

        if (request.getCategoryId() != null) {
            Long categoryId = request.getCategoryId().orElse(null);
            product.setCategory(categoryId != null ? category(shopId, categoryId) : null);
        }

        if (request.getSupplierIds() != null) {
            product.setSuppliers(resolveSuppliers(product.getShop().getId(), request.getSupplierIds()));
        }
        if (request.getExtra() != null) {
            product.setExtra(firmColumns.merge(shopId, "products", product.getExtra(), request.getExtra()));
        }

        Map<String, String> after = ActivityChanges.product(product);
        after.putAll(firmColumns.named(shopId, "products", product.getExtra()));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, after);
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(), changes);
        }
        return toResponse(productRepository.save(product));
    }

    private Category category(Long shopId, Long categoryId) {
        return categoryRepository.findByIdAndShopId(categoryId, shopId)
                .orElseThrow(() -> new BadRequestException("Category not found"));
    }

    /** Replace the full supplier list for a product (idempotent set assignment). */
    @Transactional
    public ProductResponse setSuppliers(Long shopId, Long productId, List<Long> supplierIds) {
        Product product = lockProduct(shopId, productId);
        Map<String, String> before = ActivityChanges.product(product);
        product.setSuppliers(resolveSuppliers(product.getShop().getId(), supplierIds == null ? List.of() : supplierIds));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.product(product));
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.PRODUCT_SUPPLIER_LINKED, "PRODUCT", product.getId(), product.getName(), changes);
        }
        return toResponse(productRepository.save(product));
    }

    /** Remove a single supplier association from a product. */
    @Transactional
    public ProductResponse removeSupplier(Long shopId, Long productId, Long supplierId) {
        Product product = lockProduct(shopId, productId);
        Map<String, String> before = ActivityChanges.product(product);
        product.getSuppliers().removeIf(s -> s.getId().equals(supplierId));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.product(product));
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.PRODUCT_SUPPLIER_UNLINKED, "PRODUCT", product.getId(), product.getName(), changes);
        }
        return toResponse(productRepository.save(product));
    }

    /** Returns the suppliers attached to a product as lightweight DTOs. */
    public List<SupplierMini> getSuppliers(Long shopId, Long productId) {
        Product product = findProduct(shopId, productId);
        return product.getSuppliers().stream()
                .map(s -> SupplierMini.builder().id(s.getId()).name(s.getName()).build())
                .toList();
    }

    /**
     * The shop's suppliers with these ids, as a Set for assignment. Only this shop's are looked
     * up, so another firm's id gets the same answer as one that doesn't exist.
     */
    private Set<Supplier> resolveSuppliers(Long shopId, List<Long> ids) {
        if (ids == null || ids.isEmpty()) return new HashSet<>();
        Set<Long> wanted = new HashSet<>(ids);
        if (wanted.size() > MAX_SUPPLIERS) {
            throw new BadRequestException("A product can have at most " + MAX_SUPPLIERS + " suppliers");
        }
        List<Supplier> found = supplierRepository.findByShopIdAndIdIn(shopId, wanted);
        if (found.size() != wanted.size()) {
            throw new BadRequestException("Supplier not found");
        }
        return new HashSet<>(found);
    }

    @Transactional
    public void softDelete(Long shopId, Long id) {
        Product product = lockProduct(shopId, id);
        boolean wasActive = !Boolean.FALSE.equals(product.getIsActive());
        product.setIsActive(false);
        productRepository.save(product);
        if (wasActive) {
            Map<String, String> was = ActivityChanges.product(product);
            was.put("Stock", Quantities.format(product.getStockQuantity()));
            activity.record(shopId, ActivityAction.PRODUCT_DELETED, "PRODUCT", product.getId(), product.getName(),
                    ActivityChanges.deleted(was));
        }
    }

    public List<com.server.dto.product.PriceHistoryResponse> getPriceHistory(Long shopId, Long productId) {
        findProduct(shopId, productId);
        return priceHistoryRepository.findByProductIdOrderByChangedAtDesc(productId)
                .stream()
                .map(ph -> com.server.dto.product.PriceHistoryResponse.builder()
                        .id(ph.getId())
                        .oldPrice(ph.getOldPrice())
                        .newPrice(ph.getNewPrice())
                        .changedBy(ph.getChangedBy().getName())
                        .changedAt(ph.getChangedAt().toString())
                        .build())
                .toList();
    }

    /** A product's unit as typed: trimmed, blank as PC; longer than 20 characters is refused. */
    /** A big unit as kept ("carton " is "CARTON"): null when none; refused without its pieces, or as the piece's own unit. */
    static String packUnit(String unit, BigDecimal size) {
        String u = unit == null ? null : unit.strip().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
        if (u == null || u.isEmpty()) {
            if (size != null) throw new BadRequestException("Type the big unit's name too, like CART or BOX.");
            return null;
        }
        if (u.length() > 20) throw new BadRequestException("A big unit's name can be at most 20 characters");
        if (size == null) throw new BadRequestException("Type how many pieces are in 1 " + u + ".");
        return u;
    }

    /** The pieces in the big unit: a whole number, 2 or more; null when there's no big unit. */
    static BigDecimal packSize(String unit, BigDecimal size) {
        if (unit == null || unit.isBlank() || size == null) return null;
        if (size.stripTrailingZeros().scale() > 0 || size.compareTo(BigDecimal.valueOf(2)) < 0
                || size.compareTo(BigDecimal.valueOf(1_000_000)) > 0) {
            throw new BadRequestException("Pieces in 1 " + unit.strip().toUpperCase(java.util.Locale.ROOT) + " must be a whole number, 2 or more.");
        }
        return size.setScale(0, java.math.RoundingMode.UNNECESSARY);
    }

    private static String unit(String typed) {
        String unit = Units.ofProduct(typed);
        if (unit == null) throw new BadRequestException("A unit can be at most " + Units.MAX + " characters");
        return unit;
    }

    private Product findProduct(Long shopId, Long id) {
        return productRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    /**
     * The product for a change, its row locked: a stock move (a sale, an adjust, a transfer) holds
     * the same lock, so an edit made meanwhile waits for it and then reads the stock and version it
     * left, instead of failing on the version when it saves.
     */
    /**
     * Units that are a box of pieces: a product sold in one can be opened into pieces ({@link #openBox}).
     * Every word voice knows as a big unit (CommandParserService.BIG_UNITS: a CART, a PETI, a BORI…),
     * so a product kept in its carton can be opened too (owner, 22 Nov 2026).
     */
    public static final Set<String> BOX_UNITS = Set.of("BOX", "BOXES", "DABBA", "CASE", "CASES", "CS", "CARTON", "CARTONS",
            "CARTOON", "CARTOONS", "CTN", "CTNS", "CART", "PETI", "PETTI", "PETHI", "BAG", "BAGS", "BORI", "KATTA",
            "DOZEN", "DOZ", "BUNDLE", "BUNDLES");

    /**
     * "Also sold as piece" (owner, 19 Nov 2026): a product sold by the box becomes a product of pieces
     * with the box as its big unit (1 BOX = 24 PC), in one go: its unit is the piece; the box's price
     * stays the box's (its pack price) and the piece's is the one given, else the box's ÷ the pieces;
     * its cost and low-stock level become a piece's; and every godown's stock becomes pieces (5 BOX →
     * 120 PC), each as an adjustment in the stock history. The MRP is left as it is. What was saved in
     * the box keeps its box ({@link #keepBoxLines}): "5 BOX" on a bill, an order or a purchase stays 5 BOX,
     * now 60 pieces. Moving stock needs INVENTORY_MANAGE besides PRODUCTS_MANAGE.
     */
    @Transactional
    public ProductResponse openBox(Long shopId, Long id, OpenBoxRequest request, User user) {
        Product product = stockService.lockProducts(shopId, List.of(id)).get(id);
        if (product == null) throw new ResourceNotFoundException("Product not found");
        String boxUnit = product.getUnit() == null ? "" : product.getUnit().strip().toUpperCase(Locale.ROOT);
        if (!BOX_UNITS.contains(boxUnit)) {
            throw new BadRequestException(product.getName() + " is sold by the " + (boxUnit.isEmpty() ? "piece" : boxUnit)
                    + ", not by a box: give it a box size instead");
        }
        if (product.getPackUnit() != null || product.getPackSize() != null) {
            throw new BadRequestException(product.getName() + " already has a box size");
        }
        String pieceUnit = Units.ofProduct(request.getPieceUnit());
        if (pieceUnit == null) throw new BadRequestException("The piece unit can be at most " + Units.MAX + " characters");
        pieceUnit = pieceUnit.toUpperCase(Locale.ROOT);
        if (pieceUnit.equals(boxUnit)) throw new BadRequestException("The piece's unit can't be " + boxUnit + " too");
        BigDecimal pieces = BigDecimal.valueOf(request.getPiecesPerBox());

        StockService.Stock stock = stockService.hold(List.of(product));
        Map<Long, BigDecimal> rows = stock.byWarehouse(product);
        if (rows.values().stream().anyMatch(q -> q.signum() != 0) && !mayChangeStock()) {
            throw new ForbiddenException("Opening " + product.getName() + " into pieces changes its stock: only someone who may adjust stock can do it");
        }

        Map<String, String> before = ActivityChanges.product(product);
        BigDecimal stockBefore = Quantities.orZero(product.getStockQuantity());
        BigDecimal boxPrice = product.getSellingPrice() == null ? BigDecimal.ZERO : product.getSellingPrice();
        BigDecimal piecePrice = request.getPiecePrice() != null ? request.getPiecePrice()
                : boxPrice.signum() > 0 ? boxPrice.divide(pieces, 2, java.math.RoundingMode.HALF_UP) : boxPrice;
        if (piecePrice.compareTo(boxPrice) != 0) {
            priceHistoryRepository.save(PriceHistory.builder()
                    .product(product).oldPrice(boxPrice).newPrice(piecePrice).changedBy(user).build());
        }

        product.setPackUnit(boxUnit);
        product.setPackSize(pieces);
        product.setPackPrice(boxPrice.signum() > 0 ? boxPrice : null);
        product.setSellingPrice(piecePrice);
        if (piecePrice.signum() > 0) product.setIncomplete(false);
        if (product.getCostPrice() != null && product.getCostPrice().signum() > 0) {
            product.setCostPrice(product.getCostPrice().divide(pieces, 2, java.math.RoundingMode.HALF_UP));
        }
        if (product.getLowStockThreshold() != null) product.setLowStockThreshold(product.getLowStockThreshold().multiply(pieces));
        product.setUnit(pieceUnit);

        // Each godown's boxes become pieces: n boxes are n × pieces, so each moves by n × (pieces − 1).
        String reason = "Opened into pieces: 1 " + boxUnit + " = " + request.getPiecesPerBox() + " " + pieceUnit;
        BigDecimal more = pieces.subtract(BigDecimal.ONE);
        for (Map.Entry<Long, BigDecimal> row : new java.util.TreeMap<>(rows).entrySet()) {
            if (row.getValue().signum() == 0) continue;
            Warehouse warehouse = warehouseRepository.findByIdAndShopId(row.getKey(), shopId)
                    .orElseThrow(() -> new IllegalStateException("Warehouse " + row.getKey() + " isn't this firm's"));
            stockService.move(stock, product, warehouse, row.getValue().multiply(more), StockHistory.ChangeType.ADJUSTMENT,
                    reason, null, user, false);
        }
        stockService.save(stock);
        String keptLines = keepBoxLines(product.getId(), boxUnit, pieces);

        List<ActivityChanges.Change> changes = new ArrayList<>(ActivityChanges.diff(before, ActivityChanges.product(product)));
        if (stockBefore.signum() != 0) {
            changes.add(new ActivityChanges.Change("Stock", Units.withQuantity(stockBefore, boxUnit),
                    Units.withQuantity(Quantities.orZero(product.getStockQuantity()), pieceUnit)));
        }
        if (!keptLines.isEmpty()) changes.add(new ActivityChanges.Change("Kept in " + boxUnit, "", keptLines));
        activity.record(shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(), changes);
        return toResponse(productRepository.save(product));
    }

    /**
     * A product opened into pieces keeps what was saved in its box (owner, 22 Nov 2026: "its original
     * unit should be preserved"): its bill, order and purchase lines in the box (or with no unit: the
     * product's own then) become box lines of {@code pieces}, as if billed with "+1 BOX", so "5 BOX"
     * stays 5 BOX at the box's price, and a return, a load, a cancel or billing the order moves 60
     * pieces, never 5. Pending purchase plans have no unit of their own: their quantity becomes pieces.
     * Lines in another unit (the product's unit before an earlier change) are left as they are. The
     * product is locked, so no bill or purchase of it is being saved meanwhile. What was kept, as
     * "3 bill lines, 1 purchase line", or "" when none.
     */
    private String keepBoxLines(Long productId, String boxUnit, BigDecimal pieces) {
        String inBox = " AND pack_size IS NULL AND (unit IS NULL OR upper(btrim(unit)) = ?)";
        int bills = jdbc.update("UPDATE bill_items SET pack_size = ?, unit = COALESCE(unit, ?) WHERE product_id = ?" + inBox,
                pieces, boxUnit, productId, boxUnit);
        int purchases = jdbc.update("UPDATE purchase_items SET pack_size = ?, unit = COALESCE(unit, ?) WHERE product_id = ?" + inBox,
                pieces, boxUnit, productId, boxUnit);
        int plans = jdbc.update("UPDATE purchase_plans SET quantity = quantity * ? WHERE product_id = ? AND status = 'PENDING'",
                pieces, productId);
        List<String> kept = new ArrayList<>();
        if (bills > 0) kept.add(bills + " bill line" + (bills == 1 ? "" : "s"));
        if (purchases > 0) kept.add(purchases + " purchase line" + (purchases == 1 ? "" : "s"));
        if (plans > 0) kept.add(plans + " purchase plan" + (plans == 1 ? "" : "s") + " in pieces");
        return String.join(", ", kept);
    }

    /** The signed-in person may adjust stock (INVENTORY_MANAGE in this firm). */
    private static boolean mayChangeStock() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "INVENTORY_MANAGE".equals(a.getAuthority()));
    }

    private Product lockProduct(Long shopId, Long id) {
        return productRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
    }

    private ProductResponse toResponse(Product p) {
        // Materialise the lazy supplier set inside the active transaction so
        // controllers/JSON serializers don't trigger LazyInitializationException.
        List<SupplierMini> supplierMinis = p.getSuppliers() == null ? List.of()
                : p.getSuppliers().stream()
                        .map(s -> SupplierMini.builder().id(s.getId()).name(s.getName()).build())
                        .toList();
        return ProductResponse.builder()
                .id(p.getId())
                .name(p.getName())
                .barcode(p.getBarcode())
                .company(p.getCompany())
                .sellingPrice(p.getSellingPrice())
                .wholesalePrice(p.getWholesalePrice())
                .costPrice(p.getCostPrice())
                .mrp(p.getMrp())
                .packUnit(p.getPackUnit())
                .packSize(p.getPackSize())
                .packPrice(p.getPackPrice())
                .extra(firmColumns.shown(p.getExtra()))
                .categoryId(p.getCategory() != null ? p.getCategory().getId() : null)
                .categoryName(p.getCategory() != null ? p.getCategory().getName() : null)
                .shopId(p.getShop().getId())
                .stockQuantity(p.getStockQuantity())
                .lowStockThreshold(p.getLowStockThreshold())
                .unit(p.getUnit())
                .isActive(p.getIsActive())
                .incomplete(Boolean.TRUE.equals(p.getIncomplete()))
                .suppliers(supplierMinis)
                .build();
    }
}
