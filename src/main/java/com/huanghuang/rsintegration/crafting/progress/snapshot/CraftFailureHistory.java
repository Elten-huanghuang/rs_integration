package com.huanghuang.rsintegration.crafting.progress.snapshot;

import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.world.item.ItemStack;
import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.Set;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Session-local failure history, separate from live HUD/status reconciliation. */
public final class CraftFailureHistory {
    public static final int MAX_ENTRIES = 8;
    private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>();
    private final Set<UUID> seen = new HashSet<>();

    public boolean record(CraftProgressSnapshot snapshot, ItemStack target) {
        return record(snapshot, target, CraftFailureContext.unknown("unknown"));
    }

    public boolean record(CraftProgressSnapshot snapshot, ItemStack target, CraftFailureContext context) {
        return record(snapshot, target, context, null);
    }

    public boolean record(CraftProgressSnapshot snapshot, ItemStack target, CraftFailureContext context,
                   @Nullable StorageReference network) {
        if (snapshot.result() != CraftProgressSnapshot.Result.FAILED || !seen.add(snapshot.craftId())) return false;
        entries.put(snapshot.craftId(), new Entry(snapshot, target, context, network));
        while (entries.size() > MAX_ENTRIES) entries.remove(entries.keySet().iterator().next());
        return true;
    }

    public List<CraftProgressSnapshot> snapshots() {
        return entries.values().stream().map(Entry::snapshot).toList();
    }

    public ItemStack target(UUID id) {
        Entry entry = entries.get(id);
        return entry == null ? ItemStack.EMPTY : entry.target().copy();
    }

    public void remove(UUID id) { entries.remove(id); }
    public boolean seen(UUID id) { return seen.contains(id); }
    public Entry get(UUID id) { return entries.get(id); }
    public void clear() { entries.clear(); seen.clear(); }

    public record Entry(CraftProgressSnapshot snapshot, ItemStack target, CraftFailureContext context,
                 @Nullable StorageReference network) {
        public Entry { target = target.copy(); }
        @Override public ItemStack target() { return target.copy(); }
    }
}
