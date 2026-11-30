package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "bills")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class Bill {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "bill_number", nullable = false, length = 30)
    private String billNumber;

    /** Client id of the save that created this bill; makes retried saves idempotent. */
    @Column(name = "client_request_id", length = 64)
    private String clientRequestId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_id")
    private Customer customer;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    /** Warehouse the goods were dispatched from (null on bills made before warehouses). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "warehouse_id")
    private Warehouse warehouse;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal subtotal;

    @Column(name = "discount_amount", precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal discountAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(name = "discount_type", length = 10)
    @Builder.Default
    private DiscountType discountType = DiscountType.FLAT;

    @Column(name = "tax_amount", precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal taxAmount = BigDecimal.ZERO;

    /**
     * What rounding the bill to the nearest rupee added (or, negative, took off), already in
     * {@link #totalAmount}; 0 when the firm doesn't round off, and on bills from before 5 Nov 2026.
     */
    @Column(name = "round_off", nullable = false, precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal roundOff = BigDecimal.ZERO;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    /** Billing's "Remind me": the day (business time) the owner and managers get a phone notification at
     *  noon to collect what's due on it; null: no reminder. Only while money is due. */
    @Column(name = "remind_on")
    private java.time.LocalDate remindOn;

    @Column(name = "paid_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal paidAmount = BigDecimal.ZERO;

    @Column(name = "due_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal dueAmount = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    @Builder.Default
    private BillStatus status = BillStatus.ACTIVE;

    @Column(columnDefinition = "TEXT")
    private String notes;

    /**
     * In the order they were saved. A bill edit keeps the rows of the lines it still has (only changed
     * ones are written), so the database's own order can stop being that one; the PDF and the bill
     * link list them as read here.
     */
    @OneToMany(mappedBy = "bill", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    @Builder.Default
    private List<BillItem> items = new ArrayList<>();

    /** Extra charges (labour, hamali, freight…), up to 5, already in {@link #totalAmount}; empty: none. */
    @OneToMany(mappedBy = "bill", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("position ASC")
    @Builder.Default
    private List<BillCharge> charges = new ArrayList<>();

    @OneToMany(mappedBy = "bill", cascade = CascadeType.ALL)
    @Builder.Default
    private List<Payment> payments = new ArrayList<>();

    /** Sale returns against this bill, oldest first. */
    @OneToMany(mappedBy = "bill", cascade = CascadeType.ALL)
    @OrderBy("createdAt ASC")
    @Builder.Default
    private List<SaleReturn> returns = new ArrayList<>();

    /** Value of goods returned so far (net sale = totalAmount − returnedAmount). */
    @Column(name = "returned_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal returnedAmount = BigDecimal.ZERO;

    /** Money paid back to the customer for returns (the part not settled against due). */
    @Column(name = "refunded_amount", precision = 12, scale = 2)
    @Builder.Default
    private BigDecimal refundedAmount = BigDecimal.ZERO;

    /** The firm's own columns' values (FirmColumnsService): a JSON object, column key to value. */
    @Column(columnDefinition = "text")
    private String extra;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    @Builder.Default
    private Instant updatedAt = Instant.now();

    /** Last time the bill's items/customer were edited (null = never edited). */
    @Column(name = "edited_at")
    private Instant editedAt;

    /**
     * Goods still to load or on a vehicle (Loading &amp; Delivery's figures), so the page reads only
     * these bills. Postgres keeps it after every change to the bill's lines or loads (data.sql,
     * bills_delivery_refresh); Hibernate never writes it, and the app only reads it in SQL.
     */
    @Column(name = "delivery_open", nullable = false, insertable = false, updatable = false)
    private boolean deliveryOpen;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
        if (updatedAt == null) updatedAt = Instant.now();
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }

    public enum BillStatus {
        ACTIVE, CANCELLED, VOID
    }

    public enum DiscountType {
        FLAT, PERCENT
    }
}
