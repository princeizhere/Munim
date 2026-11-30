package com.server.controller;

import com.server.dto.inventory.GodownStock;
import com.server.dto.inventory.ProductStock;
import com.server.dto.inventory.StockAdjustRequest;
import com.server.dto.inventory.StockHistoryResponse;
import com.server.dto.inventory.StockSummary;
import com.server.dto.inventory.StockTransferRequest;
import com.server.dto.inventory.WarehouseStockRow;
import com.server.dto.product.ProductResponse;
import com.server.exception.BadRequestException;
import com.server.security.UserPrincipal;
import com.server.service.InventoryService;
import com.server.service.WarehouseService;
import com.server.util.Paging;
import com.server.util.Picks;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/inventory")
@RequiredArgsConstructor
public class InventoryController {

    private final InventoryService inventoryService;
    private final WarehouseService warehouseService;

    /** Quantity of these products (a page of the stock list, at most 100) in every warehouse. */
    @GetMapping("/warehouse-stock")
    public ResponseEntity<List<WarehouseStockRow>> warehouseStock(@AuthenticationPrincipal UserPrincipal principal,
                                                                  @RequestParam List<Long> productIds) {
        return ResponseEntity.ok(warehouseService.stockRows(principal.getShopId(), productIds));
    }

    /**
     * One warehouse's stock list, a page at a time by product name, found by name or barcode:
     * what it holds ({@code inStock}), or also what it's short of.
     */
    @GetMapping("/warehouse-stock/{warehouseId}")
    public ResponseEntity<Page<GodownStock.Row>> stockIn(@AuthenticationPrincipal UserPrincipal principal,
                                                         @PathVariable Long warehouseId,
                                                         @RequestParam(required = false) String q,
                                                         @RequestParam(defaultValue = "false") boolean inStock,
                                                         @RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(warehouseService.stockIn(principal.getShopId(), warehouseId, q, inStock, Paging.of(page, size)));
    }

    /** Several warehouses' stock page cards, over what they hold between them (the godown filter, several ticked). */
    @GetMapping("/warehouse-stock/summary")
    public ResponseEntity<GodownStock.Summary> stockInSummary(@AuthenticationPrincipal UserPrincipal principal,
                                                              @RequestParam List<Long> warehouseIds) {
        return ResponseEntity.ok(warehouseService.summaryOf(principal.getShopId(), warehouseIds));
    }

    /** One warehouse's stock page cards: products at or under their low-stock level there, and the value at cost. */
    @GetMapping("/warehouse-stock/{warehouseId}/summary")
    public ResponseEntity<GodownStock.Summary> stockInSummary(@AuthenticationPrincipal UserPrincipal principal,
                                                              @PathVariable Long warehouseId) {
        return ResponseEntity.ok(warehouseService.summaryOf(principal.getShopId(), warehouseId));
    }

    /** Move stock from one warehouse to another (INVENTORY_MANAGE via SecurityConfig). */
    @PostMapping("/transfer")
    public ResponseEntity<Void> transfer(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody StockTransferRequest request) {
        warehouseService.transfer(principal.getShopId(), principal.getUserId(), request);
        return ResponseEntity.noContent().build();
    }

    /**
     * The stock list, a page at a time (at most 100), found, filtered and ordered on the server; each row
     * says when its product was last bought. {@code q} finds a name, barcode or category; {@code categoryIds}
     * keeps any of those categories ({@code categoryId}: one, as before); {@code warehouseIds} gives what those
     * warehouses hold between them ({@code warehouseId}: one); {@code lowStock} keeps those at or under their level; {@code sort} is
     * name, stock or value ({@code desc} for the other way). See InventoryService#stockPage.
     */
    @GetMapping
    public ResponseEntity<Page<ProductResponse>> getStock(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) List<Long> categoryIds,
            @RequestParam(required = false) Long warehouseId,
            @RequestParam(required = false) List<Long> warehouseIds,
            @RequestParam(defaultValue = "false") boolean lowStock,
            @RequestParam(defaultValue = "name") String sort,
            @RequestParam(defaultValue = "false") boolean desc,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        InventoryService.StockSort by = switch (sort.toLowerCase(Locale.ROOT)) {
            case "name" -> InventoryService.StockSort.NAME;
            case "stock" -> InventoryService.StockSort.STOCK;
            case "value" -> InventoryService.StockSort.VALUE;
            default -> throw new BadRequestException("Sort by name, stock or value");
        };
        return ResponseEntity.ok(inventoryService.stockPage(principal.getShopId(), q,
                Picks.ids(Picks.one(categoryId), categoryIds), Picks.ids(Picks.one(warehouseId), warehouseIds), lowStock,
                by, desc, Paging.of(page, size)));
    }

    /** The stock page's cards over every product: how many, how many low on stock, and the value at cost. */
    @GetMapping("/summary")
    public ResponseEntity<StockSummary> summary(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(inventoryService.summary(principal.getShopId()));
    }

    /** One product's stock as it is now: its total and each warehouse's share (Quick Adjust starts from it). */
    @GetMapping("/stock/{productId}")
    public ResponseEntity<ProductStock> stockOf(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long productId) {
        return ResponseEntity.ok(warehouseService.stockOf(principal.getShopId(), productId));
    }

    /** Answers with the product's stock after the change, so the page needs no reload. */
    @PostMapping("/adjust")
    public ResponseEntity<ProductStock> adjustStock(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody StockAdjustRequest request) {
        return ResponseEntity.ok(inventoryService.adjustStock(principal.getShopId(), principal.getUserId(), request));
    }

    /** One product's stock moves, a page at a time, newest first. */
    @GetMapping("/history/{productId}")
    public ResponseEntity<List<StockHistoryResponse>> getHistory(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long productId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ResponseEntity.ok(inventoryService.getHistory(principal.getShopId(), productId, Paging.of(page, size)));
    }}
