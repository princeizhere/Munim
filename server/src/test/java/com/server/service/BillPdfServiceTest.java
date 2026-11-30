package com.server.service;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.server.model.Bill;
import com.server.model.BillItem;
import com.server.model.Customer;
import com.server.model.Payment;
import com.server.model.Shop;
import com.server.model.User;
import com.server.model.Warehouse;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The bill PDF: readable, every item on it, Hindi and odd characters never stop it, long bills run on.
 * Since 1 Nov 2026 it's Munim's modern bill (docs/bill-prototypes/2-modern-a4): this bill's due only (never
 * an earlier balance or the customer's total due) and the firm's terms. No amount in words, and Subtotal only
 * when a discount or tax makes it differ from the total (owner, 1 Nov 2026). No UPI ID or pay QR code
 * (owner, 21 Nov 2026).
 * <p>
 * Run with {@code -Dbill.samples=<folder>} to also save the sample bills there, to look at.
 */
class BillPdfServiceTest {

    private final BillPdfService service = new BillPdfService();

    private static Bill bill(int lines, String... names) {
        Shop shop = Shop.builder().name("Giriraj Agency").address("12 Siyaganj\nIndore 452001").phone("9876543210").build();
        Customer customer = Customer.builder().name("राम ट्रेडर्स (Ram Traders)").phone("9123456789").shop(shop).build();
        List<BillItem> items = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (int i = 0; i < lines; i++) {
            String name = i < names.length ? names[i] : "Item " + (i + 1);
            BigDecimal price = BigDecimal.valueOf(125000 + i);
            items.add(BillItem.builder().productName(name).quantity(BigDecimal.valueOf(2)).unitPrice(price)
                    .totalPrice(price.multiply(BigDecimal.valueOf(2))).returnedQuantity(BigDecimal.ZERO).build());
            total = total.add(price.multiply(BigDecimal.valueOf(2)));
        }
        return Bill.builder().id(7L).billNumber("26-10-26-0001").shop(shop).customer(customer).items(items)
                .subtotal(total).totalAmount(total).paidAmount(BigDecimal.valueOf(1000)).dueAmount(total.subtract(BigDecimal.valueOf(1000)))
                .discountAmount(BigDecimal.ZERO).status(Bill.BillStatus.ACTIVE).createdAt(Instant.parse("2026-10-26T08:30:00Z"))
                .build();
    }

    /**
     * The design's sample bill (docs/bill-prototypes/README.md): Giriraj Agency to Sharma Kirana Store,
     * 7 lines in their units, 1% off, ₹20,000 paid by UPI. No round-off, so the total keeps its paise:
     * ₹47,188.35, and ₹27,188.35 is due on it.
     */
    private static Bill sample() {
        Shop shop = Shop.builder().name("Giriraj Agency").address("Shop No. 14, APMC Yard, Yeshwanthpur, Bengaluru 560022")
                .phone("+91 98450 31762")
                .billTerms("Goods once sold will not be taken back\nPlease clear dues within 15 days\n"
                        + "Subject to Bengaluru jurisdiction\nE.&O.E.").build();
        Customer customer = Customer.builder().name("Sharma Kirana Store").city("Malleshwaram, Bengaluru")
                .phone("+91 99000 48213").shop(shop).build();
        Instant at = Instant.parse("2026-11-01T06:17:00Z"); // 11:47 am in India
        Bill bill = Bill.builder().id(12L).billNumber("01-11-26-0012").shop(shop).customer(customer)
                .createdBy(User.builder().name("Ramesh").build())
                .warehouse(Warehouse.builder().name("Main Godown").build())
                .subtotal(new BigDecimal("47665.00")).discountAmount(new BigDecimal("476.65")).discountType(Bill.DiscountType.PERCENT)
                .totalAmount(new BigDecimal("47188.35")).paidAmount(new BigDecimal("20000.00")).dueAmount(new BigDecimal("27188.35"))
                .notes("Deliver before 5 pm, back gate.")
                .status(Bill.BillStatus.ACTIVE).createdAt(at).build();
        Object[][] lines = {
                {"Cheeni (Sugar) 50 kg", "10", "BORI", "2150"}, {"Aashirvaad Atta 50 kg", "4", "BORI", "2240"},
                {"Fortune Soyabean Oil 15 L", "3", "TIN", "2085"}, {"Toor Dal (Arhar)", "32.5", "kg", "142"},
                {"Maggi 70 g (96 pc)", "2.5", "CASE", "1190"}, {"Parle-G ₹10 (48 pc)", "5", "CASE", "432"},
                {"Tata Salt 1 kg (25 pc)", "2", "PETI", "600"}};
        for (Object[] l : lines) {
            BigDecimal qty = new BigDecimal((String) l[1]), rate = new BigDecimal((String) l[3]);
            bill.getItems().add(BillItem.builder().productName((String) l[0]).quantity(qty).unit((String) l[2])
                    .unitPrice(rate).totalPrice(qty.multiply(rate)).returnedQuantity(BigDecimal.ZERO).build());
        }
        bill.getPayments().add(Payment.builder().amount(new BigDecimal("20000.00")).paymentMode(Payment.PaymentMode.UPI).paidAt(at).build());
        return bill;
    }

