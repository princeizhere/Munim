package com.server.astra;

import tools.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * AS-18: WhatsAppService reads bill.getItems() (lazy) outside any transaction, with
 * open-in-view off (application.properties) and findByIdAndShopId not fetching the items.
 * <p>
 * Correct behaviour: both share endpoints answer 200 with the bill's lines.
 */
class Astra18WhatsAppShareTest extends AstraTestBase {

    @Test
    void sharingAnExistingBillOnWhatsAppWorks() throws Exception {
        long product = product(firmA, "Parle G", new BigDecimal("10"), 100);
        var customer = newCustomer(firmA, "WA Cust");
        JsonNode bill = dueBill(firmA, customer.getId(), product, 3);
        long billId = bill.path("id").asLong();

        MvcResult text = call(owner, firmA, get("/api/v1/bills/" + billId + "/share-text"));
        MvcResult send = call(owner, firmA, post("/api/v1/bills/" + billId + "/whatsapp/send"), Map.of("phone", "9876543210"));

        log("AS-18", "GET  /bills/" + billId + "/share-text     -> HTTP " + status(text) + " " + text.getResponse().getContentAsString());
        log("AS-18", "POST /bills/" + billId + "/whatsapp/send  -> HTTP " + status(send) + " " + send.getResponse().getContentAsString());
        if (text.getResolvedException() != null) log("AS-18", "exception: " + text.getResolvedException());

        assertThat(status(text)).as("share-text").isEqualTo(200);
        assertThat(body(text).path("text").asString()).contains("Parle G");
        assertThat(status(send)).as("whatsapp/send").isEqualTo(200);
        assertThat(body(send).path("url").asString()).startsWith("https://wa.me/919876543210?text=");
    }
}
