package com.server.service;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.model.Product;
import com.server.repository.ProductRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

/**
 * Security review 30 Oct 2026, the voice parser (CommandParserService), with the catalogue faked:
 * <ul>
 *   <li>S-M12: one command, with its alternatives, makes at most MAX_LOOKUPS catalogue lookups
 *       (it made thousands), and an ordinary one is still found in one;</li>
 *   <li>B-L14: a price said is rounded to the paisa, and one no bill line can take is no price;</li>
 *   <li>B-L15: a missing alternative ({@code alternatives: [null]}) is left out, never a 500.</li>
 * </ul>
 */
class VoiceParserLimitsTest {

    private static final long SHOP = 1L;

    private final ProductRepository repo = mock(ProductRepository.class);
    private final CommandParserService parser = new CommandParserService(repo);

    private Product product(long id, String name, String price) {
        Product p = Product.builder().id(id).name(name).sellingPrice(new BigDecimal(price)).build();
        when(repo.findActiveByShopIdAndNameContaining(SHOP, name.toLowerCase())).thenReturn(List.of(p));
        return p;
    }

    private int lookups() {
        return mockingDetails(repo).getInvocations().size();
    }

    @Test
    void aCommandOfUnknownWords_withTenAlternatives_staysWithinItsLookups() {
        String segment = "alpha bravo charlie delta echo foxtrot golf hotel";
        String text = String.join(" aur ", Collections.nCopies(9, segment));
        assertThat(text.length()).isLessThanOrEqualTo(CommandParserService.MAX_COMMAND_CHARS);
        List<String> alternatives = new ArrayList<>();
        for (int i = 0; i < 10; i++) alternatives.add(text.replace("alpha", "alpha" + i));

        int before = lookups();
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives(text, alternatives, SHOP);

        assertThat(rs).hasSize(9).noneMatch(VoiceCommandResponse::isMatched);
        assertThat(lookups() - before).as("catalogue lookups for one command").isLessThanOrEqualTo(CommandParserService.MAX_LOOKUPS);
    }

    @Test
    void anOrdinaryCommand_isFoundInOneLookupAnItem() {
        Product maggi = product(7, "Maggi", "12");
        Product parle = product(8, "Parle", "5");

        int before = lookups();
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives("2 maggi aur 3 parle", null, SHOP);

        assertThat(rs).extracting(VoiceCommandResponse::getProductId).containsExactly(maggi.getId(), parle.getId());
        assertThat(rs).extracting(VoiceCommandResponse::getQuantity).usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("2"), new BigDecimal("3"));
        assertThat(lookups() - before).isEqualTo(2);
    }

    @Test
    void aModelsAnswer_withManyUnknownItems_staysWithinItsLookups() {
        List<SarvamLlmParserService.ParsedItem> items = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            SarvamLlmParserService.ParsedItem item = new SarvamLlmParserService.ParsedItem();
            item.setProduct("unknown thing number " + i + " with many long words");
            items.add(item);
        }
        int before = lookups();
        List<VoiceCommandResponse> rs = parser.matchProducts(items, SHOP);
        assertThat(rs).hasSize(30).noneMatch(VoiceCommandResponse::isMatched);
        assertThat(lookups() - before).isLessThanOrEqualTo(Math.max(CommandParserService.MAX_LOOKUPS, 4 * 30));
    }

    @Test
    void aPriceSaid_isRoundedToThePaisa_andOneNoBillLineCanTakeIsNoPrice() {
        product(7, "Maggi", "12");

        assertThat(parser.parseCommand("maggi 10.999 rupaye", SHOP).getPrice()).isEqualByComparingTo("11.00");
        assertThat(parser.parseCommand("maggi 10.50 rupaye", SHOP).getPrice()).isEqualByComparingTo("10.50");
        VoiceCommandResponse huge = parser.parseCommand("maggi 999999999999 rupaye", SHOP);
        assertThat(huge.getPrice()).as("a misheard price is none").isNull();
        assertThat(huge.isMatched()).isTrue();

        VoiceCommandResponse rate = parser.parseCommandWithAlternatives("maggi ka rate 12.345 karo", null, SHOP).get(0);
        assertThat(rate.getAction()).isEqualTo("EDIT_PRICE");
        assertThat(rate.getPrice()).isEqualByComparingTo("12.35");
        VoiceCommandResponse badRate = parser.parseCommandWithAlternatives("maggi ka rate 999999999999 karo", null, SHOP).get(0);
        assertThat(badRate.isMatched()).isFalse();
        assertThat(badRate.getMessage()).isEqualTo("Say the new rate");
    }

    @Test
    void aModelsPrice_isRoundedAndBoundedToo() {
        product(7, "Maggi", "12");
        List<SarvamLlmParserService.ParsedItem> items = new ArrayList<>();
        for (String price : new String[]{"10.999", "-5", "123456789012"}) {
            SarvamLlmParserService.ParsedItem item = new SarvamLlmParserService.ParsedItem();
            item.setProduct("Maggi");
            item.setPrice(new BigDecimal(price));
            items.add(item);
        }
        List<VoiceCommandResponse> rs = parser.matchProducts(items, SHOP);
        assertThat(rs.get(0).getPrice()).isEqualByComparingTo("11.00");
        assertThat(rs.get(1).getPrice()).isNull();
        assertThat(rs.get(2).getPrice()).isNull();
    }

    @Test
    void aMissingAlternative_isLeftOut() {
        Product maggi = product(7, "Maggi", "12");

        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives("xyzzy", Arrays.asList(null, "maggi", null), SHOP);
        assertThat(rs).singleElement().satisfies(r -> assertThat(r.getProductId()).isEqualTo(maggi.getId()));

        // The variant shorthand ("kitkat 5 wala 2 10 wala 2") reads each alternative too.
        assertThat(parser.parseCommandWithAlternatives("kitkat 5 wala 2 10 wala 2", Arrays.asList((String) null), SHOP))
                .hasSize(2).noneMatch(VoiceCommandResponse::isMatched);
    }
}
