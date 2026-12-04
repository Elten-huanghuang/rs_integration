package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageItemKey;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import com.huanghuang.rsintegration.storage.StorageSnapshotResult;
import com.huanghuang.rsintegration.storage.StorageSnapshotStatus;
import com.huanghuang.rsintegration.storage.StoredItem;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.CraftLogContext;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StableRecipeBatchTest extends BootstrapTest {

    @BeforeAll
    static void configureEnvironment() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @Test
    void batchesConsecutiveCompressionStepsWithLongIntermediateCounts() {
        ResourceLocation tier1 = new ResourceLocation("test", "compressed_stone_1");
        ResourceLocation tier2 = new ResourceLocation("test", "compressed_stone_2");
        ResourceLocation tier3 = new ResourceLocation("test", "compressed_stone_3");
        ShapedRecipe first = compressionRecipe(tier1, Items.COBBLESTONE, Items.STONE);
        ShapedRecipe second = compressionRecipe(tier2, Items.STONE, Items.DEEPSLATE);
        ShapedRecipe third = compressionRecipe(tier3, Items.DEEPSLATE, Items.BEDROCK);
        Fixture fixture = fixture(Map.of(tier1, first, tier2, second, tier3, third));

        List<ItemStack> inventory = new ArrayList<>(List.of(new ItemStack(Items.COBBLESTONE, 729)));
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, tier1, 81, inventory, ledger));
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, tier2, 9, inventory, ledger));
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, tier3, 1, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.BEDROCK));
        assertEquals(1, inventory.get(0).getCount());
    }

    @Test
    void keepsLargeIntermediateOutputAsOneAggregatedVirtualStack() {
        ResourceLocation tier1 = new ResourceLocation("test", "large_compressed_stone");
        ShapedRecipe recipe = compressionRecipe(tier1, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(tier1, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 9000)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, tier1, 1000, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
        assertEquals(1000, inventory.get(0).getCount());
    }

    @Test
    void aggregatesBillionsOfStableWorkbenchExecutionsWithoutPerCraftLooping() {
        ResourceLocation recipeId = new ResourceLocation("test", "billion_stone");
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE),
                NonNullList.withSize(1, Ingredient.of(Items.COBBLESTONE)));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        int executions = 2_100_000_000;
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, executions)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    execute(fixture, recipeId, executions, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
        assertEquals(executions, inventory.get(0).getCount());
    }

    @Test
    void compressesNetworkStockBeyondTheItemStackLimitWithoutLosingMaterials() {
        ResourceLocation recipeId = new ResourceLocation("test", "large_copper_compression");
        Fixture fixture = fixture(Map.of(recipeId,
                compressionRecipe(recipeId, Items.COPPER_BLOCK, Items.RAW_COPPER_BLOCK)));
        int executions = Integer.MAX_VALUE;
        long surplus = 17L;
        AtomicLong stock = new AtomicLong(9L * executions + surplus);
        StorageBackendId backend = new StorageBackendId("large-copper");
        StorageItemKey copper = StorageItemKey.fromItemStack(backend, new ItemStack(Items.COPPER_BLOCK));
        StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, "compression"));
        when(session.snapshotItems(fixture.player())).thenAnswer(call -> StorageSnapshotResult.success(
                new StorageSnapshot(backend, List.of(new StoredItem(copper, stock.get())))));
        when(session.extractExact(eq(fixture.player()), eq(copper), anyLong(), eq(false)))
                .thenAnswer(call -> {
                    long requested = call.getArgument(2);
                    assertTrue(requested <= Integer.MAX_VALUE);
                    assertTrue(stock.addAndGet(-requested) >= 0);
                    return StorageOperationResult.extracted(StorageOperationMode.PERFORM, requested,
                            List.of(copper.displayStack().copyWithCount(Math.toIntExact(requested))));
                });
        CraftStorageEndpoint endpoint = () -> session;
        List<ItemStack> inventory = new ArrayList<>();

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setStorageEndpoint(endpoint);
            StableRecipeBatch.Result result = executeDetailed(fixture, recipeId, executions, inventory, ledger);
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, result.outcome(), result.detail());
            assertTrue(ledger.commitToEndpoint(endpoint, fixture.player()));
            ledger.settleAllCommitted();
        }

        assertEquals(surplus, stock.get());
        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.RAW_COPPER_BLOCK));
        assertEquals(executions, inventory.get(0).getCount());
    }

    @Test
    void compressesIntermediateMaterialsSplitAcrossVirtualStacks() {
        ResourceLocation recipeId = new ResourceLocation("test", "large_intermediate_compression");
        Fixture fixture = fixture(Map.of(recipeId,
                compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE)));
        int executions = Integer.MAX_VALUE / 9 + 1;
        int overflow = (int) (9L * executions - Integer.MAX_VALUE);
        List<ItemStack> inventory = new ArrayList<>(List.of(
                new ItemStack(Items.COBBLESTONE, Integer.MAX_VALUE),
                new ItemStack(Items.COBBLESTONE, overflow)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            StableRecipeBatch.Result result = executeDetailed(fixture, recipeId, executions, inventory, ledger);
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, result.outcome(), result.detail());
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
        assertEquals(executions, inventory.get(0).getCount());
    }

    @Test
    void executesSelfAmplifyingSeedStagesWithoutCollapsingToPerCraftLoops() {
        ResourceLocation recipeId = new ResourceLocation("test", "amplifying_stage");
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC,
                new ItemStack(Items.DIAMOND, 2),
                NonNullList.of(Ingredient.EMPTY,
                        Ingredient.of(Items.DIAMOND), Ingredient.of(Items.REDSTONE)));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(List.of(
                new ItemStack(Items.DIAMOND, 1),
                new ItemStack(Items.REDSTONE, 7)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    execute(fixture, recipeId, 1, inventory, ledger));
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    execute(fixture, recipeId, 2, inventory, ledger));
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    execute(fixture, recipeId, 4, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.DIAMOND));
        assertEquals(8, inventory.get(0).getCount());
    }

    @Test
    void preservesMultiItemRecipeYieldAcrossEveryWoodPlankCraft() {
        ResourceLocation recipeId = new ResourceLocation("test", "test_planks");
        NonNullList<Ingredient> ingredients =
                NonNullList.withSize(9, Ingredient.EMPTY);
        ingredients.set(0, Ingredient.of(Items.OAK_LOG));
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC,
                new ItemStack(Items.OAK_PLANKS, 4),
                ingredients);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.OAK_LOG, 3)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, recipeId, 3, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.OAK_PLANKS));
        assertEquals(12, inventory.get(0).getCount());
    }

    @Test
    void batchesTenThousandPlankCraftsUsingOnlyTheLockedWood() {
        ResourceLocation recipeId = new ResourceLocation("minecraft", "oak_planks");
        Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture fixture = fixture(Map.of(recipeId, oakPlanksRecipe(recipeId, logs)));
        CraftingResolver.ResolutionStep step = vanillaStep(recipeId, 10_000);
        Map<String, ItemStack> locks = Map.of(
                MaterialLocks.key(recipeId, logs), new ItemStack(Items.OAK_WOOD));
        ItemStack target = new ItemStack(Items.OAK_PLANKS);
        FlatCraftExecutor.Host host = mock(FlatCraftExecutor.Host.class);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                recipeId, target, host, locks);
        List<ItemStack> inventory = new ArrayList<>(List.of(
                new ItemStack(Items.OAK_LOG, 10_000), new ItemStack(Items.OAK_WOOD, 10_000)));

        VanillaCraftingTickBudget budget = new VanillaCraftingTickBudget(24);
        assertEquals(step.executions(), AsyncCraftChain.claimGraphVanillaExecutions(
                budget.allowance(8), step.executions(),
                StableRecipeBatch.isEligible(fixture.level(), step, target, locks)));
        assertEquals(1, budget.used());
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertTrue(FlatCraftExecutor.execute(
                    List.of(step), fixture.player(), inventory, ledger, false, context));
        }

        verify(host).onCrafted(any(ItemStack.class), eq(40_000L));
        assertEquals(2, inventory.size());
        assertTrue(inventory.get(0).is(Items.OAK_LOG));
        assertEquals(10_000, inventory.get(0).getCount());
        assertTrue(inventory.get(1).is(Items.OAK_PLANKS));
        assertEquals(40_000, inventory.get(1).getCount());
    }

    @Test
    void doesNotUseAlternativeLogsWhenLockedWoodIsShort() {
        ResourceLocation recipeId = new ResourceLocation("minecraft", "oak_planks");
        Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture fixture = fixture(Map.of(recipeId, oakPlanksRecipe(recipeId, logs)));
        CraftingResolver.ResolutionStep step = vanillaStep(recipeId, 10_000);
        Map<String, ItemStack> locks = Map.of(
                MaterialLocks.key(recipeId, logs), new ItemStack(Items.OAK_WOOD));
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                recipeId, null, mock(FlatCraftExecutor.Host.class), locks);
        List<ItemStack> inventory = new ArrayList<>(List.of(
                new ItemStack(Items.OAK_LOG, 10_000), new ItemStack(Items.OAK_WOOD, 7)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            FlatCraftExecutor.ExecutionResult result = FlatCraftExecutor.executeDetailed(
                    List.of(step), fixture.player(), inventory, ledger, false, context);
            assertEquals(FlatCraftExecutor.Status.DEFERRED, result.status());
            assertEquals(CraftFailureCode.WAITING_MATERIALS, result.failureCode());
            assertTrue(result.detail().contains("available=7 candidate=minecraft:oak_wood"));
        }

        assertEquals(2, inventory.size());
        assertTrue(inventory.get(0).is(Items.OAK_LOG));
        assertEquals(10_000, inventory.get(0).getCount());
        assertTrue(inventory.get(1).is(Items.OAK_WOOD));
        assertEquals(7, inventory.get(1).getCount());
    }

    @Test
    void invalidMaterialLockDoesNotClaimBatchBudgetOrExecute() {
        ResourceLocation recipeId = new ResourceLocation("minecraft", "oak_planks");
        Ingredient logs = Ingredient.of(Items.OAK_LOG, Items.OAK_WOOD);
        Fixture fixture = fixture(Map.of(recipeId, oakPlanksRecipe(recipeId, logs)));
        CraftingResolver.ResolutionStep step = vanillaStep(recipeId, 10);
        Map<String, ItemStack> locks = Map.of(
                MaterialLocks.key(recipeId, logs), new ItemStack(Items.BIRCH_LOG));
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                recipeId, null, mock(FlatCraftExecutor.Host.class), locks);
        List<ItemStack> inventory = new ArrayList<>(List.of(new ItemStack(Items.OAK_LOG, 10)));

        assertFalse(StableRecipeBatch.isEligible(fixture.level(), step, null, locks));
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertThrows(IllegalArgumentException.class, () -> FlatCraftExecutor.executeDetailed(
                    List.of(step), fixture.player(), inventory, ledger, false, context));
        }
        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.OAK_LOG));
        assertEquals(10, inventory.get(0).getCount());
    }

    @Test
    void finalTargetAndItsMaterialLockDoNotDisableStableBatchingForUpstreamTiers() {
        ResourceLocation tier1 = new ResourceLocation("test", "target_chain_1");
        ResourceLocation tier2 = new ResourceLocation("test", "target_chain_2");
        ShapedRecipe first = compressionRecipe(tier1, Items.COBBLESTONE, Items.STONE);
        ShapedRecipe second = compressionRecipe(tier2, Items.STONE, Items.DEEPSLATE);
        Fixture fixture = fixture(Map.of(tier1, first, tier2, second));
        CraftingResolver.ResolutionStep firstStep = new CraftingResolver.ResolutionStep(
                tier1, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 81);
        CraftingResolver.ResolutionStep secondStep = new CraftingResolver.ResolutionStep(
                tier2, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 9);
        ItemStack target = new ItemStack(Items.DEEPSLATE);
        Map<String, ItemStack> locks = Map.of(
                MaterialLocks.key(tier2, second.getIngredients().get(0)), new ItemStack(Items.STONE));
        FlatCraftExecutor.Host host = mock(FlatCraftExecutor.Host.class);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), tier2),
                secondStep.recipeId(), target, host, locks);
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 729)));

        assertTrue(StableRecipeBatch.isEligible(
                fixture.level(), firstStep, target, locks));
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    StableRecipeBatch.tryExecute(fixture.level(), firstStep,
                            fixture.player(), inventory, ledger, context));
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    StableRecipeBatch.tryExecute(fixture.level(), secondStep,
                            fixture.player(), inventory, ledger, context));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.DEEPSLATE));
        assertEquals(9, inventory.get(0).getCount());
    }

    @Test
    void stableBatchRunsForGenericNodeInMixedExecutionGraph() {
        ResourceLocation recipeId = new ResourceLocation("test", "mixed_graph_generic_node");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        CraftingResolver.ResolutionStep genericStep = new CraftingResolver.ResolutionStep(
                recipeId, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 27);
        CraftingResolver.ResolutionStep machineStep = new CraftingResolver.ResolutionStep(
                new ResourceLocation("test", "machine_terminal"),
                ModType.FLUID_CONTAINER,
                new ResourceLocation("test", "machine"),
                List.of(), List.of(), false, 1);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                machineStep.recipeId(), null,
                mock(FlatCraftExecutor.Host.class), Map.of());
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 243)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    StableRecipeBatch.tryExecute(fixture.level(), genericStep,
                            fixture.player(), inventory, ledger, context));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
        assertEquals(27, inventory.get(0).getCount());
    }

    @Test
    void acceptsRuntimeNbtVariantForPlainItemIngredient() {
        ResourceLocation recipeId = new ResourceLocation("test", "nbt_agnostic_input");
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC, new ItemStack(Items.DIAMOND),
                NonNullList.withSize(1, Ingredient.of(Items.IRON_SWORD)));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        ItemStack taggedSword = new ItemStack(Items.IRON_SWORD);
        taggedSword.getOrCreateTag().putString("runtime_marker", "kept");
        fixture.player().getInventory().setItem(0, taggedSword);
        List<ItemStack> inventory = new ArrayList<>();

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    execute(fixture, recipeId, 1, inventory, ledger));
        }

        assertTrue(inventory.stream().anyMatch(stack ->
                stack.is(Items.DIAMOND) && stack.getCount() == 1));
    }

    @Test
    void rejectsCraftingRecipeSubclassesUsedByDynamicRecipeSystems() {
        ResourceLocation recipeId = new ResourceLocation("test", "dynamic_recipe");
        ShapelessRecipe dynamicRecipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE),
                NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE))) {
            @Override
            public ItemStack assemble(CraftingContainer container,
                                      RegistryAccess registryAccess) {
                return new ItemStack(Items.STONE);
            }
        };
        Fixture fixture = fixture(Map.of(recipeId, dynamicRecipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 9)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.NOT_APPLICABLE, execute(
                    fixture, recipeId, 1, inventory, ledger));
        }
        assertEquals(9, inventory.get(0).getCount());
    }

    @Test
    void statefulToolRemainderFallsBackToPerExecutionDamage() {
        ResourceLocation recipeId = new ResourceLocation("test", "stateful_tool_recipe");
        StatefulToolRecipe recipe = new StatefulToolRecipe(recipeId);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.IRON_SWORD)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.NOT_APPLICABLE, execute(
                    fixture, recipeId, 64, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.IRON_SWORD));
        assertEquals(0, inventory.get(0).getDamageValue());
    }

    @Test
    void acceptsExplicitlyDeclaredStableRecipeImplementations() {
        ResourceLocation recipeId = new ResourceLocation("test", "opted_in_compression");
        OptedInRecipe recipe = new OptedInRecipe(recipeId);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 90)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, recipeId, 10, inventory, ledger));
        }
        assertTrue(inventory.stream().anyMatch(stack ->
                stack.is(Items.STONE) && stack.getCount() == 10));
        assertEquals(1, recipe.assembleCalls());
    }

    @Test
    void choosesOneConcreteVariantForTagLikeIngredients() {
        ResourceLocation recipeId = new ResourceLocation("test", "alternative_compression");
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC, new ItemStack(Items.DEEPSLATE),
                NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE, Items.STONE)));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.STONE, 90)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, recipeId, 10, inventory, ledger));
        }
        assertTrue(inventory.stream().anyMatch(stack ->
                stack.is(Items.DEEPSLATE) && stack.getCount() == 10));
        assertTrue(inventory.stream().noneMatch(stack -> stack.is(Items.STONE)));
    }

    @Test
    void canCombineConcreteVariantsForTagLikeIngredients() {
        ResourceLocation recipeId = new ResourceLocation("test", "mixed_alternative_compression");
        ShapelessRecipe recipe = new ShapelessRecipe(
                recipeId, "", CraftingBookCategory.MISC, new ItemStack(Items.DEEPSLATE),
                NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE, Items.STONE)));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(List.of(
                new ItemStack(Items.COBBLESTONE, 45),
                new ItemStack(Items.STONE, 45)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, recipeId, 10, inventory, ledger));
        }
        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.DEEPSLATE));
        assertEquals(10, inventory.get(0).getCount());
    }

    @Test
    void flatExecutorUsesStableBatchPathInsteadOfPerCraftLoop() {
        ResourceLocation recipeId = new ResourceLocation("test", "executor_compression");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        CraftingResolver.ResolutionStep step = new CraftingResolver.ResolutionStep(
                recipeId, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 1000);
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 9000)));
        FlatCraftExecutor.Host host = mock(FlatCraftExecutor.Host.class);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                step.recipeId(), null, host, Map.of());

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertTrue(FlatCraftExecutor.execute(
                    List.of(step), fixture.player(), inventory, ledger, true, context));
        }
        assertEquals(1, inventory.size());
        assertEquals(1000, inventory.get(0).getCount());
        assertTrue(inventory.get(0).is(Items.STONE));
    }

    @Test
    void defersInsteadOfAbortingWhenStorageSnapshotIsTemporarilyUnavailable() {
        ResourceLocation recipeId = new ResourceLocation("test", "deferred_storage");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(
                new StorageBackendId("test"), "deferred-storage"));
        when(session.snapshotItems(fixture.player()))
                .thenReturn(StorageSnapshotResult.failure(StorageSnapshotStatus.UNAVAILABLE));
        CraftStorageEndpoint endpoint = () -> session;
        CraftingResolver.ResolutionStep step = new CraftingResolver.ResolutionStep(
                recipeId, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, 1024);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                step.recipeId(), null, mock(FlatCraftExecutor.Host.class), Map.of());

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setStorageEndpoint(endpoint);
            FlatCraftExecutor.ExecutionResult result = FlatCraftExecutor.executeDetailed(
                    List.of(step), fixture.player(), new ArrayList<>(), ledger, true, context);
            assertEquals(FlatCraftExecutor.Status.DEFERRED, result.status());
            assertTrue(result.detail().contains("storage snapshot unavailable"));
        }
    }

    @Test
    void defersPartialStableStockSoTheNextTickCanRecheckIt() {
        ResourceLocation recipeId = new ResourceLocation("test", "partial_stable_stock");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 512)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.DEFERRED,
                    execute(fixture, recipeId, 1024, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.COBBLESTONE));
        assertEquals(512, inventory.get(0).getCount());
    }

    @Test
    void defersWhenRepeatedIngredientSlotsShareTheSameShortStock() {
        ResourceLocation recipeId = new ResourceLocation("test", "shared_slot_stock");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 8)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.DEFERRED,
                    execute(fixture, recipeId, 1, inventory, ledger));
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.COBBLESTONE));
        assertEquals(8, inventory.get(0).getCount());
    }

    @Test
    void fallsBackToAnotherEndpointBeforeDeferringStableBatch() {
        ResourceLocation recipeId = new ResourceLocation("test", "endpoint_fallback");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        CraftStorageEndpoint preferred = storageEndpoint(
                fixture.player(), "preferred", new ItemStack(Items.COBBLESTONE, 8));
        CraftStorageEndpoint fallback = storageEndpoint(
                fixture.player(), "fallback", new ItemStack(Items.COBBLESTONE, 27));
        List<ItemStack> inventory = new ArrayList<>();

        try (var endpointCandidates = mockStatic(CraftPacketUtils.class, CALLS_REAL_METHODS);
             ExtractionLedger ledger = ExtractionLedger.external()) {
            endpointCandidates.when(() -> CraftPacketUtils.resolveEndpointCandidatesForCraft(
                    fixture.player(), null, null)).thenReturn(List.of(preferred, fallback));
            ledger.setStorageEndpoint(preferred);

            StableRecipeBatch.Result result =
                    executeDetailed(fixture, recipeId, 3, inventory, ledger);
            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    result.outcome(), result.detail());
            assertEquals(fallback, ledger.storageEndpoint());
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
        assertEquals(3, inventory.get(0).getCount());
    }

    @Test
    void graphExecutionUsesAFreshLedgerAfterNodeInputsWereCommitted() {
        ResourceLocation recipeId = new ResourceLocation("test", "graph_fresh_ledger");
        ShapedRecipe recipe = compressionRecipe(recipeId, Items.COBBLESTONE, Items.STONE);
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        CraftStorageEndpoint endpoint = storageEndpoint(
                fixture.player(), "graph-fresh", new ItemStack(Items.COBBLESTONE, 9));
        List<ItemStack> inventory = new ArrayList<>();

        try (ExtractionLedger nodeLedger = ExtractionLedger.external();
             ExtractionLedger executionLedger = ExtractionLedger.external()) {
            nodeLedger.setStorageEndpoint(endpoint);
            assertTrue(nodeLedger.commitToEndpoint(endpoint, fixture.player()));
            assertTrue(nodeLedger.isCommitted());
            executionLedger.setStorageEndpoint(endpoint);

            StableRecipeBatch.Result result =
                    executeDetailed(fixture, recipeId, 1, inventory, executionLedger);

            assertEquals(StableRecipeBatch.Outcome.SUCCESS,
                    result.outcome(), result.detail());
            assertEquals(ExtractionLedger.State.RESERVING, executionLedger.state());
        }

        assertEquals(1, inventory.size());
        assertTrue(inventory.get(0).is(Items.STONE));
    }

    @Test
    void preservesEmptyShapedRecipeSlotsDuringBatchAssembly() {
        ResourceLocation recipeId = new ResourceLocation("test", "sparse_compression");
        NonNullList<Ingredient> ingredients = NonNullList.of(
                Ingredient.EMPTY,
                Ingredient.of(Items.COBBLESTONE),
                Ingredient.EMPTY);
        ShapedRecipe recipe = new ShapedRecipe(
                recipeId, "", CraftingBookCategory.MISC, 3, 1,
                ingredients, new ItemStack(Items.STONE));
        Fixture fixture = fixture(Map.of(recipeId, recipe));
        List<ItemStack> inventory = new ArrayList<>(
                List.of(new ItemStack(Items.COBBLESTONE, 300)));

        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            assertEquals(StableRecipeBatch.Outcome.SUCCESS, execute(
                    fixture, recipeId, 100, inventory, ledger));
        }
        assertEquals(2, inventory.size());
        assertTrue(inventory.stream().anyMatch(stack ->
                stack.is(Items.STONE) && stack.getCount() == 100));
        assertTrue(inventory.stream().anyMatch(stack ->
                stack.is(Items.COBBLESTONE) && stack.getCount() == 200));
    }

    private static StableRecipeBatch.Outcome execute(
            Fixture fixture, ResourceLocation recipeId, int executions,
            List<ItemStack> inventory, ExtractionLedger ledger) {
        return executeDetailed(fixture, recipeId, executions, inventory, ledger).outcome();
    }

    private static StableRecipeBatch.Result executeDetailed(
            Fixture fixture, ResourceLocation recipeId, int executions,
            List<ItemStack> inventory, ExtractionLedger ledger) {
        CraftingResolver.ResolutionStep step = vanillaStep(recipeId, executions);
        FlatCraftExecutor.Host host = mock(FlatCraftExecutor.Host.class);
        FlatCraftExecutor.Context context = new FlatCraftExecutor.Context(
                fixture.level(), CraftLogContext.create(UUID.randomUUID(), recipeId),
                step.recipeId(), null, host, Map.of());
        return StableRecipeBatch.tryExecuteDetailed(
                fixture.level(), step, fixture.player(), inventory, ledger, context);
    }

    private static CraftingResolver.ResolutionStep vanillaStep(ResourceLocation recipeId, int executions) {
        return new CraftingResolver.ResolutionStep(
                recipeId, ModType.GENERIC, new ResourceLocation("minecraft", "crafting"),
                List.of(), List.of(), false, executions);
    }

    private static ShapelessRecipe oakPlanksRecipe(ResourceLocation recipeId, Ingredient logs) {
        return new ShapelessRecipe(recipeId, "", CraftingBookCategory.MISC,
                new ItemStack(Items.OAK_PLANKS, 4), NonNullList.withSize(1, logs));
    }

    private static Fixture fixture(
            Map<? extends ResourceLocation, ? extends CraftingRecipe> recipes) {
        ServerLevel level = mock(ServerLevel.class);
        RecipeManager recipesManager = mock(RecipeManager.class);
        when(level.getRecipeManager()).thenReturn(recipesManager);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        recipes.forEach((id, recipe) ->
                doReturn(Optional.of(recipe)).when(recipesManager).byKey(id));

        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(mock(Player.class)));
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.getTickCount()).thenReturn(1);
        try {
            var field = ServerPlayer.class.getField("server");
            field.setAccessible(true);
            field.set(player, server);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("failed to install test server", exception);
        }
        return new Fixture(level, player);
    }

    private static CraftStorageEndpoint storageEndpoint(
            ServerPlayer player, String id, ItemStack... items) {
        StorageBackendId backend = new StorageBackendId(id);
        StorageSession session = mock(StorageSession.class, CALLS_REAL_METHODS);
        when(session.reference()).thenReturn(new StorageReference(backend, id));
        when(session.snapshotItems(player)).thenReturn(StorageSnapshotResult.success(
                new StorageSnapshot(backend, Arrays.stream(items)
                        .map(stack -> new StoredItem(
                                StorageItemKey.fromItemStack(backend, stack), stack.getCount()))
                        .toList())));
        return () -> session;
    }

    private static ShapedRecipe compressionRecipe(ResourceLocation id,
                                                  Item input,
                                                  Item output) {
        NonNullList<Ingredient> ingredients =
                NonNullList.withSize(9, Ingredient.of(input));
        return new ShapedRecipe(id, "", CraftingBookCategory.MISC, 3, 3,
                ingredients, new ItemStack(output));
    }

    private record Fixture(ServerLevel level, ServerPlayer player) {}

    private static final class OptedInRecipe extends ShapelessRecipe
            implements StableBatchRecipe {
        private int assembleCalls;

        private OptedInRecipe(ResourceLocation id) {
            super(id, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE),
                    NonNullList.withSize(9, Ingredient.of(Items.COBBLESTONE)));
        }

        @Override
        public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess) {
            assembleCalls++;
            return super.assemble(container, registryAccess);
        }

        private int assembleCalls() {
            return assembleCalls;
        }
    }

    private static final class StatefulToolRecipe extends ShapelessRecipe
            implements StableBatchRecipe {
        private StatefulToolRecipe(ResourceLocation id) {
            super(id, "", CraftingBookCategory.MISC, new ItemStack(Items.STONE),
                    NonNullList.of(Ingredient.of(Items.IRON_SWORD)));
        }

        @Override
        public NonNullList<ItemStack> getRemainingItems(CraftingContainer container) {
            NonNullList<ItemStack> remainders =
                    NonNullList.withSize(container.getContainerSize(), ItemStack.EMPTY);
            ItemStack tool = container.getItem(0).copy();
            if (!tool.isEmpty()) tool.setDamageValue(tool.getDamageValue() + 1);
            remainders.set(0, tool);
            return remainders;
        }
    }
}
