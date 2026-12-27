package com.example.wechatlightning.service;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 标题长度契约：微信 draft/add 的 title 上限为 32 个字符（省略号也计入）。
 * 截断按字素簇（grapheme cluster）进行，避免拆开中文、代理对、emoji 组合序列。
 */
public final class TitleService {

    public static final int WECHAT_TITLE_MAX_CHARS = 32;
    private static final String ELLIPSIS = "…";

    private TitleService() {
    }

    public static String truncateForWechat(String title) {
        return truncateForWechat(title, WECHAT_TITLE_MAX_CHARS);
    }

    /**
     * 将标题规整为单行，并保证结果严格不超过 maxChars（含省略号）。
     *
     * <p>预算按 Unicode 码元（Java/JS 的 length 口径）计算，并且只在字素簇边界截断：
     * 这样既不会拆开代理对、emoji 组合序列，也确保在所有常见计数口径下都不超过微信 32 字符上限。</p>
     */
    public static String truncateForWechat(String title, int maxChars) {
        if (title == null) {
            return null;
        }
        String normalized = title.replaceAll("[\\r\\n\\t]+", " ").replaceAll(" {2,}", " ").trim();
        if (maxChars <= 0) {
            return "";
        }
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        if (maxChars == 1) {
            return ELLIPSIS;
        }
        StringBuilder builder = new StringBuilder();
        int budget = maxChars - ELLIPSIS.length();
        for (String cluster : graphemes(normalized)) {
            if (builder.length() + cluster.length() > budget) {
                break;
            }
            builder.append(cluster);
        }
        String prefix = stripTrailingUnsafe(builder.toString()).stripTrailing();
        if (prefix.isEmpty()) {
            return ELLIPSIS;
        }
        return prefix + ELLIPSIS;
    }

    private static List<String> graphemes(String value) {
        List<String> result = new ArrayList<>();
        BreakIterator iterator = BreakIterator.getCharacterInstance(Locale.ROOT);
        iterator.setText(value);
        int start = iterator.first();
        for (int end = iterator.next(); end != BreakIterator.DONE; start = end, end = iterator.next()) {
            result.add(value.substring(start, end));
        }
        return result;
    }

    /**
     * 去掉尾部可能破坏 emoji 组合序列的码点（ZWJ、变体选择符、肤色修饰符、区域指示符等）。
     */
    private static String stripTrailingUnsafe(String value) {
        int end = value.length();
        while (end > 0) {
            int codePoint = value.codePointBefore(end);
            if (isUnsafeTrailingCodePoint(codePoint)) {
                end -= Character.charCount(codePoint);
            } else if (isRegionalIndicator(codePoint)) {
                // 旗帜由成对的区域指示符组成；若尾部留下单个指示符则去掉。
                int count = 0;
                int cursor = end;
                while (cursor > 0) {
                    int previous = value.codePointBefore(cursor);
                    if (!isRegionalIndicator(previous)) {
                        break;
                    }
                    count++;
                    cursor -= Character.charCount(previous);
                }
                if (count % 2 == 0) {
                    break;
                }
                end = cursor;
            } else {
                break;
            }
        }
        return value.substring(0, end);
    }

    /**
     * 只在字素簇边界截断后做兜底：真正“悬空”的只有末尾的 ZWJ 与 tag 字符；
     * 变体选择符（FE0F）与肤色修饰符是完整 emoji 簇的一部分，不能误删。
     */
    private static boolean isUnsafeTrailingCodePoint(int codePoint) {
        return codePoint == 0x200D || (codePoint >= 0xE0020 && codePoint <= 0xE007F);
    }

    private static boolean isRegionalIndicator(int codePoint) {
        return codePoint >= 0x1F1E6 && codePoint <= 0x1F1FF;
    }
}
