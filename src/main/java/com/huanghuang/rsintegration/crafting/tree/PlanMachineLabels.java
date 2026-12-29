package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.machine.client.MachineDisplayNameResolver;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 计划步骤机器标签与紧凑数量格式化，供树视图与详情面板共享，避免 tree -> plan.client 反向依赖。 */
@OnlyIn(Dist.CLIENT)
public final class PlanMachineLabels {
    private static final Map<String, String> MOD_LABEL_CACHE = new ConcurrentHashMap<>();

    private PlanMachineLabels() {}

    public static String formatMachineLabel(PlanStep step) {
        if (step == null || step.modType() == null) return "?";
        String bound = findBoundMachineLabel(step.modType().id(), step.recipeId());
        String base = bound != null ? bound : formatModTypeLabel(step.modType().id());
        ParallelPlan parallel = step.parallelPlan();
        if (parallel == null || parallel.workers().isEmpty()) return base;
        StringBuilder details = new StringBuilder();
        if (parallel.workerCount() > 1) {
            details.append(parallel.workerCount()).append("台 ")
                    .append(parallel.shareSummary());
        }
        if (parallel.fuelItems() > 0L) {
            if (details.length() > 0) details.append(" · ");
            details.append("燃料×").append(parallel.fuelItems());
        }
        if (parallel.catalystItems() > 0L) {
            if (details.length() > 0) details.append(" · ");
            details.append("催化×").append(parallel.catalystItems());
        }
        if (parallel.durabilityItems() > 0L) {
            if (details.length() > 0) details.append(" · ");
            details.append("工具×").append(parallel.durabilityItems());
        }
        if (parallel.limitedBy() != null && !parallel.limitedBy().isBlank()) {
            if (details.length() > 0) details.append(" · ");
            details.append(formatParallelLimit(parallel.limitedBy()));
        }
        return details.length() == 0 ? base : details + " · " + base;
    }

    public static String formatParallelLimit(@Nullable String limitedBy) {
        if (limitedBy == null || limitedBy.isBlank()) return "";
        return I18n.exists(limitedBy) ? I18n.get(limitedBy) : limitedBy;
    }

    @Nullable
    public static String findBoundMachineLabel(String modTypeId, ResourceLocation recipeId) {
        if (PatternLeaf.NODE_KIND.equals(recipeId)) return SharedText.machineTypeName(PatternLeaf.MOD_TYPE).getString();
        ModType type = ModType.findById(modTypeId);
        Component name = MachineDisplayNameResolver.findDisplayName(type, recipeId);
        return name == null ? null : name.getString();
    }

    public static String formatModTypeLabel(String modTypeId) {
        String key = SharedText.machineTypeKey(modTypeId);
        if (I18n.exists(key)) {
            return I18n.get(key);
        }
        String cached = MOD_LABEL_CACHE.get(modTypeId);
        if (cached != null) return cached;
        String forgeName = ModList.get()
                .getModContainerById(modTypeId)
                .map(c -> c.getModInfo().getDisplayName())
                .orElse("");
        if (!forgeName.isEmpty()) {
            MOD_LABEL_CACHE.put(modTypeId, forgeName);
            return forgeName;
        }
        String fallback = capitalizeWords(modTypeId.replace('_', ' '));
        MOD_LABEL_CACHE.put(modTypeId, fallback);
        return fallback;
    }

    private static String capitalizeWords(String input) {
        StringBuilder sb = new StringBuilder();
        boolean cap = true;
        for (char c : input.toCharArray()) {
            sb.append(cap ? Character.toUpperCase(c) : c);
            cap = (c == ' ');
        }
        return sb.toString();
    }

    public static String formatCompact(long n) {
        return CompactQuantityFormat.format(n);
    }

    /** 仅带单位的紧凑显示；其它原始/完整数量格式保留各自入口。 */
    public static String formatQuantity(ItemStack stack, long amount) {
        String number = formatCompact(amount);
        return FluidTokenItem.isToken(stack) ? number + " mB" : number;
    }
}
