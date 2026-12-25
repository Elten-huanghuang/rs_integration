package com.huanghuang.rsintegration.util;

import com.ibm.icu.text.Transliterator;

import java.text.Normalizer;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

public final class PinyinUtil {

    static final int CACHE_LIMIT = 8192;
    private static final int GENERATION_LIMIT = CACHE_LIMIT / 2;
    private static final int BMP_HAN_START = 0x4E00;
    private static final int BMP_HAN_END = 0xA000;
    // 懒加载 BMP 汉字到无声调拼音的平表（仅 ~20,992 槽，仍由 ICU Han-Latin 首次填充以保持 100% 语义等价）。
    private static final String[] BMP_HAN_PINYIN = new String[BMP_HAN_END - BMP_HAN_START];

    private static final ThreadLocal<Transliterator> HAN_TO_LATIN =
            ThreadLocal.withInitial(() -> Transliterator.getInstance("Han-Latin"));
    // 双代有界缓存：热代达上限时整体降为温代而非直接 clear()，彻底消除大整合包并发清零雪崩。
    private static final Object ROTATE_LOCK = new Object();
    private static volatile ConcurrentHashMap<String, SearchForms> hotCache = new ConcurrentHashMap<>(512);
    private static volatile ConcurrentHashMap<String, SearchForms> warmCache = new ConcurrentHashMap<>(0);

    private PinyinUtil() {}

    /** Convert Chinese text to pinyin (no tones, lowercase). Non-Chinese chars pass through unchanged. */
    public static String toPinyin(String text) {
        return formsFor(text).full();
    }

    /** Extract pinyin initials (e.g. "\u82f9\u679c" becomes "pg"). Non-Chinese chars pass through. */
    public static String toPinyinInitials(String text) {
        return formsFor(text).initials();
    }

    /** 一次转换同时返回全拼与首字母，避免调用方重复扫描与查表。 */
    public static SearchForms searchForms(String text) {
        return formsFor(text);
    }

    private static SearchForms formsFor(String text) {
        if (text == null || text.isEmpty()) return SearchForms.EMPTY;
        ConcurrentHashMap<String, SearchForms> hot = hotCache;
        SearchForms cached = hot.get(text);
        if (cached != null) return cached;

        SearchForms fromWarm = warmCache.get(text);
        if (fromWarm != null) {
            putBounded(text, fromWarm);
            return fromWarm;
        }

        SearchForms forms;
        try {
            forms = transliterate(text);
        } catch (Throwable t) {
            String fallback = text.toLowerCase(Locale.ROOT);
            forms = new SearchForms(fallback, fallback);
        }
        return putBounded(text, forms);
    }

    private static SearchForms putBounded(String text, SearchForms forms) {
        ConcurrentHashMap<String, SearchForms> hot = hotCache;
        if (hot.size() >= GENERATION_LIMIT) {
            synchronized (ROTATE_LOCK) {
                if (hotCache.size() >= GENERATION_LIMIT) {
                    warmCache = hotCache;
                    hotCache = new ConcurrentHashMap<>(512);
                }
                hot = hotCache;
            }
        }
        SearchForms raced = hot.putIfAbsent(text, forms);
        return raced != null ? raced : forms;
    }

    private static SearchForms transliterate(String text) {
        int len = text.length();
        // 快速路径：纯 ASCII 文本直接做零额外对象的小写转换，且 full 与 initials 共享同一 String。
        boolean asciiOnly = true;
        boolean hasUpper = false;
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (c >= 128) {
                asciiOnly = false;
                break;
            }
            if (c >= 'A' && c <= 'Z') hasUpper = true;
        }
        if (asciiOnly) {
            String lower = hasUpper ? asciiLower(text) : text;
            return new SearchForms(lower, lower);
        }

        StringBuilder full = new StringBuilder(len * 2);
        StringBuilder initials = new StringBuilder(len);

