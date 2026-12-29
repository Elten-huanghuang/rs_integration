package com.huanghuang.rsintegration.network.binding;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class MachineFavoritesSavedData extends SavedData {
    static final String NAME = "rsi_machine_favorites";
    public static final int MAX_FAVORITES = 64;
    public static final int MAX_BLOCKED = 4096;

    private final Map<UUID, List<MachineFavoriteKey>> byPlayer = new LinkedHashMap<>();
    private final Map<UUID, Set<MachineFavoriteKey>> blockedByPlayer = new LinkedHashMap<>();

    public static final int MAX_PRIORITY = 99;
    private final Map<UUID, Map<MachineFavoriteKey, Integer>> priorities = new LinkedHashMap<>();

    MachineFavoritesSavedData() {}

    public Map<MachineFavoriteKey, Integer> priorities(UUID player) {
        return Map.copyOf(priorities.getOrDefault(player, Map.of()));
    }

    public int priority(UUID player, MachineFavoriteKey key) {
        return priorities.getOrDefault(player, Map.of()).getOrDefault(key, 0);
    }

    public int priorityFingerprint(UUID player) {
        int hash = 1;
        for (var entry : priorities.getOrDefault(player, Map.of()).entrySet()) {
            hash = hash * 31 + entry.getKey().hashCode();
            hash = hash * 31 + entry.getValue();
        }
        return hash;
    }

    public boolean setPriority(UUID player, MachineFavoriteKey key, int priority) {
        if (priority < -MAX_PRIORITY || priority > MAX_PRIORITY) return false;
        if (priority == priority(player, key)) return false;
        var values = priorities.computeIfAbsent(player, ignored -> new LinkedHashMap<>());
        if (priority == 0) {
            values.remove(key);
            if (values.isEmpty()) priorities.remove(player);
        } else {
            if (values.size() >= MAX_BLOCKED && !values.containsKey(key)) return false;
            values.put(key, priority);
        }
        setDirty();
        return true;
    }

    public static MachineFavoritesSavedData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                MachineFavoritesSavedData::load, MachineFavoritesSavedData::new, NAME);
    }

    @Override
    public CompoundTag save(CompoundTag tag) {
        ListTag players = new ListTag();
        Set<UUID> playerIds = new LinkedHashSet<>(byPlayer.keySet());
        playerIds.addAll(blockedByPlayer.keySet());
        playerIds.addAll(priorities.keySet());
        for (UUID playerId : playerIds) {
            List<MachineFavoriteKey> favorites = byPlayer.getOrDefault(playerId, List.of());
            Set<MachineFavoriteKey> blocked = blockedByPlayer.getOrDefault(playerId, Set.of());
            var values = priorities.getOrDefault(playerId, Map.of());
            if (favorites.isEmpty() && blocked.isEmpty() && values.isEmpty()) continue;
            CompoundTag encodedPlayer = new CompoundTag();
            encodedPlayer.putUUID("player", playerId);
            ListTag encodedFavorites = new ListTag();
            for (MachineFavoriteKey key : favorites) encodedFavorites.add(key.save());
            encodedPlayer.put("favorites", encodedFavorites);
            ListTag encodedBlocked = new ListTag();
            for (MachineFavoriteKey key : blocked) encodedBlocked.add(key.save());
            encodedPlayer.put("blocked", encodedBlocked);
            ListTag encodedPriorities = new ListTag();
            values.forEach((key, priority) -> {
                var entry = key.save();
                entry.putInt("priority", priority);
                encodedPriorities.add(entry);
            });
            encodedPlayer.put("priorities", encodedPriorities);
            players.add(encodedPlayer);
        }
        tag.put("players", players);
        return tag;
    }

    static MachineFavoritesSavedData load(CompoundTag tag) {
        MachineFavoritesSavedData data = new MachineFavoritesSavedData();
        ListTag players = tag.getList("players", Tag.TAG_COMPOUND);
        for (int playerIndex = 0; playerIndex < players.size(); playerIndex++) {
            CompoundTag encodedPlayer = players.getCompound(playerIndex);
            if (!encodedPlayer.hasUUID("player")) continue;
            UUID playerId = encodedPlayer.getUUID("player");
            var values = new LinkedHashMap<MachineFavoriteKey, Integer>();
            for (var raw : encodedPlayer.getList("priorities", Tag.TAG_COMPOUND)) {
                if (values.size() >= MAX_BLOCKED) break;
                var entry = (CompoundTag) raw;
                var key = MachineFavoriteKey.load(entry);
                int priority = entry.getInt("priority");
                if (key != null && priority != 0 && priority >= -MAX_PRIORITY && priority <= MAX_PRIORITY)
                    values.put(key, priority);
            }
            if (!values.isEmpty()) data.priorities.put(playerId, values);
            ListTag encodedFavorites = encodedPlayer.getList("favorites", Tag.TAG_COMPOUND);
            List<MachineFavoriteKey> favorites = new ArrayList<>(MAX_FAVORITES);
            Set<MachineFavoriteKey> unique = new HashSet<>();
            for (int index = 0; index < encodedFavorites.size()
                    && favorites.size() < MAX_FAVORITES; index++) {
                MachineFavoriteKey key = MachineFavoriteKey.load(encodedFavorites.getCompound(index));
                if (key != null && unique.add(key)) favorites.add(key);
            }
            if (!favorites.isEmpty()) data.byPlayer.put(playerId, favorites);
            ListTag encodedBlocked = encodedPlayer.getList("blocked", Tag.TAG_COMPOUND);
            Set<MachineFavoriteKey> blocked = new LinkedHashSet<>();
            for (int index = 0; index < encodedBlocked.size(); index++) {
                MachineFavoriteKey key = MachineFavoriteKey.load(encodedBlocked.getCompound(index));
                if (key != null) blocked.add(key);
            }
            if (!blocked.isEmpty()) data.blockedByPlayer.put(playerId, blocked);
        }
        return data;
    }

    public List<MachineFavoriteKey> getFavorites(UUID playerId) {
        List<MachineFavoriteKey> favorites = byPlayer.get(playerId);
        return favorites == null ? List.of() : List.copyOf(favorites);
    }

    public ToggleResult toggle(UUID playerId, MachineFavoriteKey key) {
        List<MachineFavoriteKey> favorites = byPlayer.computeIfAbsent(
                playerId, ignored -> new ArrayList<>(MAX_FAVORITES));
        if (favorites.remove(key)) {
            if (favorites.isEmpty()) byPlayer.remove(playerId);
            setDirty();
            return ToggleResult.REMOVED;
        }
        if (favorites.size() >= MAX_FAVORITES) return ToggleResult.LIMIT_REACHED;
        favorites.add(key);
        setDirty();
        return ToggleResult.ADDED;
    }

    public boolean remove(UUID playerId, MachineFavoriteKey key) {
        boolean removedBlocked = removeBlocked(playerId, key);
        boolean removedPriority = setPriority(playerId, key, 0);
        List<MachineFavoriteKey> favorites = byPlayer.get(playerId);
        if (favorites == null || !favorites.remove(key)) return removedBlocked || removedPriority;
        if (favorites.isEmpty()) byPlayer.remove(playerId);
        setDirty();
        return true;
    }

    /**
     * A machine binding is identified by its dimension and position. The
     * display key may change when a mod updates or a legacy binding migrates,
     * so unbinding must not leave an old favorite behind on that basis.
     */
    public boolean removeAt(UUID playerId, ResourceLocation dimension, BlockPos pos) {
        List<MachineFavoriteKey> favorites = byPlayer.get(playerId);
        boolean removed = favorites != null && favorites.removeIf(favorite ->
                favorite.dimension().equals(dimension) && favorite.pos().equals(pos));
        if (removed && favorites.isEmpty()) byPlayer.remove(playerId);
        Set<MachineFavoriteKey> blocked = blockedByPlayer.get(playerId);
        boolean removedBlocked = blocked != null && blocked.removeIf(key ->
                key.dimension().equals(dimension) && key.pos().equals(pos));
        if (blocked != null && blocked.isEmpty()) blockedByPlayer.remove(playerId);
        var values = priorities.get(playerId);
        boolean removedPriority = values != null && values.keySet().removeIf(key ->
                key.dimension().equals(dimension) && key.pos().equals(pos));
        if (values != null && values.isEmpty()) priorities.remove(playerId);
        if (removed || removedBlocked || removedPriority) {
            setDirty();
            return true;
        }
        return false;
    }

    /** 仅由确认原物理方块未替换的模式迁移调用，包含离线玩家。 */
    void migrateKey(MachineFavoriteKey before, MachineFavoriteKey after) {
        if (before.equals(after)) return;
        boolean changed = false;
        for (List<MachineFavoriteKey> favorites : byPlayer.values()) {
            int index = favorites.indexOf(before);
            if (index < 0) continue;
            int existing = favorites.indexOf(after);
            if (existing >= 0 && existing < index) favorites.remove(index);
            else {
                if (existing > index) favorites.remove(existing);
                favorites.set(index, after);
            }
            changed = true;
        }
        for (Set<MachineFavoriteKey> blocked : blockedByPlayer.values()) {
            if (blocked.remove(before)) {
                blocked.add(after);
                changed = true;
            }
        }
        for (var values : priorities.values()) {
            Integer value = values.remove(before);
            if (value != null) {
                values.put(after, value);
                changed = true;
            }
        }
        if (changed) setDirty();
    }

    /** 被销毁的已绑定物理机器不能把旧偏好遗留给原址新机器。 */
    void removeEverywhereAt(ResourceLocation dimension, BlockPos pos) {
        Set<UUID> players = new HashSet<>(byPlayer.keySet());
        players.addAll(blockedByPlayer.keySet());
        players.addAll(priorities.keySet());
        for (UUID player : players) removeAt(player, dimension, pos);
    }

    public List<MachineFavoriteKey> getBlocked(UUID playerId) {
        Set<MachineFavoriteKey> blocked = blockedByPlayer.get(playerId);
        return blocked == null ? List.of() : List.copyOf(blocked);
    }

    public boolean isBlocked(UUID playerId, MachineFavoriteKey key) {
        Set<MachineFavoriteKey> blocked = blockedByPlayer.get(playerId);
        return blocked != null && blocked.contains(key);
    }

    public ToggleResult toggleBlocked(UUID playerId, MachineFavoriteKey key) {
        Set<MachineFavoriteKey> blocked = blockedByPlayer.computeIfAbsent(
                playerId, ignored -> new LinkedHashSet<>());
        if (blocked.remove(key)) {
            if (blocked.isEmpty()) blockedByPlayer.remove(playerId);
            setDirty();
            return ToggleResult.REMOVED;
        }
        blocked.add(key);
        setDirty();
        return ToggleResult.ADDED;
    }

    /** 批量设置自动化黑名单，只在内容变化时标脏。 */
    public int setBlocked(UUID playerId, Collection<MachineFavoriteKey> keys,
                          boolean shouldBlock) {
        if (keys == null || keys.isEmpty()) return 0;
        if (!shouldBlock) {
            Set<MachineFavoriteKey> blocked = blockedByPlayer.get(playerId);
            if (blocked == null) return 0;
            int before = blocked.size();
            blocked.removeAll(keys);
            int changed = before - blocked.size();
            if (changed > 0) {
                if (blocked.isEmpty()) blockedByPlayer.remove(playerId);
                setDirty();
            }
            return changed;
        }

        Set<MachineFavoriteKey> blocked = blockedByPlayer.computeIfAbsent(
                playerId, ignored -> new LinkedHashSet<>());
        int before = blocked.size();
        blocked.addAll(keys);
        int changed = blocked.size() - before;
        if (changed > 0) setDirty();
        return changed;
    }

    private boolean removeBlocked(UUID playerId, MachineFavoriteKey key) {
        Set<MachineFavoriteKey> blocked = blockedByPlayer.get(playerId);
        if (blocked == null || !blocked.remove(key)) return false;
        if (blocked.isEmpty()) blockedByPlayer.remove(playerId);
        setDirty();
        return true;
    }

    public enum ToggleResult {
        ADDED,
        REMOVED,
        LIMIT_REACHED
    }
}
