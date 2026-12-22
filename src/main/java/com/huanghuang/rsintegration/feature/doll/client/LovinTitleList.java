package com.huanghuang.rsintegration.feature.doll.client;

import java.util.function.IntConsumer;

import static com.huanghuang.rsintegration.feature.doll.LovinState.AUTO;
import static com.huanghuang.rsintegration.feature.doll.LovinState.COUNT;
import static com.huanghuang.rsintegration.feature.doll.LovinState.HIDDEN;

/** A filtered view of server title IDs. Neither scrolling nor a locked preview changes the equipped title. */
final class LovinTitleList {
    static final int ORDINARY = (1 << 12) - 1;
    private static final int ALL = (1 << COUNT) - 1;

    enum Filter {
        ALL("all"), UNLOCKED("unlocked"), SPECIAL("special");

        final String key;

        Filter(String key) {
            this.key = key;
        }
    }

    private Filter filter = Filter.ALL;
    private int available, unlocked;
    private int shown = HIDDEN, preview = HIDDEN;

    void sync(int available, int unlocked, int shown) {
        this.available = available & ALL;
        this.unlocked = unlocked & this.available;
        this.shown = contains(this.unlocked, shown) ? shown : HIDDEN;
        if (!contains(this.available, preview) || unlocked(preview)) preview = HIDDEN;
    }

    Filter filter() {
        return filter;
    }

    void filter(Filter value) {
        filter = value;
    }

    int displayed() {
        return preview == HIDDEN ? shown : preview;
    }

    int total() {
        return Integer.bitCount(available);
    }

    int unlockedCount() {
        return Integer.bitCount(unlocked);
    }

    boolean unlocked(int index) {
        return contains(unlocked, index);
    }

    private static boolean contains(int mask, int index) {
        return index >= 0 && index < COUNT && (mask & (1 << index)) != 0;
    }

    private int visible() {
        return switch (filter) {
            case ALL -> available;
            case UNLOCKED -> unlocked;
            case SPECIAL -> available & ~ORDINARY;
        };
    }

    int size() {
        return Integer.bitCount(visible());
    }

    /** Returns the original title ID even when unavailable entries leave holes in the list. */
    int titleAt(int row) {
        int mask = visible();
        if (row < 0 || row >= Integer.bitCount(mask)) return -1;
        for (int i = 0; i < row; i++) mask &= mask - 1;
        return Integer.numberOfTrailingZeros(mask);
    }

    int initialOffset() {
        int index = displayed();
        if (!contains(visible(), index)) return 0;
        return Math.max(0, Integer.bitCount(visible() & ((1 << index) - 1)) - 2);
    }

    void choose(int index, IntConsumer submit) {
        if (index != AUTO && index != HIDDEN) {
            if (!contains(visible(), index)) return;
            if (!unlocked(index)) {
                preview = index;
                return;
            }
        }
        preview = HIDDEN;
        submit.accept(index);
    }
}
