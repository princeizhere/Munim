package com.server.service;

import com.server.dto.bill.BillResponse;
import com.server.dto.bill.CreateSaleReturnRequest;
import com.server.exception.BadRequestException;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Sale returns: a customer brings back goods from a bill.
 * <p>
 * In one transaction:
 * <ol>
 *   <li>Validate quantities against what is still returnable on each bill line.</li>
 *   <li>Value the goods at the bill's effective rate (line price scaled by
 *       total/subtotal, so any bill discount or tax is shared proportionally), from what has
 *       come back of each line in all, so splitting a return up never credits more.</li>
 *   <li>Settle the value against what is still due on the bill first (reducing the
 *       bill's due and the customer's balance); anything left is refunded.</li>
 *   <li>Put the goods back in stock (unless written off) with stock-history entries.</li>
 * </ol>
 * The bill keeps its original lines and total; {@code returnedAmount} /
 * {@code refundedAmount} record the returns, and a bill with returns can no
 * longer be edited.
 */
@Service
@RequiredArgsConstructor
public class SaleReturnService {

    private final BillRepository billRepository;
    private final SaleReturnRepository saleReturnRepository;
    private final ProductRepository productRepository;
    private final CustomerRepository customerRepository;
    private final StockHistoryRepository stockHistoryRepository;
    private final UserRepository userRepository;
    private final ActivityService activity;
    private final BillService billService;
    private final StockService stockService;
    private final BillLoads billLoads;
    private final AdvisoryLocks advisoryLocks;
    private final JdbcTemplate jdbc;

    @PersistenceContext
    private EntityManager entityManager;

