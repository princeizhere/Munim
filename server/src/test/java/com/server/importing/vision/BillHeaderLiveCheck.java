package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.AnswerSchema;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiTextModel;
import com.server.ai.OpenAiVisionModel;
import com.server.ai.SarvamTextModel;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.DocumentHeader;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.VisionRead;
import com.server.importing.read.UniversalFileReader;
import com.server.model.Supplier;
import com.server.repository.AiReadRepository;
import com.server.repository.SupplierRepository;
import com.server.service.BillImageParserService;
import com.server.service.BillSupplierMatcher;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.util.ReflectionTestUtils;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Not a test: the purchase bill header's seller "gstin" and "mobile" (12 Nov 2026) as AI_PROVIDER's
 * real models read them, text read and photo read, each through its strict schema, nothing kept and
 * no cache (ai_reads mocked empty, so every read calls the model). A made bill prints both the
 * seller's and the buyer's GSTIN and mobile; the DDS 2289 bill prints neither. The supplier match
 * runs on a mocked supplier list holding the seller's GSTIN under another name. Runs only with
 * BILL_HEADER_LIVE=1 and the dev env's AI keys.
 */
@EnabledIfEnvironmentVariable(named = "BILL_HEADER_LIVE", matches = "1")
class BillHeaderLiveCheck {

    static final String SELLER_GSTIN = withCheck("23AAKFS4821M1Z");
    static final String BUYER_GSTIN = withCheck("23BCQPG7315H1Z");
    static final String SELLER_MOBILE = "9826012345";
    static final String BUYER_MOBILE = "9425098765";

