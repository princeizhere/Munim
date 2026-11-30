package com.server.importing.vision;

import com.server.importing.ImportRow;
import com.server.importing.ImportTarget;
import com.server.importing.ReadResponse;
import com.server.importing.ReadResult;
import com.server.security.UserPrincipal;
import com.server.service.UniversalImportService;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The AI text read checked by hand against the dev database and AI_PROVIDER's real model (8 Nov 2026):
 * runs only with TEXT_READ_LIVE=1 and the dev env sourced. Prints what each file gave; saves nothing
 * but the upload and the kept read, which the caller removes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "TEXT_READ_LIVE", matches = "1")
class TextReadLiveCheck {

    @Autowired private UniversalImportService universal;

    @Test
    void readsFiles() throws Exception {
        String sp = System.getenv("TEXT_READ_DIR");
        UserPrincipal owner = new UserPrincipal(Long.parseLong(System.getenv("TEXT_READ_USER")), 1L, "OWNER", true);
        List<org.springframework.security.core.authority.SimpleGrantedAuthority> granted = new java.util.ArrayList<>();
        for (String p : List.of("FIRM_MEMBER", "ROLE_OWNER", "PRODUCTS_MANAGE", "CUSTOMERS_MANAGE", "SUPPLIERS_MANAGE",
                "PURCHASES_MANAGE", "BILLING_CREATE")) granted.add(new org.springframework.security.core.authority.SimpleGrantedAuthority(p));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(owner, null, granted));
        Path csv = Path.of(sp, "products-1000.csv");
        Path xlsx = Path.of(sp, "products-1000.xlsx");
        if (!Files.exists(xlsx)) {
            try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                var sheet = wb.createSheet("Stock");
                List<String> lines = Files.readAllLines(csv);
                for (int i = 0; i < lines.size(); i++) {
                    var row = sheet.createRow(i);
                    String[] c = lines.get(i).split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
                    for (int j = 0; j < c.length; j++) {
                        String v = c[j].replace("\"", "");
                        if (i == 0) v = List.of("Item Name", "UOM", "MRP (Rs)", "Sale Rate", "Stock Qty", "Location").get(j);
                        if (i > 0 && j >= 2 && j <= 4) row.createCell(j).setCellValue(Double.parseDouble(v));
                        else row.createCell(j).setCellValue(v);
                    }
                }
                wb.write(out);
                Files.write(xlsx, out.toByteArray());
            }
        }
        String only = System.getenv().getOrDefault("TEXT_READ_ONLY", "");
        List<Object[]> cases = List.of(
                new Object[]{"/Users/lakshyabagani/Downloads/Sale.pdf", ImportTarget.SUPPLIERS},
                new Object[]{"/Users/lakshyabagani/Downloads/Sale.pdf", ImportTarget.PRODUCTS},
                new Object[]{"/Users/lakshyabagani/Downloads/Sale.pdf", ImportTarget.PURCHASE_LINES},
                new Object[]{"/Users/lakshyabagani/Downloads/Sale.pdf", ImportTarget.SALE_LINES},
                new Object[]{"/Users/lakshyabagani/Downloads/Sales_DDS_2289_2026-27.pdf", ImportTarget.PURCHASE_LINES},
                new Object[]{"/Users/lakshyabagani/Downloads/Sales_DDS_2289_2026-27.pdf", ImportTarget.PRODUCTS},
                new Object[]{sp + "/parties.csv", ImportTarget.CUSTOMERS},
                new Object[]{sp + "/dues.csv", ImportTarget.DUES},
                new Object[]{csv.toString(), ImportTarget.PRODUCTS},
                new Object[]{xlsx.toString(), ImportTarget.PRODUCTS});
        for (Object[] c : cases) {
            String path = (String) c[0];
            ImportTarget target = (ImportTarget) c[1];
            if (!only.isEmpty() && !only.contains(Path.of(path).getFileName() + ":" + target)) continue;
            byte[] bytes = Files.readAllBytes(Path.of(path));
            String type = path.endsWith(".pdf") ? "application/pdf" : path.endsWith(".csv") ? "text/csv"
                    : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            long t0 = System.nanoTime();
            ReadResult r;
            try {
                ReadResponse res = universal.read(owner, target, new MockMultipartFile("file", Path.of(path).getFileName().toString(), type, bytes), null);
                r = res.preview();
            } catch (RuntimeException e) {
                System.out.println("LIVE " + Path.of(path).getFileName() + " " + target + " FAILED: " + e);
                continue;
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            Map<ImportRow.Status, Long> st = r.rows().stream().collect(Collectors.groupingBy(ImportRow::status, Collectors.counting()));
            System.out.println("LIVE " + Path.of(path).getFileName() + " " + target + " in " + ms + " ms: source=" + r.mapping().source()
                    + " docKind=" + r.docKind() + " suggested=" + r.suggestedTarget() + " rows=" + r.rows().size()
                    + " counts=" + r.counts() + " statuses=" + st + " header=" + r.header() + " titles=" + r.titles()
                    + " notes=" + r.notes());
            int shown = 0;
            for (ImportRow row : r.rows()) {
                boolean check = !row.notes().isEmpty();
                if (shown < 15 || (check && shown < 25)) {
                    System.out.println("   " + row.status() + " " + row.values() + (row.notes().isEmpty() ? "" : " notes=" + row.notes()));
                    shown++;
                }
            }
        }
    }
}