    @Transactional
    public BillResponse create(Long shopId, Long userId, Long billId, CreateSaleReturnRequest request) {
        // Retried save (timeout, dropped reply, double tap): the return already recorded stands and
        // the bill is handed back as it is. The lock makes a retry sent while the first is still
        // saving wait for it, then find it.
        String requestId = request.getClientRequestId();
        if (requestId != null) {
            advisoryLocks.lock("sale-return:" + shopId + ":" + requestId);
            if (saleReturnRepository.existsByBillIdAndShopIdAndClientRequestId(billId, shopId, requestId)) {
                return billService.getById(shopId, billId, false);
            }
        }
        // The bill's customer, then the bill (the order every change to a customer's money uses).
        Bill bill = billService.lockBill(shopId, billId);
        if (bill.getStatus() != Bill.BillStatus.ACTIVE) {
            throw new BadRequestException("Only active bills can have returns");
        }
        User user = userRepository.findById(userId).orElseThrow();

        Map<Long, BillItem> billItems = new LinkedHashMap<>();
        for (BillItem item : bill.getItems()) billItems.put(item.getId(), item);

        // Merge repeated lines for the same bill item, and check each line and each running
        // total against what can still be returned (in decimals: 0.5 of 2.5 kg), before any
        // money or stock is worked out.
        Map<Long, BigDecimal> requested = new LinkedHashMap<>();
        for (CreateSaleReturnRequest.Line line : request.getItems()) {
            BillItem item = billItems.get(line.getBillItemId());
            if (item == null) {
                // An edit kept each line's row where it could (BillService#keepRows); one it wrote
                // again (lines moved) has a new id, which a Return opened before it doesn't know.
                throw new BadRequestException("This bill was changed after Return was opened. Close Return and open it again.");
            }
            BigDecimal merged = requested.getOrDefault(item.getId(), BigDecimal.ZERO).add(line.getQuantity());
            if (merged.compareTo(item.remainingQuantity()) > 0) {
                throw tooMany(item);
            }
            requested.put(item.getId(), merged);
        }

        // Effective-rate factor: shares any bill-level discount/tax across returned goods. The extra
        // charges (labour, freight…) aren't goods: returning goods never gives them back.
        BigDecimal factor = bill.getSubtotal() != null && bill.getSubtotal().signum() > 0
                ? bill.getTotalAmount().subtract(BillService.chargesTotal(bill))
                        .divide(bill.getSubtotal(), 10, RoundingMode.HALF_UP)
                : BigDecimal.ONE;

        long seq = saleReturnRepository.countByBillId(bill.getId()) + 1;
        SaleReturn saleReturn = SaleReturn.builder()
                .bill(bill)
                .shop(bill.getShop())
                .customer(bill.getCustomer())
                .createdBy(user)
                .returnNumber(bill.getBillNumber() + "-R" + seq)
                .restocked(request.getRestock() == null || request.getRestock())
                .reason(request.getReason() != null && !request.getReason().isBlank() ? request.getReason().trim() : null)
                .clientRequestId(requestId)
                .build();

        // Each line credits what everything returned of it is worth so far, less what its earlier
        // returns credited: rounded once from the running total, so returns split into pieces
        // (100 of 0.005 of a Rs 1 line) credit what the whole would (Rs 0.50), not a paisa each.
        // The return's lines are saved together once the return has its id (insertLines).
        List<SaleReturnItem> lines = new ArrayList<>();
        BigDecimal value = BigDecimal.ZERO;
        for (Map.Entry<Long, BigDecimal> e : requested.entrySet()) {
            BillItem item = billItems.get(e.getKey());
            BigDecimal qty = e.getValue();
            BigDecimal before = Quantities.orZero(item.getReturnedQuantity());
            BigDecimal after = before.add(qty);
            value = value.add(credit(item, after, factor).subtract(credit(item, before, factor)));
            lines.add(SaleReturnItem.builder()
                    .saleReturn(saleReturn)
                    .billItem(item)
                    .product(item.getProduct())
                    .productName(item.getProductName())
                    .quantity(qty)
                    .unitPrice(item.getUnitPrice())
                    .totalPrice(Quantities.lineTotal(item.getUnitPrice(), qty))
                    .build());
            item.setReturnedQuantity(after);
        }

        // Never more than the bill's remaining net sale of goods: its extra charges (labour,
        // freight) are never refunded, not even when every item comes back (owner, 13 Nov 2026).
        BigDecimal returnedSoFar = nz(bill.getReturnedAmount());
        BigDecimal remainingNet = bill.getTotalAmount().subtract(BillService.chargesTotal(bill)).subtract(returnedSoFar)
                .max(BigDecimal.ZERO);
        boolean everythingReturned = bill.getItems().stream().allMatch(i -> i.remainingQuantity().signum() == 0);
        if (value.compareTo(remainingNet) > 0 || everythingReturned) {
            value = remainingNet; // absorb rounding so a full return nets to exactly zero
        }

        // Settle against what's still due on the bill first; refund the rest.
        BigDecimal due = nz(bill.getDueAmount());
        BigDecimal dueAdjusted = value.min(due);
        BigDecimal refund = value.subtract(dueAdjusted);
        Payment.PaymentMode refundMode = null;
        if (refund.signum() > 0) {
            refundMode = parseRefundMode(request.getRefundMode());
        }

        saleReturn.setTotalAmount(value);
        saleReturn.setDueAdjusted(dueAdjusted);
        saleReturn.setRefundAmount(refund);
        saleReturn.setRefundMode(refundMode);

        bill.setReturnedAmount(returnedSoFar.add(value));
        bill.setRefundedAmount(nz(bill.getRefundedAmount()).add(refund));
        bill.setDueAmount(due.subtract(dueAdjusted));

        // Products locked in id order (the customer and the bill are locked already).
        Map<Long, Product> products = saleReturn.getRestocked()
                ? stockService.lockProducts(shopId, lines.stream()
                        .filter(ri -> ri.getProduct() != null)
                        .map(ri -> ri.getProduct().getId())
                        .toList())
                : Map.of();

        // The customer was read under its row lock (lockBill), so a payment saved at the same moment
        // waits for this return, and the balance here is current.
        Customer customer = bill.getCustomer();
        if (customer != null && dueAdjusted.signum() > 0) {
            customer.setTotalDue(customer.getTotalDue().subtract(dueAdjusted));
            customerRepository.save(customer);
        }

        saleReturn = saleReturnRepository.save(saleReturn);
        saleReturn.getItems().addAll(insertLines(saleReturn, lines));
        bill.getReturns().add(saleReturn);

        // Where each unit goes back: what was never loaded for delivery into the line's own godown
        // (the Shop for a line packed there), the rest into the godown its load went out from
        // (BillLoads). Worked out even for goods written off, so the loads' counts stay right.
        Warehouse billGodown = stockService.orDefault(bill.getWarehouse(), shopId);
        List<BillLoad> loads = billLoads.of(bill);
        StockService.Stock stock = stockService.hold(products.values());
        for (SaleReturnItem ri : saleReturn.getItems()) {
            List<BillLoads.Part> parts = billLoads.takeBack(ri.getBillItem(), ri.getQuantity(),
                    BillLoads.godownOf(ri.getBillItem(), billGodown), loads);
            // Stock back in, unless the goods were written off.
            if (!saleReturn.getRestocked() || ri.getProduct() == null) continue; // custom line — not stocked
            Product product = products.get(ri.getProduct().getId());
            if (product == null) continue; // product deleted since — nothing to restock
            for (BillLoads.Part part : parts) {
                // In pieces: a box line's boxes back × its box size.
                stockService.move(stock, product, part.warehouse(), ri.getBillItem().pieces(part.quantity()),
                        StockHistory.ChangeType.SALE_RETURN, "Return " + saleReturn.getReturnNumber(),
                        bill.getId(), user, false);
            }
        }
        stockService.save(stock);

        billRepository.save(bill);

        Map<String, String> made = new LinkedHashMap<>();
        made.put("Return", saleReturn.getReturnNumber());
        made.put("Items", saleReturn.getItems().stream()
                .map(ri -> ri.getProductName() + " × " + Quantities.format(ri.getQuantity())).collect(Collectors.joining(", ")));
        made.put("Value", ActivityChanges.rupees(value));
        made.put("Taken off the due", dueAdjusted.signum() > 0 ? ActivityChanges.rupees(dueAdjusted) : null);
        made.put("Refunded", refund.signum() > 0
                ? ActivityChanges.rupees(refund) + (refundMode != null ? " " + ActivityChanges.label(refundMode.name()) : "") : null);
        made.put("Back in stock", saleReturn.getRestocked() ? "Yes" : "No, written off");
        made.put("Reason", saleReturn.getReason());
        activity.record(shopId, ActivityAction.BILL_RETURN, "BILL", bill.getId(),
                saleReturn.getReturnNumber() + " · " + BillService.line(bill), ActivityChanges.created(made));

        return billService.getById(shopId, bill.getId(), false);
    }

