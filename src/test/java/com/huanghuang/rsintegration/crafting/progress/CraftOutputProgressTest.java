package com.huanghuang.rsintegration.crafting.progress;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressOverlay;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class CraftOutputProgressTest extends BootstrapTest {
    private final OutputPortId targetPort = new OutputPortId(new NodeId(1), 1);
    private final OutputPortId intermediatePort = new OutputPortId(new NodeId(0), 0);

    @Test
    void rootOutputUsesItsRequestedQuantityInsteadOfTheGhostStackOrRecipeExecutionCount() {
        ItemStack target = new ItemStack(Items.DIAMOND);
        CraftPlanGraph graph = graph(target, 64L);

        assertEquals(new CraftOutputProgress(0L, 64L), CraftOutputProgress.fromGraph(graph, target, Map.of()));
        assertEquals(new CraftOutputProgress(4L, 64L), CraftOutputProgress.fromGraph(graph, target,
                Map.of(targetPort, 4L, intermediatePort, 500L)));
        assertEquals(new CraftOutputProgress(64L, 64L), CraftOutputProgress.fromGraph(graph, target,
                Map.of(targetPort, 68L)));
    }

    @Test
    void repeatedAllocationsOfTheSamePortDoNotCountOnePublicationTwice() {
        ItemStack target = new ItemStack(Items.DIAMOND);
        MaterialKey material = MaterialKey.of(target);
        var source = new MaterialSource.ProducerOutput(targetPort);
        var root = new RootDemand(Ingredient.of(target), 64L, 0L, target,
                List.of(new RootAllocation(source, material, 32L), new RootAllocation(source, material, 32L)));
        var graph = new CraftPlanGraph(1, List.of(), List.of(), List.of(root), List.of(), List.of());

        assertEquals(new CraftOutputProgress(4L, 64L), CraftOutputProgress.fromGraph(graph, target, Map.of(targetPort, 4L)));
    }

    @Test
    void fluidProgressUsesMillibucketsAndDoesNotIncludeAnotherFluid() {
        ItemStack water = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1));
        ItemStack lava = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.LAVA, 1));

        assertEquals(new CraftOutputProgress(250L, 1000L), CraftOutputProgress.fromGraph(graph(water, 1000L),
                water, Map.of(targetPort, 250L)));
        assertFalse(CraftOutputProgress.fromGraph(graph(lava, 1000L), water, Map.of(targetPort, 1000L)).known());
    }

    @Test
    void outputProgressNeverBorrowsAnUnrelatedTargetsQuantityOrOverflowsLong() {
        ItemStack target = new ItemStack(Items.DIAMOND);
        assertFalse(CraftOutputProgress.fromGraph(graph(target, 64L), new ItemStack(Items.GOLD_INGOT),
                Map.of(targetPort, 64L)).known());
        assertEquals(new CraftOutputProgress(Long.MAX_VALUE - 1L, Long.MAX_VALUE),
                CraftOutputProgress.fromGraph(graph(target, Long.MAX_VALUE), target,
                        Map.of(targetPort, Long.MAX_VALUE - 1L)));
    }

    private CraftPlanGraph graph(ItemStack target, long quantity) {
        MaterialKey material = MaterialKey.of(target);
        var root = new RootDemand(Ingredient.of(target), quantity, 0L, target,
                List.of(new RootAllocation(new MaterialSource.ProducerOutput(targetPort), material, quantity)));
        return new CraftPlanGraph(1, List.of(), List.of(), List.of(root), List.of(), List.of());
    }

    @Test
    void detailedProgressReflectsIncrementalOperationsAndMachineCycleBeforeNodeCompletes() {
        var furnaceHalfway = new CraftProgressSnapshot.NodeProgress(0, CraftProgressSnapshot.NodeState.RUNNING,
                "minecraft:iron_ingot_from_smelting_raw_iron", "vanilla_furnace", new ItemStack(Items.IRON_INGOT),
                26, 52, 26, "overworld@85,-60,155", CraftProgressSnapshot.Reason.NONE, "", false,
                List.of(), false, MachineCycleProgress.of(100, 200));
        var pickaxeWaiting = new CraftProgressSnapshot.NodeProgress(1, CraftProgressSnapshot.NodeState.BLOCKED,
                "minecraft:iron_pickaxe", "generic", new ItemStack(Items.IRON_PICKAXE),
                0, 20, 0, "", CraftProgressSnapshot.Reason.WAITING_MATERIALS, "", false);
        var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 5,
                CraftProgressSnapshot.Result.RUNNING, CraftProgressSnapshot.Reason.NONE,
                0, 2, 1, null, List.of(furnaceHalfway, pickaxeWaiting));

        assertEquals(0.5096f, CraftProgressOverlay.nodeProgressFraction(furnaceHalfway), 0.01f);
        assertEquals(25, CraftProgressOverlay.detailedProgressPercent(snapshot));

        var done = new CraftProgressSnapshot(snapshot.craftId(), CraftProgressSnapshot.TERMINAL_SEQUENCE,
                CraftProgressSnapshot.Result.SUCCEEDED, CraftProgressSnapshot.Reason.NONE,
                2, 2, 0, null, List.of(furnaceHalfway, pickaxeWaiting));
        assertEquals(100, CraftProgressOverlay.detailedProgressPercent(done));
    }
}
