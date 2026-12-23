package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;

import java.util.LinkedHashSet;
import java.util.Set;

/** Per-player permanent collection. Stores registry IDs, never entity instances or entity NBT. */
final class GooseProgress {
    private static final String KEY = "rs_integration:goose_collection";
    private static final String IDS = "EntityIds";
    private static final String WORN_SINCE_FEED = "WornSinceFeedTicks";
    private final CompoundTag data;

    GooseProgress(CompoundTag persisted) {
        if (!persisted.contains(KEY, Tag.TAG_COMPOUND)) persisted.put(KEY, new CompoundTag());
        data = persisted.getCompound(KEY);
    }

    Set<ResourceLocation> ids() {
        LinkedHashSet<ResourceLocation> result = new LinkedHashSet<>();
        ListTag list = data.getList(IDS, Tag.TAG_STRING);
        for (int i = 0; i < list.size(); i++) {
            ResourceLocation id = ResourceLocation.tryParse(list.getString(i));
            if (id != null) result.add(id);
        }
        return result;
    }

    int choice() { return data.contains("TitleChoice") ? data.getInt("TitleChoice") : GooseState.AUTO; }
    void choice(int value) { if (value == GooseState.AUTO) data.remove("TitleChoice"); else data.putInt("TitleChoice", value); }

    long feedCount() { return data.getLong("FeedCount"); }
    int unlockedTitles() { return data.getInt("UnlockedTitles"); }
    int unlockTitles(int mask) {
        int unlocked = unlockedTitles() | mask;
        data.putInt("UnlockedTitles", unlocked);
        return unlocked;
    }

    long selfFeedAttempts() { return data.getLong("SelfFeedAttempts"); }
    void recordSelfFeedAttempt() {
        long attempts = selfFeedAttempts();
        if (attempts < Long.MAX_VALUE) data.putLong("SelfFeedAttempts", attempts + 1);
    }

    boolean themeRewarded() { return data.getBoolean("ThemeRewarded"); }
    boolean themePending() { return data.getBoolean("ThemePending"); }
    boolean claimThemeReward() {
        if (themeRewarded()) return false;
        data.putBoolean("ThemeRewarded", true);
        data.putBoolean("ThemePending", true);
        return true;
    }
    void markThemeDelivered() { data.putBoolean("ThemePending", false); }

    boolean preferGoose() { return data.getBoolean("PreferGoose"); }
    void preferGoose(boolean value) {
        if (value) data.putBoolean("PreferGoose", true);
        else data.remove("PreferGoose");
    }

    long repeated(ResourceLocation id) { return data.getCompound("ByType").getLong(id.toString()); }

    void wornTick(long ticks) {
        if (ticks <= 0) return;
        long streak = wornSinceFeedTicks();
        long value = data.getLong("WornTicks");
        data.putLong("WornTicks", value > Long.MAX_VALUE - ticks ? Long.MAX_VALUE : value + ticks);
        data.putLong(WORN_SINCE_FEED, streak > Long.MAX_VALUE - ticks ? Long.MAX_VALUE : streak + ticks);
    }

    long wornTicks() { return data.getLong("WornTicks"); }

    /** Wearing duration accumulated since the last feed (inherits total wornTicks if never fed). */
    long wornSinceFeedTicks() {
        if (!data.contains(WORN_SINCE_FEED, Tag.TAG_LONG)) {
            return feedCount() == 0 ? wornTicks() : 0L;
        }
        return data.getLong(WORN_SINCE_FEED);
    }

    boolean rapid(long now) {
        long[] recent = data.getLongArray("RecentFeedTicks");
        if (recent.length < 10) return false;
        long delta = now - recent[0];
        return delta >= 0L && delta <= 200L;
    }

    void recordRapid(long now) {
        long[] old = data.getLongArray("RecentFeedTicks");
        int n = Math.min(old.length, 9);
        long[] next = new long[n + 1];
        if (n > 0) System.arraycopy(old, old.length - n, next, 0, n);
        next[n] = now;
        data.putLongArray("RecentFeedTicks", next);
    }

    long record(ResourceLocation id) {
        long old = repeated(id);
        CompoundTag byType = data.getCompound("ByType");
        if (old < Long.MAX_VALUE) byType.putLong(id.toString(), old + 1);
        data.put("ByType", byType);
        long count = feedCount();
        if (count < Long.MAX_VALUE) data.putLong("FeedCount", count + 1);
        data.putLong(WORN_SINCE_FEED, 0L);
        return old == Long.MAX_VALUE ? Long.MAX_VALUE : old + 1;
    }

    boolean add(ResourceLocation id) {
        Set<ResourceLocation> old = ids();
        if (!old.add(id)) return false;
        ListTag list = new ListTag();
        old.stream().map(ResourceLocation::toString).sorted().map(StringTag::valueOf).forEach(list::add);
        data.put(IDS, list);
        return true;
    }
}
