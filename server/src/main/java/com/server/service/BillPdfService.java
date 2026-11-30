package com.server.service;

import com.server.model.Bill;
import com.server.model.BillCharge;
import com.server.model.BillItem;
import com.server.model.Customer;
import com.server.model.Payment;
import com.server.model.Shop;
import com.server.util.BusinessZone;
import com.server.util.Quantities;
import com.server.util.Units;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A bill as an A4 PDF: the file a trader shares on WhatsApp and a customer downloads from
 * the bill's link. Made on the server so it looks the same on every phone.
 * <p>
 * The layout is Munim's modern bill (docs/bill-prototypes/2-modern-a4, owner 1 Nov 2026): the firm and
 * the bill number, then who it's billed to and what's due in large type, the items, the bill's note
 * beside a totals card that ends in a terracotta "Balance due" bar (no UPI ID or pay QR code: owner,
 * 21 Nov 2026; no WhatsApp "Send my bills" QR code either: owner, 22 Nov 2026), and the thanks, terms
 * and signature pinned to the foot of the last page. Only this bill's due,
 * never the customer's other dues (the owner, 1 Nov 2026: the Customers page has those). Totals keep
 * their paise (there's no round-off).
 * <p>
 * Text is set in Noto Sans, and any Hindi in Noto Sans Devanagari (both embedded, only the
 * glyphs used), so names typed in Hindi print instead of failing. A character neither font
 * has prints as "?" rather than stopping the bill. Long item lists continue on more pages,
 * with the table header repeated.
 */
@Service
public class BillPdfService {

    private static final float PAGE_W = PDRectangle.A4.getWidth();
    private static final float PAGE_H = PDRectangle.A4.getHeight();
    /** Sizes follow the design's page (794 × 1123 CSS px) at 0.75 pt to its pixel. */
    private static final float MARGIN = 42, TOP = 34.5f, RIGHT = PAGE_W - MARGIN;
    /** How low the items go on a page the bill continues from. */
    private static final float BOTTOM = 40;
    private static final Color INK = new Color(0x1c, 0x19, 0x17);
    private static final Color INK_2 = new Color(0x44, 0x40, 0x3c);
    private static final Color MUTED = new Color(0x78, 0x71, 0x6c);
    private static final Color FAINT = new Color(0xa8, 0xa2, 0x9e);
    private static final Color HAIR = new Color(0xec, 0xe5, 0xde);
    private static final Color ACCENT = new Color(0xbd, 0x57, 0x33);
    /** The totals card. */
    private static final Color PAPER = new Color(0xf8, 0xf4, 0xef);
    private static final Color CARD_RULE = new Color(0xe4, 0xdb, 0xd1);
    private static final Color GREEN = new Color(0x2e, 0x7d, 0x4f);
    private static final Color RED = new Color(0xb3, 0x26, 0x1e);
    /** The small line on the terracotta bar: white at 85%. */
    private static final Color ON_ACCENT = new Color(0xf5, 0xe6, 0xe0);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).withZone(BusinessZone.ZONE);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH).withZone(BusinessZone.ZONE);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).withZone(BusinessZone.ZONE);

    /** The items table: #, item, qty (left edges), rate and amount (right edges). */
    private static final float COL_NO = MARGIN, COL_ITEM = MARGIN + 22.5f, COL_QTY = MARGIN + 256.5f,
            COL_RATE_R = MARGIN + 421.5f, COL_AMT_R = RIGHT;
    private static final float ITEM_W = COL_QTY - 9 - COL_ITEM;
    /** The quantity column's width: "2.5 CASE" fits on one line; a longer unit goes under the quantity. */
    private static final float QTY_W = COL_RATE_R - 82.5f - 6 - COL_QTY;
    /** The three columns between the rules under the header: billed to, details, what's due. */
    private static final float BILLED_W = 174.75f, DETAILS_X = MARGIN + 192.75f, DETAILS_W = 139.9f, DUE_W = 160.8f;
    /** Below the items: the left column (the bill's note) and the totals card on the right. */
    private static final float LEFT_W = 261, CARD_W = 228;
    /** The firm's logo (or initials tile): this tall. */
    private static final float MARK = 37.5f;
    /** The foot's two columns: thanks and terms on the left, the signature on the right. */
    private static final float TERMS_W = 309, SIGN_W = 172.5f;

    private final Map<String, byte[]> fontFiles = new HashMap<>();

    /** How many bills' PDFs are kept, the most recently used. */
    private static final int KEPT = 32;
    /**
     * The PDFs made last, by everything they print ({@link #key}): a bill's link opened again, or by
     * several people at once, gets the PDF already made until anything on the bill changes.
     */
    private final Map<String, byte[]> made = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > KEPT;
                }
            });

    /** Reads the firm's logo for the header. Absent (null) in tests that build this class by hand. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SupabaseStorageService storage;

    /** A logo storage couldn't hand over is asked for again after this long. */
    private static final long LOGO_RETRY_MS = 10 * 60_000L;

    /**
     * Firms' logos as last read, by address: every upload gets a new address (MediaService), so a logo
     * kept here is never out of date. One that couldn't be read is kept as null for {@link #LOGO_RETRY_MS}.
     */
    private final Map<String, Logo> logos = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Logo> eldest) {
                    return size() > 64;
                }
            });

    private record Logo(byte[] bytes, long readAt) {}

    public BillPdfService() {
        for (String name : List.of("NotoSans-Regular", "NotoSans-Bold", "NotoSansDevanagari-Regular", "NotoSansDevanagari-Bold")) {
            try (InputStream in = BillPdfService.class.getResourceAsStream("/fonts/" + name + ".ttf")) {
                if (in == null) throw new IllegalStateException("Missing font /fonts/" + name + ".ttf");
                fontFiles.put(name, in.readAllBytes());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * The bill's PDF, made once for what it prints now and then kept ({@link #made}): opened again,
     * it's the one made before, until anything printed on it changes. Reads the bill's items, payments,
     * customer, maker, godown and firm, which have to be loaded; it needs no transaction, so the
     * database isn't held while a PDF is made (or while the firm's logo is read the first time).
     */
    public byte[] pdf(Bill bill) {
        byte[] logo = logo(bill.getShop(), true);
        String key = key(bill, logo);
        byte[] kept = made.get(key);
        if (kept != null) return kept;
        byte[] pdf = render(bill, logo);
        made.put(key, pdf);
        return pdf;
    }

    /**
     * The bill as PDF bytes, made now. Reads the bill's items, payments, customer, maker, godown and
     * firm (call inside a transaction). The firm's logo only if it has been read already: storage is
     * never waited on inside a transaction (one not read yet is read for the next bill).
     */
    public byte[] render(Bill bill) {
        return render(bill, logo(bill.getShop(), false));
    }

    private byte[] render(Bill bill, byte[] logo) {
        try (PDDocument doc = new PDDocument()) {
            Writer w = new Writer(doc);
            Figures f = Figures.of(bill);
            w.newPage();
            header(w, bill, f, logo);
            float foot = footer(w, bill, false);
            items(w, bill, rowPad(w, bill, f, foot));
            bottom(w, bill, f, foot);
            footer(w, bill, true);
            w.close();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("The bill's PDF couldn't be made", e);
        }
    }

    /**
     * Everything the PDF prints, hashed: two bills (or one bill twice) with the same key print the
     * same. Cheap next to making the PDF: one pass over the lines.
     */
    private static String key(Bill bill, byte[] logo) {
        StringBuilder k = new StringBuilder();
        Shop shop = bill.getShop();
        k.append(bill.getId()).append('|').append(bill.getBillNumber()).append('|').append(bill.getCreatedAt())
                .append('|').append(bill.getStatus()).append('|').append(shop.getName()).append('|').append(shop.getAddress())
                .append('|').append(shop.getPhone()).append('|').append(shop.getGstNumber())
                .append('|').append(shop.getBillTerms()).append('|').append(shop.getLogoUrl()).append('|').append(logo != null)
                .append('|');
        if (bill.getCustomer() != null) {
            k.append(bill.getCustomer().getName()).append('|').append(bill.getCustomer().getPhone()).append('|').append(bill.getCustomer().getCity());
        }
        k.append('|').append(bill.getCreatedBy() != null ? bill.getCreatedBy().getName() : null)
                .append('|').append(bill.getWarehouse() != null ? bill.getWarehouse().getName() : null)
                .append('|').append(bill.getSubtotal()).append('|').append(bill.getDiscountAmount()).append('|').append(bill.getDiscountType())
                .append('|').append(bill.getTaxAmount()).append('|').append(bill.getRoundOff()).append('|').append(bill.getTotalAmount()).append('|').append(bill.getReturnedAmount())
                .append('|').append(bill.getRefundedAmount()).append('|').append(bill.getPaidAmount()).append('|').append(bill.getDueAmount()).append('|').append(bill.getNotes());
        for (BillCharge c : bill.getCharges()) k.append("\nc|").append(c.getNote()).append('|').append(c.getAmount());
        for (BillItem i : bill.getItems()) {
            k.append('\n').append(i.getProductName()).append('|').append(i.getQuantity()).append('|').append(i.getUnit())
                    .append('|').append(i.getUnitPrice()).append('|').append(i.getTotalPrice()).append('|').append(i.getReturnedQuantity());
        }
        for (Payment p : bill.getPayments()) k.append("\npaid|").append(p.getPaymentMode()).append('|').append(p.getPaidAt());
        return com.server.security.Secrets.sha256Hex(k.toString());
    }

    /** "Bill-26-10-26-0001.pdf": letters, digits and dashes only, as phones' share sheets require. */
    public static String fileName(Bill bill) {
        String number = bill.getBillNumber() == null ? String.valueOf(bill.getId()) : bill.getBillNumber();
        return "Bill-" + number.replaceAll("[^A-Za-z0-9-]", "-") + ".pdf";
    }

    // ------------------------------------------------------------------ sections

    /** The bill's money as printed: whether it's cancelled, and what's left to pay on it. */
    private record Figures(boolean cancelled, BigDecimal due) {

        static Figures of(Bill bill) {
            boolean cancelled = bill.getStatus() == Bill.BillStatus.CANCELLED;
            // A cancelled bill asks for nothing: no balance, no pay card.
            return new Figures(cancelled, cancelled ? BigDecimal.ZERO : orZero(bill.getDueAmount()));
        }
    }

    /**
     * The firm's logo and name, BILL with its number and time on the right, the firm's address, phone
     * and GSTIN, then between two rules: who it's billed to, the bill's details and what's due.
     */
    private void header(Writer w, Bill bill, Figures f, byte[] logo) throws IOException {
        Shop shop = bill.getShop();
        float top = PAGE_H - TOP;

        // Right: BILL, its number and when; a cancelled bill says so under them, as it always has.
        String when = bill.getCreatedAt() == null ? null
                : DAY.format(bill.getCreatedAt()) + " · " + TIME.format(bill.getCreatedAt()).toLowerCase(Locale.ROOT);
        w.label("BILL", RIGHT, top - 8.5f, ACCENT, true);
        w.textRight(bill.getBillNumber(), RIGHT, top - 27.5f, 16.5f, true, INK);
        float rightBase = top - 27.5f;
        if (when != null) {
            rightBase = top - 43;
            w.textRight(when, RIGHT, rightBase, 9.4f, false, MUTED);
        }
        if (f.cancelled()) {
            rightBase -= 14;
            w.textRight("CANCELLED", RIGHT, rightBase, 9.4f, true, RED);
        }
        float rightW = Math.max(w.width(bill.getBillNumber(), 16.5f, true), when != null ? w.width(when, 9.4f, false) : 0);

        // Left: the logo (or the firm's initials on a terracotta tile) and the firm's name beside it.
        float nameX = MARGIN + mark(w, logo, shop.getName(), top) + 10.5f;
        List<String> name = wrapLines(w, shop.getName(), 18.5f, true, Math.max(120, RIGHT - rightW - 24 - nameX));
        float y = name.size() <= 1 ? top - MARK / 2 - 6.6f : top - 15;
        for (String line : name) {
            w.text(line, nameX, y, 18.5f, true, INK);
            y -= 20.5f;
        }
        float leftBottom = Math.min(top - MARK, y + 20.5f - 5);

        // Under both: the address, with the phone and GSTIN beside its first line.
        float base = Math.min(rightBase - 26.6f, leftBottom - 29.6f);
        List<String[]> extras = new ArrayList<>();
        if (notBlank(shop.getPhone())) extras.add(new String[] {"", shop.getPhone().trim()});
        if (notBlank(shop.getGstNumber())) extras.add(new String[] {"GSTIN ", shop.getGstNumber().trim()});
        float extrasW = 0;
        for (String[] e : extras) extrasW += w.width(e[0], 8.6f, false) + w.width(e[1], 8.6f, true) + 13.5f;
        List<String> address = wrapLines(w, joinNonBlank(shop.getAddress()), 8.6f, false, RIGHT - MARGIN - extrasW);
        float last = base;
        for (int i = 0; i < address.size(); i++) {
            last = base - i * 12.5f;
            w.text(address.get(i), MARGIN, last, 8.6f, false, MUTED);
        }
        float x = address.isEmpty() ? MARGIN : MARGIN + w.width(address.get(0), 8.6f, false) + 13.5f;
        for (String[] e : extras) {
            w.text(e[0], x, base, 8.6f, false, MUTED);
            x += w.width(e[0], 8.6f, false);
            w.text(e[1], x, base, 8.6f, true, INK_2);
            x += w.width(e[1], 8.6f, true) + 13.5f;
        }
        float rule = (address.isEmpty() && extras.isEmpty() ? base + 14 : last) - 21;
        w.line(MARGIN, rule, RIGHT, rule, HAIR, 0.75f);
        w.y = meta(w, bill, f, rule);
    }

    /** Billed to, the bill's details and what's due, under the rule at {@code rule}; returns the rule drawn under them. */
    private float meta(Writer w, Bill bill, Figures f, float rule) throws IOException {
        float label = rule - 20.4f;
        float lowest = label;

        // Billed to: the customer, their area and mobile.
        Customer customer = bill.getCustomer();
        w.label("BILLED TO", MARGIN, label, MUTED, false);
        float y = label - 18.7f;
        for (String line : wrapLines(w, customer != null ? customer.getName() : "Walk-in customer", 11.6f, true, BILLED_W)) {
            w.text(line, MARGIN, y, 11.6f, true, INK);
            lowest = y;
            y -= 15.5f;
        }
        if (customer != null) {
            List<String> lines = new ArrayList<>(wrapLines(w, customer.getCity(), 9.4f, false, BILLED_W));
            if (notBlank(customer.getPhone())) lines.add(customer.getPhone().trim());
            y = lowest - 15.3f;
            for (String line : lines) {
                w.text(line, MARGIN, y, 9.4f, false, INK_2);
                lowest = y;
                y -= 13.5f;
            }
        }

        // Details: who made the bill, the godown it went out from, and how it was paid.
        List<String[]> details = new ArrayList<>();
        if (bill.getCreatedBy() != null && notBlank(bill.getCreatedBy().getName())) {
            details.add(new String[] {"Billed by", bill.getCreatedBy().getName()});
        }
        if (bill.getWarehouse() != null && !StockService.isShop(bill.getWarehouse()) && notBlank(bill.getWarehouse().getName())) {
            details.add(new String[] {"Godown", bill.getWarehouse().getName()});
        }
        String paidBy = paidBy(bill);
        if (paidBy != null) details.add(new String[] {"Paid by", paidBy});
        if (!details.isEmpty()) w.label("DETAILS", DETAILS_X, label, MUTED, false);
        y = label - 16.3f;
        for (String[] d : details) {
            float keyW = w.width(d[0] + " ", 9.4f, false);
            w.text(d[0] + " ", DETAILS_X, y, 9.4f, false, MUTED);
            for (String line : wrapLines(w, d[1], 9.4f, false, DETAILS_W - keyW)) {
                w.text(line, DETAILS_X + keyW, y, 9.4f, false, INK_2);
                lowest = Math.min(lowest, y);
                y -= 13.5f;
            }
        }

        // What's due, large: what's left on this bill (never the customer's other dues).
        BigDecimal total = orZero(bill.getTotalAmount());
        BigDecimal paid = orZero(bill.getPaidAmount());
        String dueLabel;
        String big;
        String sub;
        Color bigColor = ACCENT;
        Color subColor = MUTED;
        if (f.cancelled()) {
            dueLabel = "BILL TOTAL";
            big = rupees(total);
            bigColor = MUTED;
            sub = "Cancelled";
            subColor = RED;
        } else if (f.due().signum() > 0) {
            dueLabel = "BALANCE DUE";
            big = rupees(f.due());
            sub = "Bill total " + brief(total) + " · paid " + brief(paid);
        } else {
            dueLabel = "BILL TOTAL";
            big = rupees(total);
            bigColor = INK;
            sub = paid.compareTo(total) >= 0 ? "Paid in full" : "Nothing due";
            subColor = GREEN;
        }
        w.label(dueLabel, RIGHT, label, MUTED, true);
        // A very large amount is set smaller to fit its column.
        float bigSize = Math.min(23.25f, 23.25f * DUE_W / w.width(big, 23.25f, true));
        w.textRight(big, RIGHT, label - 26.9f, bigSize, true, bigColor);
        y = label - 44.2f;
        for (String line : wrapLines(w, sub, 8.6f, false, DUE_W)) {
            w.textRight(line, RIGHT, y, 8.6f, false, subColor);
            lowest = Math.min(lowest, y);
            y -= 12.5f;
        }
        float under = lowest - 17.1f;
        w.line(MARGIN, under, RIGHT, under, HAIR, 0.75f);
        return under;
    }

    /**
     * The firm's logo at the header's left, {@link #MARK} tall and at most three times as wide; without
     * one (or one the PDF can't take, such as WebP), the firm's initials on a terracotta tile. Returns
     * the width it took.
     */
    private static float mark(Writer w, byte[] logo, String firm, float top) throws IOException {
        if (logo != null) {
            try {
                PDImageXObject image = PDImageXObject.createFromByteArray(w.doc, logo, "logo");
                float scale = Math.min(MARK / image.getHeight(), MARK * 3 / image.getWidth());
                float width = image.getWidth() * scale, height = image.getHeight() * scale;
                w.cs.drawImage(image, MARGIN, top - MARK + (MARK - height) / 2, width, height);
                return width;
            } catch (IOException | RuntimeException e) {
                // The initials instead.
            }
        }
        w.roundRect(MARGIN, top - MARK, MARK, MARK, 9, 9, ACCENT, null);
        String initials = initials(firm);
        w.text(initials, MARGIN + (MARK - w.width(initials, 11.25f, true)) / 2, top - MARK / 2 - 4, 11.25f, true, Color.WHITE);
        return MARK;
    }

    /** "GA" for Giriraj Agency: the first letters of its first two words. */
    private static String initials(String name) {
        StringBuilder out = new StringBuilder();
        for (String word : (name == null ? "" : name.trim()).split("\\s+")) {
            if (word.isEmpty() || !Character.isLetter(word.codePointAt(0))) continue;
            out.appendCodePoint(Character.toUpperCase(word.codePointAt(0)));
            if (out.codePointCount(0, out.length()) == 2) break;
        }
        return out.toString();
    }

    /**
     * An item's row laid out: its name over as many lines as it takes, its quantity with the unit beside
     * it ("2.5 CASE") or, when both don't fit the column, under it, and what's been returned.
     */
    private record ItemRow(List<String> name, String qty, String unit, boolean beside, List<String> under, BigDecimal returned) {

        static ItemRow of(Writer w, BillItem item) throws IOException {
            String qty = Quantities.format(item.getQuantity()) + " ";
            String unit = item.getUnit() == null ? "" : item.getUnit().strip();
            boolean beside = w.width(qty, 9.4f, true) + w.width(unit, 7.9f, true) <= QTY_W;
            return new ItemRow(wrapLines(w, item.getProductName(), 9.75f, false, ITEM_W), qty, unit, beside,
                    beside ? List.of() : wrapLines(w, unit, 7.9f, true, QTY_W), Quantities.orZero(item.getReturnedQuantity()));
        }

        int lines() {
            return Math.max(Math.max(1, name.size()), 1 + under.size());
        }

        /** Its height with {@code pad} above and below its text. */
        float height(float pad) {
            return pad * 2 + lines() * 13.6f + (returned.signum() > 0 ? 11 : 0);
        }
    }

    /**
     * Space above and below each item's text: the design's, or tighter when that's what keeps the whole
     * bill on one page (a dozen items with a pay card, where the design's spacing fits fewer), and on a
     * bill too long for one page, so it takes fewer.
     */
    private static final float ROW_PAD = 6.75f, ROW_PAD_TIGHT = 3;
    /** The least space between the cards and the last page's foot. */
    private static final float FOOT_GAP = 12;

    /**
     * The items' spacing ({@link #ROW_PAD}): the design's when the whole bill fits on this page above
     * the foot with it. No WhatsApp QR code takes room on a bill (owner, 22 Nov 2026).
     */
    private float rowPad(Writer w, Bill bill, Figures f, float foot) throws IOException {
        // The table's header, the line under the items, and the gap before the cards.
        float height = 31.7f + 19.5f + 15;
        for (BillItem item : bill.getItems()) height += ItemRow.of(w, item).height(ROW_PAD);
        float top = w.y - height;
        height += Math.max(top - left(w, bill, top, false), top - card(w, rows(bill, f), top, false));
        return w.y - height >= foot + FOOT_GAP ? ROW_PAD : ROW_PAD_TIGHT;
    }

    private void items(Writer w, Bill bill, float pad) throws IOException {
        tableHeader(w);
        int n = 0;
        for (BillItem item : bill.getItems()) {
            n++;
            ItemRow row = ItemRow.of(w, item);
            float rowH = row.height(pad);
            if (w.y - rowH < BOTTOM) {
                w.newPage();
                continued(w, bill);
                tableHeader(w);
            }
            float base = w.y - pad - 10.2f;
            w.text(n < 10 ? "0" + n : String.valueOf(n), COL_NO, base, 8.25f, false, MUTED);
            for (int i = 0; i < row.name().size(); i++) w.text(row.name().get(i), COL_ITEM, base - i * 13.6f, 9.75f, false, INK);
            w.text(row.qty(), COL_QTY, base, 9.4f, true, INK);
            if (row.beside()) w.text(row.unit(), COL_QTY + w.width(row.qty(), 9.4f, true), base, 7.9f, true, MUTED);
            for (int i = 0; i < row.under().size(); i++) w.text(row.under().get(i), COL_QTY, base - (i + 1) * 13.6f, 7.9f, true, MUTED);
            w.textRight(rupees(item.getUnitPrice()), COL_RATE_R, base, 9.4f, false, INK_2);
            w.textRight(rupees(item.getTotalPrice()), COL_AMT_R, base, 9.4f, true, INK);
            if (row.returned().signum() > 0) {
                w.text(Units.withQuantity(row.returned(), item.getUnit()) + " returned", COL_ITEM, base - row.lines() * 13.6f + 2,
                        8, false, ACCENT);
            }
            w.y -= rowH;
            w.line(MARGIN, w.y, RIGHT, w.y, HAIR, 0.75f);
        }
        summary(w, bill);
    }

    /** The table's column names over a dark rule, repeated at the top of each page the items run on to. */
    private void tableHeader(Writer w) throws IOException {
        float base = w.y - 21.4f;
        w.label("#", COL_NO, base, MUTED, false);
        w.label("ITEM", COL_ITEM, base, MUTED, false);
        w.label("QTY", COL_QTY, base, MUTED, false);
        w.label("RATE", COL_RATE_R, base, MUTED, true);
        w.label("AMOUNT", COL_AMT_R, base, MUTED, true);
        w.y = base - 10.3f;
        w.line(MARGIN, w.y, RIGHT, w.y, INK, 1.1f);
    }

    /** At the top of each page after the first: whose bill it is, so a loose page still says. */
    private static void continued(Writer w, Bill bill) throws IOException {
        w.text(bill.getShop().getName() + " · Bill " + bill.getBillNumber() + " (continued)", MARGIN, w.y - 8, 7.5f, false, MUTED);
        w.y -= 12;
    }

    /** Under the table: how many items (no per-unit totals or subtotal here: owner, 1 Nov 2026). */
    private void summary(Writer w, Bill bill) throws IOException {
        int n = bill.getItems().size();
        if (w.y - 20 < BOTTOM) {
            w.newPage();
            continued(w, bill);
        }
        float base = w.y - 16.5f;
        w.text(n + (n == 1 ? " item" : " items"), MARGIN, base, 8.6f, true, INK_2);
        w.y = base - 3;
    }

    /**
     * Below the items: the bill's note on the left, the totals
     * card on the right; on a new page when they don't fit above the foot (its top at {@code foot}).
     */
    private void bottom(Writer w, Bill bill, Figures f, float foot) throws IOException {
        List<Row> rows = rows(bill, f);
        float top = w.y - 15;
        float height = Math.max(top - left(w, bill, top, false), top - card(w, rows, top, false));
        if (top - height < foot + FOOT_GAP) {
            w.newPage();
            continued(w, bill);
            top = w.y - 6;
        }
        w.y = Math.min(left(w, bill, top, true), card(w, rows, top, true));
    }

    /** The left column below the items, drawn when {@code draw} (else only measured); returns its bottom. */
    private float left(Writer w, Bill bill, float top, boolean draw) throws IOException {
        float y = top;
        // No amount in words (owner, 1 Nov 2026).
        if (notBlank(bill.getNotes())) {
            float base = y - 20.6f;
            List<String> note = wrapLines(w, "Note: " + bill.getNotes().trim(), 9.4f, false, LEFT_W);
            for (int i = 0; i < note.size(); i++) {
                if (draw && i == 0) {
                    // "Note:" in grey, the note itself in ink.
                    w.text("Note:", MARGIN, base, 9.4f, false, MUTED);
                    w.text(note.get(0).substring("Note:".length()), MARGIN + w.width("Note:", 9.4f, false), base, 9.4f, false, INK_2);
                } else if (draw) {
                    w.text(note.get(i), MARGIN, base, 9.4f, false, INK_2);
                }
                base -= 13.6f;
            }
            y = base + 13.6f - 3.4f;
        }
        return y;
    }

    /** A line of the totals card, and the height it takes. */
    private enum Kind {
        ROW(18.8f), PAID(18.8f), RULE(13.5f), TOTAL(25.1f), BAR(55.8f);

        final float height;

        Kind(float height) {
            this.height = height;
        }
    }

    /** One line of the totals card: its name, a note beside the name (how it was paid), its amount. */
    private record Row(Kind kind, String key, String note, String value, Color color) {
        static Row of(Kind kind, String key, String value) {
            return new Row(kind, key, null, value, INK);
        }
    }

    /**
     * The totals card: subtotal, discount and tax, the bill total, returns, what was paid, cash refunded, and what's left
     * on this bill in the terracotta bar at the end. A cancelled bill stops after what was paid.
     */
    private static List<Row> rows(Bill bill, Figures f) {
        List<Row> rows = new ArrayList<>();
        BigDecimal subtotal = orZero(bill.getSubtotal());
        BigDecimal discount = orZero(bill.getDiscountAmount());
        BigDecimal tax = orZero(bill.getTaxAmount());
        BigDecimal roundOff = orZero(bill.getRoundOff());
        // Subtotal only when a discount, tax, extra charge or round-off makes it differ from the bill total (owner, 1 Nov 2026).
        if (discount.signum() > 0 || tax.signum() != 0 || !bill.getCharges().isEmpty() || roundOff.signum() != 0) {
            rows.add(Row.of(Kind.ROW, "Subtotal", rupees(subtotal)));
            if (discount.signum() > 0) rows.add(Row.of(Kind.ROW, discountLabel(bill, subtotal, discount), "− " + rupees(discount)));
            if (tax.signum() != 0) rows.add(Row.of(Kind.ROW, "Tax", "+ " + rupees(tax)));
            // Each extra charge on its own line (labour, hamali, freight…).
            for (BillCharge c : bill.getCharges()) rows.add(Row.of(Kind.ROW, BillService.chargeLabel(c.getNote()), "+ " + rupees(c.getAmount())));
            if (roundOff.signum() != 0) rows.add(Row.of(Kind.ROW, "Round off", (roundOff.signum() > 0 ? "+ " : "− ") + rupees(roundOff.abs())));
            rows.add(Row.of(Kind.RULE, null, null));
        }
        rows.add(Row.of(Kind.TOTAL, "Bill total", rupees(bill.getTotalAmount())));
        BigDecimal returned = orZero(bill.getReturnedAmount());
        if (returned.signum() > 0) rows.add(Row.of(Kind.ROW, "Returned", "− " + rupees(returned)));
        BigDecimal paid = orZero(bill.getPaidAmount());
        String by = paidBy(bill);
        Instant lastPaid = bill.getPayments().stream().map(Payment::getPaidAt).filter(java.util.Objects::nonNull)
                .max(Comparator.naturalOrder()).orElse(null);
        String note = by == null ? null : " · " + by + (lastPaid != null ? " · " + SHORT_DAY.format(lastPaid) : "");
        rows.add(paid.signum() > 0 ? new Row(Kind.PAID, "Paid", note, "− " + rupees(paid), GREEN)
                : new Row(Kind.PAID, "Paid", note, rupees(paid), INK_2));
        // Cash given back for returns: what was paid stays as paid, so the refund shows to add up to the due.
        BigDecimal refunded = orZero(bill.getRefundedAmount());
        if (refunded.signum() > 0) rows.add(Row.of(Kind.ROW, "Refunded", "+ " + rupees(refunded)));
        if (!f.cancelled()) rows.add(new Row(Kind.BAR, "Balance due", "on this bill", rupees(f.due()), Color.WHITE));
        return rows;
    }

    /** "Discount (1%)" for a percent discount (worked out from the amount, which is what's kept), else "Discount". */
    private static String discountLabel(Bill bill, BigDecimal subtotal, BigDecimal discount) {
        if (bill.getDiscountType() != Bill.DiscountType.PERCENT || subtotal.signum() <= 0) return "Discount";
        BigDecimal percent = discount.multiply(BigDecimal.valueOf(100)).divide(subtotal, 2, RoundingMode.HALF_UP);
        return "Discount (" + Quantities.plain(percent).toPlainString() + "%)";
    }

    /** How the bill was paid ("UPI", "Cash + UPI"), each way in the order first used; null when it has no payments. */
    private static String paidBy(Bill bill) {
        Set<String> ways = new LinkedHashSet<>();
        bill.getPayments().stream()
                .sorted(Comparator.comparing(Payment::getPaidAt, Comparator.nullsLast(Comparator.naturalOrder())))
                .forEach(p -> {
                    // CASH as "Cash", CARD as "Card"; UPI stays as it is.
                    if (p.getPaymentMode() == null) return;
                    String mode = p.getPaymentMode().name();
                    ways.add(mode.length() <= 3 ? mode : mode.charAt(0) + mode.substring(1).toLowerCase(Locale.ROOT));
                });
        return ways.isEmpty() ? null : String.join(" + ", ways);
    }

    /** The totals card, drawn when {@code draw} (else only measured); returns its bottom. */
    private float card(Writer w, List<Row> rows, float top, boolean draw) throws IOException {
        float h = 12;
        for (Row r : rows) h += r.kind().height;
        if (rows.get(rows.size() - 1).kind() != Kind.BAR) h += 13.5f;
        if (!draw) return top - h;

        float x = RIGHT - CARD_W, in = x + 15, out = RIGHT - 15;
        float bottom = top - h;
        w.roundRect(x, bottom, CARD_W, h, 13.5f, 13.5f, PAPER, null);
        float y = top - 12;
        for (Row r : rows) {
            switch (r.kind()) {
                case RULE -> w.line(in, y - 6.75f, out, y - 6.75f, CARD_RULE, 0.75f);
                case TOTAL -> {
                    w.text(r.key(), in, y - 17.1f, 14.25f, true, INK);
                    w.textRight(r.value(), out, y - 17.1f, 14.25f, true, INK);
                }
                case BAR -> {
                    float barTop = y - 6;
                    w.roundRect(x, bottom, CARD_W, barTop - bottom, 0, 13.5f, ACCENT, null);
                    w.text(r.key(), in, barTop - 22.6f, 12.4f, true, Color.WHITE);
                    w.textRight(r.value(), out, barTop - 22.6f, 12.4f, true, Color.WHITE);
                    w.text(r.note(), in, barTop - 35.7f, 7.9f, false, ON_ACCENT);
                }
                default -> {
                    // A payment's amount in bold green.
                    boolean strong = r.color() == GREEN;
                    float keyW = w.width(r.key(), 9.4f, false);
                    w.text(r.key(), in, y - 12.8f, 9.4f, false, INK_2);
                    if (r.note() != null) {
                        float room = out - w.width(r.value(), 9.4f, strong) - 8 - (in + keyW);
                        float noteSize = Math.max(6, Math.min(8.25f, 8.25f * room / w.width(r.note(), 8.25f, false)));
                        w.text(r.note(), in + keyW, y - 12.8f, noteSize, false, MUTED);
                    }
                    w.textRight(r.value(), out, y - 12.8f, 9.4f, strong, r.color());
                }
            }
            y -= r.kind().height;
        }
        return bottom;
    }

    /**
     * The last page's foot, pinned to the bottom: thanks (to the customer by name) and the firm's terms
     * on the left, "For &lt;firm&gt; / Authorised signatory" on the right, then under a rule who made the
     * bill and "Made with Munim". Drawn when {@code draw} (else only measured); returns its top.
     */
    private float footer(Writer w, Bill bill, boolean draw) throws IOException {
        Shop shop = bill.getShop();
        float base = 58;
        // Right, from the bottom up: who signs, for the firm, under a line.
        List<String> forFirm = wrapLines(w, "For " + shop.getName(), 9.4f, true, SIGN_W);
        float signLine = base + 12.5f + (forFirm.size() - 1) * 13.6f + 15.4f;
        // Left, from the bottom up: the terms (each line as typed, run together), the thanks above them.
        List<String> terms = wrapLines(w, terms(shop.getBillTerms()), 7.9f, false, TERMS_W);
        Customer customer = bill.getCustomer();
        List<String> thanks = wrapLines(w, "Thank you for your business"
                + (customer != null && notBlank(customer.getName()) ? ", " + customer.getName().trim() : "") + ".", 10.5f, true, TERMS_W);
        float thanksBase = terms.isEmpty() ? base : base + (terms.size() - 1) * 11.4f + 14.5f;
        float top = Math.max(thanksBase + (thanks.size() - 1) * 14 + 10.5f, signLine) + 2;
        if (!draw) return top;

        w.line(RIGHT - SIGN_W, signLine, RIGHT, signLine, INK, 0.75f);
        for (int i = 0; i < forFirm.size(); i++) {
            w.textRight(forFirm.get(i), RIGHT, base + 12.5f + (forFirm.size() - 1 - i) * 13.6f, 9.4f, true, INK);
        }
        w.textRight("Authorised signatory", RIGHT, base, 8.25f, false, MUTED);
        for (int i = 0; i < terms.size(); i++) w.text(terms.get(i), MARGIN, base + (terms.size() - 1 - i) * 11.4f, 7.9f, false, MUTED);
        for (int i = 0; i < thanks.size(); i++) w.text(thanks.get(i), MARGIN, thanksBase + (thanks.size() - 1 - i) * 14, 10.5f, true, INK);

        w.line(MARGIN, 40.9f, RIGHT, 40.9f, HAIR, 0.75f);
        String by = bill.getCreatedBy() != null && notBlank(bill.getCreatedBy().getName()) ? "Billed by " + bill.getCreatedBy().getName().trim() + " · " : "";
        w.text(by + "Bill " + bill.getBillNumber(), MARGIN, 24.2f, 7.5f, false, FAINT);
        w.textRight("Made with Munim", RIGHT, 24.2f, 7.5f, false, FAINT);
        return top;
    }

    /** The firm's terms on one run: each line as typed, joined with " · " (empty when it has none). */
    private static String terms(String typed) {
        if (typed == null) return "";
        return java.util.Arrays.stream(typed.split("\\R")).map(String::strip).filter(s -> !s.isEmpty())
                .collect(java.util.stream.Collectors.joining(" · "));
    }

    /**
     * The firm's logo (read once per address, see {@link #logos}), or null: none, or storage didn't hand
     * it over. One not read yet is read now when {@code wait}, else in the background (null this time).
     */
    private byte[] logo(Shop shop, boolean wait) {
        String url = shop != null ? shop.getLogoUrl() : null;
        if (url == null || storage == null) return null;
        Logo kept = logos.get(url);
        if (kept != null && (kept.bytes() != null || System.currentTimeMillis() - kept.readAt() < LOGO_RETRY_MS)) {
            return kept.bytes();
        }
        if (!wait) {
            java.util.concurrent.CompletableFuture.runAsync(() -> readLogo(url));
            return null;
        }
        return readLogo(url);
    }

    private byte[] readLogo(String url) {
        byte[] bytes = storage.read(url);
        logos.put(url, new Logo(bytes, System.currentTimeMillis()));
        return bytes;
    }

    // ------------------------------------------------------------------ helpers

    /** "Rs. 1,25,000.00": money in the WhatsApp message and its template (plain text, which may lack ₹). */
    static String money(BigDecimal value) {
        BigDecimal v = (value == null ? BigDecimal.ZERO : value).setScale(2, RoundingMode.HALF_UP);
        String r = ActivityChanges.rupees(v);
        // ActivityChanges.rupees drops ".00" and writes "Rs "; the bill always shows paise.
        String digits = r.replace("Rs ", "");
        if (!digits.contains(".")) digits = digits + ".00";
        return "Rs. " + digits;
    }

    /** "+ Rs. 0.40", "− Rs. 0.40": a round-off in the WhatsApp text. */
    static String signedMoney(BigDecimal value) {
        return (value.signum() < 0 ? "− " : "+ ") + money(value.abs());
    }

    /** "₹1,25,000.00": the PDF's money, always with paise (its fonts have the rupee sign). */
    private static String rupees(BigDecimal value) {
        return "₹" + money(value).substring("Rs. ".length());
    }

    /** "₹27,188", "₹27,188.50": an amount in a sentence, with paise only when it has some. */
    private static String brief(BigDecimal value) {
        String s = rupees(value);
        return s.endsWith(".00") ? s.substring(0, s.length() - 3) : s;
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    private static String joinNonBlank(String s) {
        return s == null ? "" : s.replaceAll("\\s*\\n\\s*", ", ").trim();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /**
     * Splits text into lines no wider than {@code width} points, breaking at spaces (or mid-word for a
     * very long word). Each character is measured once per document (Writer#advance), and a long word
     * is cut in one pass, so a bill of long names costs little to lay out.
     */
    private static List<String> wrapLines(Writer w, String text, float size, boolean bold, float width) throws IOException {
        List<String> lines = new ArrayList<>();
        if (text == null || text.isBlank()) return lines;
        StringBuilder line = new StringBuilder();
        for (String word : text.trim().split("\\s+")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (w.width(candidate, size, bold) <= width) {
                line.setLength(0);
                line.append(candidate);
                continue;
            }
            if (!line.isEmpty()) lines.add(line.toString());
            line.setLength(0);
            if (w.width(word, size, bold) <= width) {
                line.append(word);
                continue;
            }
            // A single word wider than the column: as many characters on each line as fit (at least one).
            float used = 0;
            for (int i = 0; i < word.length(); ) {
                String ch = new String(Character.toChars(word.codePointAt(i)));
                i += ch.length();
                float cw = w.width(ch, size, bold);
                if (used + cw > width && !line.isEmpty()) {
                    lines.add(line.toString());
                    line.setLength(0);
                    used = 0;
                }
                line.append(ch);
                used += cw;
            }
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines;
    }

    /** Pages, fonts and the current position for one document. */
    private final class Writer {
        final PDDocument doc;
        final PDFont latin, latinBold, deva, devaBold;
        PDPageContentStream cs;
        float y;
        private final Map<PDFont, Map<Integer, Boolean>> hasGlyph = new HashMap<>();
        private final Map<PDFont, Map<Integer, Float>> glyphWidth = new HashMap<>();

        Writer(PDDocument doc) throws IOException {
            this.doc = doc;
            latin = load("NotoSans-Regular");
            latinBold = load("NotoSans-Bold");
            deva = load("NotoSansDevanagari-Regular");
            devaBold = load("NotoSansDevanagari-Bold");
        }

        private PDFont load(String name) throws IOException {
            return PDType0Font.load(doc, new java.io.ByteArrayInputStream(fontFiles.get(name)), true);
        }

        void newPage() throws IOException {
            if (cs != null) cs.close();
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            cs = new PDPageContentStream(doc, page);
            // Munim's terracotta stripe along the top of every page.
            fill(0, PAGE_H - 4.5f, PAGE_W, 4.5f, ACCENT);
            y = PAGE_H - TOP;
        }

        void close() throws IOException {
            if (cs != null) cs.close();
            cs = null;
        }

        void text(String s, float x, float baseline, float size, boolean bold, Color color) throws IOException {
            if (s == null || s.isEmpty()) return;
            cs.setNonStrokingColor(color);
            float cx = x;
            for (Run run : runs(s, bold)) {
                cs.beginText();
                cs.setFont(run.font, size);
                cs.newLineAtOffset(cx, baseline);
                cs.showText(run.text);
                cs.endText();
                cx += advance(run) / 1000f * size;
            }
        }

        void textRight(String s, float right, float baseline, float size, boolean bold, Color color) throws IOException {
            if (s == null || s.isEmpty()) return;
            text(s, right - width(s, size, bold), baseline, size, bold, color);
        }

        /**
         * A small bold caps label ("BILLED TO"), its letters spaced a little: less than PDF readers take
         * for a space, so copied or searched text still reads "BILLED TO". At {@code x}, or ending there.
         */
        void label(String s, float x, float baseline, Color color, boolean right) throws IOException {
            float tracking = 0.75f, size = 7.5f;
            float w = width(s, size, true) + tracking * (s.length() - 1);
            cs.setCharacterSpacing(tracking);
            text(s, right ? x - w : x, baseline, size, true, color);
            cs.setCharacterSpacing(0);
        }

        float width(String s, float size, boolean bold) throws IOException {
            float w = 0;
            for (Run run : runs(s, bold)) w += advance(run);
            return w / 1000f * size;
        }

        /**
         * A run's width in glyph units (1/1000 of the font size): the sum of its characters' widths,
         * as the font measures a string, each measured once per document.
         */
        private float advance(Run run) throws IOException {
            Map<Integer, Float> widths = glyphWidth.computeIfAbsent(run.font, f -> new HashMap<>());
            float sum = 0;
            for (int i = 0; i < run.text.length(); ) {
                int cp = run.text.codePointAt(i);
                i += Character.charCount(cp);
                Float cw = widths.get(cp);
                if (cw == null) {
                    cw = run.font.getStringWidth(new String(Character.toChars(cp)));
                    widths.put(cp, cw);
                }
                sum += cw;
            }
            return sum;
        }

        void line(float x1, float y1, float x2, float y2, Color color, float width) throws IOException {
            cs.setStrokingColor(color);
            cs.setLineWidth(width);
            cs.moveTo(x1, y1);
            cs.lineTo(x2, y2);
            cs.stroke();
        }

        void fill(float x, float y0, float w, float h, Color color) throws IOException {
            cs.setNonStrokingColor(color);
            cs.addRect(x, y0, w, h);
            cs.fill();
        }

        /**
         * A rectangle with rounded corners, {@code top} the radius of its upper two and {@code bottom} of
         * its lower two (0: square), filled with {@code fill} or outlined in {@code stroke} (one is null).
         */
        void roundRect(float x, float y0, float w, float h, float top, float bottom, Color fill, Color stroke) throws IOException {
            float k = 0.5523f; // how far a quarter circle's Bézier handles reach
            cs.moveTo(x + bottom, y0);
            cs.lineTo(x + w - bottom, y0);
            if (bottom > 0) cs.curveTo(x + w - bottom * (1 - k), y0, x + w, y0 + bottom * (1 - k), x + w, y0 + bottom);
            cs.lineTo(x + w, y0 + h - top);
            if (top > 0) cs.curveTo(x + w, y0 + h - top * (1 - k), x + w - top * (1 - k), y0 + h, x + w - top, y0 + h);
            cs.lineTo(x + top, y0 + h);
            if (top > 0) cs.curveTo(x + top * (1 - k), y0 + h, x, y0 + h - top * (1 - k), x, y0 + h - top);
            cs.lineTo(x, y0 + bottom);
            if (bottom > 0) cs.curveTo(x, y0 + bottom * (1 - k), x + bottom * (1 - k), y0, x + bottom, y0);
            cs.closePath();
            if (fill != null) {
                cs.setNonStrokingColor(fill);
                cs.fill();
            } else {
                cs.setStrokingColor(stroke);
                cs.setLineWidth(0.75f);
                cs.stroke();
            }
        }

        /** The text cut into runs of one font: Devanagari in the Devanagari font, the rest in Noto Sans. */
        private List<Run> runs(String s, boolean bold) {
            PDFont base = bold ? latinBold : latin;
            PDFont hindi = bold ? devaBold : deva;
            List<Run> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            PDFont curFont = null;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i);
                i += Character.charCount(cp);
                if (cp == '\t' || cp == '\n' || cp == '\r') cp = ' ';
                // Spaces, digits and punctuation stay in the font around them, so a Hindi phrase is
                // one run: PDFBox measures a run before joining its letters, and switching fonts
                // at every space would leave a wide gap after each Hindi word.
                boolean neutral = Character.isWhitespace(cp) || Character.isDigit(cp)
                        || (cp < 0x80 && !Character.isLetter(cp));
                PDFont font = neutral && curFont != null && has(curFont, cp) ? curFont
                        : isDevanagari(cp) ? hindi : base;
                String ch = new String(Character.toChars(cp));
                if (!has(font, cp)) {
                    // Try the other font before giving up on the character.
                    PDFont other = font == base ? hindi : base;
                    if (has(other, cp)) font = other;
                    else { font = base; ch = "?"; }
                }
                if (curFont != null && font != curFont) {
                    out.add(new Run(curFont, cur.toString()));
                    cur.setLength(0);
                }
                curFont = font;
                cur.append(ch);
            }
            if (curFont != null && !cur.isEmpty()) out.add(new Run(curFont, cur.toString()));
            return out;
        }

        private boolean has(PDFont font, int cp) {
            return hasGlyph.computeIfAbsent(font, f -> new HashMap<>()).computeIfAbsent(cp, c -> {
                try {
                    font.encode(new String(Character.toChars(c)));
                    return true;
                } catch (IllegalArgumentException | IOException e) {
                    return false;
                }
            });
        }
    }

    private record Run(PDFont font, String text) {}

    private static boolean isDevanagari(int cp) {
        return (cp >= 0x0900 && cp <= 0x097F) || (cp >= 0xA8E0 && cp <= 0xA8FF) || cp == 0x200C || cp == 0x200D;
    }
}
