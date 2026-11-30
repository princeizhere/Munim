package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

/**
 * Last bill sequence number used by a shop on a given day. Only ever goes up,
 * so a deleted bill's number is never handed out again, and the atomic upsert
 * in {@code BillNumberGenerator} means two concurrent bills can't share a number.
 */
@Entity
@Table(name = "bill_sequences",
        uniqueConstraints = @UniqueConstraint(name = "uk_bill_sequence_shop_day", columnNames = {"shop_id", "seq_date"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class BillSequence {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(name = "seq_date", nullable = false)
    private LocalDate seqDate;

    @Column(name = "last_value", nullable = false)
    private Integer lastValue;
}
