package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.reflection.probes.EmbersReflection;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import com.rekindled.embers.recipe.AlchemyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

class EreAlchemyRecipeHandlerTest extends BootstrapTest {

    @BeforeAll
    static void configureEnvironment() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        CommentedConfig common = CommentedConfig.inMemory();
        RSIntegrationConfig.COMMON_SPEC.correct(common);
        RSIntegrationConfig.COMMON_SPEC.setConfig(common);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @Test
    void exposesRecursiveInputsAndCountedOutputForRealAlchemyRecipe() {
        ArrayList<Ingredient> aspects = new ArrayList<>();
        aspects.add(Ingredient.of(Items.COAL));
        ArrayList<Ingredient> inputs = new ArrayList<>();
        inputs.add(Ingredient.of(Items.COPPER_INGOT));
        inputs.add(Ingredient.of(Items.REDSTONE));
        inputs.add(Ingredient.of(Items.COPPER_INGOT));
        inputs.add(Ingredient.of(Items.REDSTONE));
        AlchemyRecipe recipe = new AlchemyRecipe(
                new ResourceLocation("embers", "alchemy/intelligent_apparatus"),
                Ingredient.of(Items.COPPER_INGOT),
                aspects,
                inputs,
                new ItemStack(Items.CLAY_BALL, 4),
                ItemStack.EMPTY);
        EreAlchemyRecipeHandler handler = new EreAlchemyRecipeHandler();
        EreAlchemyRSModule.INSTANCE.registerModType();

        assertTrue(handler.canHandle(recipe));
        assertSame(handler.modType(), ModType.classifyRecipe(recipe));
        ItemStack output = handler.getResultItem(recipe, RegistryAccess.EMPTY);
        assertEquals(Items.CLAY_BALL, output.getItem());
        assertEquals(4, output.getCount());
        List<IngredientSpec> specs = handler.getIngredients(recipe);
        assertNotNull(specs);
        assertEquals(5, specs.size());
    }

    @Test
    void executionMaterialsDeclareSelectedAspectsAsReusableCatalysts() {
        MaterialPlan materials = EreAlchemyMaterials.create(
                Ingredient.of(Items.COPPER_INGOT),
                List.of(Ingredient.of(Items.DIAMOND), Ingredient.of(Items.GOLD_INGOT)),
                List.of(Ingredient.of(Items.CLAY_BALL), Ingredient.of(Items.REDSTONE)));

        assertEquals(5, materials.entries().size());
        assertTrue(materials.supplementalEntries().isEmpty());
        assertEquals(DemandRole.CATALYST, materials.entries().get(1).spec().role());
        assertEquals(DemandRole.CONSUMED, materials.entries().get(2).spec().role());
        assertEquals(DemandRole.CATALYST, materials.entries().get(3).spec().role());
        assertEquals(DemandRole.CONSUMED, materials.entries().get(4).spec().role());
    }

    @Test
    void adhesivePlanningIncludesTheSameCatalystsAsExecutionWithoutMultiplyingThem() {
        AlchemyRecipe recipe = adhesiveRecipe();
        EreAlchemyRecipeHandler handler = new EreAlchemyRecipeHandler();
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        when(player.serverLevel()).thenReturn(level);
        when(level.getSeed()).thenReturn(42L);
        boolean original = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.get();
        RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
        try {
            List<IngredientSpec> planned = handler.getPlanningIngredients(
                    recipe, player, handler.getIngredients(recipe));
            assertEquals(5, planned.size());
            assertEquals(2, planned.stream().filter(s -> s.role() == DemandRole.CATALYST).count());
            List<IngredientSpec> batch = planned.stream()
                    .map(s -> new IngredientSpec(s.ingredient(),
                            RecipeConsumption.requiredCount(s, 4), s.consumption()))
                    .toList();
            List<Ingredient> selected = recipe.getCode(42L);
            Map<StackKey, Integer> stock = Map.of(
                    new StackKey(Items.CLAY_BALL, null), 4,
                    new StackKey(Items.BONE_MEAL, null), 8,
                    new StackKey(Items.GOLD_INGOT, null), 2);
            assertTrue(DirectMaterialAllocator.allocate(batch, stock).feasible());
            assertFalse(DirectMaterialAllocator.allocate(batch, Map.of(
                    new StackKey(Items.CLAY_BALL, null), 4,
                    new StackKey(Items.BONE_MEAL, null), 8)).feasible());
            MaterialPlan execution = EreAlchemyMaterials.create(
                    recipe.tablet, selected, recipe.inputs);
            assertTrue(DirectMaterialAllocator.allocate(execution.graphEntries().stream().map(MaterialPlan.Entry::spec).toList(), stock).feasible());
            assertSame(planned, handler.getPlanningIngredients(recipe, player, planned));
        } finally {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(original);
        }
    }

