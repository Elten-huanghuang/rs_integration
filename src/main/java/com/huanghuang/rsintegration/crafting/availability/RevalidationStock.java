package com.huanghuang.rsintegration.crafting.availability;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import javax.annotation.Nullable;
import java.util.Set;

/** 按请求材料源设置采集复验库存快照。 */
public final class RevalidationStock {
    private RevalidationStock() {}

    /** 实物和报价必须分别交给求解器，同一额度池不能按每种物品的可兑换上限重复计数。 */
    public record Supply(MaterialSources.AvailabilityLoad physical, StockSnapshot quote) {}

    public static Supply readForPlanning(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                                         PlanningPreferences preferences, ResourceLocation target,
                                         RSICraftingMaterialSources.Phase phase) {
        var selected = selection(preferences);
        try (var ignored = selected.enter()) {
            var physical = MaterialSources.readAllAvailable(player, endpoint, phase != RSICraftingMaterialSources.Phase.PLAN);
            // 网络读取失败时只保留已知实物，不能按空网络计算付费缺口。
            var quote = physical.snapshotSuccessful()
                    ? RegisteredMaterialSources.capture(player, endpoint, selected, Set.of(), phase,
                            new RSICraftingMaterialSources.Plan(target, 0L), null)
                    : StockSnapshot.EMPTY;
            return new Supply(physical, quote);
        }
    }

    private static MaterialSourceSelection selection(PlanningPreferences preferences) {
        return MaterialSourceSelection.fromMask(
                MaterialSourceSelection.current().mask() & preferences.materialSources().mask());
    }

    public static StockSnapshot captureRevalidationStock(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, PlanningPreferences preferences,
            @Nullable ResourceLocation recipeId) {
        var plan = recipeId == null ? null : new RSICraftingMaterialSources.Plan(recipeId, 0L);
        return RegisteredMaterialSources.capture(player, endpoint, selection(preferences), Set.of(),
                RSICraftingMaterialSources.Phase.REVALIDATE, plan, null);
    }
}
