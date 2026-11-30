package com.server.controller;

import com.server.dto.customer.DuesPhotoReadResponse;
import com.server.dto.customer.OpenDueResponse;
import com.server.dto.customer.OpeningDueAddRequest;
import com.server.dto.customer.OpeningDueRequest;
import com.server.dto.customer.OpeningDueResponse;
import com.server.dto.customer.OpeningDuesImportRequest;
import com.server.security.UserPrincipal;
import com.server.service.ImportJobs;
import com.server.service.OpeningDueService;
import com.server.service.UniversalImportService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Import Dues on the Customers page (opening dues read from photos of the paper dues register),
 * and a customer's open bills and opening dues for the Record Payment dialog. Under
 * /customers, so the Customers permissions apply: CUSTOMERS_VIEW to read, CUSTOMERS_MANAGE to
 * read photos and save, DUES_CORRECT (Owner and Manager) to edit or delete one (SecurityConfig).
 */
@RestController
@RequestMapping("/api/v1/customers")
@RequiredArgsConstructor
public class OpeningDueController {

    private final OpeningDueService openingDueService;
    private final ImportJobs importJobs;
    private final UniversalImportService universalImport;

    /**
     * Reads up to 10 photos and matches each line to a customer. Saves nothing: the review screen
     * shows it first. Any other file (universal import, 3 Nov 2026), a PDF (text or scanned), Excel
     * or CSV list of dues, is read by the universal import into the same lines.
     */
    @PostMapping(value = "/opening-dues/read", consumes = "multipart/form-data")
    public ResponseEntity<DuesPhotoReadResponse> readPhotos(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam("photos") List<MultipartFile> photos) {
        Long shopId = principal.getShopId();
        return ResponseEntity.ok(openingDueService.readPhotos(shopId, photos,
                (bytes, name, type) -> universalImport.duesLines(bytes, name, type, shopId)));
    }

    /**
     * Saves the checked lines as opening dues; lines already there add nothing. In the background, as
     * the import buttons' files are ({@link ImportJobs}): 201 with what was saved when it's done within
     * {@code wait} seconds, else 202 with the save to follow.
     */
    @PostMapping("/opening-dues")
    public ResponseEntity<Object> save(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody OpeningDuesImportRequest request,
            @RequestParam(defaultValue = ImportJobs.WAIT) int wait) {
        return importJobs.run(principal, ImportJobs.Kind.DUES, wait, progress -> {
            progress.total(request.getLines().size());
            return openingDueService.save(principal.getShopId(), principal.getUserId(), request);
        });
    }

    /**
     * Add Due on the Customers page: one due the customer owed from before Munim, added by hand. Saved
     * as an opening due (Munim numbers it) and their due goes up by it. 201 with the opening due.
     */
    @PostMapping("/{id}/opening-dues")
    public ResponseEntity<OpeningDueResponse> add(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody OpeningDueAddRequest request) {
        return ResponseEntity.status(201).body(openingDueService.add(principal.getShopId(), principal.getUserId(), id, request));
    }

    @GetMapping("/{id}/opening-dues")
    public ResponseEntity<List<OpeningDueResponse>> list(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(openingDueService.list(principal.getShopId(), id));
    }

    /** Corrects one opening due's bill number, date and amount (not below what's paid on it). */
    @PutMapping("/{id}/opening-dues/{dueId}")
    public ResponseEntity<OpeningDueResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @PathVariable Long dueId,
            @Valid @RequestBody OpeningDueRequest request) {
        return ResponseEntity.ok(openingDueService.update(principal.getShopId(), id, dueId, request));
    }

    /** Deletes one opening due with nothing paid on it. */
    @DeleteMapping("/{id}/opening-dues/{dueId}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @PathVariable Long dueId) {
        openingDueService.delete(principal.getShopId(), id, dueId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{id}/open-dues")
    public ResponseEntity<List<OpenDueResponse>> openDues(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(openingDueService.openDues(principal.getShopId(), id));
    }
}
