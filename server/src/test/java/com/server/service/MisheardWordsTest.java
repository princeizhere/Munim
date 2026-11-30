package com.server.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Words a speech service mishears in a trader's Hinglish (30 Nov 2026, from a real recording):
 * "Maggi" written "Meggy", and "karo" written "crore" at the end of a quantity change.
 */
class MisheardWordsTest {

    @Test
    void aNameWithItsVowelsHeardDifferently_isTheSameProduct() {
        assertThat(CommandParserService.namesProduct("meggy", "Maggi Noodles")).isTrue();
        assertThat(CommandParserService.namesProduct("megi", "Maggi Noodles")).isTrue();
        // Other consonants, or another first letter: not the same sound.
        assertThat(CommandParserService.sameSound("mango", "magi")).isFalse();
        assertThat(CommandParserService.sameSound("nagi", "magi")).isFalse();
        assertThat(CommandParserService.sameSound("magi", "maga")).isTrue();
        assertThat(CommandParserService.sameSound("mag", "meg")).as("too short").isFalse();
        assertThat(CommandParserService.sameSound("aaaa", "eeee")).as("no consonants to compare").isFalse();
    }

    @Test
    void crore_endingAQuantityChange_isKaro_andOnlyThere() {
        assertThat(CommandParserService.editVerbHeardAsCrore("meggy quantity teen crore."))
                .isEqualTo("meggy quantity teen karo.");
        assertThat(CommandParserService.editVerbHeardAsCrore("maggi ki qty 5 crore"))
                .isEqualTo("maggi ki qty 5 karo");
        // Not a quantity change, or "crore" not at the end: left as said.
        assertThat(CommandParserService.editVerbHeardAsCrore("maggi do crore ka maal"))
                .isEqualTo("maggi do crore ka maal");
        assertThat(CommandParserService.editVerbHeardAsCrore("quantity do crore wala maggi"))
                .isEqualTo("quantity do crore wala maggi");
    }
}
