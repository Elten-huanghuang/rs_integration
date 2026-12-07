package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 执行侧发出补料请求；端口只在主线程采集，账本不会离开执行侧。 */
@FunctionalInterface
public interface SupplementalPlanningPort {
    Runnable request(ServerPlayer player, Request request, Consumer<Result> complete);

    record Request(UUID taskId, NodeId nodeId, int round, long revision, ResourceLocation recipeId,
                   @Nullable CraftStorageEndpoint endpoint, ResourceLocation dimension, BlockPos position,
                   Map<String, StackKey> materialLocks, Map<ResourceLocation, ResourceLocation> forcedRecipes,
                   Set<ResourceLocation> excluded, List<MissingPort> missing, Map<StackKey, Long> surplus,
                   Map<StackKey, Long> held, Map<StackKey, Long> protectedHeld, MaterialSourceSelection sources) {
        public Request {
            materialLocks = Map.copyOf(materialLocks);
            forcedRecipes = Map.copyOf(forcedRecipes);
            excluded = Set.copyOf(excluded);
            missing = List.copyOf(missing);
            surplus = Map.copyOf(surplus);
            held = Map.copyOf(held);
            protectedHeld = Map.copyOf(protectedHeld);
            position = position.immutable();
        }
    }

    /** 配方世界对象仅供主线程投影，不能进入后台搜索闭包。 */
    record MissingPort(IngredientSpec spec, @Nullable MachineSlotBinding binding) {}

    enum Status { READY, MISSING, BUDGET, RECAPTURE, STALE, UNSUPPORTED }

    record Result(Status status, @Nullable CraftPlanGraph graph, StockSnapshot quote,
                  BooleanSupplier contextCurrent) {
        public static Result of(Status status) {
            return new Result(status, null, StockSnapshot.EMPTY, () -> false);
        }
    }
}
