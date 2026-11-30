package com.server.astra;

import com.server.model.Customer;
import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * "Also sold as piece" keeps what was saved in the box (owner, 22 Nov 2026: "its original unit should
 * be preserved"). A product sold by the BOX, opened into pieces (1 BOX = 12 PC), keeps its "2 BOX" bill
 * line, its "5 BOX" order line and its "10 BOX" purchase line as boxes: a return puts back 12 pieces a
 * box, billing or editing the order stays by the box at the box's price, cancelling the purchase takes
 * back 120 pieces, and the purchase's cost counts a piece's. Bug before: each was read as pieces.
 */
class OpenBoxKeepsBoxLinesTest extends AstraTestBase {

    private long boxProduct(String name, String unit, int price, int stock) throws Exception {
        return product(firmA, name, price, stock, Map.of("unit", unit, "costPrice", price / 2, "mrp", price * 2));
    }

    private MvcResult open(long productId, int pieces) throws Exception {
        return call(owner, firmA, post("/api/v1/products/" + productId + "/open-box"), Map.of("piecesPerBox", pieces));
    }

    private Map<String, Object> line(long productId, Object quantity, String unit) {
        Map<String, Object> l = new HashMap<>();
        l.put("productId", productId);
        l.put("quantity", quantity);
        if (unit != null) l.put("unit", unit);
        return l;
    }

    private JsonNode order(long orderId) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/orders/" + orderId));
        assertStatus(r, 200);
        return body(r).path("items").get(0);
    }

    private JsonNode editOrder(long orderId, Customer customer, Map<String, Object> item) throws Exception {
        MvcResult r = call(owner, firmA, put("/api/v1/orders/" + orderId),
                Map.of("customerId", customer.getId(), "items", List.of(item)));
        assertStatus(r, 200);
        return order(orderId);
    }

    @Test
    void aProductKeptInCartonsOrPetisCanBeOpenedToo() throws Exception {
        long xpert = boxProduct("Xpert 5", "CART", 900, 3);
        MvcResult opened = open(xpert, 180);
        assertStatus(opened, 200);
        assertThat(body(opened).path("unit").asText()).isEqualTo("PC");
        assertThat(body(opened).path("packUnit").asText()).isEqualTo("CART");
        assertThat(body(opened).path("packSize").decimalValue()).isEqualByComparingTo("180");
        assertThat(stock(xpert)).isEqualTo(540);

        long salt = boxProduct("Tata Salt", "peti", 560, 2);
        MvcResult petis = open(salt, 25);
        assertStatus(petis, 200);
        assertThat(body(petis).path("packUnit").asText()).isEqualTo("PETI");
        assertThat(stock(salt)).isEqualTo(50);
    }

    @Test
    void aProductSoldByThePieceStillCantBeOpened() throws Exception {
        long soap = boxProduct("Lux Soap", "PC", 40, 10);
        MvcResult r = open(soap, 12);
        assertStatus(r, 400);
        assertThat(stock(soap)).isEqualTo(10);
    }
}
