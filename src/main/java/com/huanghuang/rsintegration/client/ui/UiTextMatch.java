package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.util.PinyinUtil;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Shared multi-term case-insensitive + Pinyin search matcher for client UI screens. */
public final class UiTextMatch {
    private UiTextMatch() {}

    public static List<String> splitTerms(@Nullable String query) {
        if (query == null || query.isBlank()) return List.of();
        String lower = query.trim().toLowerCase(Locale.ROOT);
        int start = 0, len = lower.length();
        List<String> terms = new ArrayList<>(4);
        while (start < len) {
            while (start < len && Character.isWhitespace(lower.charAt(start))) start++;
            int end = start;
            while (end < len && !Character.isWhitespace(lower.charAt(end))) end++;
            if (end > start) terms.add(lower.substring(start, end));
            start = end;
        }
        return terms;
    }

    public static boolean matchesAllTerms(List<String> terms, String... haystacks) {
        if (terms.isEmpty()) return true;
        for (String term : terms) {
            boolean matched = false;
            for (String h : haystacks) {
                if (h != null && !h.isEmpty() && matchesTerm(h, term)) { matched = true; break; }
            }
            if (!matched) return false;
        }
        return true;
    }

    public static boolean matchesQuery(@Nullable String query, String... haystacks) {
        if (query == null || query.isBlank()) return true;
        return matchesAllTerms(splitTerms(query), haystacks);
    }

    public static boolean matchesTerm(String text, String lowerTerm) {
        if (text.toLowerCase(Locale.ROOT).contains(lowerTerm)) return true;
        PinyinUtil.SearchForms forms = PinyinUtil.searchForms(text);
        return forms.full().contains(lowerTerm) || forms.initials().contains(lowerTerm);
    }
}
