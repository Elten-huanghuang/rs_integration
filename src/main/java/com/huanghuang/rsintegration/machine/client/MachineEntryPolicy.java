package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;

/** 侧栏机器入口是否可直接打开或操作。 */
public final class MachineEntryPolicy {
    static {
        registerFilter();
    }

    public static void registerFilter() {
        com.huanghuang.rsintegration.machine.client.data.BindingCache.registerSelectabilityFilter(
                MachineEntryPolicy::isSelectable);
    }

    private MachineEntryPolicy() {}

    public static java.util.List<BindingInfo> selectableMachines() {
        var cache = com.huanghuang.rsintegration.machine.client.data.BindingCache.getInstance();
        if (cache.getMachineCount() == 0) return java.util.Collections.emptyList();
        var list = new java.util.ArrayList<>(cache.getAll());
        list.removeIf(info -> !isSelectable(info));
        return list;
    }

    public static boolean isSelectable(BindingInfo info) {
        return info != null
                && BindingEventHandler.supportsGuiByInfo(info)
                && !MachinePreferenceClient.isBlocked(info);
    }
}
