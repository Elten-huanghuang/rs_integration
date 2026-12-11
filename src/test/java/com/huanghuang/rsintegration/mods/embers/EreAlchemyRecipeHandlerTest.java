package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.*;
import com.huanghuang.rsintegration.crafting.consumption.*;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.reflection.probes.EmbersReflection;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.testutil.RsiTestKit.MockEnv;
import com.huanghuang.rsintegration.util.ModIds;
import com.rekindled.embers.recipe.AlchemyRecipe;
import net.minecraft.core.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.*;
import net.minecraftforge.items.ItemStackHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class EreAlchemyRecipeHandlerTest extends BootstrapTest {
    private final EreAlchemyRecipeHandler handler = new EreAlchemyRecipeHandler();

    @BeforeAll static void configureEnvironment() { RsiTestKit.initModConfigs(); }

    @Test void exposesRecursiveInputsAndCountedOutputForRealAlchemyRecipe() {
        AlchemyRecipe recipe = new AlchemyRecipe(new ResourceLocation("embers", "alchemy/intelligent_apparatus"),
                ing(Items.COPPER_INGOT), ings(Items.COAL),
                ings(Items.COPPER_INGOT, Items.REDSTONE, Items.COPPER_INGOT, Items.REDSTONE),
                new ItemStack(Items.CLAY_BALL, 4), ItemStack.EMPTY);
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

    @Test void executionMaterialsDeclareSelectedAspectsAsReusableCatalysts() {
        MaterialPlan m = EreAlchemyMaterials.create(ing(Items.COPPER_INGOT),
                ings(Items.DIAMOND, Items.GOLD_INGOT), ings(Items.CLAY_BALL, Items.REDSTONE));
        assertEquals(5, m.entries().size());
        assertTrue(m.supplementalEntries().isEmpty());
        assertEquals(DemandRole.CATALYST, m.entries().get(1).spec().role());
        assertEquals(DemandRole.CONSUMED, m.entries().get(2).spec().role());
        assertEquals(DemandRole.CATALYST, m.entries().get(3).spec().role());
        assertEquals(DemandRole.CONSUMED, m.entries().get(4).spec().role());
    }

    @Test void adhesivePlanningIncludesTheSameCatalystsAsExecutionWithoutMultiplyingThem() {
        AlchemyRecipe recipe = adhesiveRecipe();
        MockEnv env = RsiTestKit.mockEnv();
        when(env.level().getSeed()).thenReturn(42L);
        withAlchemyConfig(() -> {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
            List<IngredientSpec> planned = handler.getPlanningIngredients(recipe, env.player(), handler.getIngredients(recipe));
            assertEquals(5, planned.size());
            assertEquals(2, catalystCount(planned));
            List<IngredientSpec> batch = scaleSpecs(planned, 4);
            Map<StackKey, Integer> stock = Map.of(key(Items.CLAY_BALL), 4, key(Items.BONE_MEAL), 8, key(Items.GOLD_INGOT), 2);
            assertTrue(DirectMaterialAllocator.allocate(batch, stock).feasible());
            assertFalse(DirectMaterialAllocator.allocate(batch, Map.of(key(Items.CLAY_BALL), 4, key(Items.BONE_MEAL), 8)).feasible());
            MaterialPlan exec = EreAlchemyMaterials.create(recipe.tablet, recipe.getCode(42L), recipe.inputs);
            assertTrue(DirectMaterialAllocator.allocate(exec.graphEntries().stream().map(MaterialPlan.Entry::spec).toList(), stock).feasible());
            assertSame(planned, handler.getPlanningIngredients(recipe, env.player(), planned));
        });
    }

    @Test void requestedInferenceUsesOnlyDiscoveredCodesEvenWhenSeedModeIsEnabled() {
        AlchemyRecipe recipe = adhesiveRecipe();
        MockEnv env = RsiTestKit.mockEnv();
        KnownCodeSavedData codes = mock(KnownCodeSavedData.class);
        withAlchemyConfig(() -> {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
            try (var saved = mockStatic(KnownCodeSavedData.class)) {
                saved.when(() -> KnownCodeSavedData.get(env.level())).thenReturn(codes);
                List<IngredientSpec> declared = handler.getIngredients(recipe);
                assertSame(declared, handler.getPlanningIngredients(recipe, env.player(), declared, true));
                when(codes.getCode(recipe.getId().toString())).thenReturn(new int[]{0, 0});
                List<IngredientSpec> known = handler.getPlanningIngredients(recipe, env.player(), declared, true);
                assertEquals(5, known.size());
                assertEquals(2, catalystCount(known));
                when(codes.getCode(recipe.getId().toString())).thenReturn(new int[]{0, 2});
                assertSame(declared, handler.getPlanningIngredients(recipe, env.player(), declared, true));
            }
        });
    }

    @Test void oldRevealSettingDoesNotPreventDefaultSeedCalculationOrExposeTheLayout() {
        AlchemyRecipe recipe = new AlchemyRecipe(new ResourceLocation("embers", "alchemy/embers_creative_ember_source"),
                ing(Items.CLAY_BALL), ings(Items.GOLD_INGOT, Items.IRON_INGOT, Items.COPPER_INGOT),
                ings(Items.BONE_MEAL, Items.APPLE, Items.COAL, Items.REDSTONE), new ItemStack(Items.SLIME_BALL), ItemStack.EMPTY);
        MockEnv env = RsiTestKit.mockEnv();
        var endpoint = mock(CraftStorageEndpoint.class);
        var codes = mock(KnownCodeSavedData.class);
        when(env.level().getSeed()).thenReturn(42L);
        assertTrue(RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.getDefault());
        withAlchemyConfig(() -> {
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(false);
            RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(true);
            try (var saved = mockStatic(KnownCodeSavedData.class)) {
                saved.when(() -> KnownCodeSavedData.get(env.level())).thenReturn(codes);
                var original = handler.getIngredients(recipe);
                var hidden = EmbersPlanInfo.build(env.player(), recipe, endpoint, recipe.getId(), ModIds.ID_EMBERS_ALCHEMY, true);
                assertNull(hidden.code());
                assertTrue(hidden.canInfer());
                assertEquals(recipe.getCode(42L), handler.getPlanningIngredients(recipe, env.player(), original)
                        .stream().filter(s -> s.role() == DemandRole.CATALYST).map(IngredientSpec::ingredient).toList());

                RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(false);
                RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(true);
                var revealed = EmbersPlanInfo.build(env.player(), recipe, endpoint, recipe.getId(), ModIds.ID_EMBERS_ALCHEMY, true);
                assertNotNull(revealed.code());
                assertEquals(recipe.getCode(42L), Arrays.stream(revealed.code()).mapToObj(recipe.aspects::get).toList());
                assertSame(original, handler.getPlanningIngredients(recipe, env.player(), original));
            }
        });
    }

    @Test void unknownInferenceReservesGuessedAspectsOutsideTheStableGraphAndKeepsPlacementOrder() {
        AlchemyRecipe recipe = adhesiveRecipe();
        MaterialPlan m = EreAlchemyMaterials.createInference(recipe.tablet, ings(Items.GOLD_INGOT, Items.IRON_INGOT), recipe.inputs);
        assertEquals(3, m.graphEntries().size());
        assertEquals(2, m.supplementalEntries().size());
        assertTrue(m.supplementalEntries().stream().allMatch(s -> s.spec().role() == DemandRole.CATALYST));
        assertEquals(List.of("tablet", "aspect:0", "input:0", "aspect:1", "input:1"), m.entries().stream().map(MaterialPlan.Entry::id).toList());
        assertEquals(List.of(1, 3), m.supplementalEntries().stream().map(MaterialPlan.Entry::inputSlot).toList());
    }

    @Test void aetherPearlWithoutPlannedAspectsUsesInferenceAndKeepsTheSixProducedGems() {
        Ingredient gem = ing(Items.DIAMOND), amalgam = ing(Items.COPPER_INGOT), aspect = ing(Items.GOLD_INGOT);
        List<Ingredient> input = List.of(gem, gem, gem, gem, gem, amalgam);
        List<Ingredient> code = List.of(aspect, aspect, aspect, aspect, aspect, aspect);
        MaterialPlan fixed = EreAlchemyMaterials.create(gem, code, input), inference = EreAlchemyMaterials.createInference(gem, code, input);
        CraftNode firstOrder = pearlNode(inference.graphEntries(), false);
        assertTrue(EreAlchemyDelegateMode.shouldUseInference(firstOrder, false));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(firstOrder, true), "种子计算计划缺象征时不能悄悄改为试错");
        assertTrue(EreAlchemyDelegateMode.shouldUseInference(pearlNode(inference.graphEntries(), true), true));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(pearlNode(fixed.graphEntries(), false), true));
        assertFalse(EreAlchemyDelegateMode.shouldUseInference(pearlNode(fixed.graphEntries(), true), true), "已确认的象征必须从执行图领取，不能另取一份");

        assertThrows(IllegalArgumentException.class, () -> reservePearlMaterials(fixed));
        CountedOperationMaterials reserved = reservePearlMaterials(inference);
        assertEquals(13, reserved.batchMaterials(0, 0, 1).size());
        assertEquals(6, reserved.materials(Origin.PRODUCER, 0, 1).stream().mapToInt(ItemStack::getCount).sum());
        assertEquals(6, reserved.reusableMaterials(Origin.INITIAL, 0).stream().mapToInt(ItemStack::getCount).sum());
    }

    @Test void twoAshenFabricOperationsNeedOnlyTwoCopperAndTwoIronCatalysts() {
        MaterialPlan m = EreAlchemyMaterials.create(ing(Items.CLAY_BALL),
                ings(Items.COPPER_INGOT, Items.IRON_INGOT, Items.COPPER_INGOT, Items.IRON_INGOT),
                ings(Items.BONE_MEAL, Items.BONE_MEAL, Items.BONE_MEAL, Items.BONE_MEAL));
        List<IngredientSpec> twoOps = scaleSpecs(m.graphEntries().stream().map(MaterialPlan.Entry::spec).toList(), 2);
        assertTrue(DirectMaterialAllocator.allocate(twoOps, Map.of(
                key(Items.CLAY_BALL), 2, key(Items.BONE_MEAL), 8, key(Items.COPPER_INGOT), 2, key(Items.IRON_INGOT), 2)).feasible());
    }

    @Test void successiveOperationsHandOffActualCatalystsAndReturnThemOnlyOnce() {
        try (var f = new AlchemyFixture(); var ignition = mockStatic(EmbersBeamCannonIgnition.class)) {
            f.stubIgnition(ignition);
            EreAlchemyBatchDelegate first = f.delegate();
            f.completeOperation();
            assertFalse(f.finalStacks(first).isEmpty());
            f.verifyNoInserts();

            EreAlchemyBatchDelegate next = f.delegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            assertTrue(f.reusable(first).isEmpty());
            assertTrue(f.start(next));
            f.assertBottomOwners("actual");
            f.completeOperation();
            assertFalse(f.finalStacks(next).isEmpty());
            List<ItemStack> recovered = f.reusable(next);
            assertEquals(2, recovered.size());
            assertTrue(recovered.stream().allMatch(s -> "actual".equals(s.getTag().getString("owner"))));
            assertTrue(f.reusable(next).isEmpty());
            f.verifyNoInserts();
        }
    }

    @Test void cancellationAfterHandoffRefundsOnlyTheTwoActualCatalysts() {
        try (var f = new AlchemyFixture()) {
            EreAlchemyBatchDelegate first = f.delegate();
            f.completeOperation();
            f.finalStacks(first);
            EreAlchemyBatchDelegate next = f.delegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            next.clearMachineState(f.tablet, f.player);
            next.clearMachineState(f.tablet, f.player);
            verify(f.endpoint, times(2)).insert(eq(f.player), any(), eq(false));
            assertTrue(f.reusable(first).isEmpty());
            assertTrue(f.reusable(next).isEmpty());
        }
    }

    @Test void aMissingCatalystCannotBeRecreatedFromTheNextOperationTemplate() {
        try (var f = new AlchemyFixture()) {
            EreAlchemyBatchDelegate first = f.delegate();
            f.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            f.completeOperation();
            f.finalStacks(first);
            assertFalse(first.transferReusableMaterialsTo(f.delegate()));
            assertEquals(1, f.reusable(first).size());
        }
    }

    @Test void inferredOperationHandsOffActualAspectsRatherThanReusingReservationTemplates() {
        try (var f = new AlchemyFixture(); var ignition = mockStatic(EmbersBeamCannonIgnition.class)) {
            f.stubIgnition(ignition);
            EreAlchemyInferDelegate first = f.inferDelegate();
            f.completeInfer(first);
            assertFalse(f.finalStacks(first).isEmpty());
            EreAlchemyInferDelegate next = f.inferDelegate();
            assertTrue(first.transferReusableMaterialsTo(next));
            assertTrue(f.reusable(first).isEmpty());
            assertTrue(f.start(next));
            f.assertBottomOwners("actual");
            f.verifyNoInserts();
        }
    }

    @Test void inferredOperationDoesNotReplaceAMissingAspectWithAReservationTemplate() {
        try (var f = new AlchemyFixture()) {
            EreAlchemyInferDelegate first = f.inferDelegate();
            f.completeInfer(first);
            f.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            assertFalse(f.finalStacks(first).isEmpty());
            EreAlchemyInferDelegate next = f.inferDelegate();
            assertFalse(first.transferReusableMaterialsTo(next));
            assertTrue(f.reusable(next).isEmpty());
            List<ItemStack> recovered = f.reusable(first);
            assertEquals(1, recovered.size());
            assertEquals("actual", recovered.get(0).getTag().getString("owner"));
        }
    }

    @Test void inferredRetryWithMissingAspectsReturnsOnlyPhysicalSurvivorsAndPartialRetryInputs() {
        try (var f = new AlchemyFixture(); var saved = mockStatic(EreAlchemyProgressSavedData.class)) {
            EreAlchemyProgressSavedData progress = new EreAlchemyProgressSavedData();
            saved.when(() -> EreAlchemyProgressSavedData.get(f.level)).thenReturn(progress);
            EreAlchemyInferDelegate d = f.inferDelegate();
            Ingredient ironOrCopper = ing(Items.IRON_INGOT, Items.COPPER_INGOT);
            setField(d, "aspects", List.of(ing(Items.GOLD_INGOT), ironOrCopper));
            setField(d, "inputs", f.recipe.inputs);
            setField(d, "aspectsSize", 2);
            setField(d, "aspectEquivClasses", new int[]{0, 1});
            setField(d, "candidates", List.of(new int[]{0, 0}, new int[]{1, 1}));
            setField(d, "attemptCount", 1);
            f.bottoms.get(0).inventory.setStackInSlot(0, ItemStack.EMPTY);
            ItemStack failed = new ItemStack(Items.CHARCOAL);
            f.tablet.outputHandler.setStackInSlot(0, failed);
            when(f.endpoint.extractMatching(f.player, f.recipe.inputs.get(0), 1, false)).thenReturn(extracted(new ItemStack(Items.BONE_MEAL)));
            when(f.endpoint.extractMatching(f.player, f.recipe.tablet, 1, false)).thenReturn(extracted(new ItemStack(Items.CLAY_BALL)));
            when(f.endpoint.extractMatching(f.player, ironOrCopper, 1, false))
                    .thenReturn(extracted(new ItemStack(Items.COPPER_INGOT)), extracted(ItemStack.EMPTY));

            assertEquals(true, RsiTestKit.<Boolean>call(d, "processResult", failed));
            assertTrue(f.tablet.outputHandler.getStackInSlot(0).isEmpty());
            assertNotNull(progress.getProgress(f.env.playerId(), f.recipe.getId().toString()));
            var returned = ArgumentCaptor.forClass(ItemStack.class);
            verify(f.endpoint, times(4)).insert(eq(f.player), returned.capture(), eq(false));
            assertEquals(List.of(Items.GOLD_INGOT, Items.CLAY_BALL, Items.COPPER_INGOT, Items.BONE_MEAL),
                    returned.getAllValues().stream().map(ItemStack::getItem).toList());
        }
    }

    private static Ingredient ing(Item... items) { return Ingredient.of(items); }
    private static ArrayList<Ingredient> ings(Item... items) { return new ArrayList<>(Arrays.stream(items).map(Ingredient::of).toList()); }
    private static StackKey key(Item item) { return new StackKey(item, null); }
    private static long catalystCount(List<IngredientSpec> specs) { return specs.stream().filter(s -> s.role() == DemandRole.CATALYST).count(); }

    private static List<IngredientSpec> scaleSpecs(List<IngredientSpec> specs, int batches) {
        return specs.stream().map(s -> new IngredientSpec(s.ingredient(), RecipeConsumption.requiredCount(s, batches), s.consumption())).toList();
    }

    private static void withAlchemyConfig(Runnable action) {
        boolean reveal = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.get();
        boolean seed = RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.get();
        try { action.run(); }
        finally { RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_REVEAL.set(reveal); RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.set(seed); }
    }

    private static CraftNode pearlNode(List<MaterialPlan.Entry> entries, boolean inferMode) {
        NodeId id = new NodeId(3);
        List<InputDemand> inputs = entries.stream().map(e -> new InputDemand(
                new InputPortId(id, e.inputSlot()), e.spec().ingredient(), 1, e.spec().role(), ItemStack.EMPTY)).toList();
        return new CraftNode(id, new ResourceLocation("aetherworks", "alchemy/aether_pearl"),
                ModIds.ID_EMBERS_ALCHEMY, new ResourceLocation("embers", "alchemy"),
                1, List.of(), List.of(), inferMode, null, null, inputs, List.of());
    }

    private static CountedOperationMaterials reservePearlMaterials(MaterialPlan plan) {
        Pool graph = new Pool().add(Origin.PRODUCER, new ItemStack(Items.DIAMOND, 6), 6).add(Origin.INITIAL, new ItemStack(Items.COPPER_INGOT), 1);
        Pool extra = new Pool().add(Origin.INITIAL, new ItemStack(Items.GOLD_INGOT, 6), 6);
        var builder = new CountedOperationMaterials.Builder(1, 1);
        for (MaterialPlan.Entry e : plan.entries()) {
            if (e.allocation() == MaterialPlan.Allocation.SUPPLEMENTAL) builder.add(e, extra);
            else if (e.reusable()) builder.addGraphReusable(e, graph, extra);
            else builder.add(e, graph);
        }
        return builder.build();
    }

    private static StorageOperationResult extracted(ItemStack stack) {
        return StorageOperationResult.extracted(StorageOperationMode.PERFORM, 1, stack.isEmpty() ? List.of() : List.of(stack));
    }

    private static AlchemyRecipe adhesiveRecipe() {
        return new AlchemyRecipe(new ResourceLocation("embers", "alchemy/adhesive"), ing(Items.CLAY_BALL),
                ings(Items.GOLD_INGOT), ings(Items.BONE_MEAL, Items.BONE_MEAL), new ItemStack(Items.SLIME_BALL), ItemStack.EMPTY);
    }

    private static final class AlchemyFixture implements AutoCloseable {
        final MockEnv env = RsiTestKit.mockEnv();
        final ServerLevel level = env.level();
        final ServerPlayer player = env.player();
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        final BlockPos pos = new BlockPos(0, 64, 0);
        final InventoryBlockEntity tablet = new InventoryBlockEntity(pos);
        final List<InventoryBlockEntity> tops = List.of(new InventoryBlockEntity(pos.offset(1, 1, 0)), new InventoryBlockEntity(pos.offset(-1, 1, 0)));
        final List<InventoryBlockEntity> bottoms = tops.stream().map(t -> new InventoryBlockEntity(t.getBlockPos().below())).toList();
        final AlchemyRecipe recipe = adhesiveRecipe();
        final Class<?> previousPedestalClass = EmbersReflection.alchemyPedestalBEClass;

        AlchemyFixture() {
            EmbersReflection.alchemyPedestalBEClass = InventoryBlockEntity.class;
            when(level.isLoaded(any(BlockPos.class))).thenReturn(true);
            when(level.getBlockEntity(pos)).thenReturn(tablet);
            for (InventoryBlockEntity b : bottoms) {
                when(level.getBlockEntity(b.getBlockPos())).thenReturn(b);
                ItemStack aspect = new ItemStack(Items.GOLD_INGOT);
                aspect.getOrCreateTag().putString("owner", "actual");
                b.inventory.setStackInSlot(0, aspect);
            }
            StorageOperationResult inserted = mock(StorageOperationResult.class);
            when(inserted.remainder()).thenReturn(Optional.of(ItemStack.EMPTY));
            when(endpoint.insert(eq(player), any(), eq(false))).thenReturn(inserted);
        }

        private void wireCommon(AbstractBatchDelegate d) {
            setField(d, "level", level); setField(d, "player", player); setField(d, "machinePos", pos);
            setField(d, "recipe", recipe); setField(d, "tablet", tablet);
            setField(d, "pedestals", tops.stream().map(t -> new EreAlchemyBatchDelegate.PedestalInfo(t.getBlockPos(), t)).toList());
            d.setStorageEndpoint(endpoint);
        }

        EreAlchemyBatchDelegate delegate() {
            EreAlchemyBatchDelegate d = new EreAlchemyBatchDelegate();
            wireCommon(d);
            setField(d, "code", recipe.getCode(0L));
            setField(d, "materials", EreAlchemyMaterials.create(recipe.tablet, recipe.getCode(0L), recipe.inputs));
            return d;
        }

        EreAlchemyInferDelegate inferDelegate() {
            EreAlchemyInferDelegate d = new EreAlchemyInferDelegate();
            wireCommon(d);
            setField(d, "inputsSize", recipe.inputs.size());
            setField(d, "currentGuess", new int[]{0, 0});
            setField(d, "firstAttemptMaterials", EreAlchemyMaterials.createInference(recipe.tablet, recipe.getCode(0L), recipe.inputs));
            return d;
        }

        boolean start(AbstractBatchDelegate d) {
            return d.startPreparedOperation(player, List.of(new ItemStack(Items.CLAY_BALL), new ItemStack(Items.GOLD_INGOT),
                    new ItemStack(Items.BONE_MEAL), new ItemStack(Items.GOLD_INGOT), new ItemStack(Items.BONE_MEAL)), ExtractionLedger.external());
        }
        List<ItemStack> finalStacks(AbstractBatchDelegate d) { return d.outputSource().collectFinal(player).stacks(); }
        List<ItemStack> reusable(AbstractBatchDelegate d) { return d.collectReusableMaterials(player); }
        void verifyNoInserts() { verify(endpoint, never()).insert(eq(player), any(), eq(false)); }
        void stubIgnition(MockedStatic<EmbersBeamCannonIgnition> ig) {
            ig.when(() -> EmbersBeamCannonIgnition.ignite(level, pos, tablet)).thenReturn(EmbersBeamCannonIgnition.Result.STARTED);
        }
        void completeOperation() {
            tablet.inventory.setStackInSlot(0, ItemStack.EMPTY);
            tops.forEach(t -> t.inventory.setStackInSlot(0, ItemStack.EMPTY));
            tablet.outputHandler.setStackInSlot(0, new ItemStack(Items.SLIME_BALL));
        }
        void completeInfer(EreAlchemyInferDelegate d) {
            completeOperation(); setField(d, "succeeded", true); setField(d, "successResult", new ItemStack(Items.SLIME_BALL));
        }
        void assertBottomOwners(String owner) {
            for (InventoryBlockEntity b : bottoms) assertEquals(owner, b.inventory.getStackInSlot(0).getTag().getString("owner"));
        }
        @Override public void close() { EmbersReflection.alchemyPedestalBEClass = previousPedestalClass; }
    }

    private static final class InventoryBlockEntity extends BlockEntity {
        public final ItemStackHandler inventory = new ItemStackHandler(1), outputHandler = new ItemStackHandler(1);
        InventoryBlockEntity(BlockPos pos) { super(BlockEntityType.FURNACE, pos, Blocks.FURNACE.defaultBlockState()); }
    }
}
