package com.huanghuang.rsintegration.crafting.progress.snapshot;

import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

public record CraftFailureContext(ZonedDateTime receivedAt, String mode, Map<String, String> clientVersions) {
    public static final int MAX_REPORT_NODES = 32;

    public CraftFailureContext {
        clientVersions = Collections.unmodifiableMap(new LinkedHashMap<>(clientVersions));
    }

    public static CraftFailureContext capture(CraftProgressSnapshot snapshot, ItemStack target, Boolean graphMode) {
        ZonedDateTime received = ZonedDateTime.now();
        Map<String, String> versions = new LinkedHashMap<>();
        versions.put("minecraft", SharedConstants.getCurrentVersion().getName());
        Set<String> relevant = new LinkedHashSet<>();
        relevant.add("forge");
        relevant.add("rs_integration");
        if (!target.isEmpty()) relevant.add(BuiltInRegistries.ITEM.getKey(target.getItem()).getNamespace());
        for (var node : snapshot.nodes().stream().limit(MAX_REPORT_NODES).toList()) {
            if (relevant.size() >= 32) break;
            ResourceLocation recipe = ResourceLocation.tryParse(node.recipeId());
            if (recipe != null) relevant.add(recipe.getNamespace());
            ItemStack output = node.displayOutput();
            if (!output.isEmpty()) {
                relevant.add(BuiltInRegistries.ITEM.getKey(output.getItem()).getNamespace());
            }
            ResourceLocation adapter = ResourceLocation.tryParse(node.modTypeId());
            if (adapter != null) {
                String adapterModId = node.modTypeId().contains(":")
                        ? adapter.getNamespace() : adapter.getPath();
                // 跳过内部虚拟适配器名，避免占用模组抽样名额。
                if (!adapterModId.equals("generic") && !adapterModId.equals("integration_api")) {
                    relevant.add(adapterModId);
                }
            }
        }
        ModList mods = ModList.get();
        for (String id : relevant.stream().limit(32).toList()) {
            if (id.equals("minecraft")) continue;
            var mod = mods == null ? null : mods.getModContainerById(id).orElse(null);
            if (mod != null) {
                versions.put(id, mod.getModInfo().getVersion().toString());
            } else if (id.equals("forge") || id.equals("rs_integration")) {
                // 适配器名和命名空间不一定是已安装模组，只有核心模组明确标记未记录。
                versions.put(id, "unknown");
            }
        }
        return new CraftFailureContext(received, graphMode == null ? "unknown" : graphMode ? "graph" : "flat", versions);
    }

    public static CraftFailureContext unknown(String version) {
        return new CraftFailureContext(null, "unknown", Map.of("rs_integration", version));
    }
}
