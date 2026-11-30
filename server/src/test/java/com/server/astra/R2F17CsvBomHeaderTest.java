package com.server.astra;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.SoftAssertions.assertSoftly;

/**
 * R2-17: CsvParserService.readAllRows (lines 138-154) reads with InputStreamReader(UTF-8), which
 * keeps a leading byte-order mark as U+FEFF; headerIndex (line 196) only trim()s, which doesn't
 * remove it, so the first header is "﻿name" and the 'name' column isn't found.
 * <p>
 * Input: what Excel's "CSV UTF-8" save writes, EF BB BF then the sheet.
 * Correct behaviour: the BOM file parses like the same file without it.
 */
class R2F17CsvBomHeaderTest extends R2TestBase {

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static byte[] withBom(String text) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BOM);
        out.write(text.getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    @Test
    void anExcelUtf8CsvWithAByteOrderMarkIsRead() throws Exception {
        String customers = "name,phone,city\r\nRamesh Traders,9876543210,Indore\r\n";
        String products = "name,quantity,price,mrp\r\nRice,12,100,120\r\n";

        MvcResult cust = listImport(owner, firmA, "CUSTOMERS", "customers.csv", "text/csv", withBom(customers));
        r2(17, "the customers import (BOM file) -> HTTP " + status(cust) + " " + cust.getResponse().getContentAsString());
        MvcResult prod = listImport(owner, firmA, "PRODUCTS", "products.csv", "text/csv", withBom(products));
        r2(17, "the products import (BOM file) -> HTTP " + status(prod) + " " + prod.getResponse().getContentAsString());

        assertSoftly(s -> {
            s.assertThat(status(cust)).as("customer import of a BOM file").isEqualTo(201);
            s.assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM customers WHERE shop_id = ? AND name = 'Ramesh Traders'"
                    + " AND phone = '9876543210'", Integer.class, firmA.getId())).as("customer read with its first column").isEqualTo(1);
            s.assertThat(status(prod)).as("product import of a BOM file").isEqualTo(201);
            s.assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM products WHERE shop_id = ? AND name = 'Rice'",
                    Integer.class, firmA.getId())).as("product read with its first column").isEqualTo(1);
        });
    }
}
