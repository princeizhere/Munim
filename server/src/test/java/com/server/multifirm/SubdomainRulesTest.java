package com.server.multifirm;

import com.server.service.SubdomainRules;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Web address naming rules: plain unit tests, no Spring and no database. */
class SubdomainRulesTest {

    private static final String FORMAT = "Use only small letters (a–z), numbers and single hyphens, e.g. giriraj-agency";

    /** The reserved list exactly as the spec gives it. */
    private static final List<String> SPEC_RESERVED = Arrays.asList(("www app api admin mail email smtp ftp static assets cdn "
            + "media img images help support status blog docs login signup register dashboard billing account accounts "
            + "shop shops store catalogue catalog vyapaar munim test dev staging demo localhost m auth sso oauth id my secure "
            + "pay payments sandbox internal ns1 ns2 mx webmail imap pop owner cashier manager staff web mobile beta "
            + "preview prod production public portal").split(" "));

    @Test
    void normalize_trimsAndLowercases_nullIsEmpty() {
        assertThat(SubdomainRules.normalize(null)).isEmpty();
        assertThat(SubdomainRules.normalize("   ")).isEmpty();
        assertThat(SubdomainRules.normalize("  Giriraj-AGENCY \t")).isEqualTo("giriraj-agency");
        // Only trims and lowercases; the format check finds the rest.
        assertThat(SubdomainRules.normalize("Giri Raj")).isEqualTo("giri raj");
    }

    @Test
    void formatProblem_everyMessage_inCheckOrder() {
        assertThat(SubdomainRules.formatProblem("")).isEqualTo("Use at least 3 characters");
        assertThat(SubdomainRules.formatProblem("ab")).isEqualTo("Use at least 3 characters");
        assertThat(SubdomainRules.formatProblem("a".repeat(41))).isEqualTo("Use at most 40 characters");
        for (String bad : List.of("giriraj_agency", "-abc", "abc-", "ab--cd", "xn--abc", "Abc", "giri raj", "gir.raj",
                "गणेश", "café")) {
            assertThat(SubdomainRules.formatProblem(bad)).as(bad).isEqualTo(FORMAT);
        }
        assertThat(SubdomainRules.formatProblem("admin")).isEqualTo("\"admin\" is reserved. Try another.");

        // Length is checked before the pattern and the reserved list.
        assertThat(SubdomainRules.formatProblem("m")).isEqualTo("Use at least 3 characters");
        assertThat(SubdomainRules.formatProblem("-" + "a".repeat(40))).isEqualTo("Use at most 40 characters");

        for (String ok : List.of("abc", "giriraj-agency", "a1-b2-c3", "123", "a".repeat(40), "admin-2", "my-shop")) {
            assertThat(SubdomainRules.formatProblem(ok)).as(ok).isNull();
        }
    }

    @Test
    void reservedNames_areTheSpecListExactly() {
        assertThat(SubdomainRules.RESERVED).containsExactlyInAnyOrderElementsOf(SPEC_RESERVED);
        for (String name : SPEC_RESERVED) {
            assertThat(SubdomainRules.isReserved(name)).as(name).isTrue();
            String expected = name.length() < SubdomainRules.MIN
                    ? "Use at least 3 characters" : "\"" + name + "\" is reserved. Try another.";
            assertThat(SubdomainRules.formatProblem(name)).as(name).isEqualTo(expected);
        }
        assertThat(SubdomainRules.isReserved("giriraj")).isFalse();
        assertThat(SubdomainRules.isReserved("admin-2")).isFalse();
        assertThat(SubdomainRules.isReserved(null)).isFalse();
        assertThrows(UnsupportedOperationException.class, () -> SubdomainRules.RESERVED.add("extra"));
    }

    @Test
    void fromName_dropsAccents_collapsesHyphens_andCutsAt40() {
        assertThat(SubdomainRules.fromName("Giriraj Agency")).isEqualTo("giriraj-agency");
        // Accents are dropped, not turned into hyphens.
        assertThat(SubdomainRules.fromName("Café Shrī Gaṇesh")).isEqualTo("cafe-shri-ganesh");
        assertThat(SubdomainRules.fromName("İstanbul Ticaret")).isEqualTo("istanbul-ticaret");
        assertThat(SubdomainRules.fromName("ＡＢＣ Traders")).isEqualTo("abc-traders");
        // Runs of anything else become one hyphen, none at the ends.
        assertThat(SubdomainRules.fromName("  --Ram   &   Sons--  ")).isEqualTo("ram-sons");
        assertThat(SubdomainRules.fromName("M/s. Giriraj Agency (Jaipur)")).isEqualTo("m-s-giriraj-agency-jaipur");
        assertThat(SubdomainRules.fromName("A & B")).isEqualTo("a-b");

        // Other scripts leave nothing usable.
        assertThat(SubdomainRules.fromName("गणेश ट्रेडर्स")).isEmpty();
        assertThat(SubdomainRules.fromName("广州贸易")).isEmpty();
        assertThat(SubdomainRules.fromName("गणेश Traders")).isEqualTo("traders");
        // Fewer than 3 characters left: nothing.
        assertThat(SubdomainRules.fromName("AB")).isEmpty();
        assertThat(SubdomainRules.fromName("A")).isEmpty();
        assertThat(SubdomainRules.fromName("!!!")).isEmpty();
        assertThat(SubdomainRules.fromName(null)).isEmpty();

        // Cut at 40, and a hyphen left at the end of the cut is dropped.
        String longName = SubdomainRules.fromName("Shree Balaji Wholesale Traders and General Merchants Jaipur");
        assertThat(longName).isEqualTo("shree-balaji-wholesale-traders-and-gener").hasSize(40);
        assertThat(SubdomainRules.fromName("a".repeat(39) + " Traders")).isEqualTo("a".repeat(39));
        assertThat(SubdomainRules.fromName("x".repeat(60))).isEqualTo("x".repeat(40));
    }

    @Test
    void fromName_alwaysGivesAWellFormedNameOrNothing() {
        for (String name : List.of("Giriraj Agency", "Café Shrī Gaṇesh", "  --Ram & Sons--  ", "गणेश Traders",
                "a".repeat(39) + " Traders", "Shree Balaji Wholesale Traders and General Merchants Jaipur", "AB", "123 Stores",
                "Ünïcödé — Wholesale", "x--y", "Admin")) {
            String slug = SubdomainRules.fromName(name);
            assertThat(slug.isEmpty() || SubdomainRules.PATTERN.matcher(slug).matches()).as(name + " -> " + slug).isTrue();
            assertThat(slug.length()).as(name).isLessThanOrEqualTo(SubdomainRules.MAX);
        }
        // A reserved word is well formed; the service then adds a number to it.
        assertThat(SubdomainRules.fromName("Admin")).isEqualTo("admin");
    }
}
