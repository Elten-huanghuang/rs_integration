package com.huanghuang.rsintegration.machine.client;



import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import com.huanghuang.rsintegration.network.machine.MachineAutomationBlockTogglePacket;
import com.huanghuang.rsintegration.network.machine.MachineAutomationBlockBatchPacket;
import com.huanghuang.rsintegration.network.machine.MachineFavoriteTogglePacket;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Client-neutral machine favorite and automation-block state. */
public final class MachinePreferenceClient {
    private static List<MachineFavoriteKey> favorites = List.of();
    private static List<MachineFavoriteKey> blocked = List.of();

    // 仅在客户端主线程访问；增量回包无需重建整个偏好快照。
    private static final Map<MachineFavoriteKey, Integer> priorities = new HashMap<>();

    private MachinePreferenceClient() {}

    public static int priority(BindingInfo info) {
        return priorities.getOrDefault(MachineFavoriteKey.from(info), 0);
    }

    public static void adjustPriority(BindingInfo info, int delta) {
        if (info == null || (delta != -1 && delta != 1)) return;
        var key = MachineFavoriteKey.from(info);
        int next = priorities.getOrDefault(key, 0) + delta;
        if (next < -MachineFavoritesSavedData.MAX_PRIORITY || next > MachineFavoritesSavedData.MAX_PRIORITY) return;
        NetworkHandler.CHANNEL.sendToServer(new MachineAutomationBlockTogglePacket(key, delta));
    }

    public static void update(List<MachineFavoriteKey> synchronizedFavorites,
                              List<MachineFavoriteKey> synchronizedBlocked) {
        update(synchronizedFavorites, synchronizedBlocked, Map.of());
    }

    public static void update(List<MachineFavoriteKey> synchronizedFavorites,
                              List<MachineFavoriteKey> synchronizedBlocked,
                              Map<MachineFavoriteKey, Integer> synchronizedPriorities) {
        priorities.clear();
        priorities.putAll(synchronizedPriorities);
        favorites = List.copyOf(synchronizedFavorites);
        blocked = List.copyOf(synchronizedBlocked);
    }

    public static void updatePriority(MachineFavoriteKey key, int value) {
        if (value == 0) priorities.remove(key);
        else priorities.put(key, value);
    }

    public static List<MachineFavoriteKey> favorites() {
        return favorites;
    }

    /** 本地预先修改和服务端同步都会替换整个不可变快照。 */
    public static List<MachineFavoriteKey> blockedSnapshot() {
        return blocked;
    }

    public static List<BindingInfo> resolveFavorites(
            List<BindingInfo> availableBindings) {
        if (availableBindings == null || availableBindings.isEmpty()) {
            return List.of();
        }
        List<BindingInfo> result = new ArrayList<>(favorites.size());
        for (MachineFavoriteKey favorite : favorites) {
            for (BindingInfo info : availableBindings) {
                if (favorite.matches(info) && !isBlocked(info)) {
                    result.add(info);
                    break;
                }
            }
        }
        return List.copyOf(result);
    }

    public static boolean isFavorite(BindingInfo info) {
        return info != null && favorites.contains(MachineFavoriteKey.from(info));
    }

    public static boolean isBlocked(BindingInfo info) {
        return info != null && isBlocked(
                info.dim(), info.pos(), info.blockKey());
    }

    public static boolean isBlocked(BindingStorage.BindingEntry entry) {
        return entry != null && isBlocked(
                entry.dim(), entry.pos(), entry.blockKey());
    }

    public static boolean isBlocked(ResourceLocation dim,
                                    BlockPos pos,
                                    String blockKey) {
        return dim != null && pos != null && blockKey != null
                && blocked.contains(new MachineFavoriteKey(dim, pos, blockKey));
    }

    public static void requestFavoriteToggle(BindingInfo info) {
        if (info == null) return;
        MachineFavoriteKey key = MachineFavoriteKey.from(info);
        List<MachineFavoriteKey> optimistic = new ArrayList<>(favorites);
        if (!optimistic.remove(key)) optimistic.add(key);
        favorites = List.copyOf(optimistic);
        NetworkHandler.CHANNEL.sendToServer(new MachineFavoriteTogglePacket(key));
    }

    public static void requestAutomationBlockToggle(BindingInfo info) {
        if (info == null) return;
        MachineFavoriteKey key = MachineFavoriteKey.from(info);
        List<MachineFavoriteKey> optimistic = new ArrayList<>(blocked);
        if (!optimistic.remove(key)) optimistic.add(key);
        blocked = List.copyOf(optimistic);
        NetworkHandler.CHANNEL.sendToServer(
                new MachineAutomationBlockTogglePacket(key));
    }

    /** 批量设置状态，一次网络包完成框选拉黑。 */
    public static void requestAutomationBlocked(List<BindingInfo> infos,
                                                boolean shouldBlock) {
        if (infos == null || infos.isEmpty()) return;
        LinkedHashSet<MachineFavoriteKey> updated = new LinkedHashSet<>(blocked);
        List<MachineFavoriteKey> changed = new ArrayList<>();
        for (BindingInfo info : infos) {
            if (info == null) continue;
            MachineFavoriteKey key = MachineFavoriteKey.from(info);
            boolean present = updated.contains(key);
            if (present == shouldBlock) continue;
            if (shouldBlock) updated.add(key);
            else updated.remove(key);
            changed.add(key);
        }
        if (changed.isEmpty()) return;
        blocked = List.copyOf(updated);
        NetworkHandler.CHANNEL.sendToServer(
                new MachineAutomationBlockBatchPacket(changed, shouldBlock));
    }

    public static void clear() {
        priorities.clear();
        favorites = List.of();
        blocked = List.of();
    }
}
