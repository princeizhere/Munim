package com.server.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * One list page's columns in a firm (owner, 16 Nov 2026): Products, Customers, Suppliers, Inventory
 * or Bills. {@link #columns} is a JSON list, in the order shown, of
 * {@link com.server.dto.columns.ColumnDef}:
 * <ul>
 *   <li>a built-in column the firm renamed, hid or moved (its {@code key} is the website's own, like
 *       {@code company}; no kind);</li>
 *   <li>the firm's own column ({@code c1}, {@code c2}…, with a name and a kind). Its values are in each
 *       record's {@code extra}.</li>
 * </ul>
 * A page with no row shows the website's own columns. {@link #nextKey} numbers the firm's own columns,
 * so a deleted column's key is never given again.
 */
@Entity
@Table(name = "firm_columns",
        uniqueConstraints = @UniqueConstraint(name = "uk_firm_columns_shop_page", columnNames = {"shop_id", "page"}))
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
public class FirmColumns {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "shop_id", nullable = false)
    private Long shopId;

    @Column(nullable = false, length = 20)
    private String page;

    @Column(nullable = false, columnDefinition = "text")
    private String columns;

    @Column(name = "next_key", nullable = false)
    private int nextKey;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private Long updatedBy;
}
