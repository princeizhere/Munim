package com.server.service;

import com.server.dto.purchase.*;
import com.server.exception.BadRequestException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Amounts;
import com.server.util.MultiRowInsert;
import com.server.util.BusinessZone;
import com.server.util.Quantities;
import com.server.util.Units;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Year;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PurchaseService {

    /** Every product a bill brings in needs an MRP (owner, 13 Nov 2026). Off only for older tests' fixtures. */
    @org.springframework.beans.factory.annotation.Value("${munim.mrp-required:true}")
    private boolean mrpRequired = true;

    /** Shown for a line whose product row is gone altogether (never expected: products are only deactivated). */
    private static final String DELETED_PRODUCT = "Deleted product";

    private final PurchaseRepository purchaseRepository;
    private final ProductRepository productRepository;
    private final SupplierRepository supplierRepository;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final StockHistoryRepository stockHistoryRepository;
    private final PurchasePlanService purchasePlanService;
    private final StockService stockService;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final PurchaseItemRepository purchaseItemRepository;
    private final CategoryRepository categoryRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final FirmColumnsService firmColumns;
    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    /** A purchase of the firm's products only (no new product on any line). */
    @Transactional
    public PurchaseResponse create(Long shopId, Long userId, CreatePurchaseRequest request) {
        return create(shopId, userId, request, false);
    }

    /**
     * Records a purchase. A line may carry a product the firm doesn't have yet ({@code newProduct}):
     * it is made here, in the same transaction, with the purchase's stock as its first stock
     * (owner, 3 Nov 2026: found on the bill, add stock; not found, make the product). A product
     * with that name made meanwhile is used instead. Making products is for whoever may manage the
     * catalogue ({@code canAddProducts}: the Owner and a Manager); anyone else is refused.
     */
    @Transactional
    public PurchaseResponse create(Long shopId, Long userId, CreatePurchaseRequest request, boolean canAddProducts) {
        // Retried save (timeout, dropped reply, double tap): hand back the purchase that was
        // already saved. The lock makes a concurrent retry wait for the first save.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            entityManager.createNativeQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
                    .setParameter("key", "purchase:" + shopId + ":" + requestId)
                    .getSingleResult();
            Optional<Purchase> existing = purchaseRepository.findByShopIdAndClientRequestId(shopId, requestId);
            if (existing.isPresent()) {
                return toResponse(existing.get());
            }
        }

        Shop shop = shopRepository.findById(shopId).orElseThrow();
        User user = userRepository.findById(userId).orElseThrow();
        // The supplier is locked first (the supplier, then plans, then products: the order every
        // change to what a supplier is owed uses). A supplier payment at the same moment then
        // either lists this purchase or waits for it.
        Supplier supplier = supplierRepository.findByIdAndShopIdForUpdate(request.getSupplierId(), shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Supplier not found"));
        // Goods arrive into this warehouse (the shop's default when none is chosen).
        Warehouse warehouse = stockService.resolve(shopId, request.getWarehouseId());
        // Each line's godown: its own when given (owner, 10 Nov 2026: a bill's products may go to
        // different godowns), else the purchase's. Each is the firm's and active, or refused.
        Map<Long, Warehouse> godowns = new java.util.HashMap<>();
        godowns.put(warehouse.getId(), warehouse);
        List<Warehouse> lineGodowns = new ArrayList<>(request.getItems().size());
        for (PurchaseItemRequest itemReq : request.getItems()) {
            Long wid = itemReq.getWarehouseId();
            lineGodowns.add(wid == null ? warehouse : godowns.computeIfAbsent(wid, id -> stockService.resolve(shopId, id)));
        }
        // The firm's categories by name in lower case, read when a line first names one.
        Map<String, Category> categories = new java.util.HashMap<>();

        // Each line's product: the one it names, or the new one made (or found by name) for it.
        List<Long> productIds = productsFor(shopId, shop, supplier, request.getItems(), canAddProducts, categories);

        // Plans this purchase fulfils: locked and checked before anything is written, so a
        // plan that was bought already, or whose product isn't on this purchase, refuses the
        // whole purchase.
        List<PurchasePlan> plans = purchasePlanService.lockPending(shopId, request.getFulfillsPlanIds(), productIds);

        List<PurchaseItem> items = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        // Lock every product up front, in id order, so two purchases with the same products
        // in a different order wait for each other instead of deadlocking. Only this firm's
        // products are locked; any other id is refused below.
        Map<Long, Product> locked = stockService.lockProducts(shopId, productIds);
        StockService.Stock stock = stockService.hold(locked.values());
        if (mrpRequired) requireMrps(request.getItems(), productIds, locked);
        requirePrices(request.getItems(), productIds, locked);
        if (canAddProducts) setProductDetails(shopId, shop, user, request.getItems(), productIds, locked, categories);

        for (int at = 0; at < request.getItems().size(); at++) {
            PurchaseItemRequest itemReq = request.getItems().get(at);
            // Missing when it was deleted or isn't this firm's.
            Product product = locked.get(productIds.get(at));
            if (product == null) {
                throw new ResourceNotFoundException("Product not found: " + productIds.get(at));
            }

            // No cost on the line (optional since 19 Nov 2026): it adds nothing to the total.
            BigDecimal itemTotal = itemReq.getCostPrice() == null ? BigDecimal.ZERO
                    : Quantities.billedTotal(itemReq.getCostPrice(), itemReq.getQuantity(), itemReq.getAmount());
            // Its column holds at most Rs 9,99,99,999.99 (numeric(10,2)), the purchase's total 100 times that.
            if (itemTotal.compareTo(Amounts.MAX_LINE) > 0) {
                throw new BadRequestException("The line for " + product.getName() + " comes to " + ActivityChanges.rupees(itemTotal)
                        + ", more than one line can be (" + ActivityChanges.rupees(Amounts.MAX_LINE)
                        + "). Check its quantity and cost.");
            }

            PurchaseItem purchaseItem = PurchaseItem.builder()
                    .product(product)
                    .quantity(itemReq.getQuantity())
                    .unit(product.getUnit())
                    .warehouse(lineGodowns.get(at))
                    .costPrice(itemReq.getCostPrice() != null ? itemReq.getCostPrice() : BigDecimal.ZERO)
                    .totalPrice(itemTotal)
                    .build();
            items.add(purchaseItem);
            totalAmount = totalAmount.add(itemTotal);

            // Increase stock in the line's godown
            stockService.move(stock, product, lineGodowns.get(at), itemReq.getQuantity(), StockHistory.ChangeType.PURCHASE,
                    null, null, user, false);
        }

        // The bill's charges beyond its lines (13 Nov 2026): carting, tax, round-off, or a discount
        // on the whole bill (negative). In the total, so the supplier's due is the bill's grand total.
        BigDecimal otherCharges = request.getOtherCharges() == null ? BigDecimal.ZERO
                : request.getOtherCharges().setScale(2, java.math.RoundingMode.HALF_UP);
        if (otherCharges.signum() != 0) {
            totalAmount = totalAmount.add(otherCharges);
            if (totalAmount.signum() <= 0) {
                throw new BadRequestException("Other charges of " + ActivityChanges.rupees(otherCharges)
                        + " would take the purchase to Rs 0 or less. Check them.");
            }
        }
        if (totalAmount.compareTo(Amounts.MAX_TOTAL) > 0) {
            throw new BadRequestException("The purchase comes to " + ActivityChanges.rupees(totalAmount)
                    + ", more than one purchase can be (" + ActivityChanges.rupees(Amounts.MAX_TOTAL)
                    + "). Split it into two purchases.");
        }
        BigDecimal paidAmount = request.getPaidAmount() != null ? request.getPaidAmount() : BigDecimal.ZERO;
        if (paidAmount.signum() < 0) {
            throw new BadRequestException("Paid amount cannot be negative");
        }
        if (paidAmount.compareTo(totalAmount) > 0) {
            // Tolerate a paisa of rounding; anything more is a mistake.
            if (paidAmount.subtract(totalAmount).compareTo(new BigDecimal("0.01")) > 0) {
                throw new BadRequestException("Paid amount Rs " + paidAmount + " is more than the purchase total Rs " + totalAmount);
            }
            paidAmount = totalAmount;
        }
        BigDecimal dueAmount = totalAmount.subtract(paidAmount);
        Purchase.PaymentMode paymentMode = null;
        if (paidAmount.signum() > 0 && request.getPaymentMode() != null && !request.getPaymentMode().isBlank()) {
            try {
                paymentMode = Purchase.PaymentMode.valueOf(request.getPaymentMode().trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("Unknown payment mode: " + request.getPaymentMode());
            }
        }
        stockService.save(stock);

        Purchase purchase = Purchase.builder()
                .clientRequestId(requestId)
                .supplier(supplier)
                .shop(shop)
                .warehouse(warehouse)
                .createdBy(user)
                .totalAmount(totalAmount)
                .otherCharges(otherCharges.signum() != 0 ? otherCharges : null)
                .paidAmount(paidAmount)
                .paidAtPurchase(paidAmount)
                .paymentMode(paymentMode)
                .dueAmount(dueAmount)
                .notes(request.getNotes())
                .supplierReference(request.getSupplierReference())
                .status(Purchase.Status.RECEIVED)
                .build();

        purchase = purchaseRepository.save(purchase);
        // Assign sequential per-shop PO number after we have the row id
        purchase.setPurchaseNumber(String.format("PUR-%d-%04d", Year.now().getValue(), purchase.getId()));
        purchase = purchaseRepository.save(purchase);
        insertLines(purchase, items);

        // Update supplier due. The supplier was read under its row lock above, so a payment or
        // another purchase saved together isn't lost.
        if (dueAmount.compareTo(BigDecimal.ZERO) > 0) {
            supplier.setTotalDue(supplier.getTotalDue().add(dueAmount));
            supplierRepository.save(supplier);
        }

        // Mark the plans this purchase fulfils (locked and checked above)
        purchasePlanService.markFulfilled(plans, purchase);

        activity.record(shopId, ActivityAction.PURCHASE_CREATED, "PURCHASE", purchase.getId(), line(purchase),
                ActivityChanges.created(ActivityChanges.purchase(purchase)));
        Map<Long, String> names = new java.util.HashMap<>();
        locked.forEach((id, product) -> names.put(id, product.getName()));
        return toResponse(purchase, names);
    }

    /**
     * Owner, 14 Nov 2026: every product a bill brings in ends up with a selling price (the line's, a new
     * product's, or its own in Munim), and no line's sale or cost price is above its MRP per piece (the
     * line's MRP, else the product's; times the line's pack when it's in cases). Refused naming the first
     * few: "Type the sale price for Maggi to save.", "The sale price is above the MRP for Maggi. Check them."
     */
    private static void requirePrices(List<PurchaseItemRequest> lines, List<Long> productIds, Map<Long, Product> locked) {
        java.util.LinkedHashSet<String> noPrice = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> saleAbove = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> costAbove = new java.util.LinkedHashSet<>();
        for (int at = 0; at < lines.size(); at++) {
            PurchaseItemRequest line = lines.get(at);
            Product product = locked.get(productIds.get(at));
            if (product == null) continue; // refused below as not found
            BigDecimal selling = line.getSellingPrice();
            if ((selling == null || selling.signum() <= 0) && line.getNewProduct() != null) selling = line.getNewProduct().getSellingPrice();
            boolean typed = selling != null && selling.signum() > 0;
            if (!typed && (product.getSellingPrice() == null || product.getSellingPrice().signum() <= 0)) noPrice.add(product.getName());
            BigDecimal mrp = line.getMrp() != null && line.getMrp().signum() > 0 ? line.getMrp() : product.getMrp();
            BigDecimal limit = ImportValues.priceLimit(mrp, line.getPack() == null ? null : BigDecimal.valueOf(line.getPack()));
            if (ImportValues.above(selling, limit)) saleAbove.add(product.getName());
            if (ImportValues.above(line.getCostPrice(), limit)) costAbove.add(product.getName());
        }
        if (!noPrice.isEmpty()) throw new BadRequestException(ImportValues.typeTheSalePrice(noPrice));
        if (!saleAbove.isEmpty()) throw new BadRequestException(ImportValues.salePriceAboveMrp(saleAbove));
        if (!costAbove.isEmpty()) throw new BadRequestException(ImportValues.costPriceAboveMrp(costAbove));
    }

    /**
     * Every product a bill brings in ends up with an MRP (owner, 13 Nov 2026): the line's (above 0),
     * or the product's own in Munim. A new product made without one has none, so it is refused too.
     * Refused naming the first few, e.g. "Type the MRP for Maggi, Sugar 1kg to save."
     */
    private static void requireMrps(List<PurchaseItemRequest> lines, List<Long> productIds, Map<Long, Product> locked) {
        java.util.LinkedHashSet<String> missing = new java.util.LinkedHashSet<>();
        for (int at = 0; at < lines.size(); at++) {
            BigDecimal mrp = lines.get(at).getMrp();
            if (mrp != null && mrp.signum() > 0) continue;
            Product product = locked.get(productIds.get(at));
            if (product == null) continue; // refused below as not found
            if (product.getMrp() != null && product.getMrp().signum() > 0) continue;
            missing.add(product.getName());
        }
        if (missing.isEmpty()) return;
        throw new BadRequestException(ImportValues.typeTheMrp(missing));
    }

    /**
     * The product of each line, in order: its {@code productId}, or for a {@code newProduct} the
     * firm's active product of that name (made meanwhile, or earlier on this bill), else a new one:
     * the line's cost as its cost price, its selling price when given (else saved needing one), its
     * company and category when given (the firm's category of that name in any capitals, else added),
     * no opening stock (the purchase brings it), in the default godown, logged as made.
     */
    private List<Long> productsFor(Long shopId, Shop shop, Supplier supplier, List<PurchaseItemRequest> lines,
                                   boolean canAddProducts, Map<String, Category> categories) {
        List<Long> ids = new ArrayList<>(lines.size());
        Warehouse home = null;
        // One product per name: a purchase making these names at the same time waits here, then finds them.
        // Every name locked first, in name order, so two purchases making the same names never deadlock.
        // A new category's name is locked the same way, so two purchases never add it twice.
        java.util.SortedSet<String> keys = new java.util.TreeSet<>();
        for (PurchaseItemRequest line : lines) {
            PurchaseItemRequest.NewProduct made = line.getNewProduct();
            if (made == null) {
                // A category typed for a product the firm has may be added too (setProductDetails).
                String category = canAddProducts ? cleaned(line.getCategory()) : null;
                if (category != null) keys.add("category-name:" + shopId + ":" + category.toLowerCase(Locale.ROOT));
                continue;
            }
            if (made.getName() != null && !made.getName().isBlank()) keys.add("product-name:" + shopId + ":" + nameKey(made.getName()));
            String category = cleaned(made.getCategory());
            if (category != null) keys.add("category-name:" + shopId + ":" + category.toLowerCase(Locale.ROOT));
        }
        for (String key : keys) {
            entityManager.createNativeQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
                    .setParameter("key", key)
                    .getSingleResult();
        }
        for (PurchaseItemRequest line : lines) {
            PurchaseItemRequest.NewProduct made = line.getNewProduct();
            if (made == null) {
                ids.add(line.getProductId());
                continue;
            }
            String name = made.getName() == null ? "" : made.getName().strip().replaceAll("\\s+", " ");
            if (name.isEmpty()) throw new BadRequestException("Product name is required");
            if (name.length() > 200) throw new BadRequestException("A product name can be at most 200 characters: " + name);
            String key = nameKey(name);
            Optional<Product> same = sameProduct(shopId, key, line.getMrp());
            if (same.isPresent()) {
                ids.add(same.get().getId());
                continue;
            }
            if (!canAddProducts) {
                throw new com.server.exception.ForbiddenException("Only the Owner or a Manager can add new products. Pick a product"
                        + " the firm has for \u201c" + name + "\u201d, or leave that line out.");
            }
            String unit = Units.ofProduct(made.getUnit());
            if (unit == null) {
                throw new BadRequestException("The unit of " + name + " can be at most " + Units.MAX + " characters");
            }
            BigDecimal selling = made.getSellingPrice() != null && made.getSellingPrice().signum() > 0 ? made.getSellingPrice() : null;
            String company = cleaned(made.getCompany());
            if (company != null && company.length() > 100) {
                throw new BadRequestException("The company of " + name + " can be at most 100 characters");
            }
            String categoryName = cleaned(made.getCategory());
            if (categoryName != null && categoryName.length() > 100) {
                throw new BadRequestException("The category of " + name + " can be at most 100 characters");
            }
            Category category = categoryName != null ? categoryNamed(shopId, shop, categoryName, categories) : null;
            Product product = productRepository.save(Product.builder()
                    .name(name)
                    .unit(unit)
                    .company(company)
                    .category(category)
                    .sellingPrice(selling != null ? selling : BigDecimal.ZERO)
                    .incomplete(selling == null)
                    .costPrice(line.getCostPrice())
                    .mrp(line.getMrp())
                    .shop(shop)
                    .stockQuantity(BigDecimal.ZERO)
                    .lowStockThreshold(BigDecimal.TEN)
                    .build());
            if (home == null) home = stockService.defaultWarehouse(shopId);
            stockService.placeOpeningStock(product, home);
            Map<String, String> fields = ActivityChanges.product(product);
            fields.put("Added from", "Bill of " + supplier.getName());
            activity.record(shopId, ActivityAction.PRODUCT_CREATED, "PRODUCT", product.getId(), product.getName(),
                    ActivityChanges.created(fields));
            ids.add(product.getId());
        }
        return ids;
    }

    /**
     * The firm's product a new line's name is (owner, 15 Nov 2026: the MRP tells same-named products
     * apart, "Kit Kat" 10 and "Kit Kat" 50): with an MRP on the line, the one of that name at that
     * MRP, else one of that name with no MRP; without one, the first of that name, as before.
     */
    private Optional<Product> sameProduct(Long shopId, String key, BigDecimal mrp) {
        if (mrp == null) return productRepository.findActiveByNameKey(shopId, key);
        List<Product> named = productRepository.findAllActiveByNameKey(shopId, key);
        for (Product p : named) {
            if (p.getMrp() != null && p.getMrp().compareTo(mrp) == 0) return Optional.of(p);
        }
        for (Product p : named) {
            if (p.getMrp() == null) return Optional.of(p);
        }
        return Optional.empty();
    }

    /**
     * The firm's category of that name in any capitals, else added (its name locked first, in
     * productsFor). {@code categories} is the firm's by lower-case name, read on first use.
     */
    private Category categoryNamed(Long shopId, Shop shop, String name, Map<String, Category> categories) {
        if (!categories.containsKey("")) {
            categories.put("", null); // read: names are never blank
            for (Category c : categoryRepository.findByShopId(shopId)) {
                categories.putIfAbsent(c.getName().strip().toLowerCase(Locale.ROOT), c);
            }
        }
        String key = name.toLowerCase(Locale.ROOT);
        Category category = categories.get(key);
        if (category == null) {
            category = categoryRepository.save(Category.builder().name(name).shop(shop).build());
            categories.put(key, category);
        }
        return category;
    }

    /** Trimmed, spaces run together; blank is null. */
    private static String cleaned(String text) {
        if (text == null) return null;
        String t = text.strip().replaceAll("\\s+", " ");
        return t.isEmpty() ? null : t;
    }

    /**
     * The MRP a line gives (read off the supplier's bill), and the selling price, category and company
     * typed on it, set on its product when they differ and logged as a product edit (a new selling
     * price in its price history too; a product that had none is complete from then on; a category
     * the firm hasn't got is added). Only for whoever may change products (PRODUCTS_MANAGE); for anyone
     * else all are left as they were. A blank category or company leaves it as it is. The first line
     * of a product wins when a bill has it twice.
     */
    private void setProductDetails(Long shopId, Shop shop, User user, List<PurchaseItemRequest> lines, List<Long> productIds,
                                   Map<Long, Product> locked, Map<String, Category> categories) {
        java.util.Set<Long> done = new java.util.HashSet<>();
        List<com.server.dto.columns.ColumnDef> mine = null;
        for (int at = 0; at < lines.size(); at++) {
            PurchaseItemRequest line = lines.get(at);
            BigDecimal mrp = line.getMrp();
            BigDecimal selling = line.getSellingPrice();
            Product product = locked.get(productIds.get(at));
            if (product == null || !done.add(product.getId())) continue;
            // The firm's own Products columns read from the bill (owner, 22 Nov 2026): the latest bill updates them.
            if (line.getExtra() != null && !line.getExtra().isEmpty()) {
                if (mine == null) mine = firmColumns.mine(shopId, "products");
                Map<String, String> was = firmColumns.named(shopId, "products", product.getExtra());
                String extra = firmColumns.fill(mine, product.getExtra(), line.getExtra());
                if (!java.util.Objects.equals(extra, product.getExtra())) {
                    product.setExtra(extra);
                    Map<String, String> before = new LinkedHashMap<>(was);
                    Map<String, String> after = new LinkedHashMap<>(firmColumns.named(shopId, "products", extra));
                    List<ActivityChanges.Change> changes = ActivityChanges.diff(before, after);
                    if (!changes.isEmpty() && line.getNewProduct() == null) {
                        activity.record(shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(), changes);
                    }
                }
            }
            boolean newMrp = mrp != null && mrp.signum() > 0 && (product.getMrp() == null || product.getMrp().compareTo(mrp) != 0);
            boolean newSelling = selling != null && selling.signum() > 0
                    && (product.getSellingPrice() == null || product.getSellingPrice().compareTo(selling) != 0);
            // Category and company: only on a line naming a product the firm had (a new one's are set as it's made).
            String company = line.getNewProduct() == null ? cleaned(line.getCompany()) : null;
            if (company != null && company.length() > 100) {
                throw new BadRequestException("The company of " + product.getName() + " can be at most 100 characters");
            }
            String categoryName = line.getNewProduct() == null ? cleaned(line.getCategory()) : null;
            if (categoryName != null && categoryName.length() > 100) {
                throw new BadRequestException("The category of " + product.getName() + " can be at most 100 characters");
            }
            boolean newCompany = company != null && !company.equals(product.getCompany());
            boolean newCategory = categoryName != null && (product.getCategory() == null
                    || !product.getCategory().getName().strip().equalsIgnoreCase(categoryName));
            // The big unit it came in ("CART" of 180), kept when the product has none (owner, 15 Nov 2026).
            String caseUnit = cleaned(line.getCaseUnit());
            boolean newPack = caseUnit != null && caseUnit.length() <= 20 && line.getCaseSize() != null
                    && line.getCaseSize() >= 2 && product.getPackUnit() == null;
            if (!newMrp && !newSelling && !newCompany && !newCategory && !newPack) continue;
            Map<String, String> before = ActivityChanges.product(product);
            if (newMrp) product.setMrp(mrp);
            if (newPack) {
                product.setPackUnit(caseUnit.toUpperCase(Locale.ROOT));
                product.setPackSize(BigDecimal.valueOf(line.getCaseSize()));
            }
            if (newCompany) product.setCompany(company);
            if (newCategory) product.setCategory(categoryNamed(shopId, shop, categoryName, categories));
            if (newSelling) {
                priceHistoryRepository.save(PriceHistory.builder().product(product)
                        .oldPrice(product.getSellingPrice() != null ? product.getSellingPrice() : BigDecimal.ZERO)
                        .newPrice(selling).changedBy(user).build());
                product.setSellingPrice(selling);
                if (Boolean.TRUE.equals(product.getIncomplete())) product.setIncomplete(false);
            }
            List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.product(product));
            if (!changes.isEmpty()) {
                activity.record(shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(), changes);
            }
        }
    }

    /** A product name as names are compared: lower case, spaces trimmed and run together. */
    public static String nameKey(String name) {
        return name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /**
     * A new purchase's lines, saved in one statement (through JPA each would take a round trip of its
     * own: their ids are made by the database) and read back, in order, as the purchase's lines.
     */
    private void insertLines(Purchase purchase, List<PurchaseItem> lines) {
        MultiRowInsert.insert(jdbc, "purchase_items", "purchase_id, product_id, warehouse_id, quantity, unit, cost_price, total_price",
                lines, (ps, at, i) -> {
                    ps.setLong(at++, purchase.getId());
                    ps.setLong(at++, i.getProduct().getId());
                    ps.setObject(at++, i.getWarehouse() != null ? i.getWarehouse().getId() : null, java.sql.Types.BIGINT);
                    ps.setBigDecimal(at++, i.getQuantity());
                    ps.setString(at++, i.getUnit());
                    ps.setBigDecimal(at++, i.getCostPrice());
                    ps.setBigDecimal(at++, i.getTotalPrice());
                    return at;
                });
        purchase.getItems().addAll(purchaseItemRepository.findByPurchaseIdOrderByIdAsc(purchase.getId()));
    }

    /** A purchase in one line for the activity log: "PUR-2026-0004 · Salt Supplier · Rs 2,000". */
    private static String line(Purchase p) {
        return p.getPurchaseNumber() + " · " + (p.getSupplier() != null ? p.getSupplier().getName() : "No supplier")
                + " · " + ActivityChanges.rupees(p.getTotalAmount());
    }

    /**
     * Cancel a previously-saved purchase: reverses every stock-in line, reduces
     * the supplier's outstanding due by whatever was unpaid, and writes a
     * StockHistory row per item with PURCHASE_CANCELLED.
     * <p>
     * All of it or nothing: every line must still be in full in the warehouse it was
     * received into. Otherwise (moved to another warehouse, or sold) the cancel is
     * refused, saying what is missing: taking back less than was received while
     * removing the whole due would leave goods in stock that nobody owes for.
     */
    @Transactional
    public PurchaseResponse cancel(Long shopId, Long id, Long userId) {
        // Locked before the status check, so two cancels at once can't both pass it
        // (the second waits, then sees CANCELLED). Its supplier is locked first (the order a
        // supplier payment uses); only the supplier's id is read before that.
        purchaseRepository.findSupplierIdByIdAndShopId(id, shopId)
                .ifPresent(supplierId -> supplierRepository.findByIdAndShopIdForUpdate(supplierId, shopId));
        Purchase purchase = purchaseRepository.findByIdAndShopIdForUpdate(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase not found"));
        if (purchase.getStatus() == Purchase.Status.CANCELLED) {
            throw new BadRequestException("Purchase is already cancelled");
        }
        User user = userRepository.findById(userId).orElseThrow();
        // Reverse each item's stock impact. Products locked in id order (the supplier and the
        // purchase are locked already).
        Map<Long, Product> products = stockService.lockProducts(shopId, purchase.getItems().stream()
                .map(i -> i.getProduct().getId()).toList());
        StockService.Stock stock = stockService.hold(products.values());
        // The goods come back out of the warehouse they arrived in. Check every line is
        // still there in full before changing anything (a product on two lines counts once).
        // Each line went into its own godown (older purchases: the purchase's, else the default).
        Warehouse warehouse = stockService.orDefault(purchase.getWarehouse(), shopId);
        Map<Long, Warehouse> godowns = new LinkedHashMap<>();
        Map<List<Long>, BigDecimal> received = new LinkedHashMap<>();
        for (PurchaseItem item : purchase.getItems()) {
            Warehouse into = item.getWarehouse() != null ? item.getWarehouse() : warehouse;
            godowns.putIfAbsent(into.getId(), into);
            // A product deleted since has no stock to take back.
            if (products.containsKey(item.getProduct().getId())) {
                // In pieces: a line bought by the box before the product was opened into pieces is boxes.
                received.merge(List.of(item.getProduct().getId(), into.getId()), item.pieces(item.getQuantity()), BigDecimal::add);
            }
        }
        List<String> missing = new ArrayList<>();
        for (Map.Entry<List<Long>, BigDecimal> line : received.entrySet()) {
            Product product = products.get(line.getKey().get(0));
            Warehouse into = godowns.get(line.getKey().get(1));
            BigDecimal held = stock.available(product, into).max(BigDecimal.ZERO);
            if (held.compareTo(line.getValue()) < 0) {
                BigDecimal gap = line.getValue().subtract(held);
                missing.add(Units.withQuantity(gap, product.getUnit()) + " of " + product.getName()
                        + (godowns.size() > 1 ? " in " + into.getName() : ""));
            }
        }
        if (!missing.isEmpty()) {
            if (godowns.size() > 1) {
                throw new BadRequestException("Can't cancel this purchase: missing " + joinAnd(missing)
                        + ", where it was received. Move the goods back there, then cancel.");
            }
            Warehouse only = godowns.values().iterator().next();
            throw new BadRequestException("Can't cancel this purchase: " + only.getName()
                    + ", where it was received, is missing " + joinAnd(missing)
                    + ". Move the goods back to " + only.getName() + ", then cancel.");
        }
        for (PurchaseItem item : purchase.getItems()) {
            Product product = products.get(item.getProduct().getId());
            if (product == null) continue; // product deleted since — no stock to take back
            Warehouse into = item.getWarehouse() != null ? godowns.get(item.getWarehouse().getId()) : warehouse;
            stockService.move(stock, product, into, item.pieces(item.getQuantity()).negate(), StockHistory.ChangeType.PURCHASE_CANCELLED,
                    "Purchase cancelled: " + purchase.getPurchaseNumber(), purchase.getId(), user, true);
        }
        stockService.save(stock);

        // Reverse the supplier's outstanding due (the unpaid portion), re-read under its row
        // lock (taken above) so a payment saved just before isn't overwritten.
        if (purchase.getDueAmount() != null && purchase.getDueAmount().compareTo(BigDecimal.ZERO) > 0) {
            Supplier supplier = purchase.getSupplier();
            entityManager.refresh(supplier, LockModeType.PESSIMISTIC_WRITE);
            BigDecimal newDue = supplier.getTotalDue().subtract(purchase.getDueAmount());
            if (newDue.compareTo(BigDecimal.ZERO) < 0) newDue = BigDecimal.ZERO;
            supplier.setTotalDue(newDue);
            supplierRepository.save(supplier);
        }

        purchase.setStatus(Purchase.Status.CANCELLED);
        activity.record(shopId, ActivityAction.PURCHASE_CANCELLED, "PURCHASE", purchase.getId(), line(purchase),
                List.of(new ActivityChanges.Change("Status", "Received", "Cancelled")));
        // Answered as the list shows it (who cancelled it included): the page puts it in place of the row.
        PurchaseResponse out = toResponse(purchaseRepository.save(purchase));
        addCancelledBy(shopId, List.of(out));
        return out;
    }

    /** "a", "a and b", "a, b and c". */
    private static String joinAnd(List<String> parts) {
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    /**
     * A page of purchases, newest first. {@code q} matches a purchase number, supplier invoice,
     * supplier or product; {@code supplierId} keeps one supplier's, {@code status} those of that
     * status, {@code productId} those with a line for that product. Read-only transaction: toResponse
     * reads the lazy items (open-in-view is off).
     */
    @Transactional(readOnly = true)
    public Page<PurchaseResponse> getAll(Long shopId, String q, Long supplierId, Purchase.Status status, Long productId,
                                         Pageable pageable) {
        String text = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        Page<Purchase> purchases = text.isEmpty() && supplierId == null && status == null && productId == null
                ? purchaseRepository.findByShopIdOrderByPurchasedAtDescIdDesc(shopId, pageable)
                // Typed % and _ are searched for as themselves.
                : purchaseRepository.search(shopId, supplierId == null ? 0L : supplierId, status == null ? "" : status.name(),
                        productId == null ? 0L : productId,
                        "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%", pageable);
        Map<Long, String> names = productNames(purchases.getContent());
        Page<PurchaseResponse> out = purchases.map(p -> toResponse(p, names));
        addCancelledBy(shopId, out.getContent());
        return out;
    }

    /** What was bought this month (in the business's zone) and what is still owed, over every purchase not cancelled. */
    @Transactional(readOnly = true)
    public PurchaseSummary summary(Long shopId) {
        LocalDate month = LocalDate.now(BusinessZone.ZONE).withDayOfMonth(1);
        Object[] r = purchaseRepository.summary(shopId, month.atStartOfDay(BusinessZone.ZONE).toInstant(),
                month.plusMonths(1).atStartOfDay(BusinessZone.ZONE).toInstant()).get(0);
        return new PurchaseSummary(new BigDecimal(r[0].toString()), new BigDecimal(r[1].toString()));
    }

    /** Who cancelled each cancelled purchase, from the activity log: one query for the whole list. */
    private void addCancelledBy(Long shopId, List<PurchaseResponse> purchases) {
        List<Long> cancelled = purchases.stream().filter(p -> "CANCELLED".equals(p.getStatus())).map(PurchaseResponse::getId).toList();
        Map<Long, ActivityQueryService.Who> who = activityQueryService.latest(shopId, "PURCHASE", cancelled, ActivityAction.PURCHASE_CANCELLED);
        for (PurchaseResponse p : purchases) {
            ActivityQueryService.Who c = who.get(p.getId());
            if (c != null) {
                p.setCancelledByName(c.actorName());
                p.setCancelledAt(c.at());
            }
        }
    }

    @Transactional(readOnly = true)
    public PurchaseResponse getById(Long shopId, Long id) {
        Purchase purchase = purchaseRepository.findByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Purchase not found"));
        PurchaseResponse out = toResponse(purchase);
        addCancelledBy(shopId, List.of(out));
        return out;
    }

    /**
     * Product names for these purchases' lines, deleted products included. Never read
     * through the line's lazy product: for a deleted product that load fails (Product
     * is restricted to active rows).
     */
    private Map<Long, String> productNames(List<Purchase> purchases) {
        return productRepository.namesIncludingDeleted(purchases.stream()
                .flatMap(p -> p.getItems().stream())
                .map(i -> i.getProduct().getId())
                .collect(Collectors.toSet()));
    }

    private PurchaseResponse toResponse(Purchase p) {
        return toResponse(p, productNames(List.of(p)));
    }

    private PurchaseResponse toResponse(Purchase p, Map<Long, String> productNames) {
        List<PurchaseItemResponse> itemResponses = p.getItems().stream()
                .map(i -> PurchaseItemResponse.builder()
                        .id(i.getId())
                        .productId(i.getProduct().getId())
                        .productName(productNames.getOrDefault(i.getProduct().getId(), DELETED_PRODUCT))
                        .quantity(i.getQuantity())
                        .unit(i.getUnit())
                        .costPrice(i.getCostPrice())
                        .totalPrice(i.getTotalPrice())
                        .build())
                .toList();

        return PurchaseResponse.builder()
                .id(p.getId())
                .purchaseNumber(p.getPurchaseNumber())
                .supplierReference(p.getSupplierReference())
                .status(p.getStatus() != null ? p.getStatus().name() : Purchase.Status.RECEIVED.name())
                .supplierId(p.getSupplier().getId())
                .warehouseName(p.getWarehouse() != null ? p.getWarehouse().getName() : null)
                .supplierName(p.getSupplier().getName())
                .totalAmount(p.getTotalAmount())
                .otherCharges(p.getOtherCharges())
                .paidAmount(p.getPaidAmount())
                .dueAmount(p.getDueAmount())
                .paymentMode(p.getPaymentMode() != null ? p.getPaymentMode().name() : null)
                .notes(p.getNotes())
                .items(itemResponses)
                .purchasedAt(p.getPurchasedAt().toString())
                .createdByName(p.getCreatedBy() != null ? p.getCreatedBy().getName() : null)
                .build();
    }
}
