package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.RawTable;
import com.server.importing.VisionRead;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The AI text read with a stubbed model: chunks, the row-count note and the numbers- and names-from-the-file checks. */
class TextReadTest {

    private final TextModel model = mock(TextModel.class);
    private final AiReadRepository reads = mock(AiReadRepository.class);
    private final AiUsage usage = mock(AiUsage.class);
    private final List<String> sent = Collections.synchronizedList(new ArrayList<>());
    private VisionDocuments vision;

    @BeforeEach
    void setUp() throws Exception {
        when(model.configured()).thenReturn(true);
        when(model.importModel()).thenReturn("stub");
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        vision = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, model, 100, 4, 16000, 5000);
    }

    /** A products CSV of {@code n} rows: Item N, MRP 100+N, Rate 80+N, Qty N. */
    private static RawDocument csv(int n) {
        List<List<String>> cells = new ArrayList<>();
        cells.add(List.of("Item", "M.R.P.", "Rate", "Qty"));
        for (int i = 1; i <= n; i++) cells.add(List.of("Item " + i, "₹ " + (100 + i) + ".00", (80 + i) + "/-", String.valueOf(i)));
        cells.add(List.of("Total", "", "", "999"));
        return new RawDocument("p.csv", "sha" + n, RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("p.csv", cells)), "", List.of(), List.of());
    }

    /** The stub model: each "Item N" line read back, with {@code skip} rows left out and row {@code wrong}'s rate changed. */
    private void answers(int skip, int wrong) throws Exception {
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            String user = inv.getArgument(1);
            sent.add(user);
            Matcher m = Pattern.compile("Item (\\d+) \\| ").matcher(user);
            StringBuilder rows = new StringBuilder();
            List<Integer> found = new ArrayList<>();
            while (m.find()) found.add(Integer.parseInt(m.group(1)));
            for (int k = 0; k < found.size() - (found.contains(150) ? skip : 0); k++) {
                int i = found.get(k);
                if (!rows.isEmpty()) rows.append(',');
                int rate = i == wrong ? 9999 : 80 + i;
                rows.append("{\"name\":\"Item ").append(i).append("\",\"mrp\":").append(100 + i).append(",\"sale_price\":")
                        .append(rate).append(",\"qty\":").append(i).append('}');
            }
            return "{\"rows\":[" + rows + "],\"doc_kind\":\"price_list\",\"headings_seen\":[\"Item\",\"M.R.P.\",\"Rate\",\"Qty\"]}";
        });
    }

    @Test
    void chunksRowsWithTheHeadingsInEachAndJoinsThemInOrder() throws Exception {
        answers(0, -1);
        VisionRead read = vision.readText(csv(250), ImportTarget.PRODUCTS, 1L);

        assertThat(sent).hasSize(3);
        assertThat(sent).allMatch(s -> s.contains("Item | M.R.P. | Rate | Qty"));
        assertThat(read.table().cells()).hasSize(250);
        assertThat(read.table().cells().get(0).get(0)).isEqualTo("Item 1");
        assertThat(read.table().cells().get(249).get(0)).isEqualTo("Item 250");
        assertThat(read.notes()).isEmpty();
        assertThat(read.rowChecks()).isEmpty();
        assertThat(read.mapping().source()).isEqualTo(com.server.importing.ColumnMapping.Source.VISION);
    }

    /**
     * A PDF's text is laid out by column since 22 Nov 2026 (an empty cell stays a gap): a read kept for the
     * same file's older text (cells a tab apart, where a Mfg date was read as the Batch) isn't reused, so a
     * PDF's read is looked up under its own version; a CSV's is unchanged.
     */
    @Test
    void aPdfsTextReadIsLookedUpUnderTheLayoutsVersion() throws Exception {
        answers(0, 0);
        RawDocument pdf = new RawDocument("b.pdf", "shapdf", RawDocument.Format.PDF, RawDocument.Kind.TEXT, 1,
                csv(3).tables(), "Item     M.R.P.     Rate   Qty\nItem 1   ₹ 101.00   81/-   1", List.of(), List.of());
        vision.readText(pdf, ImportTarget.PRODUCTS, 1L);
        vision.readText(csv(3), ImportTarget.PRODUCTS, 1L);
        org.mockito.ArgumentCaptor<String> shas = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> versions = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(reads, org.mockito.Mockito.atLeastOnce())
                .findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), shas.capture(), any(), versions.capture());
        String plain = vision.textVersion(ImportTarget.PRODUCTS);
        for (int i = 0; i < shas.getAllValues().size(); i++) {
            String v = versions.getAllValues().get(i);
            if (shas.getAllValues().get(i).equals("shapdf")) {
                assertThat(v).isNotEqualTo(plain).hasSizeLessThanOrEqualTo(40).startsWith(plain.substring(0, plain.indexOf('@') + 1));
            } else {
                assertThat(v).isEqualTo(plain);
            }
        }
        assertThat(shas.getAllValues()).contains("shapdf", "sha3");
    }

    @Test
    void fewerRowsThanTheFileIsNoted() throws Exception {
        answers(2, -1);
        VisionRead read = vision.readText(csv(150), ImportTarget.PRODUCTS, 1L);

        assertThat(read.table().cells()).hasSize(148);
        assertThat(read.notes()).contains("The file has 150 item rows; 148 were read: check the last rows.");
    }

    @Test
    void aNumberNotInTheFileMarksItsRow() throws Exception {
        answers(0, 7);
        VisionRead read = vision.readText(csv(20), ImportTarget.PRODUCTS, 1L);

        assertThat(read.rowChecks()).containsOnlyKeys(6);
        assertThat(read.rowChecks().get(6)).containsExactly("Rs. 9999 isn't in the file: check it");
    }

    @Test
    void numbersAreFoundWithRupeesCommasAndTrailingZeros() {
        var inFile = TextChunks.numbers("Rate ₹1,222.00 | 60.40 | 105/- | 1,22,000");
        assertThat(inFile).contains("1222", "60.4", "105", "122000");
        assertThat(TextChunks.missing(Map.of("mrp", "150.40", "qty", "30"), List.of("qty", "mrp"), "cost_price",
                TextChunks.numbers("30 PC 150.40"))).isEmpty();
        // A cost worked out as amount ÷ qty is allowed.
        assertThat(TextChunks.missing(Map.of("cost_price", "52.5", "qty", "30"), List.of("cost_price"), "cost_price",
                TextChunks.numbers("30 PC 1,575.00"))).isEmpty();
        assertThat(TextChunks.missing(Map.of("qty", "31"), List.of("qty"), "cost_price", TextChunks.numbers("30 PC")))
                .containsExactly("31 isn't in the file: check it");
    }

    @Test
    void totalsAndHeadingsAreNotItemRows() {
        assertThat(TextChunks.dataRow(List.of("Item", "Qty"))).isFalse();
        assertThat(TextChunks.dataRow(List.of("Grand Total", "1,500.00"))).isFalse();
        assertThat(TextChunks.dataRow(List.of("Parle G 100g", "₹ 10.00"))).isTrue();
    }

    /** A supplier's bill as a CSV: the seller on top, the buyer after "Bill To", one item line. */
    private static RawDocument bill() {
        List<List<String>> cells = new ArrayList<>();
        cells.add(List.of("SHREE GANESH TRADERS", "", ""));
        cells.add(List.of("Bill To: M/s Giriraj Kirana Store", "", ""));
        cells.add(List.of("Item", "Qty", "Rate"));
        cells.add(List.of("Sugar 1kg", "10", "40"));
        return new RawDocument("b.csv", "shabill", RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("b.csv", cells)), "", List.of(), List.of());
    }

    private void billAnswer(String party, String role) throws Exception {
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            sent.add(inv.getArgument(1));
            return role == null
                    ? "{\"rows\":[{\"name\":\"Sugar 1kg\",\"qty\":10,\"rate\":40,\"amount\":400}],\"doc_kind\":\"invoice\","
                      + "\"header\":{\"party\":\"" + party + "\",\"invoice_number\":\"7\"}}"
                    : "{\"rows\":[{\"name\":\"" + party + "\",\"role\":\"" + role + "\"}],\"doc_kind\":\"invoice\"}";
        });
    }

    @Test
    void theBuyerGivenAsTheSupplierIsLeftOutWithANote() throws Exception {
        billAnswer("Giriraj Kirana Store", null);
        VisionRead read = vision.readText(bill(), ImportTarget.PURCHASE_LINES, 1L);

        assertThat(sent.get(0)).contains("Bill To: M/s Giriraj Kirana Store");
        assertThat(read.header().party()).isNull();
        assertThat(read.table().titles()).noneMatch(t -> t.startsWith("Supplier:"));
        assertThat(read.notes()).contains(VisionDocuments.SUPPLIER_UNCLEAR);
        assertThat(read.table().cells()).hasSize(1);
    }

    @Test
    void theSellerOnTopIsKeptAsTheSupplier() throws Exception {
        billAnswer("SHREE GANESH TRADERS", null);
        VisionRead read = vision.readText(bill(), ImportTarget.PURCHASE_LINES, 1L);

        assertThat(read.header().party()).isEqualTo("SHREE GANESH TRADERS");
        assertThat(read.notes()).doesNotContain(VisionDocuments.SUPPLIER_UNCLEAR);
    }

    @Test
    void onSuppliersTheBuyerAsSellerLineIsLeftOut() throws Exception {
        billAnswer("M/s Giriraj Kirana Store", "seller");
        VisionRead read = vision.readText(bill(), ImportTarget.SUPPLIERS, 1L);

        assertThat(read.table().cells()).isEmpty();
        assertThat(read.notes()).contains(VisionDocuments.SUPPLIER_UNCLEAR);
    }

    @Test
    void buyerNamesAreFoundAfterTheirLabels() {
        assertThat(TextChunks.buyerNames("ABC TRADERS\nTax Invoice\nBill To: XYZ Stores | GSTIN 08AAA")).containsExactly("XYZ Stores");
        assertThat(TextChunks.buyerNames("ABC TRADERS\nBuyer (Bill to)\nXYZ Stores\nJaipur")).contains("XYZ Stores");
        assertThat(TextChunks.buyerNames("पार्टी: श्याम किराना\nfor ABC TRADERS")).containsExactly("श्याम किराना");
        assertThat(TextChunks.buyerNames("M/s ABC TRADERS\nConsignee: XYZ Stores")).containsExactly("XYZ Stores");
        assertThat(TextChunks.buyerNames("ABC TRADERS\nThirdparty goods")).isEmpty();
        assertThat(TextChunks.buyerNames("DDS | Invoice No. | Dated\nBuyer (Bill to) | DDS/2289/2026-27 | 30-Sep-26\n"
                + "Delivery Note\nSANDEEP H/W SONSAR")).contains("SANDEEP H/W SONSAR").doesNotContain("DDS");
        assertThat(TextChunks.buyerNames("INVOICE\nDDS\tInvoice No.\tDated\nBuyer (Bill to)\tDDS/2289/2026-27\t30-Sep-26\n"
                + "Delivery Note\nSANDEEP H/W SONSAR\nSONSAR\tDispatch Doc No.")).contains("SANDEEP H/W SONSAR").doesNotContain("DDS");
        assertThat(TextChunks.buyerNames("Consignee (Ship to): Gupta Store, Godown 2")).containsExactly("Gupta Store, Godown 2");
        assertThat(TextChunks.buyerNames("Billed To | | MAA DURGA DISTRIBUTORS\nOm Sai Kirana | | Ajmer"))
                .contains("Om Sai Kirana").doesNotContain("MAA DURGA DISTRIBUTORS");
        assertThat(TextChunks.isBuyer("M/s. XYZ Stores", List.of("XYZ Stores"))).isTrue();
        assertThat(TextChunks.isBuyer("XYZ Stores Jaipur", List.of("XYZ Stores"))).isTrue();
        assertThat(TextChunks.isBuyer("ABC TRADERS", List.of("XYZ Stores"))).isFalse();
    }

    @Test
    void aRateThatIsTheMrpLessTheDiscountIsNotACheck() {
        java.util.Set<String> inText = TextChunks.numbers("Item | MRP | Disc % | Qty\nSoap | 100 | 12.5 | 4");
        assertThat(TextChunks.missing(Map.of("mrp", "100", "rate", "87.50", "qty", "4"), List.of("qty", "rate", "mrp"),
                "rate", inText)).isEmpty();
        assertThat(TextChunks.missing(Map.of("mrp", "100", "rate", "86", "qty", "4"), List.of("qty", "rate", "mrp"),
                "rate", inText)).containsExactly("Rs. 86 isn't in the file: check it");
    }

    /** A bill's lines as a CSV, the stub model giving back {@code names} with each line's own qty, rate and amount. */
    private VisionRead billRead(List<String> lines, List<String> names) throws Exception {
        List<List<String>> cells = new ArrayList<>();
        cells.add(List.of("Item", "Qty", "Rate", "Amount"));
        for (int i = 0; i < lines.size(); i++) cells.add(List.of(lines.get(i), String.valueOf(10 + i), "50", String.valueOf((10 + i) * 50)));
        RawDocument doc = new RawDocument("n.csv", "shanames" + names.hashCode(), RawDocument.Format.CSV, RawDocument.Kind.TEXT, 1,
                List.of(RawTable.of("n.csv", cells)), "", List.of(), List.of());
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            StringBuilder rows = new StringBuilder();
            for (int i = 0; i < names.size(); i++) {
                if (!rows.isEmpty()) rows.append(',');
                rows.append("{\"product\":\"").append(names.get(i)).append("\",\"quantity\":").append(10 + i)
                        .append(",\"price\":50,\"amount\":").append((10 + i) * 50).append('}');
            }
            return "{\"rows\":[" + rows + "],\"doc_kind\":\"invoice\"}";
        });
        return vision.readText(doc, ImportTarget.PURCHASE_LINES, 1L);
    }

    private static final List<String> PLASTO = List.of("PLASTO PVC ELBOW 110MM", "PLASTO PVC TEE 110MM",
            "PLASTO SWR NANHI TRAP 110X75MM", "PLASTO PVC ELBOW 75MM");

    @Test
    void aNameMisreadByOneLetterMarksItsRow() throws Exception {
        VisionRead read = billRead(PLASTO, List.of("PLASTO PVC ELBOW 11OMM", "PLASTO PVC TEE 110MM",
                "PLASTO SWR NANHI TRAP 110X75MM", "PLASTO PVC ELBOW 75MM"));

        assertThat(read.table().cells()).hasSize(4);
        assertThat(read.rowChecks()).containsOnlyKeys(0);
        assertThat(read.rowChecks().get(0)).containsExactly(TextChunks.NAME_NOT_IN_FILE);
        assertThat(TextChunks.NAME_NOT_IN_FILE).isEqualTo("This name isn't in the file as written: check it");
    }

    @Test
    void theNameAsWrittenIsNotACheck() throws Exception {
        assertThat(billRead(PLASTO, PLASTO).rowChecks()).isEmpty();
    }

    @Test
    void caseSpacesPunctuationAndEntitiesAreNotACheck() throws Exception {
        VisionRead read = billRead(List.of("PLASTO PVC ELBOW 110MM", "Parle-G (48 pc)", "Nuts & Bolts 6mm", "Sugar 1kg"),
                List.of("plasto  pvc Elbow 110 MM", "PARLE G 48PC", "Nuts &amp; Bolts 6 mm", "Sugar 1 kg."));

        assertThat(read.rowChecks()).isEmpty();
    }

    @Test
    void aNameJoinedOrWithItsPackSizeLeftOutIsNotACheck() {
        String text = "Item | Qty | Rate\nPLASTO PVC ELBOW\n110MM | 10 | 50\nSugar 1kg | 5 | 40";
        assertThat(TextChunks.misnamed(List.of("PLASTO PVC ELBOW 110MM", "Sugar"), text)).isEmpty();
        assertThat(TextChunks.misnamed(List.of("PLASTO PVC ELBOW 11OMM", "Sugar"), text)).containsExactly(0);
    }

    @Test
    void aHindiChunkIsNotCheckedForItsEnglishLetterNames() {
        String text = "नाम | मात्रा | दर\nटाटा नमक 1 किलो | 25 | 20\nचीनी | 10 | 42";
        assertThat(TextChunks.misnamed(List.of("Tata namak 1 kilo", "cheeni"), text)).isEmpty();
    }

    @Test
    void anotherLinesNameWithThatLinesOwnNameMissingIsACheck() throws Exception {
        // Row 2 has row 3's name, and "PLASTO PVC TEE 110MM" is nowhere in the read.
        VisionRead read = billRead(PLASTO, List.of("PLASTO PVC ELBOW 110MM", "PLASTO SWR NANHI TRAP 110X75MM",
                "PLASTO SWR NANHI TRAP 110X75MM", "PLASTO PVC ELBOW 75MM"));
        assertThat(read.rowChecks()).containsOnlyKeys(1);
        assertThat(read.rowChecks().get(1)).containsExactly(TextChunks.NAME_NOT_IN_FILE);

        // Row 3 has row 2's name: the second one is marked.
        String text = "Item | Qty\nAlpha soap | 1\nBeta oil | 2\nGamma rice | 3\nDelta salt | 4";
        assertThat(TextChunks.misnamed(List.of("Alpha soap", "Beta oil", "Beta oil", "Delta salt"), text)).containsExactly(2);
        // The same name on two lines of the file, read twice, is fine.
        assertThat(TextChunks.misnamed(List.of("Alpha soap", "Beta oil", "Beta oil"),
                "Item | Qty\nAlpha soap | 1\nBeta oil | 2\nBeta oil | 3")).isEmpty();
    }

    @Test
    void tooManyRequestsIsTriedAgainAfterAShortWait() throws Exception {
        vision.busyBackoffMs = new long[]{1, 1};
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any())).thenAnswer(inv -> {
            if (calls.incrementAndGet() <= 2) throw new RuntimeException("Sarvam API returned 429");
            return "{\"rows\":[{\"name\":\"Item 1\",\"mrp\":101,\"sale_price\":81,\"qty\":1}],\"doc_kind\":\"price_list\"}";
        });
        VisionRead read = vision.readText(csv(1), ImportTarget.PRODUCTS, 1L);

        assertThat(calls.get()).isEqualTo(3);
        assertThat(read.table().cells()).hasSize(1);
    }

    @Test
    void tooManyRequestsThreeTimesFailsTheRead() throws Exception {
        vision.busyBackoffMs = new long[]{1, 1};
        when(model.importChat(anyString(), anyString(), anyInt(), any(), any()))
                .thenThrow(new RuntimeException("Sarvam API returned 429"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> vision.readText(csv(1), ImportTarget.PRODUCTS, 1L))
                .isInstanceOf(com.server.importing.ImportFileException.class);
        org.mockito.Mockito.verify(model, org.mockito.Mockito.times(3)).importChat(anyString(), anyString(), anyInt(), any(), any());
    }
}