        for (int offset = 0; offset < len;) {
            char ch = text.charAt(offset);
            if (ch < 128) {
                char lo = (ch >= 'A' && ch <= 'Z') ? (char) (ch + 32) : ch;
                full.append(lo);
                initials.append(lo);
                offset++;
                continue;
            }
            if (ch >= BMP_HAN_START && ch < BMP_HAN_END) {
                String syllable = bmpHanPinyin(ch);
                if (!syllable.isEmpty()) {
                    full.append(syllable);
                    char first = syllable.charAt(0);
                    if (first < 128) {
                        initials.append(first);
                    } else {
                        int firstCp = syllable.codePointAt(0);
                        if (Character.UnicodeScript.of(firstCp) == Character.UnicodeScript.HAN) {
                            initials.append(syllable);
                        } else {
                            initials.appendCodePoint(firstCp);
                        }
                    }
                }
                offset++;
                continue;
            }

            int codePoint = text.codePointAt(offset);
            if (Character.UnicodeScript.of(codePoint) != Character.UnicodeScript.HAN) {
                int charCount = Character.charCount(codePoint);
                if (charCount == 1) {
                    char lower = Character.toLowerCase(ch);
                    // 特殊 Unicode 字符（如 İ）交由 Locale.ROOT 保持精确一致。
                    if (ch == '\u0130') {
                        String literal = text.substring(offset, offset + 1).toLowerCase(Locale.ROOT);
                        full.append(literal);
                        initials.append(literal);
                    } else {
                        full.append(lower);
                        initials.append(lower);
                    }
                } else {
                    String literal = text.substring(offset, offset + charCount).toLowerCase(Locale.ROOT);
                    full.append(literal);
                    initials.append(literal);
                }
                offset += charCount;
                continue;
            }

            int runEnd = offset + Character.charCount(codePoint);
            while (runEnd < len) {
                int next = text.codePointAt(runEnd);
                if ((next >= BMP_HAN_START && next < BMP_HAN_END)
                        || Character.UnicodeScript.of(next) != Character.UnicodeScript.HAN) break;
                runEnd += Character.charCount(next);
            }
            appendHanRun(HAN_TO_LATIN.get().transliterate(text.substring(offset, runEnd)),
                    full, initials);
            offset = runEnd;
        }
        return new SearchForms(full.toString(), initials.toString());
    }

    private static String asciiLower(String text) {
        int len = text.length();
        char[] chars = new char[len];
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            chars[i] = (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
        }
        return new String(chars);
    }

    private static String bmpHanPinyin(char han) {
        int idx = han - BMP_HAN_START;
        String cached = BMP_HAN_PINYIN[idx];
        if (cached != null) return cached;
        String raw = HAN_TO_LATIN.get().transliterate(String.valueOf(han));
        StringBuilder full = new StringBuilder(8);
        StringBuilder ignored = new StringBuilder(4);
        appendHanRun(raw, full, ignored);
        String resolved = full.toString().intern();
        BMP_HAN_PINYIN[idx] = resolved;
        return resolved;
    }

    private static void appendHanRun(String transliterated, StringBuilder full,
                                     StringBuilder initials) {
        int tokenStart = 0;
        for (int offset = 0; offset <= transliterated.length();) {
            int codePoint = offset < transliterated.length()
                    ? transliterated.codePointAt(offset) : -1;
            if (codePoint == -1 || isSyllableSeparator(codePoint)) {
                if (tokenStart < offset) {
                    appendSyllable(transliterated.substring(tokenStart, offset), full, initials);
                }
                if (codePoint == -1) break;
                offset += Character.charCount(codePoint);
                tokenStart = offset;
            } else {
                offset += Character.charCount(codePoint);
            }
        }
    }

    private static boolean isSyllableSeparator(int codePoint) {
        return Character.isWhitespace(codePoint)
                || codePoint == '\'' || codePoint == '\u2019' || codePoint == '\u02bc';
    }

    private static void appendSyllable(String syllable, StringBuilder full,
                                       StringBuilder initials) {
        String normalized = normalizeSyllable(syllable);
        if (normalized.isEmpty()) return;

        full.append(normalized);
        int first = normalized.codePointAt(0);
        if (Character.UnicodeScript.of(first) == Character.UnicodeScript.HAN) {
            // ICU leaves unknown Han characters untouched; retain them instead of losing searchability.
            initials.append(normalized);
        } else {
            initials.appendCodePoint(first);
        }
    }

    private static String normalizeSyllable(String syllable) {
        String decomposed = Normalizer.normalize(syllable, Normalizer.Form.NFD);
        StringBuilder normalized = new StringBuilder(decomposed.length());
        for (int offset = 0; offset < decomposed.length();) {
            int codePoint = decomposed.codePointAt(offset);
            int nextOffset = offset + Character.charCount(codePoint);
            if (isCombiningMark(codePoint)) {
                offset = nextOffset;
                continue;
            }

            boolean hasDiaeresis = false;
            int marksEnd = nextOffset;
            while (marksEnd < decomposed.length()) {
                int mark = decomposed.codePointAt(marksEnd);
                if (!isCombiningMark(mark)) break;
                if (mark == 0x0308) hasDiaeresis = true;
                marksEnd += Character.charCount(mark);
            }
            if ((codePoint == 'u' || codePoint == 'U') && hasDiaeresis) {
                normalized.append('v');
            } else {
                normalized.appendCodePoint(codePoint);
            }
            offset = marksEnd;
        }
        return normalized.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean isCombiningMark(int codePoint) {
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    static int cacheSizeForTesting() {
        return hotCache.size() + warmCache.size();
    }

    static void clearCacheForTesting() {
        synchronized (ROTATE_LOCK) {
            hotCache.clear();
            warmCache = new ConcurrentHashMap<>(0);
        }
    }

    public record SearchForms(String full, String initials) {
        public static final SearchForms EMPTY = new SearchForms("", "");
    }
}
