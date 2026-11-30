package com.server.smallchecks;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Products page, 2 Nov 2026: a company filter where several companies can be picked. The list
 * ({@code GET /products?companies=...}) keeps products of any of them (trimmed, any capitals), with the
 * category, the search and paging; {@code GET /products/companies} lists the firm's companies once each.
 */
class ProductCompanyFilterTest extends SmallChecksBase {

    private long dairy, snacks;

    @BeforeEach
    void catalogue() throws Exception {
        dairy = category(firmA, "Dairy");
        snacks = category(firmA, "Snacks");
        item(firmA, "Amul Butter", "Amul", dairy);
        item(firmA, "Amul Milk", "  amul ", dairy);          // same company, other capitals and spaces
        item(firmA, "Amul Kool Cafe", "AMUL", snacks);
        item(firmA, "Dairy Milk", "Cadbury", snacks);
        item(firmA, "Bournvita", "cadbury", dairy);
        item(firmA, "Bingo Chips", "ITC", snacks);
        item(firmA, "Loose Rice", null, null);                // no company
        item(firmA, "Loose Dal", "   ", null);                // blank company
        // Another firm's products of the same companies are never shown.
        item(firmB, "Amul Cheese", "Amul", null);
        item(firmB, "Parle G", "Parle", null);
    }

    private long category(com.server.model.Shop firm, String name) throws Exception {
        var r = call(owner, firm, post("/api/v1/categories"), Map.of("name", name + " " + run));
        assertStatus(r, 200, 201);
        return body(r).path("id").asLong();
    }

    private long item(com.server.model.Shop firm, String name, String company, Long categoryId) throws Exception {
        Map<String, Object> req = new HashMap<>();
        req.put("name", name + " " + run);
        req.put("sellingPrice", 50);
        req.put("costPrice", 40);
        req.put("stockQuantity", 5);
        if (company != null) req.put("company", company);
        if (categoryId != null) req.put("categoryId", categoryId);
        var r = call(owner, firm, post("/api/v1/products"), req);
        assertStatus(r, 201);
        return body(r).path("id").asLong();
    }

    private JsonNode page(MockHttpServletRequestBuilder req) throws Exception {
        var r = call(owner, firmA, req);
        assertStatus(r, 200);
        return body(r);
    }

    /** Names on the page, without the run suffix. */
    private static List<String> names(JsonNode page) {
        List<String> names = new ArrayList<>();
        page.path("content").forEach(p -> {
            String n = p.path("name").asString();
            names.add(n.substring(0, n.lastIndexOf(' ')));
        });
        return names;
    }

    private List<String> list(String query) throws Exception {
        return names(page(get("/api/v1/products" + query)));
    }

    @Test
    void oneCompany_findsItsProducts_anyCapitalsAndSpaces() throws Exception {
        assertThat(list("?companies=Amul")).containsExactly("Amul Butter", "Amul Kool Cafe", "Amul Milk");
        // The asked-for name is trimmed and compared in any capitals too.
        assertThat(names(page(get("/api/v1/products").param("companies", " aMuL "))))
                .containsExactly("Amul Butter", "Amul Kool Cafe", "Amul Milk");
        assertThat(list("?companies=Nestle")).isEmpty();
        // Only blanks asked for: no company filter at all.
        assertThat(page(get("/api/v1/products").param("companies", " ")).path("totalElements").asLong()).isEqualTo(8);
    }

    @Test
    void severalCompanies_commaSeparatedOrRepeated() throws Exception {
        List<String> expected = List.of("Bingo Chips", "Bournvita", "Dairy Milk");
        assertThat(list("?companies=Cadbury,ITC")).containsExactlyElementsOf(expected);
        assertThat(names(page(get("/api/v1/products").param("companies", "cadbury", "itc"))))
                .containsExactlyElementsOf(expected);
        assertThat(list("?companies=Amul,Cadbury,ITC")).hasSize(6);
    }

