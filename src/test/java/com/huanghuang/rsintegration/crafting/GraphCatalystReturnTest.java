package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.FlatCraftExecutor;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CraftLogContext;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GraphCatalystReturnTest extends BootstrapTest {
    private static final NodeId NODE = new NodeId(0);
    private static final ResourceLocation RECIPE = id("charged_catalyst"), CRAFTING = ResourceLocation.parse("minecraft:crafting");
    private static final OutputPortId RETURN = new OutputPortId(NODE, 1);

    @BeforeAll static void initializeRuntime() { RsiTestKit.initModConfigs(); }

    private static ItemStack charged(int souls) {
        ItemStack s = new ItemStack(Items.TOTEM_OF_UNDYING);
        s.getOrCreateTag().putInt("Souls", souls); s.getOrCreateTag().putString("identity", "selected"); return s;
    }
    private static int count(List<ItemStack> stacks, Item item) { return stacks.stream().filter(s -> s.is(item)).mapToInt(ItemStack::getCount).sum(); }
    private static int totemSouls(List<ItemStack> stacks) {
        return stacks.stream().filter(s -> s.is(Items.TOTEM_OF_UNDYING)).findFirst().orElseThrow().getTag().getInt("Souls");
    }

    @Test void sixteenCraftsPublish64ItemsAndTheActualReducedCharge() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        assertEquals(64, f.broker.available(f.primarySource(), f.primaryKey));
        ItemStack ret = f.takeReturn();
        assertEquals(84, ret.getTag().getInt("Souls")); assertEquals("selected", ret.getTag().getString("identity"));
        assertFalse(MaterialMatcher.matchesOutputDeclaration(f.catalystKey, ret));
        assertThrows(IllegalArgumentException.class, () -> f.broker.publishActual(f.returnSource(), f.catalystKey, ret));
        assertTrue(f.inventory.isEmpty());
    }

    @Test void slicesAcrossTicksKeepOnlyTheFinalCatalystState() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(8)); assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(8));
        assertTrue(f.publish()); assertEquals(84, f.takeReturn().getTag().getInt("Souls"));
        assertEquals(64, f.broker.available(f.primarySource(), f.primaryKey));
    }

    @Test void mergedShapedInputsTrackTheCenterCatalystAcross22Crafts() { assertShapedCatalystReturn(false); }
    @Test void emptyShapedSlotsDoNotShiftTheGraphCatalystReturn() { assertShapedCatalystReturn(true); }

    private static void assertShapedCatalystReturn(boolean sparse) {
        var f = new Fixture(86, false, false); int catSlot = sparse ? 7 : 4;
        NonNullList<Ingredient> ins = NonNullList.withSize(9, Ingredient.EMPTY); List<IngredientSpec> specs = new ArrayList<>();
        for (int s = 0; s < 9; s++) {
            if (s == catSlot) { ins.set(s, Ingredient.of(Items.TOTEM_OF_UNDYING)); specs.add(new IngredientSpec(ins.get(s), 1, DemandRole.CATALYST)); }
            else if (!sparse || s == 1 || s == 5) { ins.set(s, Ingredient.of(s % 2 == 0 ? Items.LAPIS_LAZULI : Items.REDSTONE)); specs.add(new IngredientSpec(ins.get(s), 1)); }
            else specs.add(IngredientSpec.EMPTY);
        }
        f.specs = List.copyOf(specs);
        f.recipe = new ShapedRecipe(RECIPE, "", CraftingBookCategory.MISC, 3, 3, ins, new ItemStack(Items.EMERALD, 4)) {
            @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
                var rem = NonNullList.withSize(9, ItemStack.EMPTY); ItemStack t = c.getItem(catSlot).copy();
                t.getOrCreateTag().putInt("Souls", t.getTag().getInt("Souls") - 1); rem.set(catSlot, t); return rem;
            }
        };
        var rm = f.level.getRecipeManager();
        doReturn(Optional.of(f.recipe)).when(rm).byKey(RECIPE);
        List<InputDemand> inputs = new ArrayList<>(); List<MaterialAllocation> allocs = new ArrayList<>();
        Inventory phys = new Inventory(f.player); int invSlot = 0; InputPortId catPort = null;
        Map<Item, IngredientSpec> ports = new LinkedHashMap<>();
        for (var sp : specs) if (!sp.isEmpty()) ports.merge(sp.ingredient().getItems()[0].getItem(), sp, (a, b) -> new IngredientSpec(a.ingredient(), a.count() + b.count(), a.consumption()));
        for (var sp : ports.values()) {
            var p = new InputPortId(NODE, inputs.size());
            ItemStack sup = sp.role() == DemandRole.CATALYST ? charged(86) : sp.ingredient().getItems()[0].copy();
            long q = sp.role() == DemandRole.CATALYST ? sp.count() : sp.count() * 22L; MaterialKey mk = MaterialKey.of(sup);
            inputs.add(new InputDemand(p, StrictNBTIngredient.of(sup), q, sp.role(), sup));
            allocs.add(new MaterialAllocation(new AllocationId(allocs.size()), p, new MaterialSource.InitialPool(mk), mk, q));
            phys.items.set(invSlot++, sup.copyWithCount((int) q));
            if (sp.role() == DemandRole.CATALYST) catPort = p;
        }
        assertNotNull(catPort); assertNotEquals(catSlot, catPort.index());
        CraftNode node = new CraftNode(NODE, RECIPE, "generic", CRAFTING, 22, List.of(), List.of(), false, null, null, inputs,
                List.of(OutputDeclaration.item(new OutputPortId(NODE, 0), f.primaryKey, 88, OutputKind.PRIMARY),
                        OutputDeclaration.item(RETURN, f.catalystKey, 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, catPort)));
        CraftPlanGraph graph = new CraftPlanGraph(1, List.of(node), allocs,
                List.of(new RootDemand(Ingredient.of(Items.EMERALD), 88, 0, new ItemStack(Items.EMERALD), List.of(new RootAllocation(f.primarySource(), f.primaryKey, 88)))), List.of(), List.of(NODE));
        AsyncCraftChain chain = f.newChain(graph);
        MaterialBroker broker = RsiTestKit.getField(chain, "graphMaterials"); DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler");
        NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        when(f.player.getInventory()).thenReturn(phys);
        try (var u = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS)) {
            u.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(f.recipe)).thenAnswer(c -> f.specs);
            Object job = beginJob(chain, f, NODE, 22, broker, sched, adm, graph);
            assertTrue(runJobSlice(chain, f.player, job, 8)); assertTrue(runJobSlice(chain, f.player, job, 14));
        }
        assertEquals(DagScheduler.NodeState.SUCCEEDED, sched.state(NODE));
        List<ItemStack> res = broker.drainAvailableProducerAssets();
        assertEquals(88, count(res, Items.EMERALD)); assertEquals(1, count(res, Items.TOTEM_OF_UNDYING)); assertEquals(64, totemSouls(res));
        assertTrue(phys.items.stream().allMatch(ItemStack::isEmpty)); assertTrue(broker.drainAvailableProducerAssets().isEmpty());
    }

    @Test void twoCatalystSlotsPublishTheirOwnFinalNbt() {
        var f = new Fixture(new int[]{100, 60}, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        ItemStack first = f.takeReturn(), sec = f.broker.drainAvailable(new MaterialSource.ProducerOutput(new OutputPortId(NODE, 2)), f.catalystKeys.get(1), 1).get(0);
        assertEquals(84, first.getTag().getInt("Souls")); assertEquals("selected", first.getTag().getString("identity"));
        assertEquals(28, sec.getTag().getInt("Souls")); assertEquals("selected-2", sec.getTag().getString("identity"));
        assertEquals(0, count(f.broker.drainAvailableProducerAssets(), Items.TOTEM_OF_UNDYING));
    }

    @Test void changedNbtStillRequiresATrackedRecipeReturn() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16));
        assertFalse(f.publish(new CraftingCatalystState())); assertEquals(84, totemSouls(f.virtualInventory()));
    }

    @Test void graphJobsCarryReducedNbtAcrossSlicesAndIntoTheNextNode() {
        var f = new Fixture(100, false, false); var graph = f.twoNodeGraph(); var chain = f.newChain(graph);
        MaterialBroker broker = RsiTestKit.getField(chain, "graphMaterials"); DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler");
        NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        Inventory phys = new Inventory(f.player); phys.items.set(0, new ItemStack(Items.LAPIS_LAZULI, 17)); phys.items.set(1, charged(100));
        when(f.player.getInventory()).thenReturn(phys);
        try (var u = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS)) {
            u.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(f.recipe)).thenAnswer(c -> f.specs);
            Object j1 = beginJob(chain, f, NODE, 16, broker, sched, adm, graph);
            assertTrue(runJobSlice(chain, f.player, j1, 8)); assertEquals(DagScheduler.NodeState.RUNNING, sched.state(NODE));
            assertEquals(0, broker.available(f.primarySource(), f.primaryKey));
            assertTrue(runJobSlice(chain, f.player, j1, 8)); assertEquals(DagScheduler.NodeState.SUCCEEDED, sched.state(NODE));
            var ret = broker.reserve(new NodeId(1), List.of(new MaterialBroker.Request(f.returnSource(), f.catalystKey, 1)));
            assertNotNull(ret); assertEquals(84, broker.checkout(ret).producerStacks().get(0).getTag().getInt("Souls")); broker.release(ret);
            NodeId next = new NodeId(1);
            assertTrue(runJobSlice(chain, f.player, beginJob(chain, f, next, 1, broker, sched, adm, graph), 1));
            assertEquals(DagScheduler.NodeState.SUCCEEDED, sched.state(next));
        }
        List<ItemStack> res = broker.drainAvailableProducerAssets();
        assertEquals(68, count(res, Items.EMERALD)); assertEquals(1, count(res, Items.TOTEM_OF_UNDYING)); assertEquals(83, totemSouls(res));
        assertTrue(phys.items.stream().allMatch(ItemStack::isEmpty)); assertTrue(broker.drainAvailableProducerAssets().isEmpty());
    }

    @Test void graphJobCannotPublishAnExhaustedCatalystNeededByTheNextNode() {
        var f = new Fixture(16, false, false); var graph = f.twoNodeGraph(); var chain = f.newChain(graph);
        MaterialBroker broker = RsiTestKit.getField(chain, "graphMaterials"); DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler");
        NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        Inventory phys = new Inventory(f.player); phys.items.set(0, new ItemStack(Items.LAPIS_LAZULI, 17)); phys.items.set(1, charged(16));
        when(f.player.getInventory()).thenReturn(phys);
        try (var u = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS)) {
            u.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(f.recipe)).thenAnswer(c -> f.specs);
            assertFalse(runJobSlice(chain, f.player, beginJob(chain, f, NODE, 16, broker, sched, adm, graph), 16));
        }
        assertEquals(DagScheduler.NodeState.FAILED, sched.state(NODE)); assertNotEquals(DagScheduler.NodeState.READY, sched.state(new NodeId(1)));
        assertEquals(0, broker.available(f.primarySource(), f.primaryKey));
        List<ItemStack> rec = RsiTestKit.getField(chain, "virtualInventory");
        assertEquals(64, count(rec, Items.EMERALD)); assertEquals(0, count(rec, Items.TOTEM_OF_UNDYING)); assertEquals(1, count(phys.items, Items.LAPIS_LAZULI));
    }

    @Test void catalystCanDisappearOnTheLastCraftWhenNoConsumerNeedsIt() {
        var f = new Fixture(16, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        assertEquals(0, f.broker.available(f.returnSource(), f.catalystKey)); assertEquals(64, f.broker.available(f.primarySource(), f.primaryKey));
    }

    @Test void spentReplacementIsRecoveredAsTheRealItem() {
        var f = new Fixture(16, false, true);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        assertEquals(0, f.broker.available(f.returnSource(), f.catalystKey)); assertEquals(1, count(f.virtualInventory(), Items.STICK));
    }

    @Test void exhaustedCatalystCannotSatisfyARequiredReturn() {
        var f = new Fixture(16, true, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertFalse(f.publish());
        assertEquals(64, count(f.virtualInventory(), Items.EMERALD)); assertEquals(0, f.broker.available(f.primarySource(), f.primaryKey));
    }

    @Test void insufficientChargeStopsBeforeFabricatingTheRestOfTheBatch() {
        var f = new Fixture(8, false, false);
        assertEquals(FlatCraftExecutor.Status.FAILURE, f.execute(16));
        assertEquals(32, count(f.inventory, Items.EMERALD)); assertEquals(8, count(f.inventory, Items.LAPIS_LAZULI)); assertEquals(0, count(f.inventory, Items.TOTEM_OF_UNDYING));
    }

    @Test void missingPrimaryOutputStillFailsAndRecoversTheChangedCatalyst() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); f.inventory.removeIf(s -> s.is(Items.EMERALD));
        assertFalse(f.publish()); assertEquals(84, totemSouls(f.virtualInventory()));
    }

    @Test void unrelatedSameItemCannotReplaceTheTrackedReturn() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); f.inventory.removeIf(s -> s.is(Items.TOTEM_OF_UNDYING));
        ItemStack other = charged(84); other.getOrCreateTag().putString("identity", "other"); f.inventory.add(other);
        assertFalse(f.publish()); assertEquals(1, count(f.virtualInventory(), Items.TOTEM_OF_UNDYING));
    }

    @Test void exactRootDemandDoesNotAcceptTheOldChargeAfterItHasChanged() {
        var f = new Fixture(100, true, false); assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertFalse(f.publish());
    }

    @Test void cancellationAndReservationReleaseKeepTheReducedNbtExactlyOnce() {
        var f = new Fixture(100, false, false);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        var reqs = List.of(new MaterialBroker.Request(f.returnSource(), f.catalystKey, 1));
        var tok = f.broker.reserve(new NodeId(1), reqs); assertNotNull(tok);
        assertEquals(84, f.broker.checkout(tok).producerStacks().get(0).getTag().getInt("Souls")); f.broker.release(tok);
        tok = f.broker.reserve(new NodeId(1), reqs); f.broker.commit(tok); f.broker.refund(tok);
        List<ItemStack> rec = f.broker.drainAvailableProducerAssets();
        assertEquals(1, count(rec, Items.TOTEM_OF_UNDYING)); assertEquals(84, totemSouls(rec));
        assertTrue(f.broker.drainAvailableProducerAssets().isEmpty());
    }

    @Test void nextRecipeUsesTheReducedStateAndStillHonorsItsExactNbtRequirement() {
        var f = new Fixture(100, false, false); assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(16)); assertTrue(f.publish());
        ItemStack ret = f.takeReturn();
        var next = new Fixture(84, false, false); next.inventory.clear(); next.inventory.add(new ItemStack(Items.LAPIS_LAZULI, 16)); next.inventory.add(ret);
        assertEquals(FlatCraftExecutor.Status.SUCCESS, next.execute(1)); assertEquals(83, totemSouls(next.inventory));
        var strict = new Fixture(100, false, false);
        strict.specs = List.of(strict.specs.get(0), new IngredientSpec(StrictNBTIngredient.of(charged(100)), 1, DemandRole.CATALYST));
        strict.inventory.clear(); strict.inventory.add(new ItemStack(Items.LAPIS_LAZULI, 16)); strict.inventory.add(ret);
        assertEquals(FlatCraftExecutor.Status.FAILURE, strict.execute(1)); assertEquals(0, count(strict.inventory, Items.EMERALD)); assertEquals(84, ret.getTag().getInt("Souls"));
    }

    @Test void durableInputReturnsTheWornItemAndDoesNotRecreateABrokenTool() {
        var f = new Fixture(1, false, false); var tool = new ItemStack(Items.WOODEN_PICKAXE); tool.setDamageValue(tool.getMaxDamage() - 2);
        var ins = NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WOODEN_PICKAXE));
        f.specs = List.of(new IngredientSpec(ins.get(0), 1, InputConsumption.durability(1)));
        f.recipe = new ShapelessRecipe(RECIPE, "", CraftingBookCategory.MISC, new ItemStack(Items.EMERALD), ins) {
            @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
                var r = NonNullList.withSize(c.getContainerSize(), ItemStack.EMPTY); ItemStack u = c.getItem(0).copy();
                if (u.getDamageValue() + 1 < u.getMaxDamage()) { u.setDamageValue(u.getDamageValue() + 1); r.set(0, u); }
                return r;
            }
        };
        var rm = f.level.getRecipeManager();
        doReturn(Optional.of(f.recipe)).when(rm).byKey(RECIPE);
        f.inventory.clear(); f.inventory.add(tool.copy());
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(1));
        var exp = tool.copyWithCount(1); exp.setDamageValue(exp.getMaxDamage() - 1);
        assertTrue(f.inventory.stream().anyMatch(s -> ItemStack.isSameItemSameTags(exp, s) && s.getCount() == 1));
        assertEquals(FlatCraftExecutor.Status.SUCCESS, f.execute(1));
        assertEquals(0, count(f.inventory, Items.WOODEN_PICKAXE)); assertEquals(2, count(f.inventory, Items.EMERALD));
        assertEquals(FlatCraftExecutor.Status.FAILURE, f.execute(1)); assertEquals(2, count(f.inventory, Items.EMERALD));
    }

    private static Object beginJob(AsyncCraftChain chain, Fixture f, NodeId n, int execs, MaterialBroker broker,
                                   DagScheduler sched, NodeAdmissionCoordinator adm, CraftPlanGraph g) {
        sched.claim(n);
        var reqs = g.allocations().stream().filter(a -> a.consumer().nodeId().equals(n)).map(a -> new MaterialBroker.Request(a.source(), a.material(), a.quantity())).toList();
        var admitted = adm.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(n, reqs)); assertNotNull(admitted);
        var step = new ResolutionStep(RECIPE, ModType.GENERIC, CRAFTING, List.of(), List.of(), false, execs);
        Object job = RsiTestKit.call(chain, "beginGraphVanillaJob", n, step, admitted, execs, f.player);
        assertNotNull(job); assertEquals(MaterialBroker.ReservationState.COMMITTED, broker.state(admitted.materialToken())); return job;
    }
    private static boolean runJobSlice(AsyncCraftChain chain, ServerPlayer p, Object job, int execs) { return RsiTestKit.call(chain, "runGraphVanillaSlice", job, execs, p); }

    private static final class Fixture {
        final MaterialKey catalystKey, primaryKey = MaterialKey.of(new ItemStack(Items.EMERALD));
        final List<MaterialKey> catalystKeys = new ArrayList<>();
        final CraftingCatalystState state = new CraftingCatalystState();
        final List<ItemStack> inventory = new ArrayList<>();
        final AsyncCraftChain chain; final MaterialBroker broker;
        final ServerLevel level; final ServerPlayer player; final MinecraftServer server;
        CraftingRecipe recipe; List<IngredientSpec> specs;

        Fixture(int souls, boolean requireReturn, boolean replaceSpent) { this(new int[]{souls}, requireReturn, replaceSpent); }
        Fixture(int[] charges, boolean requireReturn, boolean replaceSpent) {
            inventory.add(new ItemStack(Items.LAPIS_LAZULI, 16));
            List<IngredientSpec> slots = new ArrayList<>(List.of(new IngredientSpec(Ingredient.of(Items.LAPIS_LAZULI), 1)));
            for (int i = 0; i < charges.length; i++) {
                ItemStack init = charged(charges[i]); if (i > 0) init.getOrCreateTag().putString("identity", "selected-" + (i + 1));
                catalystKeys.add(MaterialKey.of(init)); inventory.add(init.copy());
                slots.add(new IngredientSpec(Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST));
            }
            catalystKey = catalystKeys.get(0); specs = List.copyOf(slots);
            NonNullList<Ingredient> ins = NonNullList.create(); specs.forEach(s -> ins.add(s.ingredient()));
            recipe = new ShapelessRecipe(RECIPE, "", CraftingBookCategory.MISC, new ItemStack(Items.EMERALD, 4), ins) {
                @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
                    var rem = NonNullList.withSize(c.getContainerSize(), ItemStack.EMPTY);
                    for (int s = 1; s <= charges.length; s++) {
                        ItemStack t = c.getItem(s).copy(); int next = t.getOrCreateTag().getInt("Souls") - s;
                        if (next > 0) { t.getOrCreateTag().putInt("Souls", next); rem.set(s, t); }
                        else if (replaceSpent) rem.set(s, new ItemStack(Items.STICK));
                    }
                    return rem;
                }
            };
            var env = RsiTestKit.mockEnv().withOverworld();
            level = env.level(); player = env.player(); server = env.server();
            doReturn(Optional.of(recipe)).when(env.recipes()).byKey(RECIPE);
            chain = newChain(graph(requireReturn));
            broker = RsiTestKit.getField(chain, "graphMaterials");
        }

        FlatCraftExecutor.Status execute(int execs) {
            var step = new ResolutionStep(RECIPE, ModType.GENERIC, CRAFTING, List.of(), List.of(), false, execs);
            try (var u = mockStatic(RecipeIngredients.class, CALLS_REAL_METHODS); var l = ExtractionLedger.external()) {
                u.when(() -> RecipeIngredients.extractCraftingIngredientSpecs(recipe)).thenAnswer(c -> specs);
                return FlatCraftExecutor.executeDetailed(step, player, inventory,
                        new FlatCraftExecutor.Context(level, CraftLogContext.create(player.getUUID(), RECIPE), step.recipeId(), null, mock(FlatCraftExecutor.Host.class), Map.of(), state)).status();
            }
        }
        boolean publish() { return publish(state); }
        boolean publish(CraftingCatalystState ts) { return RsiTestKit.call(chain, "publishDeclaredNodeOutputs", NODE, inventory, ts); }
        List<ItemStack> virtualInventory() { return RsiTestKit.getField(chain, "virtualInventory"); }
        ItemStack takeReturn() { return broker.drainAvailable(returnSource(), catalystKey, 1).get(0); }
        MaterialSource.ProducerOutput primarySource() { return new MaterialSource.ProducerOutput(new OutputPortId(NODE, 0)); }
        MaterialSource.ProducerOutput returnSource() { return new MaterialSource.ProducerOutput(RETURN); }
        AsyncCraftChain newChain(CraftPlanGraph g) { return new AsyncCraftChain(player.getUUID(), server, null, g); }

        CraftPlanGraph twoNodeGraph() {
            CraftPlanGraph first = graph(false); NodeId next = new NodeId(1); MaterialKey lapis = MaterialKey.of(new ItemStack(Items.LAPIS_LAZULI));
            InputPortId raw = new InputPortId(next, 0), tool = new InputPortId(next, 1); OutputPortId prod = new OutputPortId(next, 0);
            CraftNode second = new CraftNode(next, RECIPE, "generic", CRAFTING, 1, List.of(), List.of(), false, null, null,
                    List.of(new InputDemand(raw, Ingredient.of(Items.LAPIS_LAZULI), 1, DemandRole.CONSUMED, lapis.toStack(1)),
                            new InputDemand(tool, Ingredient.of(Items.TOTEM_OF_UNDYING), 1, DemandRole.CATALYST, catalystKey.toStack(1))),
                    List.of(OutputDeclaration.item(prod, primaryKey, 4, OutputKind.PRIMARY),
                            OutputDeclaration.item(new OutputPortId(next, 1), catalystKey, 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, tool)), List.of());
            List<MaterialAllocation> allocs = new ArrayList<>(first.allocations());
            allocs.add(new MaterialAllocation(new AllocationId(2), raw, new MaterialSource.InitialPool(lapis), lapis, 1));
            allocs.add(new MaterialAllocation(new AllocationId(3), tool, returnSource(), catalystKey, 1));
            return new CraftPlanGraph(1, List.of(first.nodes().get(0), second), allocs,
                    List.of(new RootDemand(Ingredient.of(Items.EMERALD), 68, 0, primaryKey.toStack(1),
                            List.of(new RootAllocation(primarySource(), primaryKey, 64), new RootAllocation(new MaterialSource.ProducerOutput(prod), primaryKey, 4)))),
                    List.of(), List.of(NODE, next));
        }

        CraftPlanGraph graph(boolean reqRet) {
            InputPortId raw = new InputPortId(NODE, 0); MaterialKey lapis = MaterialKey.of(new ItemStack(Items.LAPIS_LAZULI));
            List<InputDemand> ins = new ArrayList<>(List.of(new InputDemand(raw, Ingredient.of(Items.LAPIS_LAZULI), 16, DemandRole.CONSUMED, lapis.toStack(1))));
            List<OutputDeclaration> outs = new ArrayList<>(List.of(OutputDeclaration.item(new OutputPortId(NODE, 0), primaryKey, 64, OutputKind.PRIMARY)));
            List<MaterialAllocation> allocs = new ArrayList<>(List.of(new MaterialAllocation(new AllocationId(0), raw, new MaterialSource.InitialPool(lapis), lapis, 16)));
            for (int i = 0; i < catalystKeys.size(); i++) {
                MaterialKey k = catalystKeys.get(i); InputPortId t = new InputPortId(NODE, i + 1);
                ins.add(new InputDemand(t, StrictNBTIngredient.of(k.toStack(1)), 1, DemandRole.CATALYST, k.toStack(1)));
                outs.add(OutputDeclaration.item(new OutputPortId(NODE, i + 1), k, 1, OutputKind.CATALYST_RETURN, 1, 1, OutputProbability.guaranteed(), false, t));
                allocs.add(new MaterialAllocation(new AllocationId(i + 1), t, new MaterialSource.InitialPool(k), k, 1));
            }
            CraftNode node = new CraftNode(NODE, RECIPE, "generic", CRAFTING, 16, List.of(), List.of(), false, null, null, ins, outs, List.of());
            List<RootDemand> roots = new ArrayList<>(List.of(new RootDemand(Ingredient.of(Items.EMERALD), 64, 0, primaryKey.toStack(1), List.of(new RootAllocation(primarySource(), primaryKey, 64)))));
            if (reqRet) roots.add(new RootDemand(StrictNBTIngredient.of(catalystKey.toStack(1)), 1, 0, catalystKey.toStack(1), List.of(new RootAllocation(returnSource(), catalystKey, 1))));
            return new CraftPlanGraph(1, List.of(node), allocs, roots, List.of(), List.of(NODE));
        }
    }
}
