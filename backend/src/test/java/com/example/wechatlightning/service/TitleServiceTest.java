package com.example.wechatlightning.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TitleServiceTest {

    @Test
    void keepsTitleOfExactly32CharactersUnchanged() {
        String title = "A".repeat(32);

        assertThat(TitleService.truncateForWechat(title)).isEqualTo(title);
    }

    @Test
    void truncatesLongAsciiTitleTo32CharactersIncludingEllipsis() {
        String truncated = TitleService.truncateForWechat("A".repeat(40));

        assertThat(truncated).hasSize(32);
        assertThat(truncated).isEqualTo("A".repeat(31) + "…");
    }

    @Test
    void truncatesLongChineseTitleTo32Characters() {
        String truncated = TitleService.truncateForWechat("中".repeat(50));

        assertThat(truncated).hasSize(32);
        assertThat(truncated).isEqualTo("中".repeat(31) + "…");
        assertThat(truncated.codePointCount(0, truncated.length())).isLessThanOrEqualTo(32);
    }

    @Test
    void truncatesEmojiWithoutSplittingSurrogatePairs() {
        String truncated = TitleService.truncateForWechat("😀".repeat(40));

        assertThat(truncated).endsWith("…");
        assertThat(truncated.length()).isLessThanOrEqualTo(32);
        assertThat(truncated.codePointCount(0, truncated.length())).isLessThanOrEqualTo(32);
        assertThat(truncated).isEqualTo("😀".repeat(15) + "…");
    }

    @Test
    void doesNotCutInsideZwjEmojiSequence() {
        String family = "👨‍👩‍👧‍👦";
        String truncated = TitleService.truncateForWechat(family.repeat(10));

        assertThat(truncated).endsWith("…");
        assertThat(truncated.length()).isLessThanOrEqualTo(32);
        assertThat(truncated.codePointCount(0, truncated.length())).isLessThanOrEqualTo(32);
        String prefix = truncated.substring(0, truncated.length() - 1);
        assertThat(prefix).isEqualTo(family.repeat(2));
        int last = prefix.codePointBefore(prefix.length());
        assertThat(last).isNotEqualTo(0x200D);
    }

    @Test
    void keepsFlagPairsTogetherAtBoundary() {
        String flag = "🇨🇳";
        String truncated = TitleService.truncateForWechat(flag.repeat(40));

        assertThat(truncated.endsWith("…")).isTrue();
        assertThat(truncated.length()).isLessThanOrEqualTo(32);
        String prefix = truncated.substring(0, truncated.length() - 1);
        assertThat(prefix).isEqualTo(flag.repeat(7));
        long indicators = prefix.codePoints().filter(cp -> cp >= 0x1F1E6 && cp <= 0x1F1FF).count();
        assertThat(indicators % 2).isZero();
    }

    @Test
    void keepsVariationSelectorsAttachedToTheirEmoji() {
        String heart = "❤️";
        String truncated = TitleService.truncateForWechat(heart.repeat(40));

        assertThat(truncated.endsWith("…")).isTrue();
        assertThat(truncated.length()).isLessThanOrEqualTo(32);
        String prefix = truncated.substring(0, truncated.length() - 1);
        // 15 个完整心形（各 2 个 UTF-16 码元）+ 省略号 = 31，未拆开变体选择符。
        assertThat(prefix).isEqualTo(heart.repeat(15));
        int last = prefix.codePointBefore(prefix.length());
        assertThat(last).isEqualTo(0xFE0F);
    }

    @Test
    void normalizesLineBreaksAndOuterWhitespace() {
        assertThat(TitleService.truncateForWechat("  第一行\n第二行\t标题  ")).isEqualTo("第一行 第二行 标题");
    }

    @Test
    void handlesDegenerateLimits() {
        assertThat(TitleService.truncateForWechat("标题", 1)).isEqualTo("…");
        assertThat(TitleService.truncateForWechat("标题", 0)).isEmpty();
        assertThat(TitleService.truncateForWechat(null)).isNull();
    }
}
