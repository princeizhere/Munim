package com.server.service;

import com.server.model.Bill;
import com.server.model.BillItem;
import com.server.model.Customer;
import com.server.model.Shop;
import com.server.model.WhatsAppConnection;
import com.server.whatsapp.WhatsAppErrors;
import com.server.whatsapp.WhatsAppException;
import com.server.whatsapp.WhatsAppGateway;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;

/**
 * The bill template every firm's WhatsApp account gets (a template belongs to one account, so
 * each firm has its own copy and its own approval): a UTILITY template with the bill's PDF as a
 * DOCUMENT header, the customer, bill number, shop, total and due, and "Reply STOP" in the footer
 * with a one-tap Stop button. Purely transactional wording (no offers), so Meta keeps it UTILITY;
 * Meta may still approve it as MARKETING, which the Settings page then says.
 * <p>
 * The body never starts or ends with a value and has enough words per value, as Meta's review
 * requires. Approval takes minutes, at most 24 hours (the template status webhook says when).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WhatsAppTemplates {

    public static final String NAME = "munim_bill_v1";
    public static final String LANGUAGE = "en";
    static final String BODY = "Hello {{1}}, your bill {{2}} from {{3}} is attached as a PDF. Bill total: {{4}}. "
            + "Amount due: {{5}}. Please keep this bill for your records. Thank you for your business.";
    static final List<String> EXAMPLES = List.of("Ramesh Traders", "B-30-10-26-0001", "Giriraj Wholesale", "Rs. 12,450.00", "Rs. 2,450.00");
    static final String FOOTER = "Reply STOP to stop bills on WhatsApp";
    static final String STOP_BUTTON = "Stop WhatsApp bills";

    private final WhatsAppGateway gateway;
    private final BillPdfService pdfService;

    /**
     * Finds the firm's bill template, or creates it (with a sample bill PDF for Meta's reviewers),
     * and writes what Meta said on {@code conn} (not saved). Never throws: a failure is kept as
     * NOT_CREATED with a plain reason, and the owner can ask again from Settings.
     */
    public void ensure(WhatsAppConnection conn, String token) {
        conn.setTemplateName(NAME);
        conn.setTemplateLanguage(LANGUAGE);
        try {
            WhatsAppGateway.Template t = gateway.findTemplate(token, conn.getWabaId(), NAME, LANGUAGE);
            if (t == null) {
                String handle = gateway.uploadSample(token, samplePdf(conn), "Sample-bill.pdf", "application/pdf");
                t = gateway.createTemplate(token, conn.getWabaId(), new WhatsAppGateway.TemplateRequest(
                        NAME, LANGUAGE, "UTILITY", handle, BODY, EXAMPLES, FOOTER, List.of(STOP_BUTTON)));
            }
            apply(conn, t.id(), t.status(), t.category(), t.reason());
        } catch (WhatsAppException e) {
            conn.setTemplateStatus("NOT_CREATED");
            conn.setTemplateReason(cut("Meta didn't make the bill template: " + WhatsAppErrors.plain(e), 300));
            log.warn("[WhatsApp] firm #{}: the bill template couldn't be made ({}: {})", conn.getShopId(), e.code(), e.getMessage());
        }
    }

    /** Reads the template's status again (Settings' Check again); keeps what's there when Meta doesn't answer. */
    public void refresh(WhatsAppConnection conn, String token) {
        if (conn.getWabaId() == null) return;
        try {
            WhatsAppGateway.Template t = gateway.findTemplate(token, conn.getWabaId(), NAME, LANGUAGE);
            if (t == null) {
                conn.setTemplateStatus("NOT_CREATED");
                conn.setTemplateReason("The bill template isn't in your WhatsApp account. Make it again below.");
            } else {
                apply(conn, t.id(), t.status(), t.category(), t.reason());
            }
        } catch (WhatsAppException e) {
            log.info("[WhatsApp] firm #{}: template status not read ({})", conn.getShopId(), e.getMessage());
        }
    }

    /** The template's statuses Munim keeps; any other word Meta sends (LOCKED, UNLOCKED...) leaves the status as it was. */
    private static final Set<String> STATUSES = Set.of("APPROVED", "FLAGGED", "PENDING", "IN_APPEAL", "REJECTED", "PAUSED",
            "DISABLED", "PENDING_DELETION", "DELETED", "ARCHIVED", "LIMIT_EXCEEDED");

    /**
     * Whether the bill template can be sent in this status: APPROVED, or FLAGGED (approved, but
     * customers' feedback is poor: Meta pauses it if that goes on). Every other status can't.
     */
    public static boolean sendable(String status) {
        return "APPROVED".equalsIgnoreCase(status) || "FLAGGED".equalsIgnoreCase(status);
    }

    /**
     * What Meta said about the template (creation, a lookup, or the status webhook's event, where
     * REINSTATED means approved again).
     */
    static void apply(WhatsAppConnection conn, String id, String status, String category, String reason) {
        if (id != null) conn.setTemplateId(id);
        String word = status == null ? null : status.toUpperCase(java.util.Locale.ROOT);
        if ("REINSTATED".equals(word)) word = "APPROVED";
        if (word != null && STATUSES.contains(word)) conn.setTemplateStatus(word);
        if (category != null) conn.setTemplateCategory(category.toUpperCase(java.util.Locale.ROOT));
        String why = reason == null || reason.isBlank() || "NONE".equalsIgnoreCase(reason) ? null : reason;
        boolean rejected = why != null && "REJECTED".equalsIgnoreCase(conn.getTemplateStatus());
        // Meta's reason goes to the log only; the page gets Munim's words (owner, 12 Nov 2026).
        if (rejected) log.warn("[WhatsApp] firm #{}: Meta rejected the bill template ({})", conn.getShopId(), cut(why, 200));
        conn.setTemplateReason(rejected ? "Meta rejected the bill template. The Munim team will fix it." : null);
    }

    /** A sample bill, as the firm's customers will get it, for Meta's reviewers. */
    private byte[] samplePdf(WhatsAppConnection conn) {
        Shop shop = Shop.builder().name("Sample shop").build();
        Customer customer = Customer.builder().name("Ramesh Traders").phone("9876543210").shop(shop).build();
        Bill bill = Bill.builder().billNumber("B-30-10-26-0001").shop(shop).customer(customer)
                .subtotal(new BigDecimal("12450.00")).totalAmount(new BigDecimal("12450.00"))
                .paidAmount(new BigDecimal("10000.00")).dueAmount(new BigDecimal("2450.00"))
                .createdAt(Instant.now()).build();
        bill.getItems().add(BillItem.builder().bill(bill).productName("Basmati rice 25 kg").quantity(new BigDecimal("5"))
                .unit("bag").unitPrice(new BigDecimal("2490.00")).totalPrice(new BigDecimal("12450.00")).build());
        return pdfService.render(bill);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
