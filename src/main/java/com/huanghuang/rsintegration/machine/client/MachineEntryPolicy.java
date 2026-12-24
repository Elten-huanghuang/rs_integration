package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 侧栏机器入口是否可直接打开或操作。 */
public final class MachineEntryPolicy {
    static {
        registerFilter();
    }

    public static void registerFilter() {
        BindingCache.registerSelectabilityFilter(
                MachineEntryPolicy::isSelectable);
    }

    private MachineEntryPolicy() {}

    public static List<BindingInfo> selectableMachines() {
        var cache = BindingCache.getInstance();
        if (cache.getMachineCount() == 0) return Collections.emptyList();
        var list = new ArrayList<>(cache.getAll());
        list.removeIf(info -> !isSelectable(info));
        return list;
    }

    public static boolean isSelectable(BindingInfo info) {
        return info != null
                && BindingEventHandler.supportsGuiByInfo(info)
                && !MachinePreferenceClient.isBlocked(info);
    }
}