    @Test
    void companyWithAComma_sentRepeated_isOneCompany() throws Exception {
        item(firmA, "Surf Excel", "Hindustan Unilever, Ltd", null);
        // Sent twice (as the page does for one picked company), the name isn't split at its comma.
        assertThat(names(page(get("/api/v1/products")
                .param("companies", "Hindustan Unilever, Ltd", "Hindustan Unilever, Ltd"))))
                .containsExactly("Surf Excel");
    }

    @Test
    void combinesWithCategoryAndSearch() throws Exception {
        assertThat(list("?companies=Amul&categoryId=" + dairy)).containsExactly("Amul Butter", "Amul Milk");
        assertThat(list("?companies=Amul,Cadbury&categoryId=" + snacks)).containsExactly("Amul Kool Cafe", "Dairy Milk");
        assertThat(list("?companies=Amul,Cadbury&q=milk")).containsExactly("Amul Milk", "Dairy Milk");
        assertThat(list("?companies=Amul,Cadbury&q=milk&categoryId=" + snacks)).containsExactly("Dairy Milk");
        // The search also finds by category name, as without companies (Bournvita is in Dairy).
        assertThat(list("?companies=Cadbury&q=dairy")).containsExactly("Bournvita", "Dairy Milk");
        // A lookup by id ignores the company filter.
        long id = page(get("/api/v1/products?companies=ITC")).path("content").get(0).path("id").asLong();
        assertThat(list("?ids=" + id + "&companies=Amul")).containsExactly("Bingo Chips");
    }

    @Test
    void paging_countsOnlyTheCompaniesProducts() throws Exception {
        JsonNode first = page(get("/api/v1/products?companies=Amul,Cadbury&size=2&page=0"));
        assertThat(first.path("totalElements").asLong()).isEqualTo(5);
        assertThat(first.path("totalPages").asInt()).isEqualTo(3);
        List<String> all = new ArrayList<>(names(first));
        all.addAll(list("?companies=Amul,Cadbury&size=2&page=1"));
        all.addAll(list("?companies=Amul,Cadbury&size=2&page=2"));
        assertThat(all).containsExactly("Amul Butter", "Amul Kool Cafe", "Amul Milk", "Bournvita", "Dairy Milk");
    }

    @Test
    void anotherFirmsProducts_neverShown() throws Exception {
        assertThat(list("?companies=Parle")).isEmpty();
        assertThat(list("?companies=Amul")).doesNotContain("Amul Cheese");
        JsonNode b = body(call(owner, firmB, get("/api/v1/products?companies=Amul")));
        assertThat(names(b)).containsExactly("Amul Cheese");
    }

    @Test
    void companies_distinctSortedNoBlanks_firmScoped() throws Exception {
        // A deleted product's company is left out too.
        long gone = item(firmA, "Old Soap", "Zebra Soaps", null);
        assertStatus(call(owner, firmA, delete("/api/v1/products/" + gone)), 204);
        // "Amul" is how most of its products spell it; Cadbury/cadbury tie, and capitals come first.
        item(firmA, "Amul Ghee", "Amul", dairy);

        var r = call(owner, firmA, get("/api/v1/products/companies"));
        assertStatus(r, 200);
        List<String> names = new ArrayList<>();
        body(r).forEach(n -> names.add(n.asString()));
        assertThat(names).containsExactly("Amul", "Cadbury", "ITC");

        var b = call(owner, firmB, get("/api/v1/products/companies"));
        List<String> namesB = new ArrayList<>();
        body(b).forEach(n -> namesB.add(n.asString()));
        assertThat(namesB).containsExactly("Amul", "Parle");
    }

    @Test
    void companies_sameRolesAsTheList() throws Exception {
        // The cashier sees products, so sees the companies too.
        assertStatus(call(cashier, firmA, get("/api/v1/products")), 200);
        assertStatus(call(cashier, firmA, get("/api/v1/products/companies")), 200);
    }
}
