package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * One paper bill a customer still owes on, brought in from a photo of the dues register (Import
 * Dues on the Customers page) or typed in its review. It isn't a sale: no stock, no bill number
 * from the bills' series, nothing in sales, profit or the day book. Its amount goes onto the
 * customer's due, and payments taken on the Customers page clear it like a bill (lump sum: oldest
 * first; bill by bill: this one).
 */
@Entity
@Table(name = "customer_opening_dues")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class CustomerOpeningDue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "shop_id", nullable = false)
    private Shop shop;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "customer_id", nullable = false)
    private Customer customer;

    /**
     * Munim's number for it, given when it's saved and never changed (OpeningDueNumberGenerator):
     * OD-{its date, or the day it was saved when it has none}-{counter}, e.g. OD-02-09-26-0001.
     * Opening dues saved before 28 Oct 2026 had the number written on the paper here (or none);
     * they're given one of Munim's once, at startup (OpeningDueRenumbering, 30 Oct 2026), the
     * paper's kept in {@link #writtenRef}.
     */
    @Column(length = 60)
    private String reference;

    /**
     * The bill number written on the paper, as read from the photo: a note only, never typed or
     * edited, and what "Already in Munim" compares. Null when the paper had none.
     */
    @Column(name = "written_ref", length = 60)
    private String writtenRef;

    /** The bill's date as written; null when it had none (then it counts as older than any dated bill). */
    @Column(name = "bill_date")
    private LocalDate billDate;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    /** What's still owed on it: the amount less the payments that reached it. */
    @Column(name = "due_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal dueAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Source source;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by")
    private User createdBy;

    @Column(name = "created_at", updatable = false)
    @Builder.Default
    private Instant createdAt = Instant.now();

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }

    /** Read from a photo, or typed by hand in the review (a line the photo missed or couldn't read). */
    public enum Source {
        PHOTO, TYPED
    }
}
