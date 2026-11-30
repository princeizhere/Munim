package com.server.astra4;

import com.server.model.FirmRole;
import com.server.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * A4-3 (medium): godowns are the Owner's to add ({@code POST /api/v1/warehouses} is Owner-only),
 * but a Manager (who now has PRODUCTS_MANAGE) can import a Tally Master.xml on the Products page
 * whose stock names an unknown GODOWNNAME, and the import adds that godown, even when the product
 * itself is a duplicate and gets skipped.
 * <p>
 * Correct behaviour: a Manager's import never adds a godown: the file is refused or its stock goes
 * to godowns the firm already has. The firm's godown list is unchanged.
 */
class A4F3ManagerGodownImportTest extends A4TestBase {

    private static byte[] master(String product, String godown) {
        return ("<ENVELOPE><BODY><IMPORTDATA><REQUESTDATA><TALLYMESSAGE>"
                + "<STOCKITEM NAME=\"" + product + "\">"
                + "<BATCHALLOCATIONS.LIST><GODOWNNAME>" + godown + "</GODOWNNAME>"
                + "<OPENINGBALANCE>1</OPENINGBALANCE></BATCHALLOCATIONS.LIST>"
                + "</STOCKITEM>"
                + "</TALLYMESSAGE></REQUESTDATA></IMPORTDATA></BODY></ENVELOPE>").getBytes(StandardCharsets.UTF_8);
    }

    private List<Map<String, Object>> godowns() {
        return jdbc.queryForList("SELECT id, name, is_default, active FROM warehouses WHERE shop_id = ? ORDER BY id",
                firmA.getId());
    }

    @Test
    void a4_3_manager_productImport_doesNotAddGodowns() throws Exception {
        User manager = staff("manager", FirmRole.MANAGER);
        String existing = "Existing item " + run;
        product(firmA, existing, 10, 0);
        // The default godown is made on first use (as the app does); make it now so it isn't counted.
        assertStatus(call(owner, firmA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/warehouses")), 200);
        List<Map<String, Object>> before = godowns();
        log("A4-3", "godowns before: " + before);

        // Control: the Manager can't add a godown directly.
        MvcResult direct = call(manager, firmA, post("/api/v1/warehouses"), Map.of("name", "Direct " + run));
        log("A4-3", "manager POST /warehouses -> HTTP " + status(direct));
        assertThat(status(direct)).isEqualTo(403);

        String newGodown = "Manager godown new " + run;
        MvcResult fresh = listImport(manager, firmA, "PRODUCTS", "Master.xml", "text/xml",
                master("Manager product " + run, newGodown));
        log("A4-3", "manager import (new product, godown '" + newGodown + "') -> HTTP " + status(fresh)
                + " " + fresh.getResponse().getContentAsString());

        String dupGodown = "Manager godown dup " + run;
        MvcResult dup = listImport(manager, firmA, "PRODUCTS", "Master.xml", "text/xml",
                master(existing, dupGodown));
        log("A4-3", "manager import (EXISTING product '" + existing + "', godown '" + dupGodown + "') -> HTTP "
                + status(dup) + " " + dup.getResponse().getContentAsString());

        List<Map<String, Object>> after = godowns();
        log("A4-3", "godowns after: " + after);
        log("A4-3", "GET /warehouses as manager: "
                + call(manager, firmA, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/warehouses"))
                        .getResponse().getContentAsString());

        assertThat(after.stream().map(g -> String.valueOf(g.get("name"))).toList())
                .as("a Manager's import must not add godowns")
                .doesNotContain(newGodown, dupGodown);
        assertThat(after).hasSameSizeAs(before);
    }
}
