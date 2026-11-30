package com.server.model;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

/**
 * One extra charge on a bill (labour, hamali, freight…), added before the round-off and already in the
 * bill's total. Up to 5 per bill, in the order typed. Never stock, cost or profit.
 */
@Entity
@Table(name = "bill_charges")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class BillCharge {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bill_id", nullable = false, foreignKey = @ForeignKey(name = "fk_bill_charges_bill"))
    private Bill bill;

    /** Its place on the bill, from 0. */
    @Column(nullable = false)
    private int position;

    /** What it is for; null prints as "Extra charge". */
    @Column(length = 60)
    private String note;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;
}