    /**
     * A return's lines, saved in one statement (through JPA each would take a round trip of its own:
     * their ids are made by the database), and read back in the order given as the return's lines.
     */
    private List<SaleReturnItem> insertLines(SaleReturn saleReturn, List<SaleReturnItem> lines) {
        MultiRowInsert.insert(jdbc, "sale_return_items", "sale_return_id, bill_item_id, product_id, product_name, quantity,"
                + " unit_price, total_price", lines, (ps, at, i) -> {
            ps.setLong(at++, saleReturn.getId());
            ps.setLong(at++, i.getBillItem().getId());
            if (i.getProduct() != null) ps.setLong(at++, i.getProduct().getId()); else ps.setNull(at++, Types.BIGINT);
            ps.setString(at++, i.getProductName());
            ps.setBigDecimal(at++, i.getQuantity());
            ps.setBigDecimal(at++, i.getUnitPrice());
            ps.setBigDecimal(at++, i.getTotalPrice());
            return at;
        });
        return entityManager.createQuery("SELECT i FROM SaleReturnItem i WHERE i.saleReturn.id = :id ORDER BY i.id",
                SaleReturnItem.class).setParameter("id", saleReturn.getId()).getResultList();
    }

    /**
     * What {@code returned} units of a bill line are worth back, all returns of it together: the
     * line's total at the bill's effective rate ({@code factor}: its share of any bill discount or
     * tax), times the part of the line returned, to the paisa. Never more than the whole line.
     */
    private static BigDecimal credit(BillItem item, BigDecimal returned, BigDecimal factor) {
        BigDecimal sold = item.getQuantity();
        if (returned.signum() <= 0 || sold == null || sold.signum() <= 0) return BigDecimal.ZERO;
        BigDecimal lineTotal = item.getTotalPrice() != null ? item.getTotalPrice() : Quantities.lineTotal(item.getUnitPrice(), sold);
        return lineTotal.multiply(factor).multiply(returned.min(sold)).divide(sold, 2, RoundingMode.HALF_UP);
    }

    private static BadRequestException tooMany(BillItem item) {
        return new BadRequestException("Only " + Quantities.format(item.remainingQuantity()) + " of '" + item.getProductName()
                + "' can be returned (sold " + Quantities.format(item.getQuantity()) + ", already returned "
                + Quantities.format(Quantities.orZero(item.getReturnedQuantity())) + ")");
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }

    private static Payment.PaymentMode parseRefundMode(String mode) {
        if (mode == null || mode.isBlank()) {
            throw new BadRequestException("Choose how the refund is paid (Cash or UPI)");
        }
        try {
            return Payment.PaymentMode.valueOf(mode.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown refund mode: " + mode);
        }
    }
}
