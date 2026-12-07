package com.huanghuang.rsintegration.crafting.availability;

import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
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

    public static StockSnapshot captureRevalidationStock(
            ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, PlanningPreferences preferences,
            @Nullable ResourceLocation recipeId) {
        var selected = MaterialSourceSelection.fromMask(
                MaterialSourceSelection.current().mask() & preferences.materialSources().mask());
        if (!RegisteredMaterialSources.hasEnabled(selected)) return StockSnapshot.EMPTY;
        var plan = recipeId == null ? null : new RSICraftingMaterialSources.Plan(recipeId, 0L);
        return RegisteredMaterialSources.capture(player, endpoint, selected, Set.of(),
                RSICraftingMaterialSources.Phase.REVALIDATE, plan, null);
    }
}
