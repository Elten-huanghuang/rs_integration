package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.network.binding.model.MachineTypeCompatibility;
import com.huanghuang.rsintegration.machine.MachineStatusKey;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.regex.Pattern;

/** 客户端机器名称解析：优先读取实际绑定方块，缺失时才回退到类型标签。 */
@OnlyIn(Dist.CLIENT)
public final class MachineDisplayNameResolver {
    private static final Pattern MACHINE_LOCATION = Pattern.compile("([^@]+)@\\s*(-?\\d+),\\s*(-?\\d+),\\s*(-?\\d+)(?: \\(\\+\\d+\\))?");

    private MachineDisplayNameResolver() {}

    public static Component displayName(BindingInfo info) {
        if (!info.customName().isEmpty()) return Component.literal(info.customName());
        return defaultDisplayName(info);
    }

    public static Component defaultDisplayName(BindingInfo info) {
        return BindingEventHandler.resolveBlockName(
                info.blockKey(), info.blockRegKey(), info.displayStack());
    }

    public static String displayText(BindingInfo info) {
        return displayName(info).getString();
    }

    /** 优先使用实际机器；没有实际位置时，只显示能从注册目标确定的方块名称。 */
    public static Component displayName(String typeId, String recipeId, String machineLocation) {
        Minecraft client = Minecraft.getInstance();
        var level = client == null ? null : client.level;
        MachineStatusKey location = parseLocation(machineLocation);
        if (location != null) {
            BindingInfo binding = BindingCache.getInstance().getByLocation(location);
            if (binding != null) return displayName(binding);
            if (level != null && level.dimension().location().equals(location.dimension())
                    && level.hasChunkAt(location.pos())) {
                var state = level.getBlockState(location.pos());
                if (!state.isAir()) return state.getBlock().getName();
            }
        }

        ModType type = ModType.findById(typeId);
        if (type != null && type != ModType.GENERIC && !type.isVirtual()) {
            ResourceLocation id = ResourceLocation.tryParse(recipeId);
            Recipe<?> recipe = level == null || id == null ? null : level.getRecipeManager().byKey(id).orElse(null);
            Component name = BindingEventHandler.findRegisteredMachineName(type, recipe);
            if (name != null) return name;
        }
        return Component.translatableWithFallback(SharedText.machineTypeKey(typeId), typeId.replace('_', ' '));
    }

    @Nullable
    private static MachineStatusKey parseLocation(String label) {
        var match = MACHINE_LOCATION.matcher(label);
        if (!match.matches()) return null;
        ResourceLocation dimension = ResourceLocation.tryParse(match.group(1));
        if (dimension == null) return null;
        try {
            return new MachineStatusKey(dimension, new BlockPos(Integer.parseInt(match.group(2)),
                    Integer.parseInt(match.group(3)), Integer.parseInt(match.group(4))));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * 从当前绑定中寻找最贴近配方的一台机器。
     * 配方路径中的机器子类型只用于同类型多机器场景的排序，不参与类型判定。
     */
    @Nullable
    public static BindingInfo findBestBinding(
            @Nullable ModType type, @Nullable ResourceLocation recipeId) {
        if (type == null || type == ModType.GENERIC || type.isVirtual()) return null;
        BindingInfo best = null;
        int bestScore = Integer.MIN_VALUE;
        BindingInfo blockedFallback = null;
        int blockedFallbackScore = Integer.MIN_VALUE;
        for (BindingInfo info : BindingCache.getInstance().getAll()) {
            ModType bindingType = ModType.fromBlockKey(info.blockKey());
            if (bindingType == null
                    || !MachineTypeCompatibility.isCompatible(
                    type.id(), bindingType.id())) {
                continue;
            }

            int score = subtypeScore(info.blockKey(), recipeId);
            if (MachinePreferenceClient.isBlocked(info)) {
                if (score > blockedFallbackScore) {
                    blockedFallback = info;
                    blockedFallbackScore = score;
                }
                continue;
            }
            if (info.displayStack() != null && !info.displayStack().isEmpty()) score += 5;
            if (score > bestScore) {
                best = info;
                bestScore = score;
            }
        }
        return best != null ? best : blockedFallback;
    }

    @Nullable
    public static Component findDisplayName(
            @Nullable ModType type, @Nullable ResourceLocation recipeId) {
        BindingInfo binding = findBestBinding(type, recipeId);
        return binding == null ? null : displayName(binding);
    }

    private static int subtypeScore(@Nullable String blockKey,
                                    @Nullable ResourceLocation recipeId) {
        if (blockKey == null || recipeId == null) return 0;
        String path = recipeId.getPath().toLowerCase(Locale.ROOT);
        int separator = path.indexOf('/');
        String category = separator > 0 ? path.substring(0, separator) : path;
        if (category.isEmpty() || "kjs".equals(category)) return 0;
        return blockKey.toLowerCase(Locale.ROOT).contains(category)
                ? 100 + category.length() : 0;
    }
}
