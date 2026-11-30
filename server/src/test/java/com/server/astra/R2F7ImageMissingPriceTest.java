package com.server.astra;

import tools.jackson.databind.JsonNode;
import com.server.service.BillImageParserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * R2-7: BillController.parseImage (lines 140-148) fills a missing or zero price with the matched
 * product's SELLING price, and returns it as an ordinary unitPrice. UpdateInventoryFromBillModal
 * (client, line 163) turns unitPrice into the purchase's costPrice.
 * <p>
 * The image AI is faked: a local OpenAI-compatible endpoint answers with one line, 10 x the product,
 * and no price. The product costs Rs 60 and sells for Rs 100.
 * <p>
 * Correct behaviour: the line comes back with no price (or the response says the price was not read
 * from the photo), so a purchase can't silently be recorded at the selling price.
 */
class R2F7ImageMissingPriceTest extends R2TestBase {

    @Autowired private BillImageParserService imageParserBean;

    @Test
    void aPriceTheModelCouldNotReadIsNotFilledWithTheSellingPrice() throws Exception {
        long rice = product(firmA, "Basmati Rice", 100, 0, Map.of("costPrice", 60));
        List<String> seen = new ArrayList<>();
        String url = fakeChatEndpoint(req -> "[{\"product\":\"Basmati Rice\",\"quantity\":10,\"price\":null}]", seen);

        BillImageParserService target = AopTestUtils.getUltimateTargetObject(imageParserBean);
        Object oldKey = ReflectionTestUtils.getField(target, "apiKey");
        Object oldUrl = ReflectionTestUtils.getField(target, "apiUrl");
        MvcResult r;
        try {
            // Sarvam has no image model today (sarvam.vision.enabled=false); this stands one in.
            ReflectionTestUtils.setField(target, "enabled", true);
            ReflectionTestUtils.setField(target, "apiKey", "r2-test-key");
            ReflectionTestUtils.setField(target, "apiUrl", url);
            r = upload(owner, firmA, "/api/v1/bills/parse-image", "supplier-bill.png", "image/png",
                    new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a});
        } finally {
            ReflectionTestUtils.setField(target, "enabled", false);
            ReflectionTestUtils.setField(target, "apiKey", oldKey);
            ReflectionTestUtils.setField(target, "apiUrl", oldUrl);
        }
        assertStatus(r, 200);
        JsonNode line = body(r).path(0);
        r2(7, "fake vision model answered: [{product: Basmati Rice, quantity: 10, price: null}] (" + seen.size() + " call)");
        r2(7, "parse-image -> HTTP " + status(r) + " " + r.getResponse().getContentAsString());

        // What UpdateInventoryFromBillModal then submits: costPrice = unitPrice (client line 163).
        BigDecimal unitPrice = line.path("unitPrice").isNull() || line.path("unitPrice").isMissingNode()
                ? null : line.path("unitPrice").decimalValue();
        if (unitPrice != null) {
            long supplier = supplier(firmA, "Rice Supplier");
            MvcResult purchase = call(owner, firmA, post("/api/v1/purchases"), Map.of(
                    "supplierId", supplier, "paidAmount", 0,
                    "items", List.of(Map.of("productId", rice, "quantity", line.path("quantity").asInt(), "costPrice", unitPrice))));
            r2(7, "purchase as the modal would send it (costPrice=unitPrice=" + unitPrice + ") -> HTTP " + status(purchase)
                    + " total=" + body(purchase).path("totalAmount") + " supplierDue=" + supplierDue(supplier)
                    + " | at the real cost (Rs 60) it would be 600");
        }
        boolean flagged = line.has("priceSource") || line.has("priceGuessed") || line.has("priceFromCatalogue")
                || line.has("suggestedPrice");
        r2(7, "observed unitPrice=" + unitPrice + " (selling price 100, cost 60), marked as not read from the photo=" + flagged
                + " | expected unitPrice=null or a marked suggestion");

        assertThat(unitPrice == null || flagged)
                .as("a missing price is left unresolved or marked, not returned as the selling price " + unitPrice)
                .isTrue();
    }
}
