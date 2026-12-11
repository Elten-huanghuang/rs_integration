package com.huanghuang.rsintegration.mods.rs;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 增量式子串候选索引：使用原始 int 二元组与 long 三元组键替代 String.substring，
 * 零子串对象分配；查询交集优先从基数最小的倒排表起步。
 */
final class SubstringCandidateIndex {
    private static final int BIGRAM = 2;
    private static final int TRIGRAM = 3;

    private static final class ModeIndex {
        private final Int2ObjectOpenHashMap<BitSet> bigrams = new Int2ObjectOpenHashMap<>();
        private final Long2ObjectOpenHashMap<BitSet> trigrams = new Long2ObjectOpenHashMap<>();
        private final BitSet indexed = new BitSet();
    }

    private final Int2ObjectOpenHashMap<ModeIndex> modes = new Int2ObjectOpenHashMap<>();
    private final Map<String, Integer> ordinals = new HashMap<>();
    private final List<String> ids = new ArrayList<>();
    private final BitSet active = new BitSet();

    static SubstringCandidateIndex build(
            Map<Integer, ? extends Map<String, String>> textsByMode) {
        SubstringCandidateIndex built = new SubstringCandidateIndex();
        for (Map.Entry<Integer, ? extends Map<String, String>> mode : textsByMode.entrySet()) {
            int m = mode.getKey();
            for (Map.Entry<String, String> entry : mode.getValue().entrySet()) {
                built.index(m, entry.getKey(), entry.getValue());
            }
        }
        return built;
    }

    static SubstringCandidateIndex build(int mode, Map<String, String> texts) {
        SubstringCandidateIndex built = new SubstringCandidateIndex();
        for (Map.Entry<String, String> entry : texts.entrySet()) {
            built.index(mode, entry.getKey(), entry.getValue());
        }
        return built;
    }

    void index(int mode, String id, String text) {
        if (text == null) return;
        Integer existing = ordinals.get(id);
        int ordinal;
        if (existing == null) {
            ordinal = ids.size();
            ids.add(id);
            ordinals.put(id, ordinal);
        } else {
            ordinal = existing;
        }
        active.set(ordinal);
        ModeIndex index = modes.get(mode);
        if (index == null) {
            index = new ModeIndex();
            modes.put(mode, index);
        }
        index.indexed.set(ordinal);
        addBigrams(index.bigrams, text, ordinal);
        addTrigrams(index.trigrams, text, ordinal);
    }

    List<String> candidates(int mode, String query) {
        ModeIndex index = modes.get(mode);
        if (index == null || query == null || query.isEmpty()) return List.of();
        BitSet candidates;
        int len = query.length();
        if (len == 1) {
            candidates = (BitSet) index.indexed.clone();
        } else if (len == BIGRAM) {
            BitSet posting = index.bigrams.get(packBigram(query, 0));
            if (posting == null) return List.of();
            candidates = (BitSet) posting.clone();
        } else {
            candidates = intersectTrigrams(index.trigrams, query);
            if (candidates == null || candidates.isEmpty()) return List.of();
        }
        candidates.and(active);
        int count = candidates.cardinality();
        if (count == 0) return List.of();
        List<String> result = new ArrayList<>(count);
        for (int bit = candidates.nextSetBit(0); bit >= 0;
             bit = candidates.nextSetBit(bit + 1)) {
            result.add(ids.get(bit));
        }
        return List.copyOf(result);
    }

    static boolean shouldUseIndex(boolean indexReady, int indexedCandidates,
                                  int searchableEntries, int maximumPercent) {
        if (!indexReady || searchableEntries <= 0) return false;
        return indexedCandidates * 100L <= searchableEntries * (long) maximumPercent;
    }

    void remove(String id) {
        Integer ordinal = ordinals.get(id);
        if (ordinal != null) active.clear(ordinal);
    }

    void clearMode(int mode) {
        modes.remove(mode);
    }

    void clear() {
        modes.clear();
        ordinals.clear();
        ids.clear();
        active.clear();
    }

    private static int packBigram(String text, int offset) {
        return (text.charAt(offset) << 16) | text.charAt(offset + 1);
    }

    private static long packTrigram(String text, int offset) {
        return ((long) text.charAt(offset) << 32)
                | ((long) text.charAt(offset + 1) << 16)
                | text.charAt(offset + 2);
    }

    private static void addBigrams(Int2ObjectOpenHashMap<BitSet> postings, String text, int ordinal) {
        int end = text.length() - BIGRAM;
        if (end < 0) return;
        int previous = -1;
        for (int offset = 0; offset <= end; offset++) {
            int key = packBigram(text, offset);
            if (key == previous) continue;
            BitSet bits = postings.get(key);
            if (bits == null) {
                bits = new BitSet();
                postings.put(key, bits);
            }
            bits.set(ordinal);
            previous = key;
        }
    }

    private static void addTrigrams(Long2ObjectOpenHashMap<BitSet> postings, String text, int ordinal) {
        int end = text.length() - TRIGRAM;
        if (end < 0) return;
        long previous = -1L;
        for (int offset = 0; offset <= end; offset++) {
            long key = packTrigram(text, offset);
            if (key == previous) continue;
            BitSet bits = postings.get(key);
            if (bits == null) {
                bits = new BitSet();
                postings.put(key, bits);
            }
            bits.set(ordinal);
            previous = key;
        }
    }

    private static BitSet intersectTrigrams(Long2ObjectOpenHashMap<BitSet> postings, String query) {
        int count = query.length() - TRIGRAM + 1;
        if (count == 1) {
            BitSet only = postings.get(packTrigram(query, 0));
            return only == null ? null : (BitSet) only.clone();
        }
        BitSet[] lists = new BitSet[count];
        int smallestIdx = 0;
        int smallestLen = Integer.MAX_VALUE;
        for (int i = 0; i < count; i++) {
            BitSet posting = postings.get(packTrigram(query, i));
            if (posting == null) return null;
            lists[i] = posting;
            int approxLen = posting.length();
            if (approxLen < smallestLen) {
                smallestLen = approxLen;
                smallestIdx = i;
            }
        }
        BitSet result = (BitSet) lists[smallestIdx].clone();
        for (int i = 0; i < count; i++) {
            if (i == smallestIdx) continue;
            result.and(lists[i]);
            if (result.isEmpty()) return result;
        }
        return result;
    }
}