    private static String text(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    /** The PDF's text with every run of spaces and line breaks as one space, so wrapped lines read whole. */
    private static String flat(byte[] pdf) throws Exception {
        return text(pdf).replaceAll("\\s+", " ");
    }

    /** What the QR code on the first page holds, read from the page as printed (200 dpi); null when it has none. */
    private static String qrIn(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            BufferedImage page = new PDFRenderer(doc).renderImageWithDPI(0, 200);
            int[] rgb = page.getRGB(0, 0, page.getWidth(), page.getHeight(), null, 0, page.getWidth());
            BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(page.getWidth(), page.getHeight(), rgb)));
            return new QRCodeReader().decode(bitmap, Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        } catch (NotFoundException e) {
            return null;
        }
    }

    /** Saves the PDF in the folder -Dbill.samples names, to look at; nothing without it. */
    private static void keep(String name, byte[] pdf) throws Exception {
        String folder = System.getProperty("bill.samples");
        if (folder == null || folder.isBlank()) return;
        Files.createDirectories(Path.of(folder));
        Files.write(Path.of(folder, name + ".pdf"), pdf);
    }

    private static int pages(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return doc.getNumberOfPages();
        }
    }

    @Test
    void aBill_withHindiAndLongNames_rendersEveryLine() throws Exception {
        byte[] pdf = service.render(bill(4, "Aashirvaad Atta 10kg (Bag)", "हल्दी पाउडर 1 किग्रा",
                "A very long product name that keeps going well past the width of the item column on the bill",
                "Emoji 😀 and ✓ marks"));
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        String text = text(pdf);
        assertThat(text).contains("Giriraj Agency", "26-10-26-0001", "Aashirvaad Atta 10kg (Bag)", "₹1,25,000.00",
                "Bill total", "Balance due", "Ram Traders");
        // A character neither font has prints as "?" instead of failing the bill.
        assertThat(text).contains("Emoji ? and");
        assertThat(pages(pdf)).isEqualTo(1);
    }

    @Test
    void aLongBill_continuesOnMorePages_withEveryItem() throws Exception {
        byte[] pdf = service.render(bill(60));
        String text = text(pdf);
        int pages = pages(pdf);
        assertThat(pages).isGreaterThan(1);
        for (int i = 1; i <= 60; i++) assertThat(text).contains("Item " + i);
        // Each page the items run on to says whose bill it is and repeats the table's header.
        assertThat(text.split("26-10-26-0001 \\(continued\\)", -1)).hasSize(pages);
        // The table header on every page with items; the last page may hold only the totals and the foot.
        assertThat(text.split("AMOUNT", -1).length - 1).isGreaterThanOrEqualTo(pages - 1);
        keep("long-bill", pdf);
    }

    @Test
    void theBill_showsTheFirm_whoItsFor_theItems_andTheTotals_butNoAmountInWords() throws Exception {
        byte[] pdf = service.render(sample());
        keep("sample", pdf);
        assertThat(pages(pdf)).isEqualTo(1);
        assertThat(flat(pdf)).contains(
                "Giriraj Agency", "Shop No. 14, APMC Yard", "+91 98450 31762", "01-11-26-0012", "1 Nov 2026 · 11:47 am",
                "BILLED TO", "Sharma Kirana Store", "Malleshwaram, Bengaluru", "+91 99000 48213",
                "Billed by Ramesh", "Godown Main Godown", "Paid by UPI",
                // Each quantity as stored, in its unit; rate and amount with paise.
                "Cheeni (Sugar) 50 kg", "10 BORI", "32.5 kg", "2.5 CASE", "₹2,150.00", "₹21,500.00", "Parle-G ₹10 (48 pc)",
                "7 items",
                "Subtotal", "₹47,665.00", "Discount (1%)", "− ₹476.65", "Bill total", "₹47,188.35",
                "Paid · UPI · 1 Nov", "− ₹20,000.00", "Balance due ₹27,188.35 on this bill",
                "Note: Deliver before 5 pm, back gate.",
                "Thank you for your business, Sharma Kirana Store.",
                "Goods once sold will not be taken back · Please clear dues within 15 days · Subject to Bengaluru jurisdiction · E.&O.E.",
                "For Giriraj Agency", "Authorised signatory", "Billed by Ramesh · Bill 01-11-26-0012", "Made with Munim")
                .doesNotContain("Rupees", "IN WORDS");
        // No tax on the bill, so no tax line; the logo's place has the firm's initials.
        assertThat(flat(pdf)).doesNotContain("Tax").contains("GA");
    }

    @Test
    void aTypicalBill_ofTwelveLines_staysOnOnePage_withEverythingOnIt() throws Exception {
        Bill b = sample();
        for (int i = 8; i <= 12; i++) {
            b.getItems().add(BillItem.builder().productName("Sooji 25 kg (line " + i + ")").quantity(BigDecimal.ONE).unit("BORI")
                    .unitPrice(new BigDecimal("950")).totalPrice(new BigDecimal("950")).returnedQuantity(BigDecimal.ZERO).build());
        }
        byte[] pdf = service.render(b);
        keep("twelve-lines", pdf);
        assertThat(pages(pdf)).isEqualTo(1);
        assertThat(flat(pdf)).contains("line 12", "Balance due", "Note:", "Goods once sold", "Made with Munim");
    }

    @Test
    void theBill_showsOnlyItsOwnDue_neverAnEarlierBalanceOrTheCustomersTotalDue() throws Exception {
        assertThat(flat(service.render(sample())))
                .contains("BALANCE DUE", "₹27,188.35", "Bill total ₹47,188.35 · paid ₹20,000", "Balance due ₹27,188.35 on this bill")
                .doesNotContain("Earlier balance", "earlier", "TOTAL DUE", "Total due");
    }

    @Test
    void theBill_hasNoPayQrCode_andNoUpiId() throws Exception {
        byte[] pdf = service.render(sample());
        assertThat(flat(pdf)).contains("Balance due ₹27,188.35 on this bill").doesNotContain("Scan to pay", "UPI app", "upi://");
        assertThat(qrIn(pdf)).isNull();
    }

    @Test
    void aPaidWalkInBill_hasNothingDue() throws Exception {
        Bill b = sample();
        b.setCustomer(null);
        b.setPaidAmount(b.getTotalAmount());
        b.setDueAmount(BigDecimal.ZERO);
        b.getPayments().get(0).setAmount(b.getTotalAmount());
        byte[] pdf = service.render(b);
        keep("walk-in", pdf);
        assertThat(flat(pdf)).contains("Walk-in customer", "BILL TOTAL", "Paid in full", "Balance due ₹0.00",
                "Thank you for your business.").doesNotContain("BALANCE DUE", "Scan to pay");
        assertThat(qrIn(pdf)).isNull();
    }

    @Test
    void aBillWithNoDiscountOrTax_showsNoSubtotal_onlyTheBillTotal() throws Exception {
        Bill b = sample();
        b.setDiscountAmount(BigDecimal.ZERO);
        b.setDiscountType(Bill.DiscountType.FLAT);
        b.setSubtotal(b.getTotalAmount());
        byte[] pdf = service.render(b);
        assertThat(flat(pdf)).contains("7 items", "Bill total").doesNotContain("Subtotal", "Discount");
    }

    @Test
    void aCancelledBill_keepsItsMark_andAsksForNothing() throws Exception {
        Bill b = sample();
        b.setStatus(Bill.BillStatus.CANCELLED);
        byte[] pdf = service.render(b);
        assertThat(flat(pdf)).contains("CANCELLED", "Cancelled", "Bill total")
                .doesNotContain("Scan to pay", "Earlier balance", "TOTAL DUE", "Total due", "Balance due");
        assertThat(qrIn(pdf)).isNull();
    }

    @Test
    void aFirmsLogo_takesTheInitialsPlace_andIsReadOnce() throws Exception {
        BufferedImage img = new BufferedImage(120, 60, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setColor(new Color(0x1f, 0x6f, 0xb2));
        g.fillRect(0, 0, 120, 60);
        g.dispose();
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(img, "png", png);
        AtomicInteger reads = new AtomicInteger();
        BillPdfService withStorage = new BillPdfService();
        ReflectionTestUtils.setField(withStorage, "storage", new SupabaseStorageService() {
            @Override
            public byte[] read(String url) {
                reads.incrementAndGet();
                return url.endsWith(".png") ? png.toByteArray() : "RIFF....WEBPVP8 ".getBytes();
            }
        });
        Bill b = sample();
        b.getShop().setLogoUrl("https://example.supabase.co/storage/v1/object/public/munim-media/shops/1/logo-a.png");
        byte[] pdf = withStorage.pdf(b);
        keep("with-logo", pdf);
        assertThat(flat(pdf)).doesNotContain("GA ");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(doc.getPage(0).getResources().getXObjectNames()).isNotEmpty();
        }
        // Made again inside a transaction (a WhatsApp send), it takes the logo already read.
        try (PDDocument doc = Loader.loadPDF(withStorage.render(b))) {
            assertThat(doc.getPage(0).getResources().getXObjectNames()).isNotEmpty();
        }
        assertThat(reads).hasValue(1);

        // A logo the PDF can't take (WebP): the initials instead.
        b.getShop().setLogoUrl("https://example.supabase.co/storage/v1/object/public/munim-media/shops/1/logo-b.webp");
        assertThat(flat(withStorage.pdf(b))).contains("GA");
    }

    @Test
    void theFileName_isSafeForPhonesShareSheets() {
        Bill b = bill(1);
        b.setBillNumber("GIR/26 0001");
        assertThat(BillPdfService.fileName(b)).isEqualTo("Bill-GIR-26-0001.pdf");
    }

    @Test
    void longNamesWithNoSpaces_areCutAcrossLines_withNothingLost() throws Exception {
        String word = "X".repeat(90) + "Y".repeat(90) + "Z".repeat(20);   // 200 characters, the most a name has
        Bill b = bill(300, word);
        for (BillItem i : b.getItems()) i.setProductName(word);
        long t0 = System.nanoTime();
        byte[] pdf = service.render(b);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        String text = text(pdf).replaceAll("\\s+", "");
        assertThat(text).contains(word);
        // Each character is measured once: 300 such lines take well under a second (it was about 1 s).
        assertThat(ms).isLessThan(5_000);
    }

    @Test
    void thePdf_isKept_untilAnythingPrintedOnTheBillChanges() {
        Bill b = bill(3);
        byte[] first = service.pdf(b);
        assertThat(service.pdf(b)).isSameAs(first);
        b.setPaidAmount(BigDecimal.valueOf(2000));
        assertThat(service.pdf(b)).isNotSameAs(first);
        b.getCustomer().setName("Shyam Stores");
        byte[] renamed = service.pdf(b);
        assertThat(renamed).isNotSameAs(first);
        assertThat(service.pdf(b)).isSameAs(renamed);
    }

    @Test
    void indianMobileNumbers_becomeWhatsAppNumbers() {
        assertThat(WhatsAppService.waNumber("+91 98765 43210")).isEqualTo("919876543210");
        assertThat(WhatsAppService.waNumber("098765-43210")).isEqualTo("919876543210");
        assertThat(WhatsAppService.waNumber("9876543210")).isEqualTo("919876543210");
        assertThat(WhatsAppService.waNumber("0120 2345678")).isNull(); // a landline (mobiles start 6-9)
        assertThat(WhatsAppService.waNumber("12345")).isNull();
        assertThat(WhatsAppService.waNumber(null)).isNull();
    }
}
