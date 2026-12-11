package com.huanghuang.rsintegration.mods.rs.monitor;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.monitor.MonitorDependencyDetails;
import com.huanghuang.rsintegration.crafting.monitor.MonitorStepEntry;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.machine.client.data.BindingCache;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.MonitorAmountsAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.MonitorItemAccessor;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.ForgeConfigSpec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorStepEntryTest extends BootstrapTest {
    @Test void processingCountsRemainOperationsAndNeverPretendToBeMachineTime() {
        var node = node(4, NodeState.RUNNING, Reason.NONE, 20, 100, 7);
        var entry = MonitorStepEntry.forRsi(snapshot(List.of(node))).get(0);
        assertEquals(0.2, entry.completedFraction());
        assertEquals(0, entry.elementIndex()); // 节点索引；点击时再按产物定位材料格。
        var counts = (TranslatableContents) entry.counts().getContents();
        assertEquals("rsi.monitor.step_counts", counts.getKey());
        assertArrayEquals(new Object[]{20, 100, 7}, counts.getArgs());
        var pending = (TranslatableContents) entry.tooltip().get(3).getContents();
        assertArrayEquals(new Object[]{73L}, pending.getArgs());
    }

    @Test void activeFilterKeepsBlockersAndRunningStepsAndSearchCanFindMachineOrRecipe() {
        var entries = MonitorStepEntry.forRsi(snapshot(List.of(
                node(1, NodeState.SUCCEEDED, Reason.NONE, 10, 10, 0),
                node(2, NodeState.BLOCKED, Reason.NO_BOUND_MACHINE, 0, 10, 0),
                node(3, NodeState.RUNNING, Reason.NONE, 2, 10, 1),
                node(4, NodeState.FAILED, Reason.OUTPUT_MISSING, 0, 10, 0))));
        assertEquals(List.of("node:2", "node:4", "node:3"),
                MonitorStepEntry.filter(entries, "", true).stream().map(MonitorStepEntry::key).toList());
        assertEquals(4, MonitorStepEntry.filter(entries, " FURNACE ", false).size());
        assertEquals("node:2", MonitorStepEntry.filter(entries, "TEST:STEP_2", true).get(0).key());
        assertTrue(MonitorStepEntry.filter(entries, "unknown material", false).isEmpty());
    }

    @Test void stepSearchAcceptsFullPinyinInitialsAndMixedTerms() {
        var empty = Component.empty();
        var entries = List.of(new MonitorStepEntry("node:1", 0, ItemStack.EMPTY, net.minecraftforge.fluids.FluidStack.EMPTY,
                empty, empty, empty, empty, List.of(), "\u94c1\u952d test:furnace", 1, true, 0.5));
        for (String query : List.of("tieding", "td", "TD furnace", "\u94c1\u952d")) {
            assertEquals(entries, MonitorStepEntry.filter(entries, query, true));
        }
        assertTrue(MonitorStepEntry.filter(entries, "td stone", true).isEmpty());
    }

    @Test void cancellingInFlightStepStaysVisibleUntilSettled() {
        var base = node(1, NodeState.RUNNING, Reason.PLAYER_CANCELLED, 3, 10, 2);
        var draining = new NodeProgress(base.nodeId(), NodeState.CANCELLED, base.recipeId(), base.modTypeId(),
                base.displayOutput(), 3, 10, 2, base.machineLabel(), base.reason(), "", true);
        var entries = MonitorStepEntry.filter(MonitorStepEntry.forRsi(snapshot(List.of(draining))), "", true);
        assertEquals(1, entries.size());
        assertEquals("rsi.monitor.draining", ((TranslatableContents) entries.get(0).state().getContents()).getKey());
    }

    @Test void nativeInputOutputAndScheduledCountsStayDistinctAndHaveNoInventedPercentage() {
        var element = nativeElement(Integer.MAX_VALUE, Integer.MAX_VALUE, 15, 4, 8);
        var entry = RsMonitorViewAdapter.steps(List.of(element)).get(0);
        assertEquals(-1, entry.completedFraction());
        assertTrue(entry.active());
        assertEquals(0, entry.priority());
        var counts = entry.counts().getSiblings().stream()
                .map(Component::getContents)
                .filter(TranslatableContents.class::isInstance)
                .map(TranslatableContents.class::cast)
                .toList();
        assertEquals(List.of("missing", "processing", "crafting", "scheduled", "available").stream()
                        .map(key -> "rsi.monitor.material.short." + key).toList(),
                counts.stream().map(TranslatableContents::getKey).toList());
        assertEquals(List.of("4", "2.1G", "2.1G", "15", "8"),
                counts.stream().map(count -> count.getArgs()[0]).toList());
        assertEquals(element.getTooltip(), entry.tooltip());
    }

    @Test void storedOnlyNativeMaterialIsAvailableInAllButNotActive() {
        var entries = RsMonitorViewAdapter.steps(List.of(nativeElement(0, 0, 0, 0, 123)));
        assertTrue(MonitorStepEntry.filter(entries, "", true).isEmpty());
        assertEquals(1, MonitorStepEntry.filter(entries, "minecraft:diamond", false).size());
    }

    @Test void machineLineDistinguishesAssignedAndCandidateLocationsAndRetainsDimensionInDetails() {
        var running = MonitorStepEntry.forRsi(snapshot(List.of(node(1, NodeState.RUNNING, Reason.NONE, 0, 10, 1)))).get(0);
        var queued = MonitorStepEntry.forRsi(snapshot(List.of(node(2, NodeState.READY, Reason.MACHINE_BUSY, 0, 10, 0)))).get(0);
        assertEquals("rsi.common.detail_pair", ((TranslatableContents) running.machine().getContents()).getKey());
        assertEquals("rsi.monitor.machine_candidate", ((TranslatableContents) queued.machine().getContents()).getKey());
        assertArrayEquals(new Object[]{Component.translatableWithFallback("rsi.batch.mod.vanilla_furnace", "vanilla furnace"), "1,2,3"},
                ((TranslatableContents) running.machine().getContents()).getArgs());
    }

    @Test void machineLineUsesTheBindingAtTheReportedDimensionAndPosition() {
        var pos = new BlockPos(1, -63, -28);
        var cache = BindingCache.getInstance();
        var previous = cache.getAll();
        cache.updateBindings(List.of(
                new BindingInfo("test:machine", new ResourceLocation("minecraft", "overworld"), pos,
                        "block.aether.freezer", "", null, null, null, null, "Wrong machine"),
                new BindingInfo("test:machine", new ResourceLocation("aether", "the_aether"), pos,
                        "block.aether.freezer", "", null, null, null, null, "Cold Room")));
        try {
            var node = new NodeProgress(1, NodeState.RUNNING, "test:freeze", "aether_freezer", ItemStack.EMPTY,
                    0, 10, 1, "aether:the_aether@1, -63, -28 (+2)", Reason.NONE, "", false);
            var entry = MonitorStepEntry.forRsi(snapshot(List.of(node))).get(0);
            assertArrayEquals(new Object[]{Component.literal("Cold Room"), "1, -63, -28 (+2)"},
                    ((TranslatableContents) entry.machine().getContents()).getArgs());
            assertEquals(List.of(entry), MonitorStepEntry.filter(List.of(entry), "Cold Room", false));
        } finally {
            cache.updateBindings(previous);
        }
    }

    @Test void unassignedMachineUsesRegisteredBlocksAndRecipeCompatibilityForAnyType() throws Exception {
        var type = BatchDelegateRegistry.register("test_monitor_machine", new String[0], new String[0], new String[0], null);
        var target = new BindingEventHandler.MachineBindingTarget("minecraft", type, mock(ForgeConfigSpec.BooleanValue.class),
                List.of(), List.of("minecraft:blast_furnace", "minecraft:smoker"), null, true);
        var client = mock(Minecraft.class);
        client.level = mock(ClientLevel.class);
        var recipes = mock(RecipeManager.class);
        when(client.level.getRecipeManager()).thenReturn(recipes);
        var recipe = mock(CraftingRecipe.class);
        doReturn(Optional.of(recipe)).when(recipes).byKey(new ResourceLocation("test", "smoking"));
        var handler = mock(ModRecipeHandler.class);
        when(handler.modType(recipe)).thenReturn(type);
        when(handler.isCompatibleBinding(recipe, Blocks.SMOKER.getDescriptionId())).thenReturn(true);
        var targetField = BindingEventHandler.class.getDeclaredField("TARGETS");
        targetField.setAccessible(true);
        @SuppressWarnings("unchecked")
        var targets = (List<BindingEventHandler.MachineBindingTarget>) targetField.get(null);
        try (var game = mockStatic(Minecraft.class);
             var handlers = mockStatic(ModRecipeHandlers.class)) {
            targets.add(target);
            game.when(Minecraft::getInstance).thenReturn(client);
            handlers.when(() -> ModRecipeHandlers.claimFor(recipe)).thenReturn(new ModRecipeHandlers.Claim(handler, List.of(handler)));
            var nodes = List.of(unassigned(1, "test:smoking", type.id()), unassigned(2, "test:unknown", type.id()));
            var entries = MonitorStepEntry.forRsi(snapshot(nodes));
            assertEquals(List.of("block.minecraft.smoker", "rsi.batch.mod." + type.id()),
                    entries.stream().map(entry -> {
                        var line = (TranslatableContents) entry.machine().getContents();
                        assertEquals("rsi.monitor.machine_unassigned", line.getKey());
                        return ((TranslatableContents) ((Component) line.getArgs()[0]).getContents()).getKey();
                    }).toList());
        } finally {
            targets.remove(target);
        }
    }

    @Test void monitorEntriesAndDependencyDetailsDecodeEncodedUserReasons() {
        String encoded = CraftFailureUserReason.encode(
                Component.translatable("rsi.ironfurnaces.error.no_fuel"),
                "worker start failed");
        var failedNode = new NodeProgress(1, NodeState.FAILED, "test:smelt", "vanilla_furnace",
                new ItemStack(Items.IRON_INGOT), 0, 1, 0, "minecraft:overworld@1, 2, 3",
                Reason.START_REJECTED, encoded, false);
        var snap = snapshot(List.of(failedNode));

        var entry = MonitorStepEntry.forRsi(snap).get(0);
        String tooltipJson = entry.tooltip().stream().map(Component.Serializer::toJson)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(tooltipJson.contains("rsi.ironfurnaces.error.no_fuel"), tooltipJson);
        assertFalse(tooltipJson.contains("[rsi_msg]"), tooltipJson);

        var rows = new MonitorDependencyDetails(snap).rows(failedNode.nodeId());
        String rowsJson = rows.stream().map(row -> Component.Serializer.toJson(row.detail()))
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(rowsJson.contains("rsi.ironfurnaces.error.no_fuel"), rowsJson);
        assertFalse(rowsJson.contains("[rsi_msg]"), rowsJson);
    }

    private static NodeProgress unassigned(int id, String recipe, String type) {
        return new NodeProgress(id, NodeState.READY, recipe, type, ItemStack.EMPTY,
                0, 10, 0, "", Reason.NONE, "", false);
    }

    private static ICraftingMonitorElement nativeElement(int processing, int crafting, int scheduled, int missing, int stored) {
        var element = mock(ICraftingMonitorElement.class,
                withSettings().extraInterfaces(MonitorAmountsAccessor.class, MonitorItemAccessor.class));
        var counts = (MonitorAmountsAccessor) element;
        when(counts.rsi$processing()).thenReturn(processing);
        when(counts.rsi$crafting()).thenReturn(crafting);
        when(counts.rsi$scheduled()).thenReturn(scheduled);
        when(counts.rsi$missing()).thenReturn(missing);
        when(counts.rsi$stored()).thenReturn(stored);
        when(((MonitorItemAccessor) element).rsi$stack()).thenReturn(new ItemStack(Items.DIAMOND));
        when(element.getTooltip()).thenReturn(List.of(Component.literal("authoritative material details")));
        when(element.getId()).thenReturn(new ResourceLocation("refinedstorage", "item"));
        return element;
    }

    private static NodeProgress node(int id, NodeState state, Reason reason, int completed, int total, int running) {
        return new NodeProgress(id, state, "test:step_" + id, "vanilla_furnace", new ItemStack(Items.IRON_INGOT),
                completed, total, running, "minecraft:overworld@1,2,3", reason, "", false);
    }

    private static CraftProgressSnapshot snapshot(List<NodeProgress> nodes) {
        return new CraftProgressSnapshot(UUID.randomUUID(), 1, CraftProgressSnapshot.Result.RUNNING,
                Reason.NONE, 0, nodes.size(), 1, null, nodes);
    }
}
