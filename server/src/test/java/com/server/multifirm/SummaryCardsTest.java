package com.server.multifirm;

import tools.jackson.databind.JsonNode;
import com.server.model.Customer;
import com.server.model.Product;
import com.server.model.Supplier;
import com.server.repository.ProductRepository;
import com.server.repository.SupplierRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A summary card the owner changed on 31 Oct 2026: Bills "Avg. settlement" is over bills made in
 * the last 4 months only, not all time.
 */
class SummaryCardsTest extends MultiFirmTestBase {

    @Autowired private ProductRepository products;
    @Autowired private SupplierRepository suppliers;

    private static void assertStatus(MvcResult r, int expected) throws Exception {
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(expected);
    }

    private Product product(String name, long price) {
        return products.save(Product.builder().name(name + " " + run).shop(firmA)
                .sellingPrice(BigDecimal.valueOf(price)).costPrice(BigDecimal.valueOf(price - 1))
                .stockQuantity(BigDecimal.valueOf(1000)).unit("PC").build());
    }

    /** A bill in firm A as its owner, for one of {@code p} at 100; returns its id. */
    private long bill(Product p, long paid) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("customerId", customerA.getId());
        body.put("items", List.of(Map.of("productId", p.getId(), "quantity", 1)));
        body.put("paidAmount", paid);
        if (paid > 0) body.put("paymentMode", "CASH");
        MvcResult r = call(owner, firmA, post("/api/v1/bills"), body);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    /** Made {@code daysAgo} days ago, and its payments made {@code paidAfter} days after that. */
    private void dated(long billId, int daysAgo, int paidAfter) {
        jdbc.update("UPDATE bills SET created_at = now() - make_interval(days => ?) WHERE id = ?", daysAgo, billId);
        jdbc.update("UPDATE payments p SET paid_at = b.created_at + make_interval(days => ?) FROM bills b"
                + " WHERE b.id = p.bill_id AND p.bill_id = ?", paidAfter, billId);
    }

    private BigDecimal avgSettlement() throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/bills/summary"));
        assertStatus(r, 200);
        return body(r).path("avgSettlementDays").decimalValue();
    }

    @Test
    void avgSettlement_readsBillsFromTheLast4MonthsOnly() throws Exception {
        Product p = product("Atta", 100);
        // Paid in full: 10 days after it was made, 12 days ago.
        dated(bill(p, 100), 12, 10);
        // Paid in full, 100 days after it was made 150 days ago: older than 4 months, so left out.
        dated(bill(p, 100), 150, 100);
        assertThat(avgSettlement()).isEqualByComparingTo("10.0");

        // Made 90 days ago and paid 20 days later: inside the 4 months, so (10 + 20) / 2.
        dated(bill(p, 100), 90, 20);
        // Still owing: no settlement to count, whatever its date.
        dated(bill(p, 40), 30, 5);
        assertThat(avgSettlement()).isEqualByComparingTo("15.0");
    }
}
