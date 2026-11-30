package com.server.util;

import com.server.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * An app version (2 Nov 2026): MAJOR.MINOR.PATCH, compared number by number. A leading "v" is accepted
 * and dropped everywhere; anything else that isn't three plain numbers is refused.
 */
class AppVersionTest {

    private static AppVersion v(String s) {
        return AppVersion.parse(s);
    }

    @Test
    void threeNumbers_areReadAndWrittenBack() {
        assertThat(v("1.2.3")).isEqualTo(new AppVersion(1, 2, 3));
        assertThat(v("1.2.3").toString()).isEqualTo("1.2.3");
        assertThat(v("0.0.0")).isEqualTo(new AppVersion(0, 0, 0));
        assertThat(v("10.20.30").toString()).isEqualTo("10.20.30");
        // Nine digits each, the most there is room for.
        assertThat(v("999999999.999999999.999999999")).isEqualTo(new AppVersion(999999999, 999999999, 999999999));
    }

    @Test
    void numbersCompareAsNumbers_notAsText() {
        assertThat(v("1.10.0")).isGreaterThan(v("1.9.0"));
        assertThat(v("1.10.0").isNewerThan(v("1.9.0"))).isTrue();
        assertThat(v("1.9.0").isNewerThan(v("1.10.0"))).isFalse();
        assertThat(v("1.0.10")).isGreaterThan(v("1.0.9"));
        assertThat(v("10.0.0")).isGreaterThan(v("9.99.99"));
        assertThat(v("2.0.0")).isGreaterThan(v("1.999.999"));
        assertThat(v("1.2.3")).isGreaterThan(v("1.2.2")).isLessThan(v("1.2.4")).isLessThan(v("1.3.0"));
        assertThat(v("1.2.3").compareTo(v("1.2.3"))).isZero();
        assertThat(v("1.2.3").isNewerThan(v("1.2.3"))).isFalse();

        List<AppVersion> shuffled = new ArrayList<>(List.of(v("1.10.0"), v("1.9.0"), v("1.2.10"), v("1.2.9"),
                v("0.9.0"), v("10.0.0"), v("2.0.0")));
        Collections.shuffle(shuffled);
        Collections.sort(shuffled);
        assertThat(shuffled).extracting(AppVersion::toString)
                .containsExactly("0.9.0", "1.2.9", "1.2.10", "1.9.0", "1.10.0", "2.0.0", "10.0.0");
    }

    /** Accepted, consistently: "v1.2.0" is 1.2.0, kept and shown without the "v". */
    @Test
    void aLeadingV_isAcceptedAndDropped() {
        assertThat(v("v1.2.0")).isEqualTo(v("1.2.0"));
        assertThat(v("V1.2.0")).isEqualTo(v("1.2.0"));
        assertThat(v("v1.2.0").toString()).isEqualTo("1.2.0");
        assertThat(v("v1.10.0")).isGreaterThan(v("1.9.0"));
    }

    @Test
    void spacesAroundTheWhole_areIgnored() {
        assertThat(v(" 1.2.0 ")).isEqualTo(v("1.2.0"));
        assertThat(v("\t v1.2.0\n")).isEqualTo(v("1.2.0"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "1", "1.2", "1.2.3.4", "1.2.", ".1.2", "1..2", "1.2.x", "a.b.c", "one.two.three",
            // Pre-release and build parts aren't versions of a release.
            "1.2.3-beta", "1.2.3-beta.1", "1.2.3+build.5", "1.2.3rc1",
            // Leading zeros: one spelling per version.
            "01.2.3", "1.02.3", "1.2.03", "00.0.0",
            "-1.2.3", "1.-2.3", "+1.2.3", "1,2,3", "1 2 3", "1. 2.3", "v 1.2.3", "vv1.2.3", "ver1.2.3", "v1.2", "v",
            // Ten digits: more than a number holds.
            "1234567890.0.0", "0.0.9999999999",
            // Digits from other scripts look like numbers, aren't ASCII.
            "１.２.３", "١.٢.٣", "1.2.3\u0000", "1.2.3 4", "1.2.3/4"})
    void anythingElse_isRefusedWithAPlainMessage(String text) {
        assertThat(AppVersion.tryParse(text)).as(text).isNull();
        assertThatThrownBy(() -> AppVersion.parse(text)).as(text)
                .isInstanceOf(BadRequestException.class)
                .hasMessage(AppVersion.FORMAT_MESSAGE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void noVersion_saysSo(String text) {
        assertThat(AppVersion.tryParse(text)).isNull();
        assertThatThrownBy(() -> AppVersion.parse(text))
                .isInstanceOf(BadRequestException.class)
                .hasMessage(AppVersion.MISSING_MESSAGE);
    }

    @Test
    void aVeryLongText_isRefusedWithoutReadingIt() {
        assertThat(AppVersion.tryParse("1".repeat(100_000) + ".0.0")).isNull();
        assertThat(AppVersion.tryParse("1.2.3" + " ".repeat(50))).isEqualTo(new AppVersion(1, 2, 3));
    }

    @Test
    void negativeNumbers_cantBeMade() {
        assertThatThrownBy(() -> new AppVersion(-1, 0, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
