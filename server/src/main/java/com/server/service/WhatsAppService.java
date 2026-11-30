package com.server.service;

import com.server.dto.bill.BillChargeLine;
import com.server.dto.bill.PublicBillResponse;
import com.server.exception.ResourceNotFoundException;
import com.server.model.ActivityAction;
import com.server.model.Bill;
import com.server.model.BillCharge;
import com.server.model.BillItem;
import com.server.model.BillShareLink;
import com.server.model.Shop;
import com.server.repository.BillRepository;
import com.server.repository.BillShareLinkRepository;
import com.server.security.Secrets;
import com.server.util.Quantities;
import com.server.util.Units;
import lombok.RequiredArgsConstructor;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Sharing a bill on WhatsApp.
 * <p>
 * A WhatsApp link (wa.me) can carry text but never a file, so a bill reaches the customer one
 * of two ways (see docs/research_notes/WhatsApp bill sharing):
 * <ul>
 *   <li><b>As the PDF</b> (phones): the app fetches {@link BillPdfService the bill's PDF} and
 *       hands it to the phone's share sheet, where the trader picks WhatsApp and the chat.</li>
 *   <li><b>As a link</b> (computers, or phones that can't share files): the customer's WhatsApp
 *       chat opens with a short message and a {@link BillShareLink link to the bill}, where the
 *       customer sees it and downloads the PDF.</li>
 * </ul>
 * Sending with no tap at all, from the firm's own number (Meta's Cloud API), is {@link WhatsAppSender}.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class WhatsAppService {

    /** How long a bill's link works. */
    public static final Duration LINK_LIFETIME = Duration.ofDays(90);
    /** A link's token: 32 random bytes, URL-safe Base64 (43 characters). */
    private static final Pattern TOKEN = Pattern.compile("^[A-Za-z0-9_-]{43}$");

    private final BillRepository billRepository;
    private final BillShareLinkRepository linkRepository;
    private final BillPdfService pdfService;
    private final ActivityService activity;
    private final TransactionTemplate tx;

    /**
     * What the app needs to share a bill.
     *
     * @param token the bill link's token ({@code /b/<token>} on the page's own address), or
     *              null when only the PDF is being shared
     * @param text  the message: the bill's number, firm, total and due
     * @param phone the customer's WhatsApp number as wa.me wants it ("919876543210"), or null
     * @param url   a wa.me link with the message and the bill link, made from {@code origin}
     */
    public record Share(String token, String text, String phone, String url) {}

    /** A bill's PDF and the file name to save or share it under. */
    public record Pdf(byte[] bytes, String fileName) {}

    /**
     * Prepares a share and notes it in the activity log. {@code withLink} makes a new link to
     * the bill (computers); without it nothing new is stored (the PDF is shared from the phone).
     * {@code phone} replaces the customer's number when given.
     */
    @Transactional
    public Share share(Long shopId, Long billId, Long userId, String phone, boolean withLink, String origin) {
        // A link is made under the bill's row lock, which a change of customer holds while it deletes the
        // bill's links (BillService.update): so it's made for the customer the bill has after that change.
        Bill bill = (withLink ? billRepository.findByIdAndShopIdForUpdate(billId, shopId) : billRepository.findByIdAndShopId(billId, shopId))
                .orElseThrow(() -> new ResourceNotFoundException("Bill not found"));
        String to = waNumber(phone != null && !phone.isBlank() ? phone
                : bill.getCustomer() != null ? bill.getCustomer().getPhone() : null);

        String token = null;
        if (withLink) {
            token = Secrets.randomToken(32);
            linkRepository.save(BillShareLink.builder()
                    .tokenHash(Secrets.sha256Hex(token))
                    .billId(bill.getId())
                    .shopId(shopId)
                    .createdBy(userId)
                    .expiresAt(Instant.now().plus(LINK_LIFETIME))
                    .build());
        }
        String text = message(bill);
        String full = token != null && origin != null ? text + "\nView or download: " + origin + "/b/" + token : text;
        String url = "https://wa.me/" + (to != null ? to : "") + "?text=" + URLEncoder.encode(full, StandardCharsets.UTF_8);

        activity.record(shopId, ActivityAction.BILL_SHARED, "BILL", billId,
                BillService.line(bill) + (to != null ? " · to " + to : "") + (withLink ? " · as a link" : " · as a PDF"));
        return new Share(token, text, to, url);
    }

    /**
     * The bill's PDF, for the signed-in app. Only reading the bill is in a transaction: the PDF is
     * made (or the one already made handed back, BillPdfService#pdf) after it, without holding the
     * database.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Pdf pdf(Long shopId, Long billId) {
        // The bill with its people, godown and lines in one read (then its payments in another).
        Bill bill = tx.execute(s -> printable(billRepository.findWholeByIdAndShopId(billId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill not found"))));
        return new Pdf(pdfService.pdf(bill), BillPdfService.fileName(bill));
    }

    /**
     * The bill with everything its PDF prints loaded (its firm, customer, maker, godown, lines, extra
     * charges and payments), to make the PDF after the transaction.
     */
    private static Bill printable(Bill bill) {
        Hibernate.initialize(bill.getShop());
        if (bill.getCustomer() != null) Hibernate.initialize(bill.getCustomer());
        Hibernate.initialize(bill.getCreatedBy());
        if (bill.getWarehouse() != null) Hibernate.initialize(bill.getWarehouse());
        Hibernate.initialize(bill.getItems());
        Hibernate.initialize(bill.getCharges());
        Hibernate.initialize(bill.getPayments());
        return bill;
    }

    /**
     * The bill a link opens, or empty: a token in the wrong shape, unknown, expired, a bill that
     * was deleted, or a firm that isn't running (suspended, closed) or is Plan Expired all look the
     * same. A Plan Expired firm is blocked in the app, so a link sent before its plan ended stops
     * working too, as its online catalogue does.
     */
    public Optional<Bill> billForLink(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) return Optional.empty();
        return linkRepository.findByTokenHash(Secrets.sha256Hex(token))
                .filter(link -> link.getExpiresAt().isAfter(Instant.now()))
                .flatMap(link -> billRepository.findByIdAndShopId(link.getBillId(), link.getShopId()))
                .filter(bill -> bill.getShop().getStatus() == Shop.Status.ACTIVE);
    }

    /** The bill a link opens, as its customer sees it, or empty (see {@link #billForLink}). */
    public Optional<PublicBillResponse> publicBill(String token) {
        return billForLink(token).map(bill -> {
            Shop shop = bill.getShop();
            BigDecimal subtotal = bill.getSubtotal() != null ? bill.getSubtotal() : BigDecimal.ZERO;
            BigDecimal total = bill.getTotalAmount() != null ? bill.getTotalAmount() : BigDecimal.ZERO;
            return PublicBillResponse.builder()
                    .firmName(shop.getName())
                    .firmAddress(shop.getAddress())
                    .firmPhone(shop.getPhone())
                    .firmLogoUrl(shop.getLogoUrl())
                    .billNumber(bill.getBillNumber())
                    .createdAt(bill.getCreatedAt() != null ? bill.getCreatedAt().toString() : null)
                    .status(bill.getStatus().name())
                    .customerName(bill.getCustomer() != null ? bill.getCustomer().getName() : null)
                    .items(bill.getItems().stream().map(i -> PublicBillResponse.Item.builder()
                            .name(i.getProductName())
                            .quantity(i.getQuantity())
                            .unit(i.getUnit())
                            .unitPrice(i.getUnitPrice())
                            .totalPrice(i.getTotalPrice())
                            .returnedQuantity(Quantities.orZero(i.getReturnedQuantity()))
                            .build()).toList())
                    .subtotal(subtotal)
                    // The bill's own discount: subtotal less total would count a round-off as one.
                    .discount(bill.getDiscountAmount() != null ? bill.getDiscountAmount() : subtotal.subtract(total).max(BigDecimal.ZERO))
                    .roundOff(bill.getRoundOff() != null ? bill.getRoundOff() : BigDecimal.ZERO)
                    .charges(bill.getCharges().stream()
                            .map(c -> new BillChargeLine(BillService.chargeLabel(c.getNote()), c.getAmount())).toList())
                    .total(total)
                    .returned(bill.getReturnedAmount() != null ? bill.getReturnedAmount() : BigDecimal.ZERO)
                    .paid(bill.getPaidAmount())
                    .due(bill.getStatus() == Bill.BillStatus.CANCELLED ? BigDecimal.ZERO : bill.getDueAmount())
                    .pdfFileName(BillPdfService.fileName(bill))
                    .build();
        });
    }

    /** The PDF of the bill a link opens, or empty (see {@link #billForLink}); made after the transaction, as {@link #pdf}. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Optional<Pdf> pdfForLink(String token) {
        Bill bill = tx.execute(s -> billForLink(token).map(WhatsAppService::printable).orElse(null));
        return Optional.ofNullable(bill).map(b -> new Pdf(pdfService.pdf(b), BillPdfService.fileName(b)));
    }

    /** The bill as WhatsApp text (also GET /bills/{id}/share-text). */
    public String generateShareText(Long shopId, Long billId) {
        Bill bill = billRepository.findByIdAndShopId(billId, shopId)
                .orElseThrow(() -> new ResourceNotFoundException("Bill not found"));

        StringBuilder sb = new StringBuilder();
        sb.append("*Bill #").append(bill.getBillNumber()).append("*\n");
        sb.append("━━━━━━━━━━━━━━━━\n");
        for (BillItem item : bill.getItems()) {
            sb.append(item.getProductName())
                    .append(" × ").append(Units.withQuantity(item.getQuantity(), item.getUnit()))
                    .append(" @ Rs ").append(item.getUnitPrice())
                    .append(" = Rs ").append(item.getTotalPrice())
                    .append("\n");
        }
        sb.append("━━━━━━━━━━━━━━━━\n");
        if (bill.getDiscountAmount() != null && bill.getDiscountAmount().signum() > 0) {
            sb.append("Discount: -Rs ").append(bill.getDiscountAmount()).append("\n");
        }
        for (BillCharge c : bill.getCharges()) {
            sb.append(BillService.chargeLabel(c.getNote())).append(": +Rs ").append(c.getAmount()).append("\n");
        }
        if (bill.getRoundOff() != null && bill.getRoundOff().signum() != 0) {
            sb.append("Round off: ").append(BillPdfService.signedMoney(bill.getRoundOff())).append("\n");
        }
        sb.append("*Total: Rs ").append(bill.getTotalAmount()).append("*\n");
        if (bill.getReturnedAmount() != null && bill.getReturnedAmount().signum() > 0) {
            sb.append("Returned: -Rs ").append(bill.getReturnedAmount()).append("\n");
            sb.append("Net: Rs ").append(bill.getTotalAmount().subtract(bill.getReturnedAmount())).append("\n");
        }
        if (bill.getPaidAmount().signum() > 0) sb.append("Paid: Rs ").append(bill.getPaidAmount()).append("\n");
        if (bill.getDueAmount().signum() > 0) sb.append("Due: Rs ").append(bill.getDueAmount()).append("\n");
        sb.append("\nThank you for your purchase!");
        return sb.toString();
    }

    /**
     * The short message that goes with the bill: a few lines, since the bill itself (the PDF or
     * the link) carries the items. A long message would also make the wa.me link too long.
     */
    static String message(Bill bill) {
        StringBuilder sb = new StringBuilder();
        sb.append("*Bill ").append(bill.getBillNumber()).append("* from ").append(bill.getShop().getName()).append("\n");
        sb.append("Total: ").append(BillPdfService.money(bill.getTotalAmount()));
        if (bill.getStatus() == Bill.BillStatus.CANCELLED) {
            sb.append("\nThis bill is cancelled.");
        } else if (bill.getDueAmount() != null && bill.getDueAmount().signum() > 0) {
            sb.append("\nDue: ").append(BillPdfService.money(bill.getDueAmount()));
        } else {
            sb.append("\nPaid in full. Thank you!");
        }
        return sb.toString();
    }

    /**
     * An Indian mobile number as wa.me wants it: 91 and the 10 digits, nothing else. "+91 98765
     * 43210", "098765 43210" and "9876543210" all give "919876543210". Null for anything that
     * isn't an Indian mobile number (the chat is then chosen in WhatsApp).
     */
    static String waNumber(String phone) {
        if (phone == null) return null;
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() == 12 && digits.startsWith("91")) digits = digits.substring(2);
        else if (digits.length() == 11 && digits.startsWith("0")) digits = digits.substring(1);
        return digits.length() == 10 && digits.charAt(0) >= '6' ? "91" + digits : null;
    }
}
