package com.server.controller;

import com.server.exception.BadRequestException;
import com.server.importing.ImportTarget;
import com.server.importing.MappingChoice;
import com.server.importing.ReadResult;
import com.server.importing.StartRequest;
import com.server.model.User;
import com.server.security.UserPrincipal;
import com.server.service.ImportJobs;
import com.server.service.ImportReads;
import com.server.service.UniversalImportService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;

/**
 * The universal import (plan §4 Stage 5): any file (Excel, CSV, Tally XML or a .zip, a PDF, a photo)
 * into any list, with a review of the rows read before anything is saved.
 * <ol>
 *   <li>{@code POST /imports/read?target=} (the file): reads it, keeps it 30 minutes for this firm,
 *       and answers {@code {uploadId, preview}};</li>
 *   <li>{@code POST /imports/{uploadId}/preview}: the preview again, from the cached AI read;
 *       {@code ?target=} reads the same upload for another list (an invoice: PURCHASE_LINES). Its
 *       body ({@link MappingChoice}) is still taken from older clients and ignored;</li>
 *   <li>{@code POST /imports/{uploadId}/start} ({@link StartRequest}): imports it through the same
 *       savers as the import buttons, in the background: 201 with what was imported, or 202 with
 *       the job to follow ({@code GET /imports/{id}}).</li>
 * </ol>
 * Who may import is who may add to that list (UniversalImportService#permission); an upload is
 * found only in the firm it was made in.
 */
@RestController
@RequestMapping("/api/v1/imports")
@RequiredArgsConstructor
public class ImportController {

    private final UniversalImportService imports;
    private final ImportReads reads;
    private final ObjectMapper objectMapper;

    /**
     * Reads the file. With {@code wait} (13 Nov 2026: today's page sends it), as a job: 200 with the
     * read when it's done within {@code wait} seconds, else 202 with {@code readId} to ask after
     * ({@code GET /imports/reads/{readId}}), so a read of minutes outlasts CloudFront's 60 s.
     * Without it (an older page), the request waits for the read as before. {@code fresh} (the
     * review's Read again): the AI reads the file anew instead of using the reading kept for it.
     * {@code section} (PRODUCTS on the Products page, PURCHASE_LINES on Inventory): only that page's
     * imports tell it was imported before; left out, the target's.
     */
    @PostMapping(value = "/read", consumes = "multipart/form-data")
    public ResponseEntity<?> read(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam ImportTarget target,
            @RequestParam("file") List<MultipartFile> files,
            @RequestParam(required = false) String fileHash,
            @RequestParam(required = false) Integer wait,
            @RequestParam(defaultValue = "false") boolean fresh,
            @RequestParam(required = false) ImportTarget section) {
        if (wait == null) return ResponseEntity.ok(imports.read(principal, target, files, fileHash, fresh, section));
        return reads.read(principal, target, files, fileHash, wait, fresh, section);
    }

    /** A read started with {@code wait}: 202 while it goes on, then its answer as the read's own. */
    @GetMapping("/reads/{readId}")
    public ResponseEntity<Object> readResult(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String readId) {
        return reads.result(principal, readId);
    }

    @PostMapping("/{uploadId}/preview")
    public ResponseEntity<ReadResult> preview(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID uploadId,
            @RequestBody(required = false) MappingChoice choice,
            @RequestParam(required = false) ImportTarget target) {
        return ResponseEntity.ok(imports.preview(principal, uploadId, choice, target));
    }

    @PostMapping("/{uploadId}/start")
    public ResponseEntity<Object> start(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable UUID uploadId,
            @RequestBody(required = false) JsonNode body,
            @RequestParam(defaultValue = ImportJobs.WAIT) int wait) {
        boolean mayAddGodowns = User.Role.OWNER.name().equals(principal.getRole()); // only the Owner adds godowns
        return imports.start(principal, uploadId, startRequest(body), wait, mayAddGodowns);
    }

    /**
     * The start's body as a {@link StartRequest}. "alsoDues" may be left out (false), or sent as
     * "alsoOpeningDues": the record's primitive would otherwise refuse a body without it.
     */
    private StartRequest startRequest(JsonNode body) {
        ObjectNode node = body instanceof ObjectNode o ? o.deepCopy() : objectMapper.createObjectNode();
        if (!node.hasNonNull("alsoDues")) {
            node.put("alsoDues", node.hasNonNull("alsoOpeningDues") && node.get("alsoOpeningDues").asBoolean());
        }
        node.remove("alsoOpeningDues");
        try {
            return objectMapper.treeToValue(node, StartRequest.class);
        } catch (JacksonException e) {
            throw new BadRequestException("The request couldn't be read. Check what was sent and try again.");
        }
    }
}
