package com.server.service;

import com.server.service.SarvamLlmParserService.ParsedItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The bill photo flow (Update Inventory, Add Bill) since the bill schema reads each line's unit,
 * discount and amount (universal import, 3 Nov 2026): the price is now the rate as printed, so a
 * discounted line is priced as paid (amount ÷ qty); lines without a discount are as before.
 */
class BillPhotoDiscountTest {

    private static List<ParsedItem> read(String answer) throws Exception {
        List<ParsedItem> items = SarvamLlmParserService.items(answer);
        BillPhotoReader.netOfDiscount(answer, items);
        return items;
    }

    @Test
    void aDiscountedLineIsPricedAsPaid_otherLinesAsRead() throws Exception {
        List<ParsedItem> items = read("""
                [{"product":"PVC ELBOW 110MM","quantity":60,"unit":"PC","price":105,"discount_percent":50,"amount":3150},
                 {"product":"GATE VALVE 25MM","quantity":8,"unit":"PC","price":480,"discount_percent":null,"amount":3840},
                 {"product":"PVC PIPE 25MM","quantity":40,"unit":"PC","price":182.5,"discount_percent":10,"amount":null},
                 {"product":"Basmati Rice","quantity":2.5,"price":90}]""");
        assertThat(items.get(0).getPrice()).isEqualByComparingTo("52.50");
        assertThat(items.get(1).getPrice()).isEqualByComparingTo("480");
        assertThat(items.get(2).getPrice()).as("no amount: the rate less the discount").isEqualByComparingTo("164.25");
        assertThat(items.get(3).getPrice()).as("an answer in the old shape").isEqualByComparingTo("90");
    }

    @Test
    void absurdNumbersLeaveTheLineAsRead() throws Exception {
        List<ParsedItem> items = read("""
                {"items":[{"product":"X","quantity":2,"unit":null,"price":10,"discount_percent":1e600000000,"amount":5},
                          {"product":"Y","quantity":2,"unit":null,"price":10,"discount_percent":150,"amount":5}]}""");
        assertThat(items.get(0).getPrice()).isEqualByComparingTo("10");
        assertThat(items.get(1).getPrice()).as("not a discount below 100%").isEqualByComparingTo("10");
    }
}
