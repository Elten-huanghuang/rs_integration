package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.CraftNode.MachineTarget;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan.CaptureFailure;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan.CaptureFailure.Reason;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 采集点只在服务端线程读已绑定机器。返回值不持有世界、机器或回调。 */
final class BiomancyTerminalPlanning {
    private static final int MAX_RUNS = 128;
    private static final int MAX_STOCK_IDENTITIES = 8_192;

    private BiomancyTerminalPlanning() {}

    static FrozenTerminalPlan freeze(ServerPlayer player, Recipe<?> recipe, ModType type,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position, int operations,
            List<ScaledIngredientSpec> inputs, Map<StackKey, Long> available) {
        if (!player.server.isSameThread()) throw new IllegalStateException("必须在服务端线程冻结生物科技机器");
        if (operations <= 0 || operations > MAX_RUNS || available.size() > MAX_STOCK_IDENTITIES) {
            throw new CaptureFailure(Reason.LIMIT);
        }
        var candidates = AltarBindingRegistry.getBoundMachinesForRecipe(player, type, recipe.getId()).stream()
                .filter(machine -> position == null || machine.pos().equals(position)
                        && machine.dim().equals(dimension == null ? player.serverLevel().dimension().location() : dimension))
                .sorted(Comparator.comparing((AltarBindingRegistry.BoundMachine machine) ->
                                !machine.dim().equals(player.serverLevel().dimension().location()))
                        .thenComparingDouble(machine -> machine.pos().distSqr(player.blockPosition()))
                        .thenComparing(machine -> machine.dim().toString()).thenComparingLong(machine -> machine.pos().asLong()))
                .toList();
        boolean deficit = false;
        for (var candidate : candidates) {
            var level = ServerLevelLookup.resolveLevel(player.server, candidate.dim(), player);
            if (level == null || !level.hasChunkAt(candidate.pos())
                    || !ProtectionChecker.canInteract(player, level, candidate.pos())) continue;
            var machine = level.getBlockEntity(candidate.pos());
            if (machine == null || machine.isRemoved() || !BiomancyBatchDelegate.machineMatchesRecipe(machine, recipe)) continue;
            var resident = BiomancyBatchDelegate.fuelSlot(machine);
            if (resident == null) throw new CaptureFailure(Reason.UNSUPPORTED);
            var handler = BiomancyBatchDelegate.fuelHandler(machine);
            var stock = BiomancyBatchDelegate.machineStock(handler, resident);
            int cost = BiomancyBatchDelegate.nutrientCost(machine, recipe);
            if (stock == null || cost < 0) throw new CaptureFailure(Reason.UNSUPPORTED);
            var supplies = stock.amount() >= (long) cost * operations ? List.<BiomancyNutrientPlan.Supply>of()
                    : BiomancyBatchDelegate.freezeFuelSupplies(available, handler);
            var frozen = freezeRuns(candidate.dim(), candidate.pos(), BiomancyBatchDelegate.machineIdentity(machine),
                    resident.isEmpty() ? null : StackKey.of(resident, true), stock, supplies, cost, operations, inputs);
            if (frozen != null) return frozen;
            deficit = true;
        }
        throw new CaptureFailure(deficit ? Reason.INSUFFICIENT_FUEL : Reason.NO_MACHINE);
    }

    @Nullable
    static FrozenTerminalPlan freezeRuns(ResourceLocation dimension, BlockPos position, UUID machine,
            @Nullable StackKey resident, BiomancyNutrientPlan.MachineStock stock,
            List<BiomancyNutrientPlan.Supply> supplies, int cost, int operations,
            List<ScaledIngredientSpec> specs) {
        List<IngredientRef> main = new ArrayList<>();
        for (var spec : specs) {
            if (spec.isEmpty()) continue;
            var ref = ImmutableRecipeGraphProjector.projectIngredient(spec);
            if (ref == null || ref.role() != DemandRole.CONSUMED || ref.count() % operations != 0) {
                throw new CaptureFailure(Reason.UNSUPPORTED);
            }
            main.add(ref.withCount(ref.count() / operations).withSlotBinding(MachineSlotBinding.WHOLE_BATCH));
        }
        if (main.isEmpty()) throw new CaptureFailure(Reason.UNSUPPORTED);
        List<BiomancyNutrientPlan.Run> allocations;
        try {
            allocations = BiomancyNutrientPlan.freeze(stock, supplies, Collections.nCopies(operations, cost));
        } catch (BiomancyNutrientPlan.Limit limit) {
            throw new CaptureFailure(Reason.LIMIT);
        }
        if (allocations == null) return null;
        var roots = new ArrayList<IngredientRef>();
        var runs = new ArrayList<FrozenTerminalPlan.Run>();
        for (var allocation : allocations) {
            roots.addAll(main);
            var target = new MachineTarget(dimension, position,
                    new BiomancyNutrientPlan.FrozenRun(machine, cost, main.size(), resident, allocation));
            var fuel = allocation.externalFuel().stream()
                    .map(part -> new FrozenTerminalPlan.Fuel(part.key(), part.count())).toList();
            runs.add(new FrozenTerminalPlan.Run(1, main.size(), fuel, target));
        }
        return new FrozenTerminalPlan(roots, runs);
    }
}
