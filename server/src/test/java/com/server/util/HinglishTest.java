package com.server.util;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Devanagari in English letters, as Sarvam writes Hinglish (an OpenAI transcript comes back in
 * Devanagari), and the loose spelling matching uses.
 */
class HinglishTest {

    private static Map<String, String> romanOf(String... words) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String w : words) out.put(w, Hinglish.toRoman(w));
        return out;
    }

    @Test
    void theWordsTheParsersKnow_comeOutAsSarvamWritesThem() {
        assertThat(romanOf("दो", "एक", "किलो", "ढाई", "डेढ़", "सवा", "पाव", "आधा", "और", "आटा", "चीनी", "मैगी"))
                .containsExactly(Map.entry("दो", "do"), Map.entry("एक", "ek"), Map.entry("किलो", "kilo"),
                        Map.entry("ढाई", "dhaai"), Map.entry("डेढ़", "dedh"), Map.entry("सवा", "sawa"),
                        Map.entry("पाव", "paav"), Map.entry("आधा", "aadha"), Map.entry("और", "aur"),
                        Map.entry("आटा", "aata"), Map.entry("चीनी", "cheeni"), Map.entry("मैगी", "maggi"));
        assertThat(Hinglish.toRoman("तीन चार पाँच पांच छह दस बीस सौ हज़ार हजार"))
                .isEqualTo("teen chaar paanch paanch chhe das bees sau hazaar hazaar");
        assertThat(Hinglish.toRoman("पौने साढ़े आधी")).isEqualTo("paune saade aadhi");
        assertThat(Hinglish.toRoman("दस वाला पचास रुपये")).isEqualTo("das wala pachas rupaye");
        assertThat(Hinglish.toRoman("मैगी हटा दो डाल दो")).isEqualTo("maggi hata do daal do");
        assertThat(Hinglish.toRoman("मैगी की क्वांटिटी पाँच करो")).isEqualTo("maggi ki quantity paanch karo");
    }

    @Test
    void aWholeSentence_asOpenAiWroteIt() {
        assertThat(Hinglish.toRoman("दो किलो आटा, एक मैगी और ढाई किलो चीनी।"))
                .isEqualTo("do kilo aata, ek maggi aur dhaai kilo cheeni.");
    }

    @Test
    void digitsAndDanda() {
        assertThat(Hinglish.toRoman("१२.५ किलो")).isEqualTo("12.5 kilo");
        assertThat(Hinglish.toRoman("०१२३४५६७८९")).isEqualTo("0123456789");
        assertThat(Hinglish.toRoman("चीनी। आटा॥")).isEqualTo("cheeni. aata.");
        assertThat(Hinglish.toRoman("आटा।मैगी")).as("the words stay apart").isEqualTo("aata. maggi");
    }

    @Test
    void anyOtherWord_isSpeltLetterByLetter() {
        assertThat(romanOf("नमकीन", "अदरक", "हल्दी", "चावल", "सरसों", "पनीर", "कपड़े", "समझना", "जीरा", "बेसन", "पोहा"))
                .containsExactly(Map.entry("नमकीन", "namkeen"), Map.entry("अदरक", "adrak"), Map.entry("हल्दी", "haldi"),
                        Map.entry("चावल", "chawal"), Map.entry("सरसों", "sarson"), Map.entry("पनीर", "paneer"),
                        Map.entry("कपड़े", "kapde"), Map.entry("समझना", "samajhna"), Map.entry("जीरा", "jeera"),
                        Map.entry("बेसन", "besan"), Map.entry("पोहा", "poha"));
    }

    @Test
    void matrasHalantNuktaAnusvaraChandrabindu() {
        // matras: ि ी ु ू े ै ो ौ
        assertThat(Hinglish.toRoman("किशमिश")).isEqualTo("kishmish");
        assertThat(Hinglish.toRoman("सूजी")).isEqualTo("sooji");
        assertThat(Hinglish.toRoman("कुरकुरे")).isEqualTo("kurkure");
        assertThat(Hinglish.toRoman("मौसम")).isEqualTo("mausam");
        // halant joins consonants: no "a" between them
        assertThat(Hinglish.toRoman("मित्र")).isEqualTo("mitra");
        assertThat(Hinglish.toRoman("स्वीट")).isEqualTo("sweet");
        // nukta: precomposed or combining, the same
        assertThat(Hinglish.toRoman("ज़ीरा")).isEqualTo("zeera");
        assertThat(Hinglish.toRoman("ज़ीरा")).isEqualTo("zeera");
        assertThat(Hinglish.toRoman("फ़्रूटी")).isEqualTo("frooti");
        assertThat(Hinglish.toRoman("गुड़")).isEqualTo("gud");
        // anusvara: m before p, ph, b, bh, m; else n. Chandrabindu: n.
        assertThat(Hinglish.toRoman("चंपा कंबल संतरा")).isEqualTo("champa kambal santra");
        assertThat(Hinglish.toRoman("हाँ")).isEqualTo("haan");
        // visarga
        assertThat(Hinglish.toRoman("दुःख")).isEqualTo("duhkh");
        // joiners are dropped
        assertThat(Hinglish.toRoman("क्‍ष")).isEqualTo(Hinglish.toRoman("क्ष"));
    }

    @Test
    void englishLettersAndOtherTextStayAsTheyAre() {
        assertThat(Hinglish.toRoman("Maggi के दो पैकेट")).isEqualTo("Maggi ke do packet");
        assertThat(Hinglish.toRoman("do kilo aata, Maggi 10.50 rs!")).isEqualTo("do kilo aata, Maggi 10.50 rs!");
        assertThat(Hinglish.toRoman(null)).isNull();
        assertThat(Hinglish.toRoman("")).isEmpty();
        assertThat(Hinglish.hasDevanagari("aata")).isFalse();
        assertThat(Hinglish.hasDevanagari("aata आटा")).isTrue();
    }

    @Test
    void looseSpelling_meetsHinglishAndEnglish() {
        assertThat(Hinglish.loose("aata")).isEqualTo(Hinglish.loose("Atta")).isEqualTo("ata");
        assertThat(Hinglish.loose("cheeni")).isEqualTo(Hinglish.loose("chini")).isEqualTo("chini");
        assertThat(Hinglish.loose("Chini (Sugar)")).isEqualTo("chini sugar");
        assertThat(Hinglish.loose("Maggi Noodles")).isEqualTo("magi nudles");
        assertThat(Hinglish.loose("Aashirvaad Atta 10kg")).isEqualTo("ashirvad ata 10kg");
        assertThat(Hinglish.loose("chawal")).isEqualTo(Hinglish.loose("Chaval"));
        assertThat(Hinglish.loose("Phenyl")).isEqualTo("fenyl");
        assertThat(Hinglish.loose(null)).isEmpty();
    }
}
