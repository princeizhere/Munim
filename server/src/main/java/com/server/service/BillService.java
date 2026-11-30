package com.server.service;

import com.server.dto.bill.*;
import com.server.exception.BadRequestException;
import com.server.exception.ConflictException;
import com.server.exception.ForbiddenException;
import com.server.exception.InsufficientStockException;
import com.server.exception.ResourceNotFoundException;
import com.server.model.*;
import com.server.repository.*;
import com.server.util.Picks;
import com.server.util.Amounts;
import com.server.util.MultiRowInsert;
import com.server.util.Quantities;
import com.server.util.Units;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class BillService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** A custom line (an item not in the catalogue) has no selling price: its price is the biller's to set. */
    static final String CUSTOM_ITEM_REFUSED = "Only the Owner or a Manager can bill an item that isn't in the catalogue. "
            + "Add it to the catalogue first.";

    private final BillRepository billRepository;
    private final ProductRepository productRepository;
    private final CustomerRepository customerRepository;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;
    private final PaymentRepository paymentRepository;
    private final StockHistoryRepository stockHistoryRepository;
    private final BillNumberGenerator billNumberGenerator;
    private final ActivityService activity;
    private final ActivityQueryService activityQueryService;
    private final SaleReturnRepository saleReturnRepository;
    private final StockService stockService;
    private final PurchaseItemRepository purchaseItemRepository;
    private final DeletedBillService deletedBills;
    private final BillLoads billLoads;
    private final CustomerPaymentShares customerPaymentShares;
    private final BillShareLinkRepository shareLinkRepository;
    private final AdvisoryLocks advisoryLocks;
    private final BillItemRepository billItemRepository;
    private final PriceHistoryRepository priceHistoryRepository;
    private final JdbcTemplate jdbc;
    private final FirmColumnsService firmColumns;

    @PersistenceContext
    private EntityManager entityManager;

    /**
     * @param mayChangePrice whether this person may set prices (BILLING_PRICE_CHANGE: Owner and
     *        Manager): bill a catalogue product at a price other than its selling price, give a
     *        discount, or bill an item that isn't in the catalogue
     */
    @Transactional
    public BillResponse create(Long shopId, Long userId, CreateBillRequest request, boolean mayChangePrice) {
        // Retried save (timeout, dropped reply, double tap): hand back the bill that
        // was already saved. The lock makes a concurrent retry wait for the first save.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            entityManager.createNativeQuery("SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))) l")
                    .setParameter("key", "bill:" + shopId + ":" + requestId)
                    .getSingleResult();
            Optional<Bill> existing = billRepository.findByShopIdAndClientRequestId(shopId, requestId);
            if (existing.isPresent()) {
                return toResponse(existing.get());
            }
        }

        // A discount sells below the selling price, so it needs the same permission as a
        // different price. Checked before anything is locked or leaves stock.
        BigDecimal requestedDiscount = request.getDiscountAmount() != null ? request.getDiscountAmount() : BigDecimal.ZERO;
        Bill.DiscountType discountType = Bill.DiscountType.FLAT;
        if (requestedDiscount.signum() != 0) {
            if (!mayChangePrice) {
                throw new ForbiddenException("Only the Owner or a Manager can give a discount.");
            }
            discountType = parseDiscountType(request.getDiscountType());
            if (requestedDiscount.signum() < 0) {
                throw new BadRequestException("A discount can't be negative");
            }
            if (discountType == Bill.DiscountType.PERCENT && requestedDiscount.compareTo(HUNDRED) > 0) {
                throw new BadRequestException("A discount can't be more than 100%");
            }
        }
        // So does an item that isn't in the catalogue: whoever bills it sets its price.
        if (!mayChangePrice && request.getItems().stream().anyMatch(i -> i.getProductId() == null)) {
            throw new ForbiddenException(CUSTOM_ITEM_REFUSED);
        }

        Shop shop = shopRepository.findById(shopId).orElseThrow();
        User user = userRepository.findById(userId).orElseThrow();
        // Bill without stock (Settings, owner 15 Nov 2026): no line is refused for stock; it may go below 0.
        boolean strict = !Boolean.TRUE.equals(shop.getBillWithoutStock());
        // Where each line's goods leave from (30 Oct 2026): a line ticked "packed at shop" from the
        // firm's Shop; any other from a godown picked for it (pickGodown: the default when it has
        // enough). An older app names one godown for the whole bill ("Dispatch from"): its lines go out
        // of that one, as before. The Shop is never one to send a bill from.
        StockService.Godowns firm = stockService.godowns(shopId);
        Warehouse defaultGodown = firm.defaultGodown();
        Warehouse named = request.getWarehouseId() != null ? stockService.resolve(shopId, request.getWarehouseId()) : null;
        if (StockService.isShop(named)) {
            throw new BadRequestException("The Shop isn't a godown to send a bill from. Tick the items packed at the shop instead.");
        }
        Warehouse shopCounter = request.getItems().stream()
                .anyMatch(i -> i.getProductId() != null && Boolean.TRUE.equals(i.getFromShop()))
                ? (firm.shop() != null ? firm.shop() : stockService.shopWarehouse(shopId)) : null;
        List<Warehouse> godowns = named == null ? firm.dispatch() : List.of();
        // Per product: what each godown has, less what the lines before took from it.
        Map<Long, Map<Long, BigDecimal>> pools = new java.util.HashMap<>();

        // The customer is locked before the products (customer, then bills, then products: the
        // order every change to a customer's money uses). A payment taken on the Customers page at
        // the same moment then either lists this bill or waits for it, never takes its money off
        // the balance without paying the bill.
        Customer customer = null;
        if (request.getCustomerId() != null) {
            customer = customerRepository.findByIdAndShopIdForUpdate(request.getCustomerId(), shopId)
                    .orElseThrow(() -> new BadRequestException("Customer not found"));
        }

        // Lock every product on the bill up front, in id order, so two bills with the
        // same products in a different order wait for each other instead of deadlocking.
        // Only this firm's products are locked; any other id is refused below.
        Map<Long, Product> locked = stockService.lockProducts(shopId, request.getItems().stream()
                .map(BillItemRequest::getProductId).toList());
        // Their stock in every godown, and what each cost last, read once for all the lines.
        StockService.Stock stock = stockService.hold(locked.values());
        Map<Long, BigDecimal> costs = latestCosts(locked.keySet());

        // Build bill items and calculate subtotal
        List<BillItem> items = new ArrayList<>();
        // Products with no selling price yet, priced on this bill: set as their price once it's saved.
        Map<Long, Map.Entry<Product, BigDecimal>> firstPrices = new LinkedHashMap<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        List<String> shortOfStock = new ArrayList<>();
        List<String> shortNames = new ArrayList<>();

        List<BillItemRequest> lines = merged(request.getItems(), (pid, box) -> !locked.containsKey(pid) ? null
                : box ? locked.get(pid).boxPrice() : locked.get(pid).getSellingPrice());
        for (BillItemRequest itemReq : lines) {
            // Custom / free-text line item: no catalog product, so no stock check,
            // no stock deduction and no StockHistory. Requires an explicit name + price.
            if (itemReq.getProductId() == null) {
                String customName = itemReq.getCustomName() != null ? itemReq.getCustomName().trim() : "";
                if (customName.isEmpty()) {
                    throw new BadRequestException("Custom item requires a name");
                }
                if (itemReq.getUnitPrice() == null || itemReq.getUnitPrice().compareTo(BigDecimal.ZERO) <= 0) {
                    throw new BadRequestException("Custom item '" + customName + "' requires a price");
                }
                BigDecimal customTotal = Quantities.lineTotal(itemReq.getUnitPrice(), itemReq.getQuantity());
                requireLineFits(customName, customTotal);
                items.add(BillItem.builder()
                        .product(null)
                        .productName(customName)
                        .quantity(itemReq.getQuantity())
                        .unit(Units.ofLine(itemReq.getUnit()))
                        .unitPrice(itemReq.getUnitPrice())
                        .totalPrice(customTotal)
                        .build());
                subtotal = subtotal.add(customTotal);
                continue;
            }

            // Locked above; missing when it was deleted or isn't this firm's.
            Product product = locked.get(itemReq.getProductId());
            if (product == null) {
                throw new ResourceNotFoundException("Product not found: " + itemReq.getProductId());
            }

            // By the box: its box price, and box × pieces leave stock (the line keeps the box size).
            BigDecimal packSize = packSizeFor(product, itemReq);
            BigDecimal listPrice = packSize != null ? product.boxPrice() : product.getSellingPrice();
            BigDecimal unitPrice = itemReq.getUnitPrice() != null ? itemReq.getUnitPrice() : listPrice;
            if (!mayChangePrice) requireSellingPrice(unitPrice, product, listPrice, null);
            requirePrice(unitPrice, product.getName());
            if (packSize == null && noSellingPrice(product)) firstPrices.putIfAbsent(product.getId(), Map.entry(product, unitPrice));
            requireQuantity(itemReq.getQuantity(), product.getName());
            BigDecimal totalPrice = Quantities.lineTotal(unitPrice, itemReq.getQuantity());
            requireCharged(totalPrice, product.getName(), mayChangePrice);
            requireLineFits(product.getName(), totalPrice);
            BigDecimal pieces = packSize != null ? itemReq.getQuantity().multiply(packSize) : itemReq.getQuantity();

            // Packed at the shop: out of the Shop. Otherwise the godown the bill names (an older app),
            // or one picked for the line. The stock leaves there (more than it holds is refused, naming
            // it: "… in Shop" for a line packed there). A line short of stock is noted and the rest
            // still checked, so one answer names every line short (nothing is written before then).
            Warehouse from;
            try {
                from = Boolean.TRUE.equals(itemReq.getFromShop()) ? shopCounter
                        : named != null ? named
                        : pickGodown(product, pieces, product.getUnit(),
                                pools.computeIfAbsent(product.getId(), k -> new java.util.HashMap<>(stock.byWarehouse(product))),
                                godowns, defaultGodown, null, strict);
                stockService.move(stock, product, from, pieces.negate(), StockHistory.ChangeType.SALE,
                        null, null, user, strict);
            } catch (InsufficientStockException e) {
                shortOfStock.add(e.getMessage());
                shortNames.add(product.getName());
                continue;
            }
            BillItem billItem = BillItem.builder()
                    .product(product)
                    .productName(product.getName())
                    .quantity(itemReq.getQuantity())
                    .unit(packSize != null ? product.getPackUnit() : product.getUnit())
                    .unitPrice(unitPrice)
                    .totalPrice(totalPrice)
                    .costPrice(boxCost(costOf(product, costs), packSize))
                    .packSize(packSize)
                    .warehouse(from)
                    .build();
            items.add(billItem);
            subtotal = subtotal.add(totalPrice);
        }
        if (shortOfStock.size() == 1) throw new InsufficientStockException(shortOfStock.get(0));
        if (!shortOfStock.isEmpty()) {
            // Short, for the toast (owner, 14 Nov 2026): the items' names, not each one's sentence.
            int n = shortNames.size();
            throw new InsufficientStockException("Not enough stock for " + n + " items: "
                    + String.join(", ", shortNames.subList(0, Math.min(3, n)))
                    + (n > 3 ? " and " + (n - 3) + " more" : "") + ".");
        }

        // Calculate discount (permission and sign checked above). At most the whole subtotal:
        // 100% is a deliberate free bill, more would make the total negative.
        BigDecimal discountAmount = BigDecimal.ZERO;
        if (requestedDiscount.signum() > 0) {
            if (discountType == Bill.DiscountType.PERCENT) {
                discountAmount = subtotal.multiply(requestedDiscount)
                        .divide(HUNDRED, 2, RoundingMode.HALF_UP)
                        .min(subtotal);
            } else {
                if (requestedDiscount.compareTo(subtotal) > 0) {
                    throw new BadRequestException("The discount Rs " + requestedDiscount.stripTrailingZeros().toPlainString()
                            + " is more than the bill's subtotal Rs " + subtotal.stripTrailingZeros().toPlainString());
                }
                discountAmount = requestedDiscount;
            }
        }

        // Calculate tax, then round to the nearest rupee when the firm rounds off.
        BigDecimal afterDiscount = subtotal.subtract(discountAmount);
        BigDecimal taxAmount = afterDiscount.multiply(shop.getTaxPercentage())
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);

        // The extra charges (labour, freight…) go in before the round-off: the total still rounds to the rupee.
        List<BillChargeLine> charges = charges(request.getCharges());
        BigDecimal beforeRounding = afterDiscount.add(taxAmount).add(chargesTotal(charges));
        BigDecimal roundOff = roundOff(beforeRounding, shop, BigDecimal.ZERO);
        BigDecimal totalAmount = beforeRounding.add(roundOff);
        requireBillFits(subtotal, discountAmount, taxAmount, totalAmount);
        BigDecimal paidAmount = request.getPaidAmount() != null ? request.getPaidAmount() : BigDecimal.ZERO;
        if (paidAmount.signum() < 0) {
            throw new BadRequestException("Paid amount cannot be negative");
        }
        // Tolerate a paisa of rounding from the client; anything more is an error.
        if (paidAmount.compareTo(totalAmount) > 0) {
            if (paidAmount.subtract(totalAmount).compareTo(new BigDecimal("0.01")) > 0) {
                throw new BadRequestException("Paid amount Rs " + paidAmount + " is more than the bill total Rs " + totalAmount);
            }
            paidAmount = totalAmount;
        }
        requirePaymentFits(paidAmount);
        BigDecimal dueAmount = totalAmount.subtract(paidAmount);
        // A due amount has to be collected from someone.
        if (dueAmount.signum() > 0 && customer == null) {
            throw new BadRequestException("Select a customer to keep Rs " + dueAmount + " as due");
        }
        Payment.PaymentMode paymentMode = null;
        if (paidAmount.signum() > 0) {
            paymentMode = parsePaymentMode(request.getPaymentMode());
        }
        BigDecimal upiPart = upiPart(request.getUpiAmount(), paidAmount);
        // Billing's "Remind me": only while money is due, and never a day gone by.
        java.time.LocalDate remindOn = remindOn(request.getRemindOn(), dueAmount, null);

        // The stock taken, then the bill number: the firm's counter is locked until the save ends, so
        // it's taken as late as it can be (another bill of the firm waits only for the bill's own rows).
        stockService.save(stock);
        String billNumber = billNumberGenerator.generate(shopId);

        Bill bill = Bill.builder()
                .billNumber(billNumber)
                .clientRequestId(requestId)
                .customer(customer)
                .shop(shop)
                .warehouse(named != null ? named : billGodown(items, defaultGodown))
                .createdBy(user)
                .subtotal(subtotal)
                .discountAmount(discountAmount)
                .discountType(discountType)
                .taxAmount(taxAmount)
                .roundOff(roundOff)
                .totalAmount(totalAmount)
                .paidAmount(paidAmount)
                .dueAmount(dueAmount)
                // Billing's "Remind me": a phone notification that day at noon (BillReminders).
                .remindOn(remindOn)
                .notes(request.getNotes())
                .build();
        setCharges(bill, charges);
        bill.setExtra(firmColumns.merge(shopId, "bills", null, request.getExtra()));

        bill = billRepository.save(bill);
        bill.getItems().addAll(insertLines(bill, items));
        setFirstPrices(shopId, user, firstPrices);

        // Record payment if paid (a split one: its cash part and its UPI part)
        if (paymentMode != null) {
            for (Payment payment : payments(bill, paidAmount, paymentMode, upiPart, user, null, null)) {
                bill.getPayments().add(paymentRepository.save(payment));
            }
        }

        // Update customer due. The customer was read under its row lock above, so two bills
        // for the same customer saved together each add their due (none is lost).
        boolean advanceHeld = customer != null && customer.getTotalDue().signum() < 0;
        if (customer != null && dueAmount.compareTo(BigDecimal.ZERO) > 0) {
            customer.setTotalDue(customer.getTotalDue().add(dueAmount));
            customerRepository.save(customer);
        }
        // The customer's advance (money of a bill moved, deleted or cancelled) pays this bill's due, as a
        // lump sum would.
        String fromAdvance = advanceHeld && dueAmount.signum() > 0 ? customerPaymentShares.useAdvance(customer) : null;

        // The bill's entries go in one statement.
        List<ActivityService.Pending> entries = new ArrayList<>();
        Map<String, String> made = ActivityChanges.bill(bill);
        if (fromAdvance != null) made.put("From advance", fromAdvance);
        entries.add(activity.entry(shopId, ActivityAction.BILL_CREATED, "BILL", bill.getId(),
                line(bill),
                ActivityChanges.created(made)));

        // Packed at the shop: its goods are recorded as gone from the Shop the moment the bill is saved.
        Map<BillItem, BigDecimal> atShop = new LinkedHashMap<>();
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() != null && StockService.isShop(item.getWarehouse())) atShop.put(item, item.getQuantity());
        }
        billLoads.loadAtShop(bill, atShop, user);
        activity.recordAll(entries);
        return toResponse(bill);
    }

    /**
     * New lines of a bill, saved in one statement (through JPA each would take a round trip of its
     * own: their ids are made by the database) and read back, only they: answered in the order given
     * (rows of one INSERT get their ids in the order they're listed).
     */
    private List<BillItem> insertLines(Bill bill, List<BillItem> lines) {
        if (lines.isEmpty()) return List.of();
        List<Long> ids = MultiRowInsert.insertReturning(jdbc, "bill_items", "bill_id, product_id, product_name, quantity, unit, unit_price,"
                + " total_price, cost_price, warehouse_id, returned_quantity, pack_size", lines, (ps, at, i) -> {
            ps.setLong(at++, bill.getId());
            if (i.getProduct() != null) ps.setLong(at++, i.getProduct().getId()); else ps.setNull(at++, Types.BIGINT);
            ps.setString(at++, i.getProductName());
            ps.setBigDecimal(at++, i.getQuantity());
            ps.setString(at++, i.getUnit());
            ps.setBigDecimal(at++, i.getUnitPrice());
            ps.setBigDecimal(at++, i.getTotalPrice());
            ps.setBigDecimal(at++, i.getCostPrice());
            if (i.getWarehouse() != null) ps.setLong(at++, i.getWarehouse().getId()); else ps.setNull(at++, Types.BIGINT);
            ps.setBigDecimal(at++, Quantities.orZero(i.getReturnedQuantity()));
            ps.setBigDecimal(at++, i.getPackSize());
            return at;
        }, "id", (rs, n) -> rs.getLong(1));
        return billItemRepository.findAllById(ids).stream().sorted(Comparator.comparing(BillItem::getId)).toList();
    }

    /**
     * The godown an unticked line's goods go out from, when the bill names none (the app since 30 Oct
     * 2026): the one it was in ({@code preferred}, a bill edit) when that has enough, else the default
     * godown when it has enough, else the active godown with the most that has enough. The Shop only
     * when it is the default (a firm that keeps its stock in the shop, owner 4 Nov 2026): a line from it
     * is packed at the shop, loaded at billing. Never split: Loading &amp; Delivery loads a line from
     * several godowns if needed. {@code pool} is what each godown has for this product (less what lines
     * before took; on an edit, plus what the bill had out); the line's part comes off it. None has
     * enough: 409, with what all have together.
     */
    private static Warehouse pickGodown(Product product, BigDecimal need, String unit, Map<Long, BigDecimal> pool,
                                        List<Warehouse> godowns, Warehouse defaultGodown, Warehouse preferred, boolean strict) {
        List<Warehouse> order = new ArrayList<>();
        if (preferred != null && !StockService.isShop(preferred)) order.add(preferred);
        order.add(defaultGodown);
        godowns.stream()
                .sorted(Comparator.comparing((Warehouse w) -> pool.getOrDefault(w.getId(), BigDecimal.ZERO)).reversed())
                .forEach(order::add);
        for (Warehouse w : order) {
            BigDecimal has = pool.getOrDefault(w.getId(), BigDecimal.ZERO);
            if (has.compareTo(need) >= 0) {
                pool.put(w.getId(), has.subtract(need));
                return w;
            }
        }
        if (!strict) {
            // Bill without stock: the first choice (the godown it was in, else the default) goes below 0.
            Warehouse first = order.get(0);
            pool.merge(first.getId(), need.negate(), BigDecimal::add);
            return first;
        }
        Map<Long, Warehouse> places = new LinkedHashMap<>();
        order.forEach(w -> places.putIfAbsent(w.getId(), w));
        BigDecimal all = places.keySet().stream().map(id -> pool.getOrDefault(id, BigDecimal.ZERO).max(BigDecimal.ZERO))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (places.size() == 1) {
            Warehouse only = places.values().iterator().next();
            throw new InsufficientStockException("Not enough " + product.getName() + ": only "
                    + Units.withQuantity(all, unit) + " in " + only.getName() + ".");
        }
        throw new InsufficientStockException(all.compareTo(need) < 0
                ? "Not enough " + product.getName() + ": only " + Units.withQuantity(all, unit) + " in all godowns."
                : "No one godown has " + Units.withQuantity(need, unit) + " of " + product.getName()
                        + " (all godowns together have " + Units.withQuantity(all, unit) + "). Move it into one godown first.");
    }

    /**
     * A bill's godown as shown ("Dispatched from"): the one all its lines not packed at the shop went
     * out from, else the default. Each line keeps its own (BillItem.warehouse).
     */
    private static Warehouse billGodown(List<BillItem> items, Warehouse defaultGodown) {
        Map<Long, Warehouse> used = new LinkedHashMap<>();
        for (BillItem i : items) {
            if (i.getProduct() != null && i.getWarehouse() != null && !StockService.isShop(i.getWarehouse())) {
                used.putIfAbsent(i.getWarehouse().getId(), i.getWarehouse());
            }
        }
        return used.size() == 1 ? used.values().iterator().next() : defaultGodown;
    }

    /**
     * A page of bills, newest first; {@code q} matches a bill number or customer name, {@code customerIds} keeps
     * any of those customers' bills (none: every customer's).
     */
    @Transactional(readOnly = true)
    public Page<BillResponse> getAll(Long shopId, String q, List<Long> customerIds, Pageable pageable) {
        String text = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        List<Long> customers = Picks.ids(customerIds);
        Page<Bill> bills;
        if (text.length() >= INDEXED_SEARCH) {
            long[] total = {-1};
            Object[] args = searchArgs(shopId, customers, text);
            List<Long> ids = jdbc.query(SEARCH + "SELECT m.id, (SELECT COUNT(*) FROM m) AS total FROM m"
                    + " ORDER BY m.created_at DESC, m.id DESC LIMIT ? OFFSET ?", (rs, i) -> {
                        total[0] = rs.getLong("total");
                        return rs.getLong("id");
                    }, withPage(args, pageable));
            Map<Long, Bill> found = new java.util.HashMap<>();
            billRepository.findAllById(ids).forEach(b -> found.put(b.getId(), b));
            bills = new PageImpl<>(ids.stream().map(found::get).filter(java.util.Objects::nonNull).toList(), pageable,
                    total[0] >= 0 ? total[0] : pageable.getOffset() == 0 ? 0 : searchCount(args));
        } else {
            bills = text.isEmpty() && customers.isEmpty()
                    ? billRepository.findByShopIdOrderByCreatedAtDescIdDesc(shopId, pageable)
                    : billRepository.search(shopId, customers.isEmpty(), Picks.orNone(customers, 0L), contains(text), pageable);
        }
        Page<BillResponse> page = bills.map(this::toResponse);
        addWho(shopId, page.getContent());
        return page;
    }

    /** {@link #getAll}'s page as the Bill Ledger's rows: one query and its count, nothing read per bill. */
    @Transactional(readOnly = true)
    public Page<BillRow> rows(Long shopId, String q, List<Long> customerIds, Pageable pageable) {
        String text = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        List<Long> customers = Picks.ids(customerIds);
        if (text.length() >= INDEXED_SEARCH) {
            long[] total = {-1};
            Object[] args = searchArgs(shopId, customers, text);
            List<BillRow> rows = jdbc.query(SEARCH + """
                    SELECT b.id, b.bill_number, b.customer_id, c.name AS customer_name, b.created_at, u.name AS created_by_name,
                           b.total_amount, b.paid_amount, b.due_amount, b.returned_amount, b.status, b.extra, (SELECT COUNT(*) FROM m) AS total
                      FROM m JOIN bills b ON b.id = m.id LEFT JOIN customers c ON c.id = b.customer_id LEFT JOIN users u ON u.id = b.created_by
                     ORDER BY m.created_at DESC, m.id DESC LIMIT ? OFFSET ?""", (rs, i) -> {
                        total[0] = rs.getLong("total");
                        long customer = rs.getLong("customer_id");
                        return new BillRow(rs.getLong("id"), rs.getString("bill_number"), rs.wasNull() ? null : customer,
                                rs.getString("customer_name"), rs.getTimestamp("created_at").toInstant(), rs.getString("created_by_name"),
                                rs.getBigDecimal("total_amount"), rs.getBigDecimal("paid_amount"), rs.getBigDecimal("due_amount"),
                                rs.getBigDecimal("returned_amount"), Bill.BillStatus.valueOf(rs.getString("status")), rs.getString("extra"));
                    }, withPage(args, pageable));
            return new PageImpl<>(rows, pageable, total[0] >= 0 ? total[0] : pageable.getOffset() == 0 ? 0 : searchCount(args));
        }
        return text.isEmpty() && customers.isEmpty()
                ? billRepository.findRows(shopId, pageable)
                : billRepository.searchRows(shopId, customers.isEmpty(), Picks.orNone(customers, 0L), contains(text), pageable);
    }

    /**
     * A search this long or longer is found through the trigram indexes on the bill number and the
     * customer's name (ix_bills_number_trgm, ix_customers_name_trgm), so a search that matches little
     * (or nothing) reads only what matches, not every bill of the firm; a shorter one has no trigram to
     * look up and reads the firm's bills newest first, stopping at the page.
     */
    private static final int INDEXED_SEARCH = 3;

    /**
     * The bills {@code q} finds, as the JPQL search finds them (the bill number, or its customer's name,
     * has it; with customers ticked, theirs only): the two index lookups ORed, all matches first, so
     * the page and the count come from one pass. Args: {@link #searchArgs}.
     */
    private static final String SEARCH = """
            WITH m AS MATERIALIZED (
              SELECT b.id, b.created_at FROM bills b
               WHERE b.shop_id = ? AND (? OR b.customer_id = ANY(CAST(? AS bigint[])))
                 AND (lower(b.bill_number) LIKE ? ESCAPE '\\'
                      OR b.customer_id = ANY(ARRAY(SELECT c.id FROM customers c WHERE c.shop_id = ? AND lower(c.name) LIKE ? ESCAPE '\\'))))
            """;

    /** {@link #SEARCH}'s args: the firm, every customer or these ones (a Postgres array, "{1,2}"), the text. */
    private static Object[] searchArgs(Long shopId, List<Long> customers, String text) {
        String ids = "{" + String.join(",", customers.stream().map(String::valueOf).toList()) + "}";
        String pattern = contains(text);
        return new Object[]{shopId, customers.isEmpty(), ids, pattern, shopId, pattern};
    }

    private static Object[] withPage(Object[] args, Pageable pageable) {
        Object[] out = java.util.Arrays.copyOf(args, args.length + 2);
        out[args.length] = pageable.getPageSize();
        out[args.length + 1] = pageable.getOffset();
        return out;
    }

    /** How many bills {@link #SEARCH} finds: only asked for a page past the last one (an empty first page found none). */
    private long searchCount(Object[] args) {
        Long n = jdbc.queryForObject(SEARCH + "SELECT COUNT(*) FROM m", Long.class, args);
        return n != null ? n : 0;
    }

    /** LIKE's pattern for text anywhere: a typed % or _ is searched for as itself (\ escapes in Postgres). */
    private static String contains(String text) {
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    /**
     * The Bill Ledger's figures over all the firm's bills, in one statement (this month in the business's zone). The
     * settlement average reads only bills made in the last 4 months (owner, 31 Oct 2026), so it stays cheap on a
     * firm with years of bills: a range of ix_bills_shop_created, then each bill's payments on ix_payments_bill_paid.
     */
    @Transactional(readOnly = true)
    public BillSummary summary(Long shopId) {
        Instant monthStart = java.time.LocalDate.now(com.server.util.BusinessZone.ZONE).withDayOfMonth(1)
                .atStartOfDay(com.server.util.BusinessZone.ZONE).toInstant();
        Instant settledSince = java.time.LocalDate.now(com.server.util.BusinessZone.ZONE).minusMonths(4)
                .atStartOfDay(com.server.util.BusinessZone.ZONE).toInstant();
        // One statement. What's owed comes from the open bills alone (ix_bills_shop_open, read without
        // the table), the cancelled ones from this month's bills: never every bill of the firm.
        Object[] r = (Object[]) entityManager.createNativeQuery("""
                SELECT o.receivables, o.outstanding, c.cancelled, s.days
                FROM (SELECT COALESCE(SUM(due_amount), 0) AS receivables, COUNT(*) FILTER (WHERE due_amount > 0) AS outstanding
                        FROM bills WHERE shop_id = :shopId AND status = 'ACTIVE' AND due_amount <> 0) o,
                     (SELECT COUNT(*) AS cancelled FROM bills
                       WHERE shop_id = :shopId AND status = 'CANCELLED' AND created_at >= :monthStart) c,
                     (SELECT COALESCE(AVG(d), 0) AS days FROM (
                        SELECT GREATEST(0, EXTRACT(EPOCH FROM (MAX(p.paid_at) - b.created_at)) / 86400) AS d
                        FROM bills b JOIN payments p ON p.bill_id = b.id
                        WHERE b.shop_id = :shopId AND b.status = 'ACTIVE' AND COALESCE(b.due_amount, 0) = 0
                          AND b.created_at >= :since
                        GROUP BY b.id, b.created_at) d) s
                """).setParameter("shopId", shopId).setParameter("monthStart", monthStart)
                .setParameter("since", settledSince).getSingleResult();
        return new BillSummary(new BigDecimal(r[0].toString()), ((Number) r[1]).longValue(), ((Number) r[2]).longValue(),
                new BigDecimal(r[3].toString()).setScale(1, RoundingMode.HALF_UP));
    }

    /** Who edited and who cancelled each bill, from the activity log: two queries for the whole list. */
    private void addWho(Long shopId, List<BillResponse> bills) {
        List<Long> edited = bills.stream().filter(b -> b.getEditedAt() != null).map(BillResponse::getId).toList();
        List<Long> cancelled = bills.stream().filter(b -> "CANCELLED".equals(b.getStatus())).map(BillResponse::getId).toList();
        Map<Long, ActivityQueryService.Who> editors = activityQueryService.latest(shopId, "BILL", edited, ActivityAction.BILL_EDITED);
        Map<Long, ActivityQueryService.Who> cancellers = activityQueryService.latest(shopId, "BILL", cancelled, ActivityAction.BILL_CANCELLED);
        for (BillResponse b : bills) {
            ActivityQueryService.Who e = editors.get(b.getId());
            if (e != null) b.setEditedByName(e.actorName());
            ActivityQueryService.Who c = cancellers.get(b.getId());
            if (c != null) {
                b.setCancelledByName(c.actorName());
                b.setCancelledAt(c.at());
            }
        }
    }

    /**
     * Sets a bill's values in the firm's own Bills columns (16 Nov 2026), like a vehicle number: only those,
     * nothing else on the bill changes. An empty value clears it.
     */
    @Transactional
    public BillResponse setColumns(Long shopId, Long id, Map<String, String> values) {
        Bill bill = lockBill(shopId, id);
        Map<String, String> before = new java.util.LinkedHashMap<>(firmColumns.named(shopId, "bills", bill.getExtra()));
        bill.setExtra(firmColumns.merge(shopId, "bills", bill.getExtra(), values == null ? Map.of() : values));
        billRepository.save(bill);
        Map<String, String> after = new java.util.LinkedHashMap<>(firmColumns.named(shopId, "bills", bill.getExtra()));
        List<ActivityChanges.Change> changes = ActivityChanges.diff(before, after);
        if (!changes.isEmpty()) {
            activity.record(shopId, ActivityAction.BILL_EDITED, "BILL", bill.getId(), bill.getBillNumber(), changes);
        }
        return getById(shopId, id);
    }

    @Transactional(readOnly = true)
    public BillResponse getById(Long shopId, Long id) {
        return getById(shopId, id, true);
    }

    /**
     * The whole bill, in a few reads: the bill with its people, godowns and lines in one, its
     * payments in another, and its returns and loads only when it has them. Its history (the bill's
     * history panel) only when asked: the bill's own panel doesn't show it.
     */
    @Transactional(readOnly = true)
    public BillResponse getById(Long shopId, Long id, boolean withHistory) {
        Bill bill = billRepository.findWholeByIdAndShopId(id, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill not found"));
        billRepository.fetchPayments(id);
        BillResponse out = toResponse(bill);
        addWho(shopId, List.of(out));
        if (withHistory) out.setHistory(activityQueryService.history(shopId, "BILL", id));
        return out;
    }

    /**
     * Edit a saved ACTIVE bill: replace its customer and items in one transaction.
     * <ul>
     *   <li>Stock moves only by the per-product difference (new qty − old qty).</li>
     *   <li>Payments already recorded are kept; an optional extra payment can be
     *       collected now. Due = new total − total paid. Lowering the total below
     *       what has been paid is rejected (no refunds yet). Given to another customer
     *       (or walk-in), the bill keeps none: they become the old customer's lump sum.</li>
     *   <li>The old due is taken off the old customer and the new due put on the
     *       new one, which covers both an amount change and a customer change.</li>
     *   <li>The bill number stays the same; the change is written to the audit log.</li>
     * </ul>
     */
    @Transactional
    public BillResponse update(Long shopId, Long userId, Long id, UpdateBillRequest request, boolean mayChangePrice) {
        // Retried save (timeout, dropped reply, double tap) of an edit that collected money: the
        // payment it recorded stands, and the bill is handed back as it is. An edit that collected
        // nothing leaves the bill the same however often it's sent. The lock makes a retry sent while
        // the first is still saving wait for it, then find it.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            advisoryLocks.lock("bill-edit:" + shopId + ":" + requestId);
            Optional<Payment> collected = paymentRepository.findByBillIdAndBillShopIdAndClientRequestId(id, shopId, requestId);
            if (collected.isPresent()) return toResponse(collected.get().getBill());
            // Recorded, then moved off with the bill (another customer's now): it stands as their lump sum.
            if (customerPaymentShares.movedOff(shopId, id, requestId)) {
                return toResponse(billRepository.findWholeByIdAndShopId(id, shopId)
                        .orElseThrow(() -> new ResourceNotFoundException("Bill not found")));
            }
        }
        // The firm's Shop: made first if a line is ticked "packed at shop" and the firm has none yet
        // (the shop row's lock comes before the customers', as on a new bill), else whatever it has.
        StockService.Godowns firm = stockService.godowns(shopId);
        Warehouse shopCounter = firm.shop() == null && request.getItems().stream()
                .anyMatch(i -> i.getProductId() != null && Boolean.TRUE.equals(i.getFromShop()))
                ? stockService.shopWarehouse(shopId) : firm.shop();
        // The old and the new customer are locked before the bill (see lockBill).
        Bill bill = lockWithCustomers(shopId, id, request.getCustomerId());
        if (bill.getStatus() != Bill.BillStatus.ACTIVE) {
            throw new BadRequestException("Only active bills can be edited");
        }
        // Goods back on a fully discounted line (or a few paise rounded to nothing) are returns too.
        if (Quantities.orZero(bill.getReturnedAmount()).signum() > 0
                || bill.getItems().stream().anyMatch(i -> Quantities.orZero(i.getReturnedQuantity()).signum() > 0)) {
            throw new BadRequestException("This bill has returns, so it can't be edited");
        }
        Shop shop = bill.getShop();
        User user = userRepository.findById(userId).orElseThrow();
        Map<String, String> before = ActivityChanges.bill(bill);

        Customer newCustomer = null;
        if (request.getCustomerId() != null) {
            newCustomer = customerRepository.findByIdAndShopId(request.getCustomerId(), shopId)
                    .orElseThrow(() -> new BadRequestException("Customer not found"));
        }
        Customer oldCustomer = bill.getCustomer();
        // The bill's loads, read once: the edit keeps `loads` up to date as it changes them
        // (BillLoads.keepLoadedLines, keepPackedInStep); `loadsBefore` stays as they were.
        List<BillLoad> loads = new ArrayList<>(billLoads.of(bill));
        List<BillLoad> loadsBefore = List.copyOf(loads);
        Set<Long> packed = BillLoads.packedIds(bill, loadsBefore);
        // A walk-in bill isn't delivered: goods loaded for delivery would be stuck on Loading & Delivery,
        // which unloads and delivers only a customer's bills. (Goods packed at the shop are taken off
        // with the edit: keepPackedInStep.)
        if (oldCustomer != null && newCustomer == null) {
            List<String> loaded = loadsBefore.stream()
                    .filter(l -> !l.isDelivered() && l.net().signum() > 0 && !packed.contains(l.getId()))
                    .map(l -> BillLoads.what(l.getBillItem(), l.net())).toList();
            if (!loaded.isEmpty()) {
                throw new BadRequestException(String.join(", ", loaded) + " of this bill " + (loaded.size() == 1 ? "is" : "are")
                        + " loaded for delivery. Unload it, or mark it delivered, on Loading & Delivery before making this"
                        + " a walk-in bill.");
            }
        }
        // Another customer: everything the old one paid on the bill stays theirs, as their lump sum (on
        // their other dues, else their advance: CustomerPaymentShares), so the bill goes with nothing
        // paid; and its links stop working, so the old customer can't open it with the new one's details
        // (a link is made again when it's shared). Before any product is locked: the old customer's other
        // bills are locked first.
        boolean customerChanged = !java.util.Objects.equals(oldCustomer != null ? oldCustomer.getId() : null,
                newCustomer != null ? newCustomer.getId() : null);
        String paymentMoved = null;
        if (customerChanged) {
            paymentMoved = customerPaymentShares.moveOff(bill, newCustomer, CustomerPaymentShares.Off.MOVED);
            shareLinkRepository.deleteByBillId(bill.getId());
        }
        // What the lines packed at the shop came to, per product: the edit loads only what it adds to
        // them (keepPackedInStep), so goods unloaded on Loading & Delivery stay unloaded. None for a bill
        // that wasn't delivered through the page: a walk-in bill given a customer loads them all, as a
        // new bill does.
        Map<Long, BigDecimal> packedBefore = new java.util.HashMap<>();
        if (billLoads.tracked(bill)) {
            for (BillItem item : bill.getItems()) {
                if (item.getProduct() != null && StockService.isShop(item.getWarehouse())) {
                    packedBefore.merge(item.getProduct().getId(), item.pieces(item.remainingQuantity()), BigDecimal::add);
                }
            }
        }

        // The old line for each product, so a line whose product was since deleted can be kept as-is;
        // by the box apart (oldBoxLine), so a box line keeps its box's size, price and cost.
        Map<Long, BillItem> oldLine = new LinkedHashMap<>();
        Map<Long, BillItem> oldBoxLine = new LinkedHashMap<>();
        Set<Long> productIds = new java.util.TreeSet<>();
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() == null) continue;
            (item.inPacks() ? oldBoxLine : oldLine).putIfAbsent(item.getProduct().getId(), item);
            productIds.add(item.getProduct().getId());
        }
        for (BillItemRequest i : request.getItems()) if (i.getProductId() != null) productIds.add(i.getProductId());
        // Every product on the bill, old and new, locked in id order before anything is read off them
        // (the customers and the bill are locked already); another firm's isn't.
        Map<Long, Product> locked = stockService.lockProducts(shopId, productIds);
        StockService.Stock stock = stockService.hold(locked.values());
        // Today's cost of each product new to the bill (one query; the bill's own lines keep theirs).
        Map<Long, BigDecimal> costs = latestCosts(locked.keySet().stream()
                .filter(pid -> !oldLine.containsKey(pid) || !oldBoxLine.containsKey(pid)).toList());

        // What the bill has out of each godown now, per product: each line's own godown (the Shop for one
        // packed there) for what isn't loaded, each load's for the rest (BillLoads). The edit moves only
        // the difference.
        Warehouse billGodown = stockService.orDefault(bill.getWarehouse(), shopId);
        Map<Long, Warehouse> godownsById = new java.util.HashMap<>();
        Map<StockKey, BigDecimal> outBefore = stockOut(bill.getItems(), billGodown, loadsBefore, godownsById);
        // Each line not packed at the shop, with the godown it had: the line stays there if it can.
        List<OldLine> oldLines = new ArrayList<>();
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() == null) continue;
            Warehouse w = BillLoads.godownOf(item, billGodown);
            if (StockService.isShop(w)) continue;
            oldLines.add(new OldLine(item.getId(), item.getProduct().getId(), item.getUnitPrice(), w));
        }

        // Custom lines already on the bill: without BILLING_PRICE_CHANGE each may only stay as it is.
        List<BillItem> earlierCustom = new ArrayList<>(bill.getItems().stream().filter(i -> i.getProduct() == null).toList());

        // Build the new lines.
        List<BillItem> newItems = new ArrayList<>();
        // Products with no selling price yet, priced on this edit: set as their price once it's saved.
        Map<Long, Map.Entry<Product, BigDecimal>> firstPrices = new LinkedHashMap<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        List<BillItemRequest> lines = merged(request.getItems(), (pid, box) -> {
            Map<Long, BillItem> olds = box ? oldBoxLine : oldLine;
            Product p = locked.get(pid);
            if (p == null) return olds.containsKey(pid) ? olds.get(pid).getUnitPrice() : null;
            return box ? p.boxPrice() : p.getSellingPrice();
        });
        for (BillItemRequest itemReq : lines) {
            BillItem line;
            if (itemReq.getProductId() == null) {
                String customName = itemReq.getCustomName() != null ? itemReq.getCustomName().trim() : "";
                // A custom line already on the bill may be kept unchanged (same name, quantity and
                // price); adding one, or changing one, needs BILLING_PRICE_CHANGE.
                if (!mayChangePrice && !takeUnchanged(earlierCustom, customName, itemReq)) {
                    throw new ForbiddenException(CUSTOM_ITEM_REFUSED);
                }
                if (customName.isEmpty()) {
                    throw new BadRequestException("Custom item requires a name");
                }
                if (itemReq.getUnitPrice() == null || itemReq.getUnitPrice().signum() <= 0) {
                    throw new BadRequestException("Custom item '" + customName + "' requires a price");
                }
                line = BillItem.builder().product(null).productName(customName)
                        .quantity(itemReq.getQuantity()).unit(Units.ofLine(itemReq.getUnit()))
                        .unitPrice(itemReq.getUnitPrice()).build();
            } else {
                // Locked above; missing when it was deleted or isn't this firm's.
                Product product = locked.get(itemReq.getProductId());
                boolean box = Boolean.TRUE.equals(itemReq.getInPacks());
                // The line the bill had of it (by the box apart): its details stay as they were billed.
                BillItem previous = (box ? oldBoxLine : oldLine).get(itemReq.getProductId());
                Product ref;
                String name;
                BigDecimal defaultPrice;
                // By the box: the size it was billed with, else the product's box of today.
                BigDecimal packSize = !box ? null
                        : previous != null ? previous.getPackSize()
                        : product != null ? packSizeFor(product, itemReq) : null;
                if (product != null) {
                    ref = product;
                    name = product.getName();
                    defaultPrice = box ? product.boxPrice() : product.getSellingPrice();
                } else if (previous != null) {
                    // Product deleted after the bill was made — keep the existing line's details.
                    ref = previous.getProduct();
                    name = previous.getProductName();
                    defaultPrice = previous.getUnitPrice();
                } else {
                    throw new ResourceNotFoundException("Product not found: " + itemReq.getProductId());
                }
                if (box && packSize == null) throw new BadRequestException(name + " has no box size: set 1 BOX = pieces on Products first.");
                BigDecimal unitPrice = itemReq.getUnitPrice() != null ? itemReq.getUnitPrice() : defaultPrice;
                // A line already on the bill may keep the price it was billed at.
                if (!mayChangePrice && product != null) {
                    requireSellingPrice(unitPrice, product, box ? product.boxPrice() : product.getSellingPrice(),
                            previous != null ? previous.getUnitPrice() : null);
                }
                requirePrice(unitPrice, name);
                if (!box && product != null && noSellingPrice(product)) firstPrices.putIfAbsent(product.getId(), Map.entry(product, unitPrice));
                requireQuantity(itemReq.getQuantity(), name);
                requireCharged(Quantities.lineTotal(unitPrice, itemReq.getQuantity()), name, mayChangePrice);
                // Keep the cost recorded when the bill was made — even "none" (older bills): the
                // reports then use the cost as of the bill date. Only products new to the bill get today's cost.
                BigDecimal cost = previous != null
                        ? previous.getCostPrice()
                        : (product != null ? boxCost(costOf(product, costs), packSize) : null);
                // Likewise the unit it was billed in, so changing the product's unit later never
                // changes this bill; a product new to the bill is billed in its unit of today.
                String unit = previous != null && previous.getUnit() != null ? previous.getUnit()
                        : product == null ? null : box ? product.getPackUnit() : product.getUnit();
                line = BillItem.builder().product(ref).productName(name)
                        .quantity(itemReq.getQuantity()).unit(unit).unitPrice(unitPrice).costPrice(cost).packSize(packSize).build();
                // Packed at the shop: ticked, or (an older app sends no tick) as the product's line was.
                // Any other line gets its godown once the loaded lines are matched (placeLines).
                boolean atShop = itemReq.getFromShop() != null ? itemReq.getFromShop()
                        : previous != null && StockService.isShop(previous.getWarehouse());
                if (atShop) line.setWarehouse(shopCounter);
            }
            line.setTotalPrice(Quantities.lineTotal(line.getUnitPrice(), line.getQuantity()));
            requireLineFits(line.getProductName(), line.getTotalPrice());
            subtotal = subtotal.add(line.getTotalPrice());
            newItems.add(line);
        }

        // Totals. A percent discount can't be re-derived (only the amount is stored),
        // so the stored discount amount is kept as a flat amount, capped at the subtotal.
        BigDecimal discountAmount = bill.getDiscountAmount() != null ? bill.getDiscountAmount() : BigDecimal.ZERO;
        BigDecimal oldSubtotal = bill.getSubtotal();
        if (!mayChangePrice && discountAmount.signum() > 0 && oldSubtotal != null && oldSubtotal.signum() > 0) {
            // Without BILLING_PRICE_CHANGE an edit can't make the discount a bigger share of the
            // bill than the Owner or Manager gave: fewer goods, a proportionally smaller discount.
            discountAmount = discountAmount.min(subtotal.multiply(discountAmount).divide(oldSubtotal, 2, RoundingMode.DOWN));
        }
        if (discountAmount.compareTo(subtotal) > 0) discountAmount = subtotal;
        BigDecimal afterDiscount = subtotal.subtract(discountAmount);
        BigDecimal taxAmount = afterDiscount.multiply(shop.getTaxPercentage())
                .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal paidAmount = bill.getPaidAmount() != null ? bill.getPaidAmount() : BigDecimal.ZERO;
        // The edit's extra charges replace the bill's (an empty list takes them off; none sent, from an older
        // app, keeps them), before the round-off as on a new bill.
        List<BillChargeLine> charges = request.getCharges() != null ? charges(request.getCharges()) : chargeLines(bill);
        BigDecimal beforeRounding = afterDiscount.add(taxAmount).add(chargesTotal(charges));
        BigDecimal roundOff = roundOff(beforeRounding, shop, paidAmount);
        BigDecimal totalAmount = beforeRounding.add(roundOff);
        requireBillFits(subtotal, discountAmount, taxAmount, totalAmount);

        if (totalAmount.compareTo(paidAmount) < 0) {
            throw new BadRequestException("Rs " + paidAmount + " has already been paid on this bill, which is more than"
                    + " the new total Rs " + totalAmount + ". Keep the total at or above the paid amount.");
        }

        // Optional extra payment collected with the edit (e.g. a walk-in paying the difference).
        BigDecimal extraPaid = request.getPaidAmount() != null ? request.getPaidAmount() : BigDecimal.ZERO;
        if (extraPaid.signum() < 0) {
            throw new BadRequestException("Paid amount cannot be negative");
        }
        BigDecimal balance = totalAmount.subtract(paidAmount);
        if (extraPaid.compareTo(balance) > 0) {
            if (extraPaid.subtract(balance).compareTo(new BigDecimal("0.01")) > 0) {
                throw new BadRequestException("Amount collected Rs " + extraPaid + " is more than the balance Rs " + balance);
            }
            extraPaid = balance;
        }
        requirePaymentFits(extraPaid);
        Payment.PaymentMode extraMode = extraPaid.signum() > 0 ? parsePaymentMode(request.getPaymentMode()) : null;
        BigDecimal extraUpi = upiPart(request.getUpiAmount(), extraPaid);
        paidAmount = paidAmount.add(extraPaid);
        BigDecimal newDue = totalAmount.subtract(paidAmount);
        if (newDue.signum() > 0 && newCustomer == null) {
            throw new BadRequestException("Select a customer to keep Rs " + newDue + " as due");
        }
        // The edit's "Remind me" replaces the bill's (none takes it off); nothing due: no reminder.
        java.time.LocalDate remindOn = remindOn(request.getRemindOn(), newDue, bill.getRemindOn());

        // Customer dues: remove the old due from the old customer, add the new due to the new one
        // (both locked before the bill; one change each, in id order). A new customer holding an
        // advance pays from it below.
        boolean advanceHeld = newCustomer != null && newCustomer.getTotalDue().signum() < 0;
        BigDecimal oldDue = bill.getDueAmount() != null ? bill.getDueAmount() : BigDecimal.ZERO;
        Map<Long, BigDecimal> dueChange = new java.util.TreeMap<>();
        Map<Long, Customer> changed = new java.util.HashMap<>();
        if (oldCustomer != null && oldDue.signum() > 0) {
            dueChange.merge(oldCustomer.getId(), oldDue.negate(), BigDecimal::add);
            changed.putIfAbsent(oldCustomer.getId(), oldCustomer);
        }
        if (newCustomer != null && newDue.signum() > 0) {
            dueChange.merge(newCustomer.getId(), newDue, BigDecimal::add);
            changed.putIfAbsent(newCustomer.getId(), newCustomer);
        }
        dueChange.forEach((customerId, delta) -> {
            if (delta.signum() != 0) addToDue(changed.get(customerId), delta);
        });

        // Lines and totals. A line loaded for delivery keeps its row (its loads point at it) and can't
        // go below what's loaded (BillLoads); goods packed at the shop follow their line. Every other
        // line the edit still has keeps its row too (keepRows). Each line not packed at the shop then
        // gets its godown.
        newItems = keepRows(bill, billLoads.keepLoadedLines(bill, newItems, packed, loads));
        Warehouse defaultGodown = firm.defaultGodown();
        placeLines(newItems, locked, stock, outBefore, loadsBefore, packed, oldLines, firm.dispatch(), defaultGodown,
                !Boolean.TRUE.equals(shop.getBillWithoutStock()));
        // The rows kept stay, written only where they changed; the lines taken off go (one statement
        // batch) and the new ones are saved together (insertLines). The bill then lists them in the edit's order.
        bill.getItems().clear();
        List<BillItem> fresh = new ArrayList<>();
        for (BillItem item : newItems) {
            if (item.getId() != null) bill.getItems().add(item);
            else fresh.add(item);
        }
        bill.setWarehouse(billGodown(newItems, defaultGodown));
        bill.setCustomer(newCustomer);
        bill.setSubtotal(subtotal);
        bill.setDiscountAmount(discountAmount);
        bill.setDiscountType(Bill.DiscountType.FLAT);
        bill.setTaxAmount(taxAmount);
        bill.setRoundOff(roundOff);
        if (request.getCharges() != null) setCharges(bill, charges);
        bill.setTotalAmount(totalAmount);
        bill.setPaidAmount(paidAmount);
        bill.setDueAmount(newDue);
        bill.setRemindOn(remindOn);
        bill.setEditedAt(Instant.now());
        bill = billRepository.save(bill);
        setFirstPrices(shopId, user, firstPrices);
        entityManager.flush();
        // The new lines with their ids: their loads and the stock below go by them.
        java.util.Iterator<BillItem> saved = insertLines(bill, fresh).iterator();
        List<BillItem> inOrder = new ArrayList<>();
        for (BillItem item : newItems) inOrder.add(item.getId() != null ? item : saved.next());
        bill.getItems().clear();
        bill.getItems().addAll(inOrder);

        // Goods packed at the shop in step with their lines; then stock moves by the difference, per
        // product and godown, everything put back before anything is taken (a line moving between the
        // Shop and a godown never falls short on the way).
        BillLoads.PackedChange packedChange = billLoads.keepPackedInStep(bill, packed, packedBefore, user, loads);
        Map<StockKey, BigDecimal> outAfter = stockOut(bill.getItems(), bill.getWarehouse(), loads, godownsById);
        moveDifference(bill, locked, stock, outBefore, outAfter, godownsById, user);

        if (extraMode != null) {
            for (Payment payment : payments(bill, extraPaid, extraMode, extraUpi, user, "Collected while editing the bill", requestId)) {
                bill.getPayments().add(paymentRepository.save(payment));
            }
        }
        // The customer's advance (money of a bill moved, deleted or cancelled) pays what the edit left due,
        // as a lump sum would.
        String fromAdvance = advanceHeld && newDue.signum() > 0 ? customerPaymentShares.useAdvance(newCustomer) : null;

        List<ActivityChanges.Change> changes = new ArrayList<>(ActivityChanges.diff(before, ActivityChanges.bill(bill)));
        if (paymentMoved != null) changes.add(new ActivityChanges.Change("Payment moved", null, paymentMoved));
        if (fromAdvance != null) changes.add(new ActivityChanges.Change("From advance", null, fromAdvance));
        // The edit's entries (edited, and goods packed at the shop loaded or taken off) in one statement.
        List<ActivityService.Pending> entries = new ArrayList<>();
        entries.add(activity.entry(shopId, ActivityAction.BILL_EDITED, "BILL", bill.getId(), line(bill), changes));
        activity.recordAll(entries);

        return toResponse(bill);
    }

    /**
     * An edit's lines, each line the bill had that the edit still has kept as its row: the same product
     * (a typed-in line: the same name), packed at the shop or not as it was, at the same price first,
     * then at any, as matchOldLines then gives it the godown it was in. Its values are set only where
     * they changed ({@link #keepRow}), so a line left as it was writes nothing. Rows kept already (lines
     * loaded for delivery: BillLoads.keepLoadedLines) stay. A bill lists its lines by id, so when keeping
     * the rows wouldn't give the edit's order (a line added before one it had, or lines moved), only those
     * are kept and the other lines are written again, as before.
     */
    private static List<BillItem> keepRows(Bill bill, List<BillItem> lines) {
        Set<BillItem> kept = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (BillItem line : lines) if (line.getId() != null) kept.add(line);
        List<BillItem> free = new ArrayList<>(bill.getItems().stream().filter(i -> !kept.contains(i)).toList());
        BillItem[] rows = new BillItem[lines.size()];
        for (boolean samePrice : new boolean[] {true, false}) {
            for (int k = 0; k < lines.size(); k++) {
                BillItem line = lines.get(k);
                if (line.getId() != null || rows[k] != null) continue;
                for (java.util.Iterator<BillItem> it = free.iterator(); it.hasNext(); ) {
                    BillItem old = it.next();
                    if (!sameLine(old, line) || (samePrice && !sameValue(old.getUnitPrice(), line.getUnitPrice()))) continue;
                    rows[k] = old;
                    it.remove();
                    break;
                }
            }
        }
        // The edit's order has to be the id order: the rows kept first, in the order they were, then the new lines.
        boolean added = false;
        long lastId = 0;
        for (int k = 0; k < lines.size(); k++) {
            Long id = lines.get(k).getId() != null ? lines.get(k).getId() : rows[k] != null ? rows[k].getId() : null;
            if (id == null) {
                added = true;
            } else {
                if (added || id < lastId) return lines;
                lastId = id;
            }
        }
        List<BillItem> out = new ArrayList<>(lines.size());
        for (int k = 0; k < lines.size(); k++) {
            if (rows[k] != null) keepRow(rows[k], lines.get(k));
            out.add(rows[k] != null ? rows[k] : lines.get(k));
        }
        return out;
    }

    /** Whether {@code old}, a line the bill had, can stay as the edit's {@code line} (see {@link #keepRows}). */
    private static boolean sameLine(BillItem old, BillItem line) {
        if (StockService.isShop(old.getWarehouse()) != StockService.isShop(line.getWarehouse())) return false;
        // By the box and by the piece are different lines (a box's loads and returns are in boxes).
        if (old.inPacks() != line.inPacks() || (old.inPacks() && !sameValue(old.getPackSize(), line.getPackSize()))) return false;
        return old.getProduct() != null
                ? line.getProduct() != null && old.getProduct().getId().equals(line.getProduct().getId())
                : line.getProduct() == null && old.getProductName().equalsIgnoreCase(line.getProductName());
    }

    /** The edit's {@code line} put in {@code row}, a line the bill had: each value set only where it changed. */
    private static void keepRow(BillItem row, BillItem line) {
        if (!row.getProductName().equals(line.getProductName())) row.setProductName(line.getProductName());
        if (!sameValue(row.getQuantity(), line.getQuantity())) row.setQuantity(line.getQuantity());
        if (!java.util.Objects.equals(row.getUnit(), line.getUnit())) row.setUnit(line.getUnit());
        if (!sameValue(row.getUnitPrice(), line.getUnitPrice())) row.setUnitPrice(line.getUnitPrice());
        if (!sameValue(row.getTotalPrice(), line.getTotalPrice())) row.setTotalPrice(line.getTotalPrice());
        if (row.getCostPrice() == null ? line.getCostPrice() != null : !sameValue(row.getCostPrice(), line.getCostPrice())) {
            row.setCostPrice(line.getCostPrice());
        }
        // Given its godown with the other lines (placeLines): written only if that's another one.
        row.setWarehouse(line.getWarehouse());
    }

    /** A product in a godown: what a bill has out of it. */
    private record StockKey(Long productId, Long warehouseId) implements Comparable<StockKey> {
        @Override
        public int compareTo(StockKey o) {
            int c = productId.compareTo(o.productId);
            return c != 0 ? c : warehouseId.compareTo(o.warehouseId);
        }
    }

    /**
     * What these lines have out of each godown, per product, in pieces (a box line's boxes × its box
     * size): what isn't loaded in the line's own godown, the rest in each load's (BillLoads.stillOut).
     * {@code godowns} collects the godowns met.
     */
    private static Map<StockKey, BigDecimal> stockOut(List<BillItem> items, Warehouse billGodown, List<BillLoad> loads,
                                                      Map<Long, Warehouse> godowns) {
        Map<StockKey, BigDecimal> out = new java.util.TreeMap<>();
        for (BillItem item : items) {
            if (item.getProduct() == null) continue; // custom line: not stocked
            for (BillLoads.Part part : BillLoads.stillOut(item, BillLoads.godownOf(item, billGodown), loads)) {
                if (part.warehouse() == null || part.quantity().signum() == 0) continue;
                godowns.putIfAbsent(part.warehouse().getId(), part.warehouse());
                out.merge(new StockKey(item.getProduct().getId(), part.warehouse().getId()), item.pieces(part.quantity()), BigDecimal::add);
            }
        }
        return out;
    }

    /** A line of the bill before an edit, not packed at the shop: its product, price and godown. */
    private record OldLine(Long id, Long productId, BigDecimal unitPrice, Warehouse godown) {}

    /**
     * Gives each line of an edit not packed at the shop (and not typed in) its godown: the one it was
     * in when that still has enough, so a line kept as it was moves nothing; else as on a new bill
     * (pickGodown). A line kept as its own row (keepRows) was in its own godown; any other takes
     * the godown of a line of the same product the bill had (one at the same price first), so two
     * lines of one product in two godowns each stay in theirs. What a godown has counts this bill's
     * goods back in, less what loads that stay hold; a line needs only what isn't loaded.
     */
    private void placeLines(List<BillItem> lines, Map<Long, Product> locked, StockService.Stock stock,
                            Map<StockKey, BigDecimal> outBefore,
                            List<BillLoad> loads, Set<Long> packed, List<OldLine> oldLines,
                            List<Warehouse> godowns, Warehouse defaultGodown, boolean strict) {
        Map<BillItem, Warehouse> preferredOf = matchOldLines(lines, oldLines);
        Map<Long, BigDecimal> heldOnLine = new java.util.HashMap<>();
        Map<StockKey, BigDecimal> heldIn = new java.util.HashMap<>();
        for (BillLoad l : loads) {
            if (packed.contains(l.getId()) || l.net().signum() <= 0 || l.getWarehouse() == null
                    || l.getBillItem().getProduct() == null) continue;
            heldOnLine.merge(l.getBillItem().getId(), l.net(), BigDecimal::add);
            heldIn.merge(new StockKey(l.getBillItem().getProduct().getId(), l.getWarehouse().getId()),
                    l.getBillItem().pieces(l.net()), BigDecimal::add);
        }
        Map<Long, Map<Long, BigDecimal>> pools = new java.util.HashMap<>();
        for (BillItem line : lines) {
            if (line.getProduct() == null || line.getWarehouse() != null) continue; // typed in, or packed at the shop
            Long pid = line.getProduct().getId();
            Warehouse preferred = preferredOf.get(line);
            Product product = locked.get(pid);
            // In pieces, as the godowns' stock (a box line: its boxes not loaded × the box size).
            BigDecimal need = line.pieces(line.getQuantity().subtract(
                    line.getId() != null ? heldOnLine.getOrDefault(line.getId(), BigDecimal.ZERO) : BigDecimal.ZERO));
            if (product == null || need.signum() <= 0) {
                // A product deleted since (its quantity can't go up), or all of it loaded: it stays put.
                line.setWarehouse(preferred != null ? preferred : defaultGodown);
                continue;
            }
            Map<Long, BigDecimal> pool = pools.computeIfAbsent(pid, k -> {
                Map<Long, BigDecimal> m = new java.util.HashMap<>(stock.byWarehouse(product));
                outBefore.forEach((key, q) -> { if (key.productId().equals(k)) m.merge(key.warehouseId(), q, BigDecimal::add); });
                heldIn.forEach((key, q) -> { if (key.productId().equals(k)) m.merge(key.warehouseId(), q.negate(), BigDecimal::add); });
                return m;
            });
            line.setWarehouse(pickGodown(product, need, product.getUnit(), pool, godowns, defaultGodown, preferred, strict));
        }
    }

    /**
     * The godown each line of an edit (not packed at the shop, not typed in) was in: a row kept from
     * before, its own; any other, that of a line of the same product the bill had that no kept row
     * stands for, at the same price first, then at any; else the product's first line's (a line
     * added); none for a product new to the bill, or one only packed at the shop before.
     */
    private static Map<BillItem, Warehouse> matchOldLines(List<BillItem> lines, List<OldLine> oldLines) {
        Map<BillItem, Warehouse> out = new java.util.IdentityHashMap<>();
        Set<Long> kept = new HashSet<>();
        List<BillItem> fresh = new ArrayList<>();
        for (BillItem line : lines) {
            if (line.getProduct() == null || line.getWarehouse() != null) continue;
            if (line.getId() != null) {
                kept.add(line.getId());
                oldLines.stream().filter(o -> o.id().equals(line.getId())).findFirst()
                        .ifPresent(o -> out.put(line, o.godown()));
            } else {
                fresh.add(line);
            }
        }
        List<OldLine> free = new ArrayList<>(oldLines.stream().filter(o -> !kept.contains(o.id())).toList());
        for (boolean samePrice : new boolean[] {true, false}) {
            for (BillItem line : fresh) {
                if (out.containsKey(line)) continue;
                Long pid = line.getProduct().getId();
                for (java.util.Iterator<OldLine> it = free.iterator(); it.hasNext(); ) {
                    OldLine o = it.next();
                    if (!o.productId().equals(pid) || (samePrice && !sameValue(o.unitPrice(), line.getUnitPrice()))) continue;
                    out.put(line, o.godown());
                    it.remove();
                    break;
                }
            }
        }
        for (BillItem line : fresh) {
            if (out.containsKey(line)) continue;
            Long pid = line.getProduct().getId();
            oldLines.stream().filter(o -> o.productId().equals(pid)).findFirst().ifPresent(o -> out.put(line, o.godown()));
        }
        return out;
    }

    /**
     * Moves an edit's stock: per product and godown, {@code after} − {@code before}. Everything going
     * back is put back first, then what's taken is taken (refused, naming the godown, when it hasn't
     * enough), each in product-then-godown order. Products are locked already, their stock held in {@code stock}.
     */
    private void moveDifference(Bill bill, Map<Long, Product> locked, StockService.Stock stock, Map<StockKey, BigDecimal> before,
                                Map<StockKey, BigDecimal> after, Map<Long, Warehouse> godowns, User user) {
        Set<StockKey> keys = new java.util.TreeSet<>(before.keySet());
        keys.addAll(after.keySet());
        String reason = "Bill edited: " + bill.getBillNumber();
        // Bill without stock (Settings): an edit taking more isn't refused either; it may go below 0.
        boolean strict = !Boolean.TRUE.equals(bill.getShop().getBillWithoutStock());
        for (boolean restocking : new boolean[] {true, false}) {
            for (StockKey key : keys) {
                BigDecimal delta = after.getOrDefault(key, BigDecimal.ZERO).subtract(before.getOrDefault(key, BigDecimal.ZERO));
                if (delta.signum() == 0 || restocking != (delta.signum() < 0)) continue;
                Product product = locked.get(key.productId());
                if (product == null) {
                    if (delta.signum() > 0) {
                        throw new BadRequestException("A product on this bill no longer exists; its quantity can't be increased");
                    }
                    continue; // deleted product, quantity reduced — nothing to restore to
                }
                stockService.move(stock, product, godowns.get(key.warehouseId()), delta.negate(),
                        delta.signum() > 0 ? StockHistory.ChangeType.SALE : StockHistory.ChangeType.ADJUSTMENT,
                        reason, bill.getId(), user, strict);
            }
        }
        stockService.save(stock);
    }

    /** The latest purchase price of each of these products that has one, by product id: one query. */
    private Map<Long, BigDecimal> latestCosts(java.util.Collection<Long> productIds) {
        Map<Long, BigDecimal> out = new java.util.HashMap<>();
        if (productIds.isEmpty()) return out;
        for (Object[] r : purchaseItemRepository.findLatestCosts(productIds)) {
            out.put(((Number) r[0]).longValue(), (BigDecimal) r[1]);
        }
        return out;
    }

    /**
     * The box size of a line billed by the box ({@code inPacks}): the product's big unit's pieces. Null
     * for a line by the piece; refused for a product with no big unit.
     */
    private static BigDecimal packSizeFor(Product product, BillItemRequest itemReq) {
        if (!Boolean.TRUE.equals(itemReq.getInPacks())) return null;
        if (product.getPackSize() == null || product.getPackSize().signum() <= 0 || product.getPackUnit() == null) {
            throw new BadRequestException(product.getName() + " has no box size: set 1 BOX = pieces on Products first.");
        }
        return product.getPackSize();
    }

    /** A box line's cost: a piece's × the box size (null size: the piece's own); null when unknown. */
    private static BigDecimal boxCost(BigDecimal pieceCost, BigDecimal packSize) {
        if (pieceCost == null || packSize == null) return pieceCost;
        return pieceCost.multiply(packSize).setScale(2, RoundingMode.HALF_UP);
    }

    /** Cost of one unit right now: the latest purchase price ({@link #latestCosts}), else the product's cost price; null if unknown. */
    private static BigDecimal costOf(Product product, Map<Long, BigDecimal> latestCosts) {
        BigDecimal latest = latestCosts.get(product.getId());
        if (latest != null) return latest;
        BigDecimal cost = product.getCostPrice();
        return cost != null && cost.signum() > 0 ? cost : null;
    }

    /**
     * A catalog line needs a price above zero: Rs 0 means the price never reached the bill (a
     * product not loaded on the device, or one with no selling price yet that nobody priced on
     * the line), and the goods would leave stock for free.
     */
    private static void requirePrice(BigDecimal unitPrice, String productName) {
        if (unitPrice == null || unitPrice.signum() <= 0) {
            throw new BadRequestException("A price above 0 is needed for " + productName);
        }
    }

    /**
     * The lines with each catalogue product at one price on one line (packed at the shop or not kept
     * apart), its quantities added up.
     * Line totals are rounded to the paisa, so 500 lines of 0.004 of a Rs 1 product would each
     * come to Rs 0.00 while 2 units leave stock; as one line they come to Rs 2. {@code priceOf}
     * is the price of a line that gives none (null for a product not found: that line is left as
     * it is, and refused later). Custom lines stay as they are.
     */
    private static List<BillItemRequest> merged(List<BillItemRequest> items,
                                                java.util.function.BiFunction<Long, Boolean, BigDecimal> priceOf) {
        List<BillItemRequest> out = new ArrayList<>();
        Map<String, BillItemRequest> byProductAndPrice = new java.util.HashMap<>();
        for (BillItemRequest item : items) {
            boolean box = Boolean.TRUE.equals(item.getInPacks());
            BigDecimal price = item.getProductId() == null ? null
                    : item.getUnitPrice() != null ? item.getUnitPrice() : priceOf.apply(item.getProductId(), box);
            if (price == null) {
                out.add(item);
                continue;
            }
            // Packed at the shop or not stays apart (null, an older app: as it was); so do boxes and pieces.
            String key = item.getProductId() + "@" + price.stripTrailingZeros().toPlainString() + "@" + item.getFromShop()
                    + (box ? "@box" : "");
            BillItemRequest line = byProductAndPrice.get(key);
            if (line != null) {
                line.setQuantity(line.getQuantity().add(item.getQuantity()));
                continue;
            }
            line = new BillItemRequest();
            line.setProductId(item.getProductId());
            line.setQuantity(item.getQuantity());
            line.setUnitPrice(item.getUnitPrice());
            line.setFromShop(item.getFromShop());
            line.setInPacks(box ? Boolean.TRUE : null);
            byProductAndPrice.put(key, line);
            out.add(line);
        }
        return out;
    }

    /** A line's quantity once lines of one product and price are added up: at most Quantities.MAX. */
    private static void requireQuantity(BigDecimal quantity, String productName) {
        String problem = Quantities.problem(quantity);
        if (problem != null) throw new BadRequestException(productName + ": " + problem);
    }

    /**
     * A catalogue line has to charge something: one so small that it comes to Rs 0.00 would let
     * goods leave stock free. Only those who may set prices (and give goods free) can save one.
     */
    private static void requireCharged(BigDecimal lineTotal, String productName, boolean mayChangePrice) {
        if (!mayChangePrice && lineTotal.signum() == 0) {
            throw new BadRequestException("The quantity of " + productName + " is too small to bill.");
        }
    }

    /** A line's total fits its column (numeric(10,2)): checked before anything is saved. */
    private static void requireLineFits(String name, BigDecimal lineTotal) {
        if (lineTotal.compareTo(Amounts.MAX_LINE) > 0) {
            throw new BadRequestException("The line for " + name + " comes to " + ActivityChanges.rupees(lineTotal)
                    + ", more than one line can be (" + ActivityChanges.rupees(Amounts.MAX_LINE)
                    + "). Check its quantity and price.");
        }
    }

    /** At most this many extra charges on a bill. */
    static final int MAX_CHARGES = 5;

    /**
     * A save's extra charges as kept, in order: each amount above 0 in rupees and paise (at most 8 digits),
     * each note trimmed, at most 60 characters, null when blank. Null or empty: none.
     */
    static List<BillChargeLine> charges(List<BillChargeLine> sent) {
        if (sent == null || sent.isEmpty()) return List.of();
        if (sent.size() > MAX_CHARGES) throw new BadRequestException("A bill can have at most " + MAX_CHARGES + " extra charges");
        BigDecimal most = new BigDecimal("99999999.99");
        List<BillChargeLine> out = new ArrayList<>();
        for (BillChargeLine c : sent) {
            BigDecimal amount = c != null ? c.amount() : null;
            if (amount == null || amount.signum() <= 0) throw new BadRequestException("An extra charge must be above 0");
            if (amount.stripTrailingZeros().scale() > 2) throw new BadRequestException("An extra charge can have at most 2 decimals");
            if (amount.compareTo(most) > 0) {
                throw new BadRequestException("An extra charge can be at most " + ActivityChanges.rupees(most));
            }
            String note = c.note() == null || c.note().isBlank() ? null : c.note().trim().replaceAll("\\s+", " ");
            if (note != null && note.length() > 60) throw new BadRequestException("An extra charge's note can be at most 60 characters");
            out.add(new BillChargeLine(note, amount.setScale(2, RoundingMode.UNNECESSARY)));
        }
        return out;
    }

    /** What the charges add to a bill; 0 when none. */
    static BigDecimal chargesTotal(List<BillChargeLine> charges) {
        return charges.stream().map(BillChargeLine::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** What a bill's extra charges add to it; 0 when none. */
    public static BigDecimal chargesTotal(Bill bill) {
        return bill.getCharges().stream().map(BillCharge::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** A bill's extra charges in order, each note as kept (null: none typed). */
    public static List<BillChargeLine> chargeLines(Bill bill) {
        return bill.getCharges().stream().map(c -> new BillChargeLine(c.getNote(), c.getAmount())).toList();
    }

    /** An extra charge's name on a bill: its note, or "Extra charge". */
    public static String chargeLabel(String note) {
        return note == null || note.isBlank() ? "Extra charge" : note.trim();
    }

    /** Puts {@code charges} on the bill in place of what it had, in order. */
    private static void setCharges(Bill bill, List<BillChargeLine> charges) {
        bill.getCharges().clear();
        int position = 0;
        for (BillChargeLine c : charges) {
            bill.getCharges().add(BillCharge.builder().bill(bill).position(position++).note(c.note()).amount(c.amount()).build());
        }
    }

    /**
     * What rounding {@code beforeRounding} to the nearest rupee adds (or, negative, takes off), when the firm
     * rounds off its bills ({@link Shop#getRoundOffBills}; 0 when it doesn't). Never so far down that the
     * total falls below {@code paid}, what's already been paid on it: an edited bill that was paid in full
     * to the paisa is then left as it is.
     */
    static BigDecimal roundOff(BigDecimal beforeRounding, Shop shop, BigDecimal paid) {
        if (Boolean.FALSE.equals(shop.getRoundOffBills())) return BigDecimal.ZERO.setScale(2);
        BigDecimal rounded = beforeRounding.setScale(0, RoundingMode.HALF_UP);
        if (rounded.compareTo(paid) < 0 && beforeRounding.compareTo(paid) >= 0) return BigDecimal.ZERO.setScale(2);
        return rounded.subtract(beforeRounding).setScale(2, RoundingMode.HALF_UP);
    }

    /** The bill's totals fit their columns: subtotal and total numeric(12,2), discount and tax numeric(10,2). */
    private static void requireBillFits(BigDecimal subtotal, BigDecimal discount, BigDecimal tax, BigDecimal total) {
        if (subtotal.compareTo(Amounts.MAX_TOTAL) > 0 || total.compareTo(Amounts.MAX_TOTAL) > 0) {
            throw new BadRequestException("The bill comes to " + ActivityChanges.rupees(subtotal.max(total))
                    + ", more than one bill can be (" + ActivityChanges.rupees(Amounts.MAX_TOTAL)
                    + "). Split it into two bills.");
        }
        if (discount.compareTo(Amounts.MAX_LINE) > 0) {
            throw new BadRequestException("The discount comes to " + ActivityChanges.rupees(discount)
                    + ", more than one discount can be (" + ActivityChanges.rupees(Amounts.MAX_LINE) + ").");
        }
        if (tax.compareTo(Amounts.MAX_LINE) > 0) {
            throw new BadRequestException("The tax comes to " + ActivityChanges.rupees(tax)
                    + ", more than one bill's tax can be (" + ActivityChanges.rupees(Amounts.MAX_LINE)
                    + "). Split it into two bills.");
        }
    }

    /**
     * Billing's "Remind me" for a bill leaving {@code due}: none when nothing is due, and never a day gone
     * by (business time). An edit may send back the bill's own day ({@code kept}) even once it has passed.
     */
    static java.time.LocalDate remindOn(java.time.LocalDate requested, BigDecimal due, java.time.LocalDate kept) {
        if (requested == null || due.signum() <= 0) return null;
        if (requested.isBefore(java.time.LocalDate.now(com.server.util.BusinessZone.ZONE)) && !requested.equals(kept)) {
            throw new BadRequestException("The reminder's day has gone by. Pick today or a later day.");
        }
        return requested;
    }

    /** One payment fits its column (numeric(10,2)). */
    private static void requirePaymentFits(BigDecimal amount) {
        if (amount.compareTo(Amounts.MAX_LINE) > 0) {
            throw new BadRequestException(ActivityChanges.rupees(amount) + " is more than one payment can be ("
                    + ActivityChanges.rupees(Amounts.MAX_LINE) + "). Take the rest as another payment.");
        }
    }

    /** A product with no selling price yet (a draft, e.g. from a bill import). */
    private static boolean noSellingPrice(Product product) {
        return product.getSellingPrice() == null || product.getSellingPrice().signum() <= 0;
    }

    /**
     * Products billed with no selling price yet: the price each was first billed at on this bill
     * becomes its selling price, as if set on the Products page, with its price history and the
     * product's activity entry (owner, 12 Nov 2026). Only the Owner or a Manager can bill such a
     * product (requireSellingPrice), so only they set it this way.
     */
    private void setFirstPrices(Long shopId, User user, Map<Long, Map.Entry<Product, BigDecimal>> firstPrices) {
        for (Map.Entry<Product, BigDecimal> e : firstPrices.values()) {
            Product product = e.getKey();
            BigDecimal price = e.getValue();
            if (!noSellingPrice(product) || price == null || price.signum() <= 0) continue;
            Map<String, String> before = ActivityChanges.product(product);
            priceHistoryRepository.save(PriceHistory.builder().product(product)
                    .oldPrice(BigDecimal.ZERO).newPrice(price).changedBy(user).build());
            product.setSellingPrice(price);
            if (Boolean.TRUE.equals(product.getIncomplete())) product.setIncomplete(false);
            productRepository.save(product);
            List<ActivityChanges.Change> changes = ActivityChanges.diff(before, ActivityChanges.product(product));
            if (!changes.isEmpty()) {
                activity.record(shopId, ActivityAction.PRODUCT_EDITED, "PRODUCT", product.getId(), product.getName(), changes);
            }
        }
    }

    /**
     * Without BILLING_PRICE_CHANGE a catalogue line is billed at the product's selling price,
     * or, on an edit, at the price that line was already billed at ({@code keptPrice}). A product
     * with no selling price yet (incomplete) counts as a price change: its price is the Owner's or
     * a Manager's to set.
     */
    private static void requireSellingPrice(BigDecimal unitPrice, Product product, BigDecimal selling, BigDecimal keptPrice) {
        if (unitPrice == null) return; // requirePrice reports it
        if (selling != null && selling.signum() > 0 && unitPrice.compareTo(selling) == 0) return;
        if (keptPrice != null && unitPrice.compareTo(keptPrice) == 0) return;
        if (selling == null || selling.signum() <= 0) {
            throw new ForbiddenException(product.getName() + " has no selling price yet: "
                    + "ask the Owner or a Manager to set it");
        }
        throw new ForbiddenException("Only the Owner or a Manager can bill " + product.getName()
                + " at a different price. It sells at Rs " + selling.stripTrailingZeros().toPlainString() + ".");
    }

    /**
     * Takes from {@code earlier} (the custom lines the bill had) one with this name, quantity and
     * price. False when there's none left: the line is new, or changed.
     */
    private static boolean takeUnchanged(List<BillItem> earlier, String name, BillItemRequest itemReq) {
        for (java.util.Iterator<BillItem> it = earlier.iterator(); it.hasNext(); ) {
            BillItem old = it.next();
            if (old.getProductName().equals(name) && sameValue(old.getQuantity(), itemReq.getQuantity())
                    && itemReq.getUnitPrice() != null && old.getUnitPrice().compareTo(itemReq.getUnitPrice()) == 0) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    /** Two numbers by value, whatever their type or scale (2.5 and 2.50 are the same). */
    private static boolean sameValue(Number a, Number b) {
        return a != null && b != null && new BigDecimal(a.toString()).compareTo(new BigDecimal(b.toString())) == 0;
    }

    /**
     * Changes a customer's balance by {@code delta}. Callers locked the customer before the
     * bill ({@link #lockBill}); it's re-read here under that lock, so a payment, return or
     * bill saved just before is never overwritten by a stale balance.
     */
    private void addToDue(Customer customer, BigDecimal delta) {
        entityManager.refresh(customer, LockModeType.PESSIMISTIC_WRITE);
        customer.setTotalDue(customer.getTotalDue().add(delta));
        customerRepository.save(customer);
    }

    /**
     * Locks a bill before its money or goods change, its customer first. The order everywhere
     * is: the customer, then its bills, then products. A payment taken on the Customers page
     * locks the customer and then lists its open bills, so no bill of that customer can be
     * saved, paid, returned or cancelled between the two (and nothing waits in a circle).
     */
    @Transactional
    public Bill lockBill(Long shopId, Long billId) {
        return lockWithCustomers(shopId, billId, null);
    }

    /**
     * {@link #lockBill}, also locking {@code otherCustomerId} (a bill edit's new customer): the
     * customers in id order, then the bill. Only the bill's customer id is read before the
     * locks; loading the bill first would let Hibernate hand back that unlocked copy.
     */
    private Bill lockWithCustomers(Long shopId, Long billId, Long otherCustomerId) {
        Long customerId = billRepository.findCustomerIdByIdAndShopId(billId, shopId).orElse(null);
        Set<Long> customerIds = new java.util.TreeSet<>();
        if (customerId != null) customerIds.add(customerId);
        if (otherCustomerId != null) customerIds.add(otherCustomerId);
        // One not in this shop isn't locked; the caller refuses it when it looks it up.
        customerIds.forEach(id -> customerRepository.findByIdAndShopIdForUpdate(id, shopId));
        Bill bill = billRepository.findByIdAndShopIdForUpdate(billId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill not found"));
        Long lockedFor = bill.getCustomer() != null ? bill.getCustomer().getId() : null;
        if (!java.util.Objects.equals(lockedFor, customerId)) {
            // An edit moved the bill to another customer between the read and the lock.
            throw new ConflictException("This bill was changed just now. Open it again and retry.");
        }
        return bill;
    }

    /** The catalog products on the bill with units not yet returned, locked in id order (deleted ones absent). */
    private Map<Long, Product> lockUnreturned(Long shopId, Bill bill) {
        return stockService.lockProducts(shopId, bill.getItems().stream()
                .filter(i -> i.getProduct() != null && i.remainingQuantity().signum() > 0)
                .map(i -> i.getProduct().getId())
                .toList());
    }

    /** FLAT (also when none is given) or PERCENT. */
    private static Bill.DiscountType parseDiscountType(String type) {
        if (type == null || type.isBlank() || "FLAT".equalsIgnoreCase(type.trim())) return Bill.DiscountType.FLAT;
        if ("PERCENT".equalsIgnoreCase(type.trim())) return Bill.DiscountType.PERCENT;
        throw new BadRequestException("Discount type must be FLAT or PERCENT");
    }

    private static Payment.PaymentMode parsePaymentMode(String mode) {
        if (mode == null || mode.isBlank()) {
            throw new BadRequestException("Payment mode is required when an amount is paid");
        }
        try {
            return Payment.PaymentMode.valueOf(mode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown payment mode: " + mode);
        }
    }

    /**
     * Billing's "Partial" (a split payment): the part of {@code paid} that came by UPI, or null when
     * nothing is split. At most what's paid (a paisa over, from rounding, is let go).
     */
    private static BigDecimal upiPart(BigDecimal upi, BigDecimal paid) {
        if (upi == null || upi.signum() <= 0 || paid.signum() <= 0) return null;
        if (upi.compareTo(paid) > 0) {
            if (upi.subtract(paid).compareTo(new BigDecimal("0.01")) > 0) {
                throw new BadRequestException("UPI Rs " + upi + " is more than the amount paid Rs " + paid);
            }
            return paid;
        }
        return upi;
    }

    /**
     * The payments for an amount paid on a bill: one in its mode; or, split (a UPI part), the cash part
     * and the UPI part, each its own payment so cash and UPI add up right everywhere. The first keeps
     * the request id (an edit's retry finds it); the second gets its own, as a bill's request ids are unique.
     */
    private static List<Payment> payments(Bill bill, BigDecimal amount, Payment.PaymentMode mode, BigDecimal upi,
                                          User user, String notes, String requestId) {
        List<Payment> out = new ArrayList<>();
        BigDecimal rest = upi == null ? amount : amount.subtract(upi);
        if (rest.signum() > 0) {
            out.add(Payment.builder().bill(bill).amount(rest)
                    .paymentMode(upi == null ? mode : Payment.PaymentMode.CASH)
                    .receivedBy(user).notes(notes).clientRequestId(requestId).build());
        }
        if (upi != null) {
            String upiRequestId = requestId == null || out.isEmpty() ? requestId
                    : requestId.substring(0, Math.min(requestId.length(), 60)) + "-upi";
            out.add(Payment.builder().bill(bill).amount(upi).paymentMode(Payment.PaymentMode.UPI)
                    .receivedBy(user).notes(notes).clientRequestId(upiRequestId).build());
        }
        return out;
    }

    /**
     * Permanently delete a bill — for an order that was fully returned or couldn't
     * be delivered. If the bill is still active, the units not already returned go
     * back into stock and its outstanding due is taken off the customer (a cancelled
     * bill already had both reversed). What its customer paid on it becomes their lump
     * sum (CustomerPaymentShares; a cancelled bill's already did when it was cancelled; a
     * walk-in bill's payments go with it), its returns are
     * removed with it, a Take Order billed from it is marked cancelled, and an audit-log entry keeps a
     * record of what was deleted: its fields, and a full copy of the bill that Deleted Bills
     * shows ({@link DeletedBillService}). {@code reason} is required (30 Oct 2026): 3 to 300
     * characters once trimmed, else nothing is deleted (400).
     */
    @Transactional
    public void delete(Long shopId, Long userId, Long id, String reason) {
        reason = deleteReason(reason);
        Bill bill = lockBill(shopId, id);
        User user = userRepository.findById(userId).orElseThrow();
        // Everything about the bill, who took each payment included, kept in the log.
        Map<String, String> record = ActivityChanges.bill(bill);
        record.put("Payments", ActivityChanges.payments(bill));
        record.put("Returned", bill.getReturnedAmount() != null && bill.getReturnedAmount().signum() > 0
                ? ActivityChanges.rupees(bill.getReturnedAmount()) : null);
        record.put("Made by", bill.getCreatedBy() != null ? bill.getCreatedBy().getName() : null);
        record.put("Made on", ActivityChanges.when(bill.getCreatedAt()));
        record.put("Reason", reason);
        // The whole bill, line by line (the fields above are cut at 500 characters each).
        DeletedBillCopy copy = deletedBills.copyOf(shopId, bill);
        String summary = line(bill);
        // Everything the customer paid on it stays theirs, as their lump sum: on their other dues, else
        // their advance (CustomerPaymentShares). Its due comes off below. Before any product is locked:
        // the customer's other bills are locked first. A bill cancelled since 1 Nov 2026 had its money
        // moved then: only what its refunds were paid from is left on it, so nothing moves twice.
        record.put("Payment moved", customerPaymentShares.moveOff(bill, null, CustomerPaymentShares.Off.DELETED));

        if (bill.getStatus() == Bill.BillStatus.ACTIVE) {
            // Products locked in id order (the customer and the bill are locked already).
            Map<Long, Product> products = lockUnreturned(shopId, bill);
            StockService.Stock stock = stockService.hold(products.values());
            // Each part back into the godown it went out from: the line's own (the Shop for one packed
            // there) for what wasn't loaded, a load's for the rest.
            Warehouse billGodown = stockService.orDefault(bill.getWarehouse(), shopId);
            List<BillLoad> loads = billLoads.of(bill);
            for (BillItem item : bill.getItems()) {
                if (item.getProduct() == null) continue; // custom line — not stocked
                BigDecimal qtyToRestore = item.remainingQuantity();
                if (qtyToRestore.signum() <= 0) continue;
                Product product = products.get(item.getProduct().getId());
                if (product == null) continue; // product deleted since — nothing to restore to
                for (BillLoads.Part part : BillLoads.stillOut(item, BillLoads.godownOf(item, billGodown), loads)) {
                    stockService.move(stock, product, part.warehouse(), item.pieces(part.quantity()),
                            StockHistory.ChangeType.ADJUSTMENT, "Bill deleted: " + bill.getBillNumber(), bill.getId(), user, false);
                }
            }
            stockService.save(stock);
            Customer customer = bill.getCustomer();
            BigDecimal due = bill.getDueAmount() != null ? bill.getDueAmount() : BigDecimal.ZERO;
            if (customer != null && due.signum() > 0) {
                addToDue(customer, due.negate());
            }
        }

        activity.record(shopId, ActivityAction.BILL_DELETED, "BILL", bill.getId(), summary,
                ActivityChanges.deleted(record), copy);

        // Returns and loads first: their lines point at the bill's lines.
        saleReturnRepository.deleteAll(bill.getReturns());
        bill.getReturns().clear();
        saleReturnRepository.flush();
        billLoads.deleteFor(bill);
        billRepository.delete(bill); // items and payments cascade
    }

    /** Shortest and longest reason for deleting a bill, in characters once trimmed. */
    static final int DELETE_REASON_MIN = 3, DELETE_REASON_MAX = 300;

    /** Why a bill is deleted, trimmed; refused when blank, shorter than 3 characters or longer than 300. */
    private static String deleteReason(String reason) {
        String why = reason == null ? "" : reason.trim();
        int length = why.codePointCount(0, why.length());
        if (length < DELETE_REASON_MIN) throw new BadRequestException("Say why this bill is being deleted");
        if (length > DELETE_REASON_MAX) {
            throw new BadRequestException("Keep the reason to " + DELETE_REASON_MAX + " characters");
        }
        return why;
    }

    /**
     * Cancel an active bill: its stock back and its due off the customer. What its customer paid on it
     * becomes their lump sum, as on a delete (CustomerPaymentShares: their other dues, oldest first, else
     * their advance; the owner, 1 Nov 2026); a walk-in bill's payments stay on it, as before. The caller
     * reads the bill after (getById).
     */
    @Transactional
    public void cancel(Long shopId, Long id, Long userId) {
        // Locked before the status check, so two cancels at once can't both pass it
        // (the second waits, then sees CANCELLED).
        Bill bill = lockBill(shopId, id);

        if (bill.getStatus() == Bill.BillStatus.CANCELLED) {
            throw new BadRequestException("Bill is already cancelled");
        }

        User user = userRepository.findById(userId).orElseThrow();
        // Everything the customer paid on it stays theirs, as their lump sum: on their other dues, else
        // their advance (CustomerPaymentShares). Its due comes off below. Before any product is locked:
        // the customer's other bills are locked first.
        String paymentMoved = customerPaymentShares.moveOff(bill, null, CustomerPaymentShares.Off.CANCELLED);

        // Restore stock for each item
        // (units already returned were handled by their sale return, so only the rest).
        // Products locked in id order (the customer and the bill are locked already).
        Map<Long, Product> products = lockUnreturned(shopId, bill);
        StockService.Stock stock = stockService.hold(products.values());
        // Each part back into the godown it went out from: the line's own (the Shop for one packed
        // there) for what wasn't loaded, a load's for the rest.
        Warehouse billGodown = stockService.orDefault(bill.getWarehouse(), shopId);
        List<BillLoad> loads = billLoads.of(bill);
        for (BillItem item : bill.getItems()) {
            if (item.getProduct() == null) continue; // custom line — no stock to restore
            BigDecimal qtyToRestore = item.remainingQuantity();
            if (qtyToRestore.signum() <= 0) continue;
            Product product = products.get(item.getProduct().getId());
            if (product == null) continue; // product deleted since — nothing to restore to
            for (BillLoads.Part part : BillLoads.stillOut(item, BillLoads.godownOf(item, billGodown), loads)) {
                stockService.move(stock, product, part.warehouse(), item.pieces(part.quantity()),
                        StockHistory.ChangeType.ADJUSTMENT, "Bill cancelled: " + bill.getBillNumber(), bill.getId(), user, false);
            }
        }
        stockService.save(stock);

        // Restore customer due
        if (bill.getCustomer() != null && bill.getDueAmount().compareTo(BigDecimal.ZERO) > 0) {
            addToDue(bill.getCustomer(), bill.getDueAmount().negate());
        }

        bill.setStatus(Bill.BillStatus.CANCELLED);
        List<ActivityChanges.Change> changes = new ArrayList<>();
        changes.add(new ActivityChanges.Change("Status", "Active", "Cancelled"));
        if (paymentMoved != null) changes.add(new ActivityChanges.Change("Payment moved", null, paymentMoved));
        activity.record(shopId, ActivityAction.BILL_CANCELLED, "BILL", bill.getId(), line(bill), changes);
        billRepository.save(bill);
    }

    /** A bill in one line for the activity log: "B-2026-0012 · Ram Traders · Rs 5,000". */
    static String line(Bill bill) {
        return bill.getBillNumber() + " · " + (bill.getCustomer() != null ? bill.getCustomer().getName() : "Walk-in")
                + " · " + ActivityChanges.rupees(bill.getTotalAmount());
    }

    private BillResponse toResponse(Bill bill) {
        // The products' MRPs (deleted ones too), read in one query, never through the lines' lazy products.
        Map<Long, BigDecimal> mrps = productRepository.mrpsIncludingDeleted(bill.getItems().stream()
                .filter(i -> i.getProduct() != null).map(i -> i.getProduct().getId()).collect(java.util.stream.Collectors.toSet()));
        List<BillItemResponse> itemResponses = bill.getItems().stream()
                .map(i -> BillItemResponse.builder()
                        .id(i.getId())
                        .productId(i.getProduct() != null ? i.getProduct().getId() : null)
                        .productName(i.getProductName())
                        .quantity(i.getQuantity())
                        .unit(i.getUnit())
                        .unitPrice(i.getUnitPrice())
                        .mrp(i.getProduct() != null ? mrps.get(i.getProduct().getId()) : null)
                        .totalPrice(i.getTotalPrice())
                        .fromShop(i.getProduct() != null && StockService.isShop(i.getWarehouse()))
                        .returnedQuantity(Quantities.orZero(i.getReturnedQuantity()))
                        .packSize(i.getPackSize())
                        .build())
                .toList();

        // Every return takes units off its lines, so a bill with nothing taken off has none to read.
        boolean hasReturns = Quantities.orZero(bill.getReturnedAmount()).signum() > 0
                || bill.getItems().stream().anyMatch(i -> Quantities.orZero(i.getReturnedQuantity()).signum() > 0);
        List<SaleReturnResponse> returnResponses = !hasReturns ? List.of() : bill.getReturns().stream()
                .map(r -> SaleReturnResponse.builder()
                        .id(r.getId())
                        .returnNumber(r.getReturnNumber())
                        .totalAmount(r.getTotalAmount())
                        .dueAdjusted(r.getDueAdjusted())
                        .refundAmount(r.getRefundAmount())
                        .refundMode(r.getRefundMode() != null ? r.getRefundMode().name() : null)
                        .restocked(r.getRestocked())
                        .reason(r.getReason())
                        .createdByName(r.getCreatedBy() != null ? r.getCreatedBy().getName() : null)
                        .createdAt(r.getCreatedAt() != null ? r.getCreatedAt().toString() : null)
                        .items(r.getItems().stream()
                                .map(ri -> SaleReturnResponse.Item.builder()
                                        .productName(ri.getProductName())
                                        .quantity(ri.getQuantity())
                                        .unit(ri.getBillItem() != null ? ri.getBillItem().getUnit() : null)
                                        .unitPrice(ri.getUnitPrice())
                                        .totalPrice(ri.getTotalPrice())
                                        .build())
                                .toList())
                        .build())
                .toList();

        // In the order they were paid: one entered later for an earlier day goes in its place.
        List<PaymentResponse> paymentResponses = bill.getPayments().stream()
                .sorted(Comparator.comparing(Payment::getPaidAt, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Payment::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(p -> PaymentResponse.builder()
                        .id(p.getId())
                        .amount(p.getAmount())
                        .paymentMode(p.getPaymentMode().name())
                        .receivedByName(p.getReceivedBy() != null ? p.getReceivedBy().getName() : null)
                        .notes(p.getNotes())
                        .paidAt(p.getPaidAt() != null ? p.getPaidAt().toString() : null)
                        .build())
                .toList();

        return BillResponse.builder()
                .id(bill.getId())
                .billNumber(bill.getBillNumber())
                .customerId(bill.getCustomer() != null ? bill.getCustomer().getId() : null)
                .customerName(bill.getCustomer() != null ? bill.getCustomer().getName() : "Walk-in Customer")
                .customerPhone(bill.getCustomer() != null ? bill.getCustomer().getPhone() : null)
                .customerArea(bill.getCustomer() != null ? bill.getCustomer().getCity() : null)
                .shopId(bill.getShop().getId())
                .shopName(bill.getShop().getName())
                .shopAddress(bill.getShop().getAddress())
                .shopPhone(bill.getShop().getPhone())
                .warehouseId(bill.getWarehouse() != null ? bill.getWarehouse().getId() : null)
                .warehouseName(bill.getWarehouse() != null ? bill.getWarehouse().getName() : null)
                .shopLogoUrl(bill.getShop().getLogoUrl())
                .billTerms(bill.getShop().getBillTerms())
                .createdByName(bill.getCreatedBy().getName())
                .subtotal(bill.getSubtotal())
                .discountAmount(bill.getDiscountAmount())
                .discountType(bill.getDiscountType().name())
                .taxAmount(bill.getTaxAmount())
                .roundOff(bill.getRoundOff())
                .charges(chargeLines(bill))
                .totalAmount(bill.getTotalAmount())
                .paidAmount(bill.getPaidAmount())
                .dueAmount(bill.getDueAmount())
                .remindOn(bill.getRemindOn() != null ? bill.getRemindOn().toString() : null)
                .status(bill.getStatus().name())
                .notes(bill.getNotes())
                .extra(firmColumns.shown(bill.getExtra()))
                .items(itemResponses)
                .payments(paymentResponses)
                .returnedAmount(bill.getReturnedAmount() != null ? bill.getReturnedAmount() : BigDecimal.ZERO)
                .refundedAmount(bill.getRefundedAmount() != null ? bill.getRefundedAmount() : BigDecimal.ZERO)
                .returns(returnResponses)
                .createdAt(bill.getCreatedAt().toString())
                .editedAt(bill.getEditedAt() != null ? bill.getEditedAt().toString() : null)
                .build();
    }
}
