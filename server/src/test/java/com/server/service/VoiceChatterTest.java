package com.server.service;

import com.server.dto.voice.VoiceCommandResponse;
import com.server.model.Product;
import com.server.repository.ProductRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 6 Nov 2026: a song played with the mic on ("Sarva") added Tata Salt 1kg to the bill, and chatter
 * did the same: every catalogue lookup finds something near any words. Here every lookup finds the
 * whole catalogue, so only the check that the words really name a product decides. Chatter names
 * none; real orders, misheard or in Hinglish, still find theirs.
 */
class VoiceChatterTest {

    private static final long SHOP = 1L;

    private final ProductRepository repo = mock(ProductRepository.class);
    private final CommandParserService parser = new CommandParserService(repo);

    VoiceChatterTest() {
        List<Product> all = new ArrayList<>();
        String[][] catalogue = {
                {"Tata Salt 1kg", "28"}, {"Munch Rs 10", "10"}, {"Munch Rs 5", "5"}, {"Maggi 70g", "14"},
                {"Aashirvaad Atta", "60"}, {"Chini (Sugar)", "45"}, {"Parle-G Rs 10", "10"}, {"5 Star", "10"},
                {"Chai Patti", "120"}, {"Chana Dal", "90"}, {"Tata Sampann Toor Dal 1kg (Case of 10)", "1500"},
                {"Saffola Gold 5L (Jar)", "900"}, {"Anmol Rs 10", "10"}, {"Good Day Cashew", "30"},
        };
        long id = 1;
        for (String[] c : catalogue) {
            all.add(Product.builder().id(id++).name(c[0]).sellingPrice(new BigDecimal(c[1])).build());
        }
        when(repo.findActiveByShopIdAndNameContaining(anyLong(), anyString())).thenReturn(all);
        when(repo.findActiveByLooseName(anyLong(), anyString())).thenReturn(all);
        when(repo.findActiveBySimilarName(anyLong(), anyString(), anyDouble())).thenReturn(all);
    }

    private static SarvamLlmParserService.ParsedItem item(String name) {
        SarvamLlmParserService.ParsedItem i = new SarvamLlmParserService.ParsedItem();
        i.setProduct(name);
        i.setQuantity(BigDecimal.ONE);
        return i;
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Sarva", "haan bhai kal aana", "chalo theek hai", "tum hi ho", "hello hello mic testing",
            "dil diyan gallan", "tujhe dekha to ye jaana sanam", "mere sapno ki rani kab aayegi tu",
            "kya haal hai", "okay sun lo", "sarva sarva sarva", "pyaar hua chupke se"})
    void chatter_namesNoProduct(String said) {
        assertThat(parser.parseCommandWithAlternatives(said, null, SHOP)).noneMatch(VoiceCommandResponse::isMatched);
        assertThat(parser.interimMatch(said, SHOP)).isEmpty();
        assertThat(parser.matchProducts(List.of(item(said)), SHOP, "ADD")).noneMatch(VoiceCommandResponse::isMatched);
    }

    @ParameterizedTest
    @CsvSource({
            "munch 5 wala 2, Munch Rs 5",
            "munch paanch wala do, Munch Rs 5",
            "do kilo aata, Aashirvaad Atta",
            "dhai kilo cheeni, Chini (Sugar)",
            "maggi, Maggi 70g",
            "maggie, Maggi 70g",
            "parle g, Parle-G Rs 10",
            "five star das wala paanch, 5 Star",
            "manch 5 wala 2, Munch Rs 5",
            "tata salt, Tata Salt 1kg",
            "toor dal, Tata Sampann Toor Dal 1kg (Case of 10)",
            "saffola, Saffola Gold 5L (Jar)",
    })
    void realOrders_stillMatch(String said, String product) {
        List<VoiceCommandResponse> rs = parser.parseCommandWithAlternatives(said, null, SHOP);
        assertThat(rs).first().satisfies(r -> assertThat(r.getMatchedName()).isEqualTo(product));
    }

    @ParameterizedTest
    @CsvSource({
            "munch, Munch Rs 10", "manch, Munch Rs 10", "maggie, Maggi 70g", "aata, Aashirvaad Atta",
            "cheeni, Chini (Sugar)", "parle g, Parle-G Rs 10", "5 star, 5 Star", "Tata Salt 1kg, Tata Salt 1kg",
            "Munch Rs 5, Munch Rs 5", "parleg, Parle-G Rs 10"})
    void modelNames_stillMatch(String said, String product) {
        assertThat(CommandParserService.namesProduct(said, product)).isTrue();
        List<VoiceCommandResponse> rs = parser.matchProducts(List.of(item(said)), SHOP, "ADD");
        assertThat(rs).first().satisfies(r -> assertThat(r.isMatched()).isTrue());
    }

    @ParameterizedTest
    @CsvSource({
            "sarva, Tata Salt 1kg", "hai, Chai Patti", "chalo, Chai Patti", "chalo, Chana Dal",
            "aana, Anmol Rs 10", "theek, Tata Salt 1kg", "sampan, Tata Sampann Toor Dal 1kg (Case of 10)"})
    void closeness(String said, String product) {
        boolean expected = said.equals("sampan");
        assertThat(CommandParserService.namesProduct(said, product)).isEqualTo(expected);
    }
}
