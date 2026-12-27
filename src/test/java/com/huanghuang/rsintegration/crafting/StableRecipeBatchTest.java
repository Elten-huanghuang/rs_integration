package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.runtime.*;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CraftLogContext;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StableRecipeBatchTest extends BootstrapTest {
    private static final ResourceLocation CRAFTING = ResourceLocation.parse("minecraft:crafting");
    private record Fixture(ServerLevel level, ServerPlayer player) {}

    @BeforeAll static void configureEnvironment() { RsiTestKit.initModConfigs(); }

    private static List<ItemStack> bag(ItemStack... s) { return new ArrayList<>(List.of(s)); }
    private static ResolutionStep step(ResourceLocation rid, int execs) { return new ResolutionStep(rid, ModType.GENERIC, CRAFTING, List.of(), List.of(), false, execs); }
    private static ShapedRecipe comp(ResourceLocation rid, Item in, Item out) { return new ShapedRecipe(rid, "", CraftingBookCategory.MISC, 3, 3, NonNullList.withSize(9, Ingredient.of(in)), new ItemStack(out)); }
    private static ShapelessRecipe oakPlanks(ResourceLocation rid, Ingredient logs) { return new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.OAK_PLANKS, 4), NonNullList.withSize(1, logs)); }
    private static FlatCraftExecutor.Context ctx(Fixture f, ResourceLocation rid, ResourceLocation tgt, ItemStack out, FlatCraftExecutor.Host h, Map<String, ItemStack> locks) {
        return new FlatCraftExecutor.Context(f.level(), CraftLogContext.create(UUID.randomUUID(), rid), tgt, out, h, locks);
    }
    private static StableRecipeBatch.Result execDetailed(Fixture f, ResourceLocation rid, int execs, List<ItemStack> inv) {
        return StableRecipeBatch.tryExecuteDetailed(f.level(), step(rid, execs), f.player(), inv, ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), Map.of()));
    }
    private static StableRecipeBatch.Outcome exec(Fixture f, ResourceLocation rid, int execs, List<ItemStack> inv) { return execDetailed(f, rid, execs, inv).outcome(); }
    private static Fixture fixture(Map<? extends ResourceLocation, ? extends CraftingRecipe> recs) {
        var env = RsiTestKit.mockEnv();
        when(env.server().getTickCount()).thenReturn(1);
        recs.forEach((id, r) -> doReturn(Optional.of(r)).when(env.recipes()).byKey(id));
        return new Fixture(env.level(), env.player());
    }
    private static void assertSingle(List<ItemStack> inv, Item item, int count) {
        assertEquals(1, inv.size()); assertTrue(inv.get(0).is(item)); assertEquals(count, inv.get(0).getCount());
    }

    @Test void batchesConsecutiveCompressionStepsWithLongIntermediateCounts() {
        ResourceLocation t1 = id("compressed_stone_1"), t2 = id("compressed_stone_2"), t3 = id("compressed_stone_3");
        Fixture f = fixture(Map.of(t1, comp(t1, Items.COBBLESTONE, Items.STONE), t2, comp(t2, Items.STONE, Items.DEEPSLATE), t3, comp(t3, Items.DEEPSLATE, Items.BEDROCK)));
        var inv = bag(new ItemStack(Items.COBBLESTONE, 729));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, t1, 81, inv));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, t2, 9, inv));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, t3, 1, inv));
        assertSingle(inv, Items.BEDROCK, 1);
    }

    @Test void keepsLargeIntermediateOutputAsOneAggregatedVirtualStack() {
        ResourceLocation t1 = id("large_compressed_stone");
        var inv = bag(new ItemStack(Items.COBBLESTONE, 9000));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(fixture(Map.of(t1, comp(t1, Items.COBBLESTONE, Items.STONE))), t1, 1000, inv));
        assertSingle(inv, Items.STONE, 1000);
    }

    @Test void aggregatesBillionsOfStableWorkbenchExecutionsWithoutPerCraftLooping() {
        ResourceLocation rid = id("billion_stone"); int execs = 2_100_000_000;
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE), NonNullList.withSize(1, Ingredient.of(Items.COBBLESTONE)))));
        var inv = bag(new ItemStack(Items.COBBLESTONE, execs));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, execs, inv));
        assertSingle(inv, Items.STONE, execs);
    }

    @Test void compressesAssignedStockBeyondTheItemStackLimitWithoutLosingMaterials() {
        ResourceLocation rid = id("large_copper_compression"); int execs = Integer.MAX_VALUE;
        List<ItemStack> inv = new ArrayList<>();
        for (int i = 0; i < 9; i++) inv.add(new ItemStack(Items.COPPER_BLOCK, Integer.MAX_VALUE));
        inv.add(new ItemStack(Items.COPPER_BLOCK, 17));
        var res = execDetailed(fixture(Map.of(rid, comp(rid, Items.COPPER_BLOCK, Items.RAW_COPPER_BLOCK))), rid, execs, inv);
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, res.outcome(), res.detail()); assertEquals(2, inv.size());
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.COPPER_BLOCK) && s.getCount() == 17));
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.RAW_COPPER_BLOCK) && s.getCount() == execs));
    }

    @Test void compressesIntermediateMaterialsSplitAcrossVirtualStacks() {
        ResourceLocation rid = id("large_intermediate_compression"); int execs = Integer.MAX_VALUE / 9 + 1;
        var inv = bag(new ItemStack(Items.COBBLESTONE, Integer.MAX_VALUE), new ItemStack(Items.COBBLESTONE, (int) (9L * execs - Integer.MAX_VALUE)));
        var res = execDetailed(fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE))), rid, execs, inv);
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, res.outcome(), res.detail()); assertSingle(inv, Items.STONE, execs);
    }

    @Test void executesSelfAmplifyingSeedStagesWithoutCollapsingToPerCraftLoops() {
        ResourceLocation rid = id("amplifying_stage");
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND, 2),
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.DIAMOND), Ingredient.of(Items.REDSTONE)))));
        var inv = bag(new ItemStack(Items.DIAMOND, 1), new ItemStack(Items.REDSTONE, 7));
        for (int n : new int[] {1, 2, 4}) assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, n, inv));
        assertSingle(inv, Items.DIAMOND, 8);
    }

    @Test void preservesMultiItemRecipeYieldAcrossEveryWoodPlankCraft() {
        ResourceLocation rid = id("test_planks");
        NonNullList<Ingredient> ins = NonNullList.withSize(9, Ingredient.EMPTY); ins.set(0, Ingredient.of(Items.OAK_LOG));
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.OAK_PLANKS, 4), ins)));
        var inv = bag(new ItemStack(Items.OAK_LOG, 3));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, 3, inv)); assertSingle(inv, Items.OAK_PLANKS, 12);
    }

    @Test void batchesTenThousandPlankCraftsUsingOnlyTheLockedWood() {
        ResourceLocation rid = ResourceLocation.parse("minecraft:oak_planks"); Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture f = fixture(Map.of(rid, oakPlanks(rid, logs))); ResolutionStep s = step(rid, 10_000);
        var locks = Map.of(MaterialLocks.key(rid, logs), new ItemStack(Items.OAK_WOOD));
        ItemStack tgt = new ItemStack(Items.OAK_PLANKS); var host = mock(FlatCraftExecutor.Host.class);
        var inv = bag(new ItemStack(Items.OAK_LOG, 10_000), new ItemStack(Items.OAK_WOOD, 10_000));
        var budget = new VanillaCraftingTickBudget(24);
        assertEquals(s.executions(), AsyncCraftChain.claimGraphVanillaExecutions(budget.allowance(8), s.executions(), StableRecipeBatch.isEligible(f.level(), s, tgt, locks)));
        assertEquals(1, budget.used());
        assertTrue(FlatCraftExecutor.execute(s, f.player(), inv, ctx(f, rid, rid, tgt, host, locks)));
        verify(host).onCrafted(any(ItemStack.class), eq(40_000L));
        assertEquals(2, inv.size()); assertTrue(inv.get(0).is(Items.OAK_LOG)); assertEquals(10_000, inv.get(0).getCount());
        assertTrue(inv.get(1).is(Items.OAK_PLANKS)); assertEquals(40_000, inv.get(1).getCount());
    }

    @Test void doesNotUseAlternativeLogsWhenLockedWoodIsShort() {
        ResourceLocation rid = ResourceLocation.parse("minecraft:oak_planks"); Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture f = fixture(Map.of(rid, oakPlanks(rid, logs)));
        var locks = Map.of(MaterialLocks.key(rid, logs), new ItemStack(Items.OAK_WOOD));
        var inv = bag(new ItemStack(Items.OAK_LOG, 10_000), new ItemStack(Items.OAK_WOOD, 7));
        var res = FlatCraftExecutor.executeDetailed(step(rid, 10_000), f.player(), inv, ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), locks));
        assertEquals(FlatCraftExecutor.Status.DEFERRED, res.status()); assertEquals(CraftFailureCode.WAITING_MATERIALS, res.failureCode());
        assertTrue(res.detail().contains("available=7 candidate=minecraft:oak_wood"));
        assertEquals(2, inv.size()); assertTrue(inv.get(0).is(Items.OAK_LOG)); assertEquals(10_000, inv.get(0).getCount());
        assertTrue(inv.get(1).is(Items.OAK_WOOD)); assertEquals(7, inv.get(1).getCount());
    }

    @Test void invalidMaterialLockDoesNotClaimBatchBudgetOrExecute() {
        ResourceLocation rid = ResourceLocation.parse("minecraft:oak_planks"); Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture f = fixture(Map.of(rid, oakPlanks(rid, logs))); ResolutionStep s = step(rid, 10);
        var locks = Map.of(MaterialLocks.key(rid, logs), new ItemStack(Items.BIRCH_LOG));
        var inv = bag(new ItemStack(Items.OAK_LOG, 10));
        assertFalse(StableRecipeBatch.isEligible(f.level(), s, null, locks));
        assertThrows(IllegalArgumentException.class, () -> FlatCraftExecutor.executeDetailed(s, f.player(), inv, ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), locks)));
        assertSingle(inv, Items.OAK_LOG, 10);
    }

    @Test void finalTargetAndItsMaterialLockDoNotDisableStableBatchingForUpstreamTiers() {
        ResourceLocation t1 = id("target_chain_1"), t2 = id("target_chain_2");
        ShapedRecipe r1 = comp(t1, Items.COBBLESTONE, Items.STONE), r2 = comp(t2, Items.STONE, Items.DEEPSLATE);
        Fixture f = fixture(Map.of(t1, r1, t2, r2)); ResolutionStep s1 = step(t1, 81), s2 = step(t2, 9);
        ItemStack tgt = new ItemStack(Items.DEEPSLATE);
        var locks = Map.of(MaterialLocks.key(t2, r2.getIngredients().get(0)), new ItemStack(Items.STONE));
        var c = ctx(f, t2, t2, tgt, mock(FlatCraftExecutor.Host.class), locks);
        var inv = bag(new ItemStack(Items.COBBLESTONE, 729));
        assertTrue(StableRecipeBatch.isEligible(f.level(), s1, tgt, locks));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, StableRecipeBatch.tryExecute(f.level(), s1, f.player(), inv, c));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, StableRecipeBatch.tryExecute(f.level(), s2, f.player(), inv, c));
        assertSingle(inv, Items.DEEPSLATE, 9);
    }

    @Test void stableBatchRunsForGenericNodeInMixedExecutionGraph() {
        ResourceLocation rid = id("mixed_graph_generic_node"); Fixture f = fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE)));
        var inv = bag(new ItemStack(Items.COBBLESTONE, 243));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, StableRecipeBatch.tryExecute(f.level(), step(rid, 27), f.player(), inv,
                ctx(f, rid, id("machine_terminal"), null, mock(FlatCraftExecutor.Host.class), Map.of())));
        assertSingle(inv, Items.STONE, 27);
    }

    @Test void acceptsRuntimeNbtVariantForPlainItemIngredient() {
        ResourceLocation rid = id("nbt_agnostic_input");
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND), NonNullList.withSize(1, Ingredient.of(Items.IRON_SWORD)))));
        ItemStack sw = new ItemStack(Items.IRON_SWORD); sw.getOrCreateTag().putString("runtime_marker", "kept");
        var inv = bag(sw);
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, 1, inv));
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.DIAMOND) && s.getCount() == 1));
    }

    @Test void rejectsCraftingRecipeSubclassesUsedByDynamicRecipeSystems() {
        ResourceLocation rid = id("dynamic_recipe");
        var dyn = new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE), NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE))) {
            @Override public ItemStack assemble(CraftingContainer c, RegistryAccess r) { return new ItemStack(Items.STONE); }
        };
        var inv = bag(new ItemStack(Items.COBBLESTONE, 9));
        assertEquals(StableRecipeBatch.Outcome.NOT_APPLICABLE, exec(fixture(Map.of(rid, dyn)), rid, 1, inv));
        assertEquals(9, inv.get(0).getCount());
    }

    @Test void statefulToolRemainderFallsBackToPerExecutionDamage() {
        ResourceLocation rid = id("stateful_tool_recipe");
        var inv = bag(new ItemStack(Items.IRON_SWORD));
        assertEquals(StableRecipeBatch.Outcome.NOT_APPLICABLE, exec(fixture(Map.of(rid, new StatefulToolRecipe(rid))), rid, 64, inv));
        assertSingle(inv, Items.IRON_SWORD, 1); assertEquals(0, inv.get(0).getDamageValue());
    }

    @Test void acceptsExplicitlyDeclaredStableRecipeImplementations() {
        ResourceLocation rid = id("opted_in_compression"); var rec = new OptedInRecipe(rid);
        var inv = bag(new ItemStack(Items.COBBLESTONE, 90));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(fixture(Map.of(rid, rec)), rid, 10, inv));
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.STONE) && s.getCount() == 10)); assertEquals(1, rec.assembleCalls);
    }

    @Test void choosesOneConcreteVariantForTagLikeIngredients() {
        ResourceLocation rid = id("alternative_compression");
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.DEEPSLATE), NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE, Items.STONE)))));
        var inv = bag(new ItemStack(Items.STONE, 90));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, 10, inv));
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.DEEPSLATE) && s.getCount() == 10));
        assertTrue(inv.stream().noneMatch(s -> s.is(Items.STONE)));
    }

    @Test void canCombineConcreteVariantsForTagLikeIngredients() {
        ResourceLocation rid = id("mixed_alternative_compression");
        var f = fixture(Map.of(rid, new ShapelessRecipe(rid, "", CraftingBookCategory.MISC, new ItemStack(Items.DEEPSLATE), NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE, Items.STONE)))));
        var inv = bag(new ItemStack(Items.COBBLESTONE, 45), new ItemStack(Items.STONE, 45));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, 10, inv)); assertSingle(inv, Items.DEEPSLATE, 10);
    }

    @Test void flatExecutorUsesStableBatchPathInsteadOfPerCraftLoop() {
        ResourceLocation rid = id("executor_compression"); Fixture f = fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE)));
        var inv = bag(new ItemStack(Items.COBBLESTONE, 9000));
        assertTrue(FlatCraftExecutor.execute(step(rid, 1000), f.player(), inv, ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), Map.of())));
        assertSingle(inv, Items.STONE, 1000);
    }

    @Test void emptyAssignmentNeverFallsBackToPublicInventory() {
        ResourceLocation rid = id("assigned_stock_only"); Fixture f = fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE)));
        Inventory pub = new Inventory(f.player()); pub.items.set(0, new ItemStack(Items.COBBLESTONE, 9));
        when(f.player().getInventory()).thenReturn(pub);
        var stock = new ArrayList<ItemStack>();
        var res = FlatCraftExecutor.executeDetailed(step(rid, 1), f.player(), stock,
                new FlatCraftExecutor.Context(f.level(), CraftLogContext.create(UUID.randomUUID(), rid), rid, null, mock(FlatCraftExecutor.Host.class)));
        assertEquals(FlatCraftExecutor.Status.DEFERRED, res.status()); assertEquals(CraftFailureCode.WAITING_MATERIALS, res.failureCode());
        assertTrue(stock.isEmpty()); assertEquals(9, pub.items.get(0).getCount());
    }

    @Test void defersPartialStableStockSoTheNextTickCanRecheckIt() {
        ResourceLocation rid = id("partial_stable_stock"); var inv = bag(new ItemStack(Items.COBBLESTONE, 512));
        assertEquals(StableRecipeBatch.Outcome.DEFERRED, exec(fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE))), rid, 1024, inv));
        assertSingle(inv, Items.COBBLESTONE, 512);
    }

    @Test void defersWhenRepeatedIngredientSlotsShareTheSameShortStock() {
        ResourceLocation rid = id("shared_slot_stock"); var inv = bag(new ItemStack(Items.COBBLESTONE, 8));
        assertEquals(StableRecipeBatch.Outcome.DEFERRED, exec(fixture(Map.of(rid, comp(rid, Items.COBBLESTONE, Items.STONE))), rid, 1, inv));
        assertSingle(inv, Items.COBBLESTONE, 8);
    }

    @Test void preservesEmptyShapedRecipeSlotsDuringBatchAssembly() {
        ResourceLocation rid = id("sparse_compression");
        var f = fixture(Map.of(rid, new ShapedRecipe(rid, "", CraftingBookCategory.MISC, 3, 1,
                NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.COBBLESTONE), Ingredient.EMPTY), new ItemStack(Items.STONE))));
        var inv = bag(new ItemStack(Items.COBBLESTONE, 300));
        assertEquals(StableRecipeBatch.Outcome.SUCCESS, exec(f, rid, 100, inv)); assertEquals(2, inv.size());
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.STONE) && s.getCount() == 100));
        assertTrue(inv.stream().anyMatch(s -> s.is(Items.COBBLESTONE) && s.getCount() == 200));
    }

    @Test void flatExecutorRejectsInputFreeCustomRecipeWithoutDuplicatingResultItem() {
        ResourceLocation rid = id("input_free_boat_plate");
        var custom = new CustomRecipe(rid, CraftingBookCategory.MISC) {
            @Override public boolean matches(CraftingContainer c, Level l) { return false; }
            @Override public ItemStack assemble(CraftingContainer c, RegistryAccess r) { return ItemStack.EMPTY; }
            @Override public ItemStack getResultItem(RegistryAccess r) { return new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5); }
            @Override public boolean canCraftInDimensions(int w, int h) { return true; }
            @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        };
        var f = fixture(Map.of(rid, custom));
        var inv = bag();
        var res = FlatCraftExecutor.executeDetailed(step(rid, 103), f.player(), inv,
                ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), Map.of()));
        assertEquals(FlatCraftExecutor.Status.FAILURE, res.status());
        assertEquals(CraftFailureCode.CONTRACT_INCOMPATIBLE, res.failureCode());
        assertTrue(inv.isEmpty());
    }

    @Test void flatExecutorRejectsUnmatchedOrEmptyAssemblyWithoutResultFallback() {
        ResourceLocation unmatchedId = id("unmatched_custom_crafting");
        var unmatched = new ShapelessRecipe(unmatchedId, "", CraftingBookCategory.MISC,
                new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG))) {
            @Override public boolean matches(CraftingContainer c, Level l) { return false; }
        };
        ResourceLocation emptyAssembleId = id("empty_assemble_custom_crafting");
        var emptyAssemble = new ShapelessRecipe(emptyAssembleId, "", CraftingBookCategory.MISC,
                new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.OAK_LOG))) {
            @Override public ItemStack assemble(CraftingContainer c, RegistryAccess r) { return ItemStack.EMPTY; }
        };
        var f = fixture(Map.of(unmatchedId, unmatched, emptyAssembleId, emptyAssemble));
        for (ResourceLocation rid : List.of(unmatchedId, emptyAssembleId)) {
            var inv = bag(new ItemStack(Items.OAK_LOG, 1));
            var res = FlatCraftExecutor.executeDetailed(step(rid, 1), f.player(), inv,
                    ctx(f, rid, rid, null, mock(FlatCraftExecutor.Host.class), Map.of()));
            assertEquals(FlatCraftExecutor.Status.FAILURE, res.status());
            assertSingle(inv, Items.OAK_LOG, 1);
        }
    }

    private static final class OptedInRecipe extends ShapelessRecipe implements StableBatchRecipe {
        int assembleCalls;
        OptedInRecipe(ResourceLocation id) { super(id, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE), NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE))); }
        @Override public ItemStack assemble(CraftingContainer c, RegistryAccess r) { assembleCalls++; return super.assemble(c, r); }
    }

    private static final class StatefulToolRecipe extends ShapelessRecipe implements StableBatchRecipe {
        StatefulToolRecipe(ResourceLocation id) { super(id, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE), NonNullList.of(Ingredient.of(Items.IRON_SWORD))); }
        @Override public NonNullList<ItemStack> getRemainingItems(CraftingContainer c) {
            var rem = NonNullList.withSize(c.getContainerSize(), ItemStack.EMPTY); ItemStack tool = c.getItem(0).copy();
            if (!tool.isEmpty()) tool.setDamageValue(tool.getDamageValue() + 1); rem.set(0, tool); return rem;
        }
    }
}
