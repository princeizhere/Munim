package com.server.importing.vision;

import com.server.ai.AiUsage;
import com.server.ai.OpenAiClient;
import com.server.ai.OpenAiTextModel;
import com.server.ai.SarvamTextModel;
import com.server.ai.TextModel;
import com.server.ai.VisionModel;
import com.server.importing.ImportTarget;
import com.server.importing.RawDocument;
import com.server.importing.VisionRead;
import com.server.importing.read.UniversalFileReader;
import com.server.repository.AiReadRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Not a test: the AI text read of the sample import files on AI_PROVIDER's real import model, with
 * nothing kept (no database). Runs only with IMPORT_FIXES_LIVE=1 and the dev env sourced; prints
 * each read's header and rows. IMPORT_FIXES_ONLY=file:TARGET,... reads just those.
 */
@EnabledIfEnvironmentVariable(named = "IMPORT_FIXES_LIVE", matches = "1")
class ImportFixesLiveCheck {

    static final List<String[]> CASES = List.of(
            new String[]{"tally-invoice-dds-2289.pdf", "PRODUCTS"},
            new String[]{"tally-invoice-dds-2289.pdf", "PURCHASE_LINES"},
            new String[]{"customers-blank-city.pdf", "CUSTOMERS"},
            new String[]{"multi-sheet-parties.xlsx", "CUSTOMERS"},
            new String[]{"parties-really-xlsx.csv", "SUPPLIERS"},
            new String[]{"utf16-parties.tsv", "CUSTOMERS"},
            new String[]{"windows-1252-semicolon.csv", "SUPPLIERS"},
            new String[]{"windows-1252-semicolon.csv", "CUSTOMERS"},
            new String[]{"parties-address2-group-drcr.csv", "CUSTOMERS"},
            new String[]{"parties-address2-group-drcr.csv", "SUPPLIERS"},
            new String[]{"ledger-debit-credit.csv", "CUSTOMERS"},
            new String[]{"grouped-under-headings.csv", "SUPPLIERS"},
            // Spreadsheets with blank cells, now sent with them (TextChunks.line).
            new String[]{"busy-stock-status.xlsx", "PRODUCTS"},
            new String[]{"numbers-as-text-and-dates.xlsx", "PRODUCTS"},
            new String[]{"hindi-headings-bom.csv", "PRODUCTS"});

    /** Party lists with the columns an AI read now fills (Address 2, Group, Dr/Cr, Debit and Credit), kept here as text. */
    static final java.util.Map<String, String> INLINE = java.util.Map.of(
            "parties-address2-group-drcr.csv", """
                    Party Name,Address,Address 2,City,Under,Closing Balance,Dr/Cr
                    Sharma Kirana Store,12 MG Road,Near Clock Tower,Indore,Sundry Debtors,4500.00,Dr
                    Gupta Hardware,5 Station Road,Opp. Bus Stand,Dewas,Sundry Creditors,12250.00,Cr
                    Verma Traders,8 Freeganj,,Ujjain,Sundry Debtors,0.00,
                    HDFC Bank,,,Indore,Bank Accounts,50000.00,Dr
                    """,
            "ledger-debit-credit.csv", """
                    Ledger,Group,Debit,Credit
                    Agarwal Stores,Sundry Debtors,4500.00,
                    Bansal Traders,Sundry Creditors,,1200.00
                    Chouhan Kirana,Sundry Debtors,300.00,
                    """,
            "grouped-under-headings.csv", """
                    Name,Mobile,Balance
                    Sundry Debtors,,
                    Sharma Kirana Store,9876543210,4500.00 Dr
                    Sundry Creditors,,
                    Gupta Hardware,9812345678,12250.00 Cr
                    Mehta Agencies,9822222222,800.00 Cr
                    """);

