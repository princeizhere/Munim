package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A supplier's companies (owner, 22 Nov 2026): worked out from what was bought from them and the products
 * linked to them, names only, the most bought first, then the typed Company; one row per supplier.
 * The Suppliers list can be searched and filtered by them.
 */
class SupplierCompaniesTest extends AstraTestBase {

    private long product(String name, String company) throws Exception {
        return product(firmA, name, 10, 0, Map.of("company", company, "mrp", 20));
    }

    /** A purchase from {@code supplier}: each line [productId, quantity, cost]. */
    private long buy(long supplier, long[]... lines) throws Exception {
        List<Map<String, Object>> items = new ArrayList<>();
        for (long[] l : lines) items.add(Map.of("productId", l[0], "quantity", l[1], "costPrice", l[2], "mrp", l[2] * 2 + 1));
        Map<String, Object> req = new HashMap<>();
        req.put("supplierId", supplier);
        req.put("items", items);
        req.put("paidAmount", 0);
        MvcResult r = call(owner, firmA, post("/api/v1/purchases"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    /** supplierId → its companies, for the list as asked (firm A, the owner). */
    private Map<Long, List<String>> list(String query) throws Exception {
        MvcResult r = call(owner, firmA, get("/api/v1/suppliers?size=100" + query));
        assertStatus(r, 200);
        Map<Long, List<String>> out = new HashMap<>();
        for (JsonNode s : body(r).path("content")) {
            List<String> names = new ArrayList<>();
            s.path("companies").forEach(c -> names.add(c.asText()));
            out.put(s.path("id").asLong(), names);
        }
        return out;
    }

    @Test
    void eachSupplierShowsTheCompaniesBoughtFromThemOnceMostBoughtFirst() throws Exception {
        long maggi = product("Maggi", "Nestlé");
        long munch = product("Munch", "Nestlé");
        long kitkat = product("Kit Kat", "NESTLÉ ");
        long classic = product("Classic", "ITC");
        long parle = product("Parle-G", "Parle");
        long dabur = product("Honey", "Dabur"); // never bought from or linked to a supplier

        long sharma = supplier(firmA, "Sharma Traders");
        long gupta = supplier(firmA, "Gupta Agency");
        long old = supplier(firmA, "Old Supplier");
        MvcResult typed = call(owner, firmA, post("/api/v1/suppliers"), Map.of("name", "Verma " + run, "company", "HUL"));
        assertThat(status(typed)).isIn(200, 201);
        long verma = body(typed).path("id").asLong();

        // Sharma: Nestlé Rs 1,300 (three products, two spellings), ITC Rs 2,000. Gupta: Parle bought, ITC linked.
        buy(sharma, new long[]{maggi, 10, 100}, new long[]{munch, 1, 50}, new long[]{kitkat, 5, 50}, new long[]{classic, 100, 20});
        buy(gupta, new long[]{parle, 2, 30});
        assertStatus(call(owner, firmA, post("/api/v1/products/" + classic + "/suppliers"), Map.of("supplierIds", List.of(gupta))), 200);
        // Old: its only purchase was cancelled.
        long cancelled = buy(old, new long[]{parle, 1, 30});
        assertStatus(call(owner, firmA, patch("/api/v1/purchases/" + cancelled + "/cancel")), 200);

        Map<Long, List<String>> all = list("");
        assertThat(all.get(sharma)).containsExactly("ITC", "Nestlé");
        assertThat(all.get(gupta)).containsExactly("Parle", "ITC");
        assertThat(all.get(verma)).containsExactly("HUL");
        assertThat(all.get(old)).isEmpty();

        // One supplier's own page says the same.
        MvcResult one = call(owner, firmA, get("/api/v1/suppliers/" + sharma));
        assertStatus(one, 200);
        assertThat(body(one).path("companies").toString()).isEqualTo("[\"ITC\",\"Nestlé\"]");

        // The Company filter, any capitals; a supplier of two companies is still one row.
        assertThat(list("&companies=itc&companies=itc").keySet()).containsExactlyInAnyOrder(sharma, gupta);
        assertThat(list("&companies=NESTLÉ&companies=NESTLÉ").keySet()).containsExactly(sharma);
        assertThat(list("&companies=Nestlé&companies=ITC").keySet()).containsExactlyInAnyOrder(sharma, gupta);
        assertThat(list("&companies=HUL&companies=HUL").keySet()).containsExactly(verma);
        assertThat(list("&companies=Parle&companies=Parle").keySet()).containsExactly(gupta); // not Old: cancelled
        assertThat(list("&companies=Dabur&companies=Dabur")).isEmpty();

        // The search finds a supplier by a company bought from them.
        assertThat(list("&q=nestl").keySet()).containsExactly(sharma);
        assertThat(list("&q=itc").keySet()).containsExactlyInAnyOrder(sharma, gupta);

        // The filter's choices: companies of suppliers only, each once.
        MvcResult choices = call(owner, firmA, get("/api/v1/suppliers/companies"));
        assertStatus(choices, 200);
        assertThat(body(choices).toString()).isEqualTo("[\"HUL\",\"ITC\",\"Nestlé\",\"Parle\"]");
        assertThat(dabur).isPositive();
    }

    @Test
    void anotherFirmsPurchasesNeverShow() throws Exception {
        long mine = supplier(firmA, "Sharma Traders");
        long theirProduct = product(firmB, "Cinthol", 30, 0, Map.of("company", "Godrej", "mrp", 40));
        long theirs = supplier(firmB, "Godrej Agency");
        MvcResult bought = call(owner, firmB, post("/api/v1/purchases"), purchaseBody(theirs, theirProduct, 5, 20));
        assertStatus(bought, 201);

        assertThat(list("").get(mine)).isEmpty();
        assertThat(list("&companies=Godrej&companies=Godrej")).isEmpty();
        MvcResult choices = call(owner, firmA, get("/api/v1/suppliers/companies"));
        assertThat(body(choices).toString()).isEqualTo("[]");
    }

    @Test
    void tooManyCompaniesAreRefusedAndTheChoicesNeedTheSuppliersPermission() throws Exception {
        StringBuilder many = new StringBuilder();
        for (int i = 0; i <= 100; i++) many.append("&companies=C").append(i);
        assertStatus(call(owner, firmA, get("/api/v1/suppliers?size=10" + many)), 400);

        // Whoever may not see suppliers gets neither the list nor its companies.
        int listStatus = status(call(cashier, firmA, get("/api/v1/suppliers")));
        int companiesStatus = status(call(cashier, firmA, get("/api/v1/suppliers/companies")));
        assertThat(companiesStatus).isEqualTo(listStatus);
    }
}
