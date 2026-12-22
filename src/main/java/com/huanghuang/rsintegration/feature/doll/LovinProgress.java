package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** All permanent facts live under Forge's PlayerPersisted compound, independent of the placed doll. */
final class LovinProgress {
    private static final String KEY = "rs_integration:lovin";
    private static final String GIFT = "Gift";
    private static final String FED = "Fed";
    private static final String UNLOCKED = "Titles";
    private static final String TICKS = "WornTicks";
    private static final String DEATHS = "Deaths";
    private static final String BOOKS = "Books";
    private static final String SELECTION = "Choice";
    private static final String PRIORITY = "PreferLovin";

    static final int COSMIC_TITLE = 1 << 12;
    static final int FAMILY = 1 << 13;
    static final int STAR_CRAFT = 1 << 14;
    static final int PATIENCE = 1 << 15;
    static final int QUEST = 1 << 16;
    static final int REFLECTION = 1 << 17;
    static final int DIFFICULTY = 1 << 18;
    static final int OUTDO = 1 << 19;
    static final int ANCESTOR = 1 << 20;
    static final long HOUR = 72_000L;
    private static final int ALL_TITLES = (1 << LovinState.COUNT) - 1;
    private final CompoundTag data;

    LovinProgress(CompoundTag playerPersisted) {
        if (!playerPersisted.contains(KEY, Tag.TAG_COMPOUND)) playerPersisted.put(KEY, new CompoundTag());
        data = playerPersisted.getCompound(KEY);
    }

    int fed() { return data.getInt(FED) & LovinFood.ALL; }
    int titles() { return data.getInt(UNLOCKED) & ALL_TITLES; }
    boolean awake() { return fed() == LovinFood.ALL; }
    long ticks() { return data.getLong(TICKS); }
    boolean pending() { return data.getByte(GIFT) == 1; }
    boolean gifted() { return data.getByte(GIFT) == 2; }

    boolean recordCraft(boolean valid, boolean cosmic) {
        boolean changed = valid && !pending() && !gifted();
        if (changed) data.putByte(GIFT, (byte) 1);
        if (cosmic && (titles() & STAR_CRAFT) == 0) {
            unlock(STAR_CRAFT);
            changed = true;
        }
        return changed;
    }

    void delivered() {
        if (pending()) data.putByte(GIFT, (byte) 2);
    }

    boolean feed(int index, int available) {
        if (index < 0 || index >= LovinFood.IDS.size()) return false;
        int bit = 1 << index;
        if ((available & bit) == 0 || (fed() & bit) != 0) return false;
        data.putInt(FED, fed() | bit);
        return true;
    }

    void death(boolean byBoss) {
        increment(DEATHS);
        if (byBoss) unlock(DIFFICULTY);
    }

    void killBoss() { unlock(OUTDO); }
    void openBook() { increment(BOOKS); }
    void reflect() { data.putBoolean("ReflectOnRespawn", true); }

    boolean takeReflection() {
        boolean queued = data.getBoolean("ReflectOnRespawn");
        data.remove("ReflectOnRespawn");
        return queued;
    }

    private void increment(String key) {
        int n = data.getInt(key);
        if (n < Integer.MAX_VALUE) data.putInt(key, n + 1);
    }

    boolean tick() {
        long ticks = ticks();
        if (ticks == Long.MAX_VALUE) return false;
        data.putLong(TICKS, ticks + 1);
        return (ticks + 1) % HOUR == 0;
    }

    private void unlock(int bits) {
        int old = titles();
        if ((old | bits) != old) data.putInt(UNLOCKED, old | bits);
    }

    static int availableTitles(int foods, boolean curios, boolean quests, boolean boss) {
        int ordinary = foods & LovinFood.ORDINARY;
        int mask = ordinary;
        if (ordinary != 0) mask |= FAMILY;
        if ((foods & LovinFood.COSMIC) != 0) {
            mask |= STAR_CRAFT;
            if (ordinary != 0) mask |= COSMIC_TITLE;
        }
        if (curios) {
            mask |= PATIENCE | REFLECTION | ANCESTOR;
            if (quests) mask |= QUEST;
            if (boss) mask |= DIFFICULTY | OUTDO;
        }
        return mask;
    }

    // Missing optional branches affect the current goal, never past unlocks or the 13-food awakening.
    void reconcile(int available, int hours, int books, int deaths) {
        int foods = fed();
        int mask = titles() | (foods & LovinFood.ORDINARY);
        int required = available & LovinFood.ORDINARY;
        if (required != 0 && (foods & required) == required) {
            mask |= FAMILY;
            if ((available & COSMIC_TITLE) != 0 && (foods & LovinFood.COSMIC) != 0) mask |= COSMIC_TITLE;
        }
        if ((available & PATIENCE) != 0 && ticks() >= hours * HOUR) mask |= PATIENCE;
        if ((available & QUEST) != 0 && data.getInt(BOOKS) >= books) mask |= QUEST;
        if ((available & REFLECTION) != 0 && data.getInt(DEATHS) >= deaths) mask |= REFLECTION;
        int needed = available & ~(ANCESTOR | STAR_CRAFT);
        if ((available & ANCESTOR) != 0 && (mask & needed) == needed) mask |= ANCESTOR;
        unlock(mask);
    }

    int choice() {
        String id = data.getString(SELECTION);
        if ("hidden".equals(id)) return LovinState.HIDDEN;
        int index = LovinAdvancements.TITLES.indexOf(id);
        return index >= 0 && LovinState.selectable(index, titles()) ? index : LovinState.AUTO;
    }

    boolean select(int id) {
        if (!LovinState.selectable(id, titles())) return false;
        if (id == LovinState.AUTO) data.remove(SELECTION);
        else data.putString(SELECTION, id < 0 ? "hidden" : LovinAdvancements.TITLES.get(id));
        preferLovin(id >= 0);
        return true;
    }

    boolean preferred() { return data.getBoolean(PRIORITY); }
    void preferLovin(boolean prefer) { data.putBoolean(PRIORITY, prefer); }
}