    @Test
    void read() throws Exception {
        String provider = System.getenv().getOrDefault("AI_PROVIDER", "sarvam");
        boolean openai = "openai".equalsIgnoreCase(provider);
        TextModel realText = openai
                ? new OpenAiTextModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                        env("OPENAI_CHAT_MODEL", "gpt-6-luna"), env("OPENAI_IMPORT_MODEL", "gpt-6-luna"), 12)
                : new SarvamTextModel(System.getenv("SARVAM_API_KEY"), "https://api.sarvam.ai/v1/chat/completions",
                        env("SARVAM_CHAT_MODEL", "sarvam-105b-conversations"), env("SARVAM_IMPORT_MODEL", "sarvam-105b-conversations"), 2);
        VisionModel realVision;
        if (openai) {
            realVision = new OpenAiVisionModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                    env("OPENAI_VISION_MODEL", "gpt-6.1-terra"), env("OPENAI_VISION_REASONING_EFFORT", "low"), "high");
        } else {
            BillImageParserService s = new BillImageParserService();
            ReflectionTestUtils.setField(s, "apiKey", System.getenv("SARVAM_API_KEY"));
            ReflectionTestUtils.setField(s, "enabled", true);
            ReflectionTestUtils.setField(s, "apiUrl", env("SARVAM_VISION_URL", "https://api.sarvam.ai/v2/chat/completions"));
            ReflectionTestUtils.setField(s, "model", env("SARVAM_VISION_MODEL", "glm5.3-flash"));
            realVision = s;
        }
        String[] raw = new String[1];
        TextModel text = new TextModel() {
            public String name() { return realText.name(); }
            public String model() { return realText.model(); }
            public boolean configured() { return realText.configured(); }
            public String importModel() { return realText.importModel(); }
            public int importCallsAtOnce() { return realText.importCallsAtOnce(); }
            public String chat(String s, String u, int m, Duration t, AnswerSchema a) throws Exception { return realText.chat(s, u, m, t, a); }
            public String importChat(String s, String u, int m, Duration t, AnswerSchema a) throws Exception {
                raw[0] = realText.importChat(s, u, m, t, a);
                return raw[0];
            }
        };
        VisionModel vision = new VisionModel() {
            public String name() { return realVision.name(); }
            public boolean configured() { return realVision.configured(); }
            public String read(byte[] image, String type, String prompt, String instruction, int tokens, AnswerSchema schema)
                    throws Exception {
                raw[0] = realVision.read(image, type, prompt, instruction, tokens, schema);
                return raw[0];
            }
        };
        AiReadRepository reads = mock(AiReadRepository.class);
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        AiUsage usage = mock(AiUsage.class);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        VisionDocuments docs = new VisionDocuments(vision, reads, usage, 12000, 5, text, 40, 8, 8000, 5000);

        SupplierRepository suppliers = mock(SupplierRepository.class);
        Supplier byGstin = Supplier.builder().id(501L).name("Mahalaxmi (seeded by GSTIN)").gstin(SELLER_GSTIN).build();
        Supplier byMobile = Supplier.builder().id(502L).name("Someone else (seller's mobile)").phone(SELLER_MOBILE).build();
        when(suppliers.findByShopId(anyLong())).thenReturn(List.of(byGstin, byMobile));
        BillSupplierMatcher matcher = new BillSupplierMatcher(suppliers);

        System.out.println("HDR provider=" + provider + " text model=" + text.importModel() + " vision=" + realVision.setting()
                + " | made bill: seller gstin=" + SELLER_GSTIN + " mobile=" + SELLER_MOBILE
                + "; buyer gstin=" + BUYER_GSTIN + " mobile=" + BUYER_MOBILE);

        byte[] pdf = madeBillPdf();
        byte[] jpg = toJpeg(pdf);
        java.nio.file.Path out = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "bill-header-live.jpg");
        java.nio.file.Files.write(out, jpg);
        UniversalFileReader reader = new UniversalFileReader();
        // A run marker in the file name only: the read isn't kept, so the cache never answers.
        run("made bill TEXT (pdf)", reader.read(pdf, "made-bill.pdf", null), docs, matcher, raw, false);
        run("made bill PHOTO (jpg)", reader.read(jpg, "made-bill.jpg", null), docs, matcher, raw, true);
        run("DDS 2289 TEXT", reader.read(new ClassPathResource("imports/universal/tally-invoice-dds-2289.pdf").getContentAsByteArray(),
                "tally-invoice-dds-2289.pdf", null), docs, matcher, raw, false);
        run("whatsapp-bill PHOTO", reader.read(new ClassPathResource("imports/universal/vision/whatsapp-bill.jpg").getContentAsByteArray(),
                "whatsapp-bill.jpg", null), docs, matcher, raw, true);
    }

    private static void run(String label, RawDocument doc, VisionDocuments docs, BillSupplierMatcher matcher, String[] raw,
                            boolean photo) {
        raw[0] = null;
        long t0 = System.nanoTime();
        VisionRead r;
        try {
            r = photo ? docs.read(doc, ImportTarget.PURCHASE_LINES, 1L) : docs.readText(doc, ImportTarget.PURCHASE_LINES, 1L);
        } catch (RuntimeException e) {
            System.out.println("HDR " + label + " FAILED (kind=" + doc.kind() + "): " + e + (e.getCause() == null ? "" : " cause=" + e.getCause()));
            return;
        }
        String rawHeader = "?";
        try {
            var node = new tools.jackson.databind.ObjectMapper().readTree(raw[0]);
            rawHeader = String.valueOf(node.get("header"));
        } catch (RuntimeException e) {
            rawHeader = "unparsed";
        }
        DocumentHeader h = r.header();
        DocumentHeader matched = matcher.match(1L, h, photo ? null : doc.text());
        DocumentHeader headerOnly = matcher.match(1L, h, null);
        System.out.println("HDR " + label + " kind=" + doc.kind() + " in " + (System.nanoTime() - t0) / 1_000_000 + " ms rows="
                + r.table().cells().size());
        System.out.println("   raw header=" + rawHeader);
        System.out.println("   kept gstin=" + (h == null ? null : h.gstin()) + " mobile=" + (h == null ? null : h.mobile())
                + " party=" + (h == null ? null : h.party()) + " notes=" + r.notes());
        System.out.println("   supplier match (header+text)=" + (matched == null ? null : matched.supplier())
                + " (header only)=" + (headerOnly == null ? null : headerOnly.supplier()));
    }

    /** A purchase bill printing the seller's GSTIN and mobile at the top and the buyer's in Bill To. */
    static byte[] madeBillPdf() throws Exception {
        try (PDDocument d = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.A4);
            d.addPage(page);
            PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
            PDType1Font plain = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            try (PDPageContentStream c = new PDPageContentStream(d, page)) {
                float y = 790;
                y = line(c, bold, 18, 170, y, "SHREE MAHALAXMI TRADERS", 22);
                y = line(c, plain, 10, 150, y, "22, Sarafa Bazar, Indore (M.P.) 452002", 14);
                y = line(c, plain, 10, 150, y, "Mob: 98260 12345   GSTIN: " + SELLER_GSTIN, 26);
                y = line(c, bold, 13, 250, y, "TAX INVOICE", 24);
                line(c, plain, 10, 360, y, "Invoice No.: SMT/0457", 0);
                y = line(c, bold, 10, 50, y, "Buyer (Bill to):", 14);
                line(c, plain, 10, 360, y, "Dated: 05-Nov-2026", 0);
                y = line(c, plain, 10, 50, y, "GUPTA HARDWARE", 14);
                y = line(c, plain, 10, 50, y, "Station Road, Dewas", 14);
                y = line(c, plain, 10, 50, y, "Mobile: 94250 98765", 14);
                y = line(c, plain, 10, 50, y, "GSTIN/UIN: " + BUYER_GSTIN, 28);
                String[][] rows = {
                        {"Sl", "Description of Goods", "Qty", "Rate", "Amount"},
                        {"1", "ASHIRVAD CPVC PIPE 1 INCH", "40 NOS", "412.00", "16,480.00"},
                        {"2", "ASHIRVAD CPVC ELBOW 1 INCH", "150 NOS", "21.50", "3,225.00"},
                        {"3", "ASHIRVAD SOLVENT CEMENT 237 ML", "24 NOS", "185.00", "4,440.00"}};
                for (String[] r : rows) {
                    line(c, plain, 10, 50, y, r[0], 0);
                    line(c, plain, 10, 80, y, r[1], 0);
                    line(c, plain, 10, 330, y, r[2], 0);
                    line(c, plain, 10, 410, y, r[3], 0);
                    y = line(c, plain, 10, 480, y, r[4], 18);
                }
                y -= 6;
                y = line(c, plain, 10, 330, y, "Sub Total        24,145.00", 16);
                y = line(c, plain, 10, 330, y, "CGST @ 9%         2,173.05", 16);
                y = line(c, plain, 10, 330, y, "SGST @ 9%         2,173.05", 16);
                y = line(c, plain, 10, 330, y, "Round Off           (-)0.10", 16);
                y = line(c, bold, 11, 330, y, "Grand Total    Rs. 28,491.00", 30);
                line(c, plain, 10, 330, y, "For SHREE MAHALAXMI TRADERS", 0);
            }
            d.save(out);
            return out.toByteArray();
        }
    }

    private static float line(PDPageContentStream c, PDType1Font font, float size, float x, float y, String s, float down)
            throws Exception {
        c.beginText();
        c.setFont(font, size);
        c.newLineAtOffset(x, y);
        c.showText(s);
        c.endText();
        return y - down;
    }

    static byte[] toJpeg(byte[] pdf) throws Exception {
        try (PDDocument d = org.apache.pdfbox.Loader.loadPDF(pdf); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            ImageIO.write(new PDFRenderer(d).renderImageWithDPI(0, 150), "jpg", out);
            return out.toByteArray();
        }
    }

    /** GSTN's check character on the first 14 (as RowValues.checkCharacter). */
    static String withCheck(String first14) {
        String chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
        int sum = 0;
        for (int i = 0; i < first14.length(); i++) {
            int v = chars.indexOf(first14.charAt(i)) * (i % 2 == 0 ? 1 : 2);
            sum += v / 36 + v % 36;
        }
        return first14 + chars.charAt((36 - sum % 36) % 36);
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