    @Test
    void read() throws Exception {
        String provider = System.getenv().getOrDefault("AI_PROVIDER", "sarvam");
        TextModel text = "openai".equalsIgnoreCase(provider)
                ? new OpenAiTextModel(new OpenAiClient(System.getenv("OPENAI_API_KEY"), "https://api.openai.com/v1", "none"),
                        env("OPENAI_CHAT_MODEL", "gpt-6-luna"), env("OPENAI_IMPORT_MODEL", "gpt-6-luna"), 12)
                : new SarvamTextModel(System.getenv("SARVAM_API_KEY"), "https://api.sarvam.ai/v1/chat/completions",
                        env("SARVAM_CHAT_MODEL", "sarvam-105b-conversations"), env("SARVAM_IMPORT_MODEL", "sarvam-105b-conversations"), 2);
        AiReadRepository reads = mock(AiReadRepository.class);
        when(reads.findFirstByShopIdAndSha256AndTargetAndPromptVersion(anyLong(), anyString(), any(), anyString()))
                .thenReturn(Optional.empty());
        AiUsage usage = mock(AiUsage.class);
        when(usage.call(any())).thenAnswer(inv -> ((AiUsage.Work<?, ?>) inv.getArgument(0)).run());
        VisionDocuments docs = new VisionDocuments(mock(VisionModel.class), reads, usage, 12000, 5, text, 40, 8, 8000, 5000);
        String only = System.getenv().getOrDefault("IMPORT_FIXES_ONLY", "");
        System.out.println("LIVE provider=" + provider + " model=" + text.importModel());
        for (String[] c : CASES) {
            if (!only.isBlank() && !only.contains(c[0] + ":" + c[1])) continue;
            byte[] bytes = INLINE.containsKey(c[0]) ? INLINE.get(c[0]).getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : new ClassPathResource("imports/universal/" + c[0]).getContentAsByteArray();
            RawDocument doc = new UniversalFileReader().read(bytes, c[0], null);
            ImportTarget target = ImportTarget.valueOf(c[1]);
            long t0 = System.nanoTime();
            VisionRead r;
            try {
                r = docs.readText(doc, target, 1L);
            } catch (RuntimeException e) {
                System.out.println("LIVE " + c[0] + " " + target + " FAILED: " + e);
                continue;
            }
            System.out.println("LIVE " + c[0] + " " + target + " kind=" + doc.kind() + " in " + (System.nanoTime() - t0) / 1_000_000
                    + " ms: docKind=" + r.docKind() + " header=" + r.header() + " headings=" + r.headingsSeen() + " notes=" + r.notes());
            System.out.println("   fields=" + r.mapping().columns().stream().map(col -> col.field()).toList());
            for (List<String> row : r.table().cells()) System.out.println("   " + row);
            com.server.importing.RowInterpreter rows = switch (target) {
                case CUSTOMERS, SUPPLIERS -> new com.server.importing.rows.PartyRows();
                case PURCHASE_LINES, SALE_LINES -> new com.server.importing.rows.LineRows();
                default -> new com.server.importing.rows.ProductRows();
            };
            com.server.importing.InterpretedRows in = rows.rows(r.table(), r.mapping());
            System.out.println("   interpreted header=" + in.header() + " notes=" + in.notes());
            for (com.server.importing.ImportRow row : in.rows())
                System.out.println("   ROW " + row.status() + " " + row.values() + " notes=" + row.notes());
            if (target == ImportTarget.PURCHASE_LINES) {
                // The purchase's total as PurchaseService saves it: qty × cost (cost to the paisa), and with each line's bill amount.
                java.math.BigDecimal plain = java.math.BigDecimal.ZERO, billed = java.math.BigDecimal.ZERO;
                for (com.server.importing.ImportRow row : in.rows()) {
                    if (!(row.values().get("cost_price") instanceof java.math.BigDecimal cost)) continue;
                    java.math.BigDecimal qty = (java.math.BigDecimal) row.values().get("qty");
                    java.math.BigDecimal amount = (java.math.BigDecimal) row.values().get("amount");
                    plain = plain.add(com.server.util.Quantities.lineTotal(cost, qty));
                    billed = billed.add(com.server.util.Quantities.billedTotal(cost, qty, amount));
                }
                System.out.println("LIVE purchase total: qty x cost=" + plain + " with bill amounts=" + billed + " header lines total="
                        + (in.header() == null ? null : in.header().linesTotal()));
            }
        }
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }
}
