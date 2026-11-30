package com.server.smallchecks;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Speed fix (30 Oct 2026): Billing's product search asks for the first matches only. The
 * answer comes by name, and {@code limit} keeps it to that many; without it, the first 50.
 */
class ProductSearchLimitTest extends SmallChecksBase {

    private List<String> names(String query) throws Exception {
        JsonNode list = body(call(owner, firmA, get("/api/v1/products/search" + query)));
        List<String> names = new ArrayList<>();
        list.forEach(p -> names.add(p.path("name").asString()));
        return names;
    }

    @Test
    void search_comesByName_andLimitKeepsTheFirst() throws Exception {
        product(firmA, "Zeera", 10, 5);
        product(firmA, "Atta", 10, 5);
        product(firmA, "Moong", 10, 5);
        // Another firm's product with the same text is never found.
        product(firmB, "Besan", 10, 5);

        List<String> all = names("?q=" + run);
        assertThat(all).hasSize(3);
        assertThat(all.get(0)).startsWith("Atta");
        assertThat(all.get(1)).startsWith("Moong");
        assertThat(all.get(2)).startsWith("Zeera");

        assertThat(names("?q=" + run + "&limit=2")).containsExactly(all.get(0), all.get(1));
        // At most 100, however many are asked for.
        assertThat(names("?q=" + run + "&limit=5000")).isEqualTo(all);
    }
}
