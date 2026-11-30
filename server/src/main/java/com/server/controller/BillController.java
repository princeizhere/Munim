package com.server.controller;

import com.server.dto.bill.*;
import com.server.dto.voice.VoiceCommandResponse;
import com.server.security.Permission;
import com.server.security.UserPrincipal;
import com.server.service.SarvamLlmParserService.ParsedItem;
import com.server.service.BillPhotoReader;
import com.server.service.BillService;
import com.server.service.CommandParserService;
import com.server.service.DeletedBillService;
import com.server.service.PaymentService;
import com.server.service.ProductService;
import com.server.service.SaleReturnService;
import com.server.service.WhatsAppService;
import com.server.service.UniversalImportService;
import com.server.importing.ImportTarget;
import com.server.util.FileBytes;
import com.server.util.Paging;
import com.server.util.Picks;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/bills")
@RequiredArgsConstructor
public class BillController {

    private final BillService billService;
    private final SaleReturnService saleReturnService;
    private final PaymentService paymentService;
    private final WhatsAppService whatsAppService;
    private final BillPhotoReader billPhotoReader;
    /** The firm's paid photo readings for today, and how many run at once. */
    private final com.server.ai.AiUsage aiUsage;
    private final CommandParserService commandParserService;
    private final ProductService productService;
    private final com.server.repository.ProductRepository productRepository;
    private final DeletedBillService deletedBillService;
    private final com.server.service.WhatsAppSender whatsAppSender;
    private final UniversalImportService universalImport;

    @PostMapping
    public ResponseEntity<BillResponse> create(
            @AuthenticationPrincipal UserPrincipal principal,
            Authentication authentication,
            @Valid @RequestBody CreateBillRequest request) {
        BillResponse saved = billService.create(principal.getShopId(), principal.getUserId(), request,
                mayChangePrice(authentication));
        // The save has committed: WhatsApp (from the firm's own number) goes on its own threads, so
        // it never slows or fails the bill. A retried save sends nothing new.
        whatsAppSender.billSaved(principal.getShopId(), saved.getId());
        return ResponseEntity.status(HttpStatus.CREATED).body(saved);
    }