    @Test
    void requestedInferenceUsesOnlyDiscoveredCodesEvenWhenSeedModeIsEnabled() {
        AlchemyRecipe recipe = adhesiveRecipe();
        EreAlchemyRecipeHandler handler = new EreAlchemyRecipeHandler();
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        KnownCodeSavedData codes = mock(KnownCodeSavedData.class);
        when(player.serverLevel()).thenReturn(level);
        boolean original = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.get();
        RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
        try (var saved = mockStatic(KnownCodeSavedData.class)) {
            saved.when(() -> KnownCodeSavedData.get(level)).thenReturn(codes);
            List<IngredientSpec> declared = handler.getIngredients(recipe);
            assertSame(declared, handler.getPlanningIngredients(recipe, player, declared, true));
            when(codes.getCode(recipe.getId().toString())).thenReturn(new int[]{0, 0});
            List<IngredientSpec> known = handler.getPlanningIngredients(recipe, player, declared, true);
            assertEquals(5, known.size());
            assertEquals(2, known.stream().filter(s -> s.role() == DemandRole.CATALYST).count());
            when(codes.getCode(recipe.getId().toString())).thenReturn(new int[]{0, 2});
            assertSame(declared, handler.getPlanningIngredients(recipe, player, declared, true));
        } finally {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(original);
        }
    }

    @Test
    void oldRevealSettingDoesNotPreventDefaultSeedCalculationOrExposeTheLayout() {
        AlchemyRecipe recipe = new AlchemyRecipe(
                new ResourceLocation("embers", "alchemy/embers_creative_ember_source"),
                Ingredient.of(Items.CLAY_BALL),
                new ArrayList<>(List.of(Ingredient.of(Items.GOLD_INGOT),
                        Ingredient.of(Items.IRON_INGOT), Ingredient.of(Items.COPPER_INGOT))),
                new ArrayList<>(List.of(Ingredient.of(Items.BONE_MEAL), Ingredient.of(Items.APPLE),
                        Ingredient.of(Items.COAL), Ingredient.of(Items.REDSTONE))),
                new ItemStack(Items.SLIME_BALL), ItemStack.EMPTY);
        EreAlchemyRecipeHandler handler = new EreAlchemyRecipeHandler();
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        var endpoint = mock(CraftStorageEndpoint.class);
        var codes = mock(KnownCodeSavedData.class);
        when(player.serverLevel()).thenReturn(level);
        when(level.getSeed()).thenReturn(42L);
        assertTrue(RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.getDefault());
        boolean reveal = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.get();
        boolean seedMode = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.get();
        RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(false);
        RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
        try (var saved = mockStatic(KnownCodeSavedData.class)) {
            saved.when(() -> KnownCodeSavedData.get(level)).thenReturn(codes);
            var original = handler.getIngredients(recipe);
            var hidden = EmbersPlanInfo.build(player, recipe, endpoint,
                    recipe.getId(), ModIds.ID_EMBERS_ALCHEMY, true);
            assertNull(hidden.code());
            assertTrue(hidden.canInfer());
            assertEquals(recipe.getCode(42L), handler.getPlanningIngredients(recipe, player, original)
                    .stream().filter(s -> s.role() == DemandRole.CATALYST).map(IngredientSpec::ingredient).toList());

            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(false);
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(true);
            var revealed = EmbersPlanInfo.build(player, recipe, endpoint,
                    recipe.getId(), ModIds.ID_EMBERS_ALCHEMY, true);
            assertNotNull(revealed.code());
            assertEquals(recipe.getCode(42L), Arrays.stream(revealed.code())
                    .mapToObj(recipe.aspects::get).toList());
            assertSame(original, handler.getPlanningIngredients(recipe, player, original));
        } finally {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(reveal);
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(seedMode);
        }
    }

