package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;

/**
 * Last opening-due number used by a shop for a given day, like {@link BillSequence} for bills but
 * its own series, so opening dues never take or skip a bill number. Only ever goes up, and the
 * atomic upsert in {@code OpeningDueNumberGenerator} means two saves at once can't share a number.
 */
@Entity
@Table(name = "opening_due_sequences",
        uniqueConstraints = @UniqueConstraint(name = "uk_opening_due_sequence_shop_day", columnNames = {"shop_id", "seq_date"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class OpeningDueSequence {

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