    /** Whether this person may bill a catalogue product at a price other than its selling price. */
    private static boolean mayChangePrice(Authentication authentication) {
        return authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> Permission.BILLING_PRICE_CHANGE.name().equals(a.getAuthority()));
    }

    /**
     * Newest first, a page at a time; {@code q} finds a bill number or customer name, {@code customerIds} those
     * customers' bills ({@code customerId}: one, as before).
     * {@code view=rows}: the Bill Ledger's rows only (BillRow), read in one query.
     */
    @GetMapping
    public ResponseEntity<Page<?>> getAll(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long customerId,
            @RequestParam(required = false) List<Long> customerIds,
            @RequestParam(required = false) String view) {
        List<Long> customers = Picks.ids(Picks.one(customerId), customerIds);
        if ("rows".equals(view)) {
            return ResponseEntity.ok(billService.rows(principal.getShopId(), q, customers, Paging.of(page, size)));
        }
        return ResponseEntity.ok(billService.getAll(principal.getShopId(), q, customers, Paging.of(page, size)));
    }

    /** The Bill Ledger's figures: receivables, outstanding, cancelled this month, and settlement over the last 4 months. */
    @GetMapping("/summary")
    public ResponseEntity<BillSummary> getSummary(@AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(billService.summary(principal.getShopId()));
    }

    /**
     * Deleted bills, newest deletion first, read from the activity log; {@code q} finds a bill
     * number or customer. Owner and Manager (BILLS_DELETE, SecurityConfig).
     * "/deleted" is a fixed path, so it's matched before "/{id}".
     */
    @GetMapping("/deleted")
    public ResponseEntity<DeletedBillList> getDeleted(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String q) {
        return ResponseEntity.ok(deletedBillService.list(principal.getShopId(), page, size, q));
    }

    /** One deleted bill, whole and read-only, by its activity entry's id (from the list). */
    @GetMapping("/deleted/{id}")
    public ResponseEntity<DeletedBillResponse> getDeletedById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        return ResponseEntity.ok(deletedBillService.get(principal.getShopId(), id));
    }

    /** The whole bill; {@code history=false} leaves out its history (the bill's panel doesn't show it). */
    @GetMapping("/{id}")
    public ResponseEntity<BillResponse> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @RequestParam(defaultValue = "true") boolean history) {
        return ResponseEntity.ok(billService.getById(principal.getShopId(), id, history));
    }

    /** Edit a saved bill's customer and items (stock, totals and dues are re-balanced). */
    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('BILLING_CREATE')")
    public ResponseEntity<BillResponse> update(
            @AuthenticationPrincipal UserPrincipal principal,
            Authentication authentication,
            @PathVariable Long id,
            @Valid @RequestBody UpdateBillRequest request) {
        return ResponseEntity.ok(billService.update(principal.getShopId(), principal.getUserId(), id, request,
                mayChangePrice(authentication)));
    }

    /** Record goods returned from a bill (stock back in, due reduced / refund). */
    @PostMapping("/{id}/returns")
    public ResponseEntity<BillResponse> createReturn(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody CreateSaleReturnRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(saleReturnService.create(principal.getShopId(), principal.getUserId(), id, request));
    }

    /**
     * Permanently delete a bill; stock is restored. Owner/Manager (BILLS_DELETE). The body gives
     * the reason, kept with the deleted bill: required (30 Oct 2026), 3 to 300 characters, else 400
     * "Say why this bill is being deleted". A request with no body gets that answer too.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) DeleteBillRequest request) {
        billService.delete(principal.getShopId(), principal.getUserId(), id, request != null ? request.getReason() : null);
        return ResponseEntity.noContent().build();
    }

    /**
     * Cancel a bill. Answers with the whole bill as it now stands (without its history), read once
     * the cancel has committed, so the panel needn't read it again.
     */
    /** The bill's values in the firm's own Bills columns (BILLS_MANAGE, SecurityConfig). */
    @PatchMapping("/{id}/columns")
    public ResponseEntity<BillResponse> setColumns(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestBody java.util.Map<String, String> values) {
        return ResponseEntity.ok(billService.setColumns(principal.getShopId(), id, values));
    }

    @PatchMapping("/{id}/cancel")
    public ResponseEntity<BillResponse> cancel(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal) {
        billService.cancel(principal.getShopId(), id, principal.getUserId());
        return ResponseEntity.ok(billService.getById(principal.getShopId(), id, false));
    }

    /**
     * Record a payment on a bill. Answers with the whole bill as it now stands (without its history),
     * read once the payment has committed, so the panel needn't read it again.
     */
    @PostMapping("/{id}/payments")
    public ResponseEntity<BillResponse> addPayment(
            @PathVariable Long id,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody PaymentRequest request) {
        paymentService.addPayment(principal.getShopId(), id, principal.getUserId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(billService.getById(principal.getShopId(), id, false));
    }

    @GetMapping("/{id}/share-text")
    public ResponseEntity<Map<String, String>> getShareText(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        String text = whatsAppService.generateShareText(principal.getShopId(), id);
        return ResponseEntity.ok(Map.of("text", text));
    }

    /**
     * Parse a photo of a paper bill / receipt and return extracted line items.
     * Each item is best-effort matched against the shop's catalog so the UI can
     * pre-fill productId; unmatched items (a name no product's is close enough to:
     * CommandParserService#matchPhotoLines) leave productId null and the user
     * picks one in the review modal. A price the photo didn't show stays null
     * (never filled in as if it were read); for a matched product its cost price
     * comes back separately as {@code suggestedUnitPrice}.
     * <p>
     * Any other file (universal import, 3 Nov 2026): a PDF bill (text, or scanned and read by the
     * vision model), an Excel or CSV bill, read by the universal import into the same lines
     * ({@code target}: PURCHASE_LINES for Update Inventory, the default, or SALE_LINES for Add Bill).
     */
    @PostMapping(value = "/parse-image", consumes = "multipart/form-data")
    public ResponseEntity<List<ParsedBillItem>> parseImage(
            @AuthenticationPrincipal UserPrincipal principal,
            Authentication authentication,
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "PURCHASE_LINES") ImportTarget target) throws Exception {
        if (target != ImportTarget.PURCHASE_LINES && target != ImportTarget.SALE_LINES) {
            throw new com.server.exception.BadRequestException("Read a bill as PURCHASE_LINES or SALE_LINES");
        }
        // Purchase staff (PURCHASES_MANAGE, SecurityConfig) read supplier bills; a sale's lines are for billing.
        if (target == ImportTarget.SALE_LINES && (authentication == null || authentication.getAuthorities().stream()
                .noneMatch(a -> Permission.BILLING_CREATE.name().equals(a.getAuthority())))) {
            throw new org.springframework.security.access.AccessDeniedException("Reading a sales bill needs billing access");
        }
        boolean photo = file != null && !file.isEmpty() && FileBytes.photo(file.getBytes()) != null;
        List<ParsedItem> raw = photo || file == null || file.isEmpty()
                ? aiUsage.call(() -> billPhotoReader.parse(file))
                : universalImport.billLines(file, target, principal.getShopId());
        List<VoiceCommandResponse> matches = commandParserService.matchPhotoLines(raw, principal.getShopId());

        List<ParsedBillItem> result = new ArrayList<>();
        for (int i = 0; i < raw.size(); i++) {
            ParsedItem r = raw.get(i);
            VoiceCommandResponse m = i < matches.size() ? matches.get(i) : null;

            ParsedBillItem out = new ParsedBillItem();
            out.setParsedName(r.getProduct());
            out.setQuantity(r.getQuantity() != null && r.getQuantity().signum() > 0 ? r.getQuantity() : BigDecimal.ONE);
            // Rs 0 is no price read either.
            boolean priceRead = r.getPrice() != null && r.getPrice().signum() > 0;
            out.setUnitPrice(priceRead ? r.getPrice() : null);

            Long matchedId = m != null && m.isMatched() ? m.getProductId() : null;
            String matchedName = m != null && m.isMatched() ? m.getMatchedName() : null;
            if (matchedId == null && target == ImportTarget.PURCHASE_LINES && r.getProduct() != null && !r.getProduct().isBlank()) {
                // A product of exactly this name, still needing its selling price (one an earlier bill
                // made: PurchaseService#productsFor): the same bill again adds to it.
                var same = productRepository.findActiveByNameKey(principal.getShopId(),
                        com.server.service.PurchaseService.nameKey(r.getProduct()));
                if (same.isPresent()) {
                    matchedId = same.get().getId();
                    matchedName = same.get().getName();
                }
            }
            if (matchedId != null) {
                out.setProductId(matchedId);
                out.setMatchedName(matchedName);
                var product = productService.getById(principal.getShopId(), matchedId);
                out.setSellingPrice(product.getSellingPrice());
                if (!priceRead) {
                    // A purchase is recorded at cost: suggest the product's cost price, never its
                    // selling price, and only as a suggestion the person confirms.
                    BigDecimal cost = product.getCostPrice();
                    out.setSuggestedUnitPrice(cost != null && cost.signum() > 0 ? cost : null);
                }
            }
            result.add(out);
        }
        return ResponseEntity.ok(result);
    }

    /**
     * Share a bill on WhatsApp. {@code link} (default true) makes a link to the bill for the
     * customer to open; false only notes the share (the app shares the PDF itself). {@code phone}
     * replaces the customer's number. The link is made for the page the request comes from.
     */
    @PostMapping("/{id}/whatsapp/send")
    public ResponseEntity<WhatsAppService.Share> share(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, Object> body,
            jakarta.servlet.http.HttpServletRequest request) {
        String phone = body != null && body.get("phone") instanceof String p ? p : null;
        boolean link = body == null || !(body.get("link") instanceof Boolean b) || b;
        return ResponseEntity.ok(whatsAppService.share(principal.getShopId(), id, principal.getUserId(), phone, link,
                pageOrigin(request)));
    }

    /** The bill as a PDF (to share from the phone, or download). */
    @GetMapping("/{id}/pdf")
    public ResponseEntity<byte[]> pdf(@AuthenticationPrincipal UserPrincipal principal, @PathVariable Long id) {
        WhatsAppService.Pdf pdf = whatsAppService.pdf(principal.getShopId(), id);
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
                .header("Content-Disposition", "inline; filename=\"" + pdf.fileName() + "\"")
                .header("Cache-Control", "private, no-store")
                .body(pdf.bytes());
    }

    /** The address of the page that called (its Origin header), else this server's. */
    private static String pageOrigin(jakarta.servlet.http.HttpServletRequest request) {
        String origin = request.getHeader("Origin");
        if (origin != null && origin.matches("^https?://[A-Za-z0-9.-]+(:\\d{1,5})?$")) return origin;
        return org.springframework.web.servlet.support.ServletUriComponentsBuilder.fromCurrentContextPath()
                .build().toUriString();
    }
}