    @Test
    void unknownInferenceReservesGuessedAspectsOutsideTheStableGraphAndKeepsPlacementOrder() {
        AlchemyRecipe recipe = adhesiveRecipe();
        MaterialPlan materials = EreAlchemyMaterials.createInference(
                recipe.tablet, List.of(Ingredient.of(Items.GOLD_INGOT),
                        Ingredient.of(Items.IRON_INGOT)), recipe.inputs);
        assertEquals(3, materials.graphEntries().size());
        assertEquals(2, materials.supplementalEntries().size());
        assertTrue(materials.supplementalEntries().stream()
                .allMatch(s -> s.spec().role() == DemandRole.CATALYST));
        assertEquals(List.of("tablet", "aspect:0", "input:0", "aspect:1", "input:1"),
                materials.entries().stream().map(MaterialPlan.Entry::id).toList());
        assertEquals(List.of(1, 3), materials.supplementalEntries().stream()
                .map(MaterialPlan.Entry::inputSlot).toList());
    }

    @Test
    void aetherPearlWithoutPlannedAspectsUsesInferenceAndKeepsTheSixProducedGems() {
        Ingredient gem = Ingredient.of(Items.DIAMOND);
        Ingredient amalgam = Ingredient.of(Items.COPPER_INGOT);
        Ingredient aspect = Ingredient.of(Items.GOLD_INGOT);
        List<Ingredient> input = List.of(gem, gem, gem, gem, gem, amalgam);
        List<Ingredient> code = List.of(aspect, aspect, aspect, aspect, aspect, aspect);
        MaterialPlan fixed = EreAlchemyMaterials.create(gem, code, input);
        MaterialPlan inference = EreAlchemyMaterials.createInference(gem, code, input);
        CraftNode firstOrder = pearlNode(inference.graphEntries(), false);
        assertTrue(EreAlchemyDelegateMode.shouldUseInference(firstOrder, false));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(firstOrder, true),
                "种子计算计划缺象征时不能悄悄改为试错");
        assertTrue(EreAlchemyDelegateMode.shouldUseInference(pearlNode(inference.graphEntries(), true), true));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(pearlNode(fixed.graphEntries(), false), true));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(pearlNode(fixed.graphEntries(), true), true),
                "已确认的象征必须从执行图领取，不能另取一份");

        assertThrows(IllegalArgumentException.class, () -> reservePearlMaterials(fixed));
        CountedOperationMaterials reserved = reservePearlMaterials(inference);
        assertEquals(13, reserved.batchMaterials(0, 0, 1).size());
        assertEquals(6, reserved.materials(Origin.PRODUCER, 0, 1).stream()
                .mapToInt(ItemStack::getCount).sum());
        assertEquals(6, reserved.reusableMaterials(Origin.INITIAL, 0).stream()
                .mapToInt(ItemStack::getCount).sum());
    }

    private static CraftNode pearlNode(List<MaterialPlan.Entry> entries, boolean inferMode) {
        NodeId id = new NodeId(3);
        List<InputDemand> inputs = entries.stream().map(entry -> new InputDemand(
                new InputPortId(id, entry.inputSlot()), entry.spec().ingredient(), 1,
                entry.spec().role(), ItemStack.EMPTY)).toList();
        return new CraftNode(id, new ResourceLocation("aetherworks", "alchemy/aether_pearl"),
                ModIds.ID_EMBERS_ALCHEMY, new ResourceLocation("embers", "alchemy"),
                1, List.of(), List.of(), inferMode, null, null, inputs, List.of());
    }

    private static CountedOperationMaterials reservePearlMaterials(MaterialPlan plan) {
        Pool graph = new Pool().add(Origin.PRODUCER, new ItemStack(Items.DIAMOND, 6), 6)
                .add(Origin.INITIAL, new ItemStack(Items.COPPER_INGOT), 1);
        Pool extra = new Pool().add(Origin.INITIAL, new ItemStack(Items.GOLD_INGOT, 6), 6);
        CountedOperationMaterials.Builder builder = new CountedOperationMaterials.Builder(1, 1);
        for (MaterialPlan.Entry entry : plan.entries()) {
            if (entry.allocation() == MaterialPlan.Allocation.SUPPLEMENTAL) builder.add(entry, extra);
            else if (entry.reusable()) builder.addGraphReusable(entry, graph, extra);
            else builder.add(entry, graph);
        }
        return builder.build();
    }

    @Test
    void twoAshenFabricOperationsNeedOnlyTwoCopperAndTwoIronCatalysts() {
        MaterialPlan materials = EreAlchemyMaterials.create(
                Ingredient.of(Items.CLAY_BALL),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT),
                        Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(Ingredient.of(Items.BONE_MEAL), Ingredient.of(Items.BONE_MEAL),
                        Ingredient.of(Items.BONE_MEAL), Ingredient.of(Items.BONE_MEAL)));
        List<IngredientSpec> twoOperations = materials.graphEntries().stream().map(MaterialPlan.Entry::spec)
                .map(s -> new IngredientSpec(s.ingredient(),
                        RecipeConsumption.requiredCount(s, 2), s.consumption()))
                .toList();
        assertTrue(DirectMaterialAllocator.allocate(twoOperations, Map.of(
                new StackKey(Items.CLAY_BALL, null), 2,
                new StackKey(Items.BONE_MEAL, null), 8,
                new StackKey(Items.COPPER_INGOT, null), 2,
                new StackKey(Items.IRON_INGOT, null), 2)).feasible());
    }

    @Test
    void successiveOperationsHandOffActualCatalystsAndReturnThemOnlyOnce() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture();
             var ignition = mockStatic(EmbersBeamCannonIgnition.class)) {
            ignition.when(() -> EmbersBeamCannonIgnition.ignite(
                    fixture.level, fixture.pos, fixture.tablet))
                    .thenReturn(EmbersBeamCannonIgnition.Result.STARTED);
            EreAlchemyBatchDelegate first = fixture.delegate();
            fixture.completeOperation();
            assertFalse(first.outputSource().collectFinal(fixture.player).stacks().isEmpty());
            verify(fixture.endpoint, never()).insert(eq(fixture.player), any(), eq(false));

            EreAlchemyBatchDelegate next = fixture.delegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            assertTrue(first.collectReusableMaterials(fixture.player).isEmpty());
            assertTrue(next.startPreparedOperation(fixture.player, List.of(
                    new ItemStack(Items.CLAY_BALL), new ItemStack(Items.GOLD_INGOT),
                    new ItemStack(Items.BONE_MEAL), new ItemStack(Items.GOLD_INGOT),
                    new ItemStack(Items.BONE_MEAL)), ExtractionLedger.external()));
            for (InventoryBlockEntity bottom : fixture.bottoms) {
                assertEquals("actual", bottom.inventory.getStackInSlot(0)
                        .getTag().getString("owner"));
            }
            fixture.completeOperation();
            assertFalse(next.outputSource().collectFinal(fixture.player).stacks().isEmpty());
            List<ItemStack> recovered = next.collectReusableMaterials(fixture.player);
            assertEquals(2, recovered.size());
            assertTrue(recovered.stream().allMatch(stack ->
                    "actual".equals(stack.getTag().getString("owner"))));
            assertTrue(next.collectReusableMaterials(fixture.player).isEmpty());
            verify(fixture.endpoint, never()).insert(eq(fixture.player), any(), eq(false));
        }
    }

    @Test
    void cancellationAfterHandoffRefundsOnlyTheTwoActualCatalysts() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture()) {
            EreAlchemyBatchDelegate first = fixture.delegate();
            fixture.completeOperation();
            first.outputSource().collectFinal(fixture.player).stacks();
            EreAlchemyBatchDelegate next = fixture.delegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            next.clearMachineState(fixture.tablet, fixture.player);
            next.clearMachineState(fixture.tablet, fixture.player);
            verify(fixture.endpoint, times(2)).insert(eq(fixture.player), any(), eq(false));
            assertTrue(first.collectReusableMaterials(fixture.player).isEmpty());
            assertTrue(next.collectReusableMaterials(fixture.player).isEmpty());
        }
    }

    @Test
    void aMissingCatalystCannotBeRecreatedFromTheNextOperationTemplate() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture()) {
            EreAlchemyBatchDelegate first = fixture.delegate();
            fixture.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            fixture.completeOperation();
            first.outputSource().collectFinal(fixture.player).stacks();
            assertFalse(first.transferReusableMaterialsTo(fixture.delegate()));
            assertEquals(1, first.collectReusableMaterials(fixture.player).size());
        }
    }

    @Test
    void inferredOperationHandsOffActualAspectsRatherThanReusingReservationTemplates() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture();
             var ignition = mockStatic(EmbersBeamCannonIgnition.class)) {
            when(fixture.level.getServer()).thenReturn(mock(MinecraftServer.class));
            ignition.when(() -> EmbersBeamCannonIgnition.ignite(
                    fixture.level, fixture.pos, fixture.tablet))
                    .thenReturn(EmbersBeamCannonIgnition.Result.STARTED);
            EreAlchemyInferDelegate first = fixture.inferDelegate();
            fixture.completeOperation();
            set(first, "succeeded", true);
            set(first, "successResult", new ItemStack(Items.SLIME_BALL));
            assertFalse(first.outputSource().collectFinal(fixture.player).stacks().isEmpty());
            EreAlchemyInferDelegate next = fixture.inferDelegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            assertTrue(first.collectReusableMaterials(fixture.player).isEmpty());
            assertTrue(next.startPreparedOperation(fixture.player, List.of(
                    new ItemStack(Items.CLAY_BALL), new ItemStack(Items.GOLD_INGOT),
                    new ItemStack(Items.BONE_MEAL), new ItemStack(Items.GOLD_INGOT),
                    new ItemStack(Items.BONE_MEAL)), ExtractionLedger.external()));
            for (InventoryBlockEntity bottom : fixture.bottoms) {
                assertEquals("actual", bottom.inventory.getStackInSlot(0).getTag().getString("owner"));
            }
            verify(fixture.endpoint, never()).insert(eq(fixture.player), any(), eq(false));
        }
    }

    @Test
    void inferredOperationDoesNotReplaceAMissingAspectWithAReservationTemplate() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture()) {
            EreAlchemyInferDelegate first = fixture.inferDelegate();
            fixture.completeOperation();
            fixture.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            set(first, "succeeded", true);
            set(first, "successResult", new ItemStack(Items.SLIME_BALL));
            assertFalse(first.outputSource().collectFinal(fixture.player).stacks().isEmpty());
            EreAlchemyInferDelegate next = fixture.inferDelegate();
            assertFalse(first.transferReusableMaterialsTo(next));
            assertTrue(next.collectReusableMaterials(fixture.player).isEmpty());
            List<ItemStack> recovered = first.collectReusableMaterials(fixture.player);
            assertEquals(1, recovered.size());
            assertEquals("actual", recovered.get(0).getTag().getString("owner"));
        }
    }

    @Test
    void inferredRetryWithMissingAspectsReturnsOnlyPhysicalSurvivorsAndPartialRetryInputs() throws Exception {
        try (AlchemyFixture fixture = new AlchemyFixture();
             var saved = mockStatic(EreAlchemyProgressSavedData.class)) {
            EreAlchemyProgressSavedData progress = new EreAlchemyProgressSavedData();
            saved.when(() -> EreAlchemyProgressSavedData.get(fixture.level)).thenReturn(progress);
            UUID playerId = UUID.randomUUID();
            when(fixture.player.getUUID()).thenReturn(playerId);
            when(fixture.level.getServer()).thenReturn(mock(MinecraftServer.class));
            when(fixture.level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            EreAlchemyInferDelegate delegate = fixture.inferDelegate();
            Ingredient ironOrCopper = Ingredient.of(Items.IRON_INGOT, Items.COPPER_INGOT);
            set(delegate, "aspects", List.of(Ingredient.of(Items.GOLD_INGOT), ironOrCopper));
            set(delegate, "inputs", fixture.recipe.inputs);
            set(delegate, "aspectsSize", 2);
            set(delegate, "aspectEquivClasses", new int[]{0, 1});
            set(delegate, "candidates", List.of(new int[]{0, 0}, new int[]{1, 1}));
            set(delegate, "attemptCount", 1);
            fixture.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            ItemStack failed = new ItemStack(Items.CHARCOAL);
            fixture.tablet.outputHandler.setStackInSlot(0, failed);
            when(fixture.endpoint.extractMatching(fixture.player, fixture.recipe.inputs.get(0), 1, false))
                    .thenReturn(extracted(new ItemStack(Items.BONE_MEAL)));
            when(fixture.endpoint.extractMatching(fixture.player, fixture.recipe.tablet, 1, false))
                    .thenReturn(extracted(new ItemStack(Items.CLAY_BALL)));
            when(fixture.endpoint.extractMatching(fixture.player, ironOrCopper, 1, false))
                    .thenReturn(extracted(new ItemStack(Items.COPPER_INGOT)), extracted(ItemStack.EMPTY));

            Method processResult = EreAlchemyInferDelegate.class.getDeclaredMethod("processResult", ItemStack.class);
            processResult.setAccessible(true);
            assertEquals(true, processResult.invoke(delegate, failed));
            assertTrue(fixture.tablet.outputHandler.getStackInSlot(0).isEmpty());
            assertNotNull(progress.getProgress(playerId, fixture.recipe.getId().toString()));
            var returned = ArgumentCaptor.forClass(ItemStack.class);
            verify(fixture.endpoint, times(4)).insert(eq(fixture.player), returned.capture(), eq(false));
            assertEquals(List.of(Items.GOLD_INGOT, Items.CLAY_BALL, Items.COPPER_INGOT, Items.BONE_MEAL),
                    returned.getAllValues().stream().map(ItemStack::getItem).toList());
        }
    }

    private static StorageOperationResult extracted(ItemStack stack) {
        return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1,
                stack.isEmpty() ? List.of() : List.of(stack));
    }

    private static AlchemyRecipe adhesiveRecipe() {
        return new AlchemyRecipe(new ResourceLocation("embers", "alchemy/adhesive"),
                Ingredient.of(Items.CLAY_BALL),
                new ArrayList<>(List.of(Ingredient.of(Items.GOLD_INGOT))),
                new ArrayList<>(List.of(Ingredient.of(Items.BONE_MEAL),
                        Ingredient.of(Items.BONE_MEAL))),
                new ItemStack(Items.SLIME_BALL), ItemStack.EMPTY);
    }

    private static final class AlchemyFixture implements AutoCloseable {
        final ServerLevel level = mock(ServerLevel.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final BlockPos pos = new BlockPos(0, 64, 0);
        final InventoryBlockEntity tablet = new InventoryBlockEntity(pos);
        final List<InventoryBlockEntity> tops = List.of(
                new InventoryBlockEntity(pos.offset(1, 1, 0)),
                new InventoryBlockEntity(pos.offset(-1, 1, 0)));
        final List<InventoryBlockEntity> bottoms = tops.stream()
                .map(top -> new InventoryBlockEntity(top.getBlockPos().below())).toList();
        final AlchemyRecipe recipe = adhesiveRecipe();
        final Class<?> previousPedestalClass = EmbersReflection.alchemyPedestalBEClass;

        AlchemyFixture() {
            EmbersReflection.alchemyPedestalBEClass = InventoryBlockEntity.class;
            when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
            when(level.getBlockEntity(pos)).thenReturn(tablet);
            for (InventoryBlockEntity bottom : bottoms) {
                when(level.getBlockEntity(bottom.getBlockPos())).thenReturn(bottom);
                ItemStack aspect = new ItemStack(Items.GOLD_INGOT);
                aspect.getOrCreateTag().putString("owner", "actual");
                bottom.inventory.setStackInSlot(0, aspect);
            }
            StorageOperationResult inserted = mock(StorageOperationResult.class);
            when(inserted.remainder()).thenReturn(Optional.of(ItemStack.EMPTY));
            when(endpoint.insert(eq(player), any(), eq(false))).thenReturn(inserted);
        }

        EreAlchemyBatchDelegate delegate() throws Exception {
            EreAlchemyBatchDelegate delegate = new EreAlchemyBatchDelegate();
            set(delegate, "level", level);
            set(delegate, "player", player);
            set(delegate, "machinePos", pos);
            set(delegate, "recipe", recipe);
            set(delegate, "code", recipe.getCode(0L));
            set(delegate, "tablet", tablet);
            set(delegate, "pedestals", tops.stream().map(top ->
                    new EreAlchemyBatchDelegate.PedestalInfo(top.getBlockPos(), top)).toList());
            set(delegate, "materials", EreAlchemyMaterials.create(
                    recipe.tablet, recipe.getCode(0L), recipe.inputs));
            delegate.setStorageEndpoint(endpoint);
            return delegate;
        }

        EreAlchemyInferDelegate inferDelegate() throws Exception {
            EreAlchemyInferDelegate delegate = new EreAlchemyInferDelegate();
            set(delegate, "level", level);
            set(delegate, "player", player);
            set(delegate, "machinePos", pos);
            set(delegate, "recipe", recipe);
            set(delegate, "tablet", tablet);
            set(delegate, "inputsSize", recipe.inputs.size());
            set(delegate, "currentGuess", new int[]{0, 0});
            set(delegate, "pedestals", tops.stream().map(top ->
                    new EreAlchemyBatchDelegate.PedestalInfo(top.getBlockPos(), top)).toList());
            set(delegate, "firstAttemptMaterials", EreAlchemyMaterials.createInference(
                    recipe.tablet, recipe.getCode(0L), recipe.inputs));
            delegate.setStorageEndpoint(endpoint);
            return delegate;
        }

        void completeOperation() {
            tablet.inventory.setStackInSlot(0, ItemStack.EMPTY);
            tops.forEach(top -> top.inventory.setStackInSlot(0, ItemStack.EMPTY));
            tablet.outputHandler.setStackInSlot(0, new ItemStack(Items.SLIME_BALL));
        }

        @Override
        public void close() {
            EmbersReflection.alchemyPedestalBEClass = previousPedestalClass;
        }
    }

    private static final class InventoryBlockEntity extends BlockEntity {
        public final ItemStackHandler inventory = new ItemStackHandler(1);
        public final ItemStackHandler outputHandler = new ItemStackHandler(1);

        InventoryBlockEntity(BlockPos pos) {
            super(BlockEntityType.FURNACE, pos, Blocks.FURNACE.defaultBlockState());
        }
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
