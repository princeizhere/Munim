package com.server.controller;

import com.server.dto.product.PriceHistoryResponse;
import com.server.dto.product.ProductRequest;
import com.server.dto.product.ProductResponse;
import com.server.dto.product.ProductStatsResponse;
import com.server.dto.product.SupplierMini;
import com.server.model.Shop;
import com.server.model.User;
import com.server.repository.ShopRepository;
import com.server.repository.UserRepository;
import com.server.security.UserPrincipal;
import com.server.service.ProductService;
import com.server.util.Paging;
import com.server.util.Picks;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;
    private final ShopRepository shopRepository;
    private final UserRepository userRepository;

    /**
     * A page of the firm's products by name (at most 100): of any of these categories ({@code categoryIds},
     * comma-separated or repeated; {@code categoryId}, one, as before), found by
     * name, barcode or category ({@code q}), of any of these companies ({@code companies}, comma-separated
     * or repeated; trimmed, any capitals), or these ones ({@code ids}, a lookup by id).
     */
    @GetMapping
    public ResponseEntity<Page<ProductResponse>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) List<Long> categoryIds,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) List<Long> ids,
            @RequestParam(required = false) List<String> companies,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        // id breaks ties between equal names, so paging through never skips or repeats a product.
        return ResponseEntity.ok(productService.getAll(principal.getShopId(), Picks.ids(Picks.one(categoryId), categoryIds), q, ids, companies,
                Paging.of(page, size, Sort.by("name", "id"))));
    }

    /** The firm's company names (its products'), each once, by name: the Products page's company filter. */
    @GetMapping("/companies")
    public ResponseEntity<List<String>> companies(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(productService.companies(principal.getShopId()));
    }

    /** The units the firm's products use, each once, the most used first: the product form's unit list. */
    @GetMapping("/units")
    public ResponseEntity<List<String>> units(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(productService.units(principal.getShopId()));
    }

    /**
     * Products whose name has {@code q}, by name (so the order holds as the text grows): only the first
     * {@code limit} (50 unless asked, at most 100), as a search box shows.
     */
    @GetMapping("/search")
    public ResponseEntity<List<ProductResponse>> search(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam String q,
            @RequestParam(defaultValue = "50") int limit) {
        return ResponseEntity.ok(productService.search(principal.getShopId(), q, Paging.of(0, limit, Sort.by("name", "id"))));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ProductResponse> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(productService.getById(principal.getShopId(), id));
    }

    @GetMapping("/stats")
    public ResponseEntity<ProductStatsResponse> getStats(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(productService.getStats(principal.getShopId()));
    }

    @PostMapping
    public ResponseEntity<ProductResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ProductRequest request) {
        Shop shop = shopRepository.findById(principal.getShopId()).orElseThrow();
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(productService.create(principal.getShopId(), request, shop));
    }

    @PutMapping("/{id}")
    public ResponseEntity<ProductResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody ProductRequest request) {
        User user = userRepository.findById(principal.getUserId()).orElseThrow();
        return ResponseEntity.ok(productService.update(principal.getShopId(), id, request, user));
    }

    /** "Also sold as piece": a product sold by the box becomes pieces, with the box as its big unit (19 Nov 2026). */
    @PostMapping("/{id}/open-box")
    public ResponseEntity<ProductResponse> openBox(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody com.server.dto.product.OpenBoxRequest request) {
        User user = userRepository.findById(principal.getUserId()).orElseThrow();
        return ResponseEntity.ok(productService.openBox(principal.getShopId(), id, request, user));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        productService.softDelete(principal.getShopId(), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/price-history")
    public ResponseEntity<List<PriceHistoryResponse>> getPriceHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(productService.getPriceHistory(principal.getShopId(), id));
    }

    /** List the suppliers currently associated with a product. */
    @GetMapping("/{id}/suppliers")
    public ResponseEntity<List<SupplierMini>> getSuppliers(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(productService.getSuppliers(principal.getShopId(), id));
    }

    /**
     * Replace the full supplier list for a product. Body shape:
     * { "supplierIds": [1, 2, 3] }. An empty array clears all associations.
     */
    @PostMapping("/{id}/suppliers")
    public ResponseEntity<ProductResponse> setSuppliers(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @RequestBody java.util.Map<String, List<Long>> body) {
        return ResponseEntity.ok(productService.setSuppliers(principal.getShopId(), id, body.get("supplierIds")));
    }

    /** Remove a single supplier from a product's association list. */
    @DeleteMapping("/{id}/suppliers/{supplierId}")
    public ResponseEntity<ProductResponse> removeSupplier(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @PathVariable Long supplierId) {
        return ResponseEntity.ok(productService.removeSupplier(principal.getShopId(), id, supplierId));
    }
}
