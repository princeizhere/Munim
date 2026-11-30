package com.server.repository;

import com.server.model.Product;
import com.server.util.Hinglish;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public interface ProductRepository extends JpaRepository<Product, Long> {

    Page<Product> findByShopId(Long shopId, Pageable pageable);

    /**
     * Products shown on the online catalogue: active, complete, priced. Optional
     * categories ({@code categoryIds}; every one when {@code anyCategory}) and name/company search ({@code pattern}
     * is a lower-case LIKE pattern, "%" for all, with {@code \} escaping a literal
     * % or _). The ESCAPE is spelled out: Hibernate otherwise adds {@code escape ''}.
     */
    @Query("""
            SELECT p FROM Product p LEFT JOIN p.category c
            WHERE p.shop.id = :shopId
              AND (p.isActive IS NULL OR p.isActive = true)
              AND (p.incomplete IS NULL OR p.incomplete = false)
              AND p.sellingPrice IS NOT NULL
              AND (:anyCategory = true OR c.id IN :categoryIds)
              AND (LOWER(p.name) LIKE :pattern ESCAPE '\\' OR LOWER(COALESCE(p.company, '')) LIKE :pattern ESCAPE '\\')
            """)
    Page<Product> findForCatalogue(@Param("shopId") Long shopId, @Param("anyCategory") boolean anyCategory,
                                   @Param("categoryIds") Collection<Long> categoryIds,
                                   @Param("pattern") String pattern, Pageable pageable);

    /** The catalogue's products among {@code ids} (a visitor's cart, checked again): the same rules as above. */
    @Query("""
            SELECT p FROM Product p LEFT JOIN FETCH p.category
            WHERE p.shop.id = :shopId AND p.id IN :ids
              AND (p.isActive IS NULL OR p.isActive = true)
              AND (p.incomplete IS NULL OR p.incomplete = false)
              AND p.sellingPrice IS NOT NULL
            ORDER BY LOWER(p.name), p.id
            """)
    List<Product> findForCatalogueByIds(@Param("shopId") Long shopId, @Param("ids") Collection<Long> ids);

    /** Category id → number of catalogue products in it; uncategorised products under a null id. */
    @Query("""
            SELECT c.id, COUNT(p) FROM Product p LEFT JOIN p.category c
            WHERE p.shop.id = :shopId
              AND (p.isActive IS NULL OR p.isActive = true)
              AND (p.incomplete IS NULL OR p.incomplete = false)
              AND p.sellingPrice IS NOT NULL
            GROUP BY c.id
            """)
    List<Object[]> countCatalogueProductsByCategory(@Param("shopId") Long shopId);

    Optional<Product> findByIdAndShopId(Long id, Long shopId);

    /** A product's total stock as the database has it now (not a copy loaded earlier); empty when it isn't this shop's. */
    @Query("SELECT COALESCE(p.stockQuantity, 0) FROM Product p WHERE p.id = :id AND p.shop.id = :shopId")
    Optional<BigDecimal> findStockQuantity(@Param("id") Long id, @Param("shopId") Long shopId);

    long countByShopId(Long shopId);

    /**
     * Name search, in {@code pageable}'s order, and only its first page when it has a size. {@code pattern}
     * is a lower-case LIKE pattern (\ escapes a typed % or _): on LOWER(name), which ix_products_name_trgm
     * (data.sql) finds without reading the whole catalogue.
     */
    @Query("SELECT p FROM Product p WHERE p.shop.id = :shopId AND LOWER(p.name) LIKE :pattern ESCAPE '\\'")
    List<Product> searchByName(@Param("shopId") Long shopId, @Param("pattern") String pattern, Pageable pageable);

    /** Products of any of these categories (the Products page's category filter, several ticked). */
    Page<Product> findByShopIdAndCategoryIdIn(Long shopId, Collection<Long> categoryIds, Pageable pageable);

    /**
     * The Products list searched: products of any of these categories ({@code categoryIds}; every one when
     * {@code anyCategory}) whose name, barcode
     * or category has the text ({@code pattern}: a lower-case LIKE pattern, \ escaping a typed % or _), in
     * {@code pageable}'s order.
     */
    @Query("SELECT p FROM Product p LEFT JOIN p.category c WHERE p.shop.id = :shopId"
            + " AND (:anyCategory = true OR c.id IN :categoryIds)"
            + " AND (LOWER(p.name) LIKE :pattern ESCAPE '\\' OR LOWER(COALESCE(p.barcode, '')) LIKE :pattern ESCAPE '\\'"
            + " OR LOWER(COALESCE(c.name, '')) LIKE :pattern ESCAPE '\\'"
            // The firm's own columns' values (16 Nov 2026), kept as JSON text.
            + " OR LOWER(COALESCE(p.extra, '')) LIKE :pattern ESCAPE '\\')")
    Page<Product> findForList(@Param("shopId") Long shopId, @Param("anyCategory") boolean anyCategory,
                              @Param("categoryIds") Collection<Long> categoryIds,
                              @Param("pattern") String pattern, Pageable pageable);

    /**
     * {@link #findForList} kept to products of these companies ({@code companies}: trimmed, lower-case
     * names; a product's company is compared trimmed, any capitals). {@code pattern} "%" is no search.
     */
    @Query("SELECT p FROM Product p LEFT JOIN p.category c WHERE p.shop.id = :shopId"
            + " AND (:anyCategory = true OR c.id IN :categoryIds)"
            + " AND LOWER(TRIM(p.company)) IN :companies"
            + " AND (:pattern = '%' OR LOWER(p.name) LIKE :pattern ESCAPE '\\'"
            + " OR LOWER(COALESCE(p.barcode, '')) LIKE :pattern ESCAPE '\\'"
            + " OR LOWER(COALESCE(c.name, '')) LIKE :pattern ESCAPE '\\'"
            // The firm's own columns' values (16 Nov 2026), kept as JSON text.
            + " OR LOWER(COALESCE(p.extra, '')) LIKE :pattern ESCAPE '\\')")
    Page<Product> findForListByCompanies(@Param("shopId") Long shopId, @Param("anyCategory") boolean anyCategory,
                                         @Param("categoryIds") Collection<Long> categoryIds,
                                         @Param("pattern") String pattern, @Param("companies") Collection<String> companies,
                                         Pageable pageable);

    /**
     * The firm's company names (its products', deleted ones left out), blanks left out and each trimmed.
     * Names that differ only in capitals are one company, spelt as most of its products have it (the
     * first in order on a tie). By name, any capitals. Native SQL: DISTINCT ON has no JPQL form, so the
     * is_active restriction is spelt out.
     */
    @Query(value = "SELECT DISTINCT ON (LOWER(BTRIM(company))) BTRIM(company) FROM products"
            + " WHERE shop_id = :shopId AND is_active = true AND BTRIM(COALESCE(company, '')) <> ''"
            + " GROUP BY BTRIM(company)"
            + " ORDER BY LOWER(BTRIM(company)), COUNT(*) DESC, BTRIM(company) COLLATE \"C\"", nativeQuery = true)
    List<String> findCompanyNames(@Param("shopId") Long shopId);

    /**
     * Every unit the firm's active products use, as written (trimmed), with how many use it: their own
     * unit and their big unit ("BOX" of "1 BOX = 24 PC"). Spellings that differ only in capitals come
     * apart here; {@code ProductService#units} joins them.
     */
    @Query(value = "SELECT u, CAST(SUM(n) AS bigint) FROM ("
            + " SELECT BTRIM(unit) AS u, COUNT(*) AS n FROM products"
            + " WHERE shop_id = :shopId AND is_active = true AND BTRIM(COALESCE(unit, '')) <> '' GROUP BY BTRIM(unit)"
            + " UNION ALL"
            + " SELECT BTRIM(pack_unit), COUNT(*) FROM products"
            + " WHERE shop_id = :shopId AND is_active = true AND BTRIM(COALESCE(pack_unit, '')) <> '' GROUP BY BTRIM(pack_unit)"
            + ") x GROUP BY u", nativeQuery = true)
    List<Object[]> findUnitCounts(@Param("shopId") Long shopId);

    /** These of the firm's products (a lookup by id), in {@code pageable}'s order. */
    Page<Product> findByShopIdAndIdIn(Long shopId, Collection<Long> ids, Pageable pageable);

    /**
     * Take Order's products: those whose name, company or category has the text ({@code pattern} as in
     * {@link #findForList}), one still without a selling price too, each with its category, in
     * {@code pageable}'s order.
     */
    @Query(value = "SELECT p FROM Product p LEFT JOIN FETCH p.category c WHERE p.shop.id = :shopId" + ORDER_SEARCH,
            countQuery = "SELECT COUNT(p) FROM Product p LEFT JOIN p.category c WHERE p.shop.id = :shopId" + ORDER_SEARCH)
    Page<Product> findForOrders(@Param("shopId") Long shopId, @Param("pattern") String pattern, Pageable pageable);

    /** The text filter of {@link #findForOrders}. */
    String ORDER_SEARCH = " AND (LOWER(p.name) LIKE :pattern ESCAPE '\\' OR LOWER(COALESCE(p.company, '')) LIKE :pattern ESCAPE '\\'"
            + " OR LOWER(COALESCE(c.name, '')) LIKE :pattern ESCAPE '\\')";

    /**
     * All three Products-page counters in ONE query. Each round trip to the
     * database costs ~135ms from here, so three separate aggregates cost three
     * trips for data a single scan already has. Native SQL because Postgres'
     * FILTER clause has no JPQL equivalent; the is_active predicate replicates
     * the @SQLRestriction that JPQL would have applied automatically.
     */
    @Query(value = """
            SELECT COALESCE(SUM(p.selling_price * p.stock_quantity), 0) AS "totalInventoryValue",
                   COUNT(*) FILTER (WHERE p.stock_quantity < p.low_stock_threshold) AS "lowStockCount",
                   COUNT(*) AS "totalProducts"
            FROM products p
            WHERE p.shop_id = :shopId AND p.is_active = true
            """, nativeQuery = true)
    ProductStatsView fetchStats(@Param("shopId") Long shopId);

    /** Projection for {@link #fetchStats(Long)}. */
    interface ProductStatsView {
        BigDecimal getTotalInventoryValue();
        long getLowStockCount();
        long getTotalProducts();
    }

    /**
     * Row lock on one of the firm's products. The firm is part of the query, so an id from
     * another firm is never locked (it just isn't found): one firm's request can't hold up
     * another firm's stock changes.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Product p WHERE p.id = :id AND p.shop.id = :shopId")
    Optional<Product> findByIdAndShopIdForUpdate(@Param("id") Long id, @Param("shopId") Long shopId);

    /**
     * Row locks on these of the firm's products, taken in id order by one statement (Postgres sorts,
     * then locks), so two saves with products in common wait for each other instead of deadlocking.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Product p WHERE p.id IN :ids AND p.shop.id = :shopId ORDER BY p.id")
    List<Product> lockAllByIdsAndShopId(@Param("ids") Collection<Long> ids, @Param("shopId") Long shopId);

    /**
     * Names of these products, deleted ones included: native SQL, so the is_active
     * restriction doesn't apply. For past documents (purchases, plans) that still
     * point at a product someone deleted since.
     */
    @Query(value = "SELECT p.id AS id, p.name AS name, p.unit AS unit, p.mrp AS mrp FROM products p WHERE p.id IN (:ids)", nativeQuery = true)
    List<ProductNameView> findNamesIncludingDeleted(@Param("ids") Collection<Long> ids);

    /** Projection for {@link #findNamesIncludingDeleted(Collection)}. */
    interface ProductNameView {
        Long getId();
        String getName();
        String getUnit();
        java.math.BigDecimal getMrp();
    }

    /**
     * Takes a category off every product in it, deleted products included (native SQL, so
     * the is_active restriction doesn't apply): they become uncategorised, and the
     * category can be deleted. Flushes first, and clears loaded entities afterwards so
     * none is saved back with the old category.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE products SET category_id = NULL WHERE category_id = :categoryId", nativeQuery = true)
    int clearCategory(@Param("categoryId") Long categoryId);

    /** {@link #findNamesIncludingDeleted} keyed by id (no query for no ids). */
    default Map<Long, String> namesIncludingDeleted(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> names = new HashMap<>();
        for (ProductNameView v : findNamesIncludingDeleted(ids)) names.put(v.getId(), v.getName());
        return names;
    }

    /** MRPs of these products that have one, deleted ones included (see {@link #findNamesIncludingDeleted}); no query for no ids. */
    default Map<Long, java.math.BigDecimal> mrpsIncludingDeleted(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, java.math.BigDecimal> mrps = new HashMap<>();
        for (ProductNameView v : findNamesIncludingDeleted(ids)) {
            if (v.getMrp() != null && v.getMrp().signum() > 0) mrps.put(v.getId(), v.getMrp());
        }
        return mrps;
    }

    /** Units of these products, deleted ones included (see {@link #findNamesIncludingDeleted}); no query for no ids. */
    default Map<Long, String> unitsIncludingDeleted(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, String> units = new HashMap<>();
        for (ProductNameView v : findNamesIncludingDeleted(ids)) {
            if (v.getUnit() != null) units.put(v.getId(), v.getUnit());
        }
        return units;
    }

    // products.loose_name (data.sql, kept by Postgres) is a product's name spelt loosely, as
    // util/Hinglish#loose spells what was said (the same steps in the same order): lower case, "ee"
    // as i, "oo" as u, w as v, ph as f, a doubled letter once, anything but a-z and 0-9 a space.
    // "Aashirvaad Atta 10kg" is "ashirvad ata 10kg", so "aata" ("ata") finds it; "Chini (Sugar)" is
    // "chini sugar ", so "cheeni" ("chini") does. Stored, so a voice utterance doesn't spell every
    // product's name again (5,000 products: 160 ms a shortlist, 17 ms stored).

    /**
     * Catalog names that plausibly appear somewhere in a voice transcript, best
     * first. Note the argument order: word_similarity(name, transcript) scores
     * how well the product name matches some run of words *inside* the
     * transcript, which is what we want when one utterance names several items.
     * A name with a word that starts with a word said (3 letters or more), both
     * spelt loosely, is in too: "aata" and "cheeni" score under 0.25 against
     * "Aashirvaad Atta 10kg" and "Chini (Sugar)", and above it against "Tata
     * Salt" and "Cheese Slices".
     *
     * Used to give the LLM parser a shortlist to copy exact names from, instead
     * of letting it invent a spelling that fuzzy matching then has to rescue.
     */
    default List<String> findCandidateNamesForTranscript(Long shopId, String transcript, int limit) {
        return findCandidateNames(shopId, transcript, Hinglish.loose(transcript), limit);
    }

    /** {@link #findCandidateNamesForTranscript}; {@code loose} is the transcript spelt loosely. */
    @Query(value = "SELECT name FROM products"
            + " WHERE shop_id = :shopId AND is_active = true"
            + "   AND (word_similarity(LOWER(name), LOWER(:transcript)) > 0.25"
            + "        OR EXISTS (SELECT 1 FROM unnest(string_to_array(:loose, ' ')) AS w(word)"
            + "                    WHERE length(w.word) >= 3 AND (' ' || loose_name) LIKE ('% ' || w.word || '%')))"
            + " ORDER BY GREATEST(word_similarity(LOWER(name), LOWER(:transcript)), word_similarity(loose_name, :loose)) DESC"
            + " LIMIT :limit", nativeQuery = true)
    List<String> findCandidateNames(@Param("shopId") Long shopId, @Param("transcript") String transcript,
                                    @Param("loose") String loose, @Param("limit") int limit);

    /**
     * The firm's active product named {@code key} (lower case, spaces trimmed and run together:
     * {@code PurchaseService#nameKey}), complete or still needing its price; a complete one first.
     */
    @Query(value = "SELECT * FROM products WHERE shop_id = :shopId AND is_active = true"
            + " AND regexp_replace(lower(btrim(name)), '\\s+', ' ', 'g') = :key"
            + " ORDER BY is_incomplete, id LIMIT 1", nativeQuery = true)
    Optional<Product> findActiveByNameKey(@Param("shopId") Long shopId, @Param("key") String key);

    /** Every active product of that name key (findActiveByNameKey's order): told apart by MRP ("Kit Kat" 10 and 50). */
    @Query(value = "SELECT * FROM products WHERE shop_id = :shopId AND is_active = true"
            + " AND regexp_replace(lower(btrim(name)), '\\s+', ' ', 'g') = :key"
            + " ORDER BY is_incomplete, id", nativeQuery = true)
    java.util.List<Product> findAllActiveByNameKey(@Param("shopId") Long shopId, @Param("key") String key);

    /**
     * The firm's active products with {@code name} in theirs (any capitals), complete or still needing
     * its selling price (owner, 10 Nov 2026: such a product is found and billed like any other, its
     * price typed on the bill), the closest first: that name itself, then names starting with it, a
     * complete one first among equals, then the shortest, so the same words always pick the same
     * product. Voice, a bill's and a photo's lines are all matched with these three lookups.
     */
    @Query(value = "SELECT * FROM products WHERE shop_id = :shopId AND is_active = true"
            + " AND LOWER(name) LIKE LOWER(CONCAT('%', :name, '%'))"
            + " ORDER BY CASE WHEN LOWER(name) = LOWER(:name) THEN 0 WHEN LOWER(name) LIKE LOWER(CONCAT(:name, '%')) THEN 1 ELSE 2 END,"
            + " is_incomplete, LENGTH(name), id LIMIT 20", nativeQuery = true)
    List<Product> findActiveByShopIdAndNameContaining(@Param("shopId") Long shopId, @Param("name") String name);

    /**
     * Active products with a word that starts with {@code loose} (a name or word said, spelt loosely:
     * util/Hinglish#loose), whole-word matches first, then the shortest names. "ata" finds
     * "Aashirvaad Atta 10kg" but not "Tata Salt".
     */
    @Query(value = "SELECT * FROM products"
            + " WHERE shop_id = :shopId AND is_active = true"
            + "   AND (' ' || loose_name) LIKE ('% ' || :loose || '%')"
            + " ORDER BY CASE WHEN (' ' || loose_name || ' ') LIKE ('% ' || :loose || ' %') THEN 0 ELSE 1 END,"
            + "   is_incomplete, LENGTH(name), id LIMIT 10", nativeQuery = true)
    List<Product> findActiveByLooseName(@Param("shopId") Long shopId, @Param("loose") String loose);

    /** Active products whose name is like {@code name} (pg_trgm), the closest first. */
    @Query(value = "SELECT * FROM products WHERE shop_id = :shopId AND is_active = true AND word_similarity(LOWER(:name), LOWER(name)) > :threshold ORDER BY word_similarity(LOWER(:name), LOWER(name)) DESC, is_incomplete, LENGTH(name), id LIMIT 10", nativeQuery = true)
    List<Product> findActiveBySimilarName(@Param("shopId") Long shopId, @Param("name") String name, @Param("threshold") double threshold);
}
