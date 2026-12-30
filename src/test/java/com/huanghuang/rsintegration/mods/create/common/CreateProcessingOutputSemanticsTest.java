package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.recipe.OutputSemantics;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Verifies Create's two output probability models without double-rolling:
 * 1) Independent {@link ProcessingOutput} (milling/crushing/etc.)
 * 2) Mutually exclusive weighted pool ({@code SequencedAssemblyRecipe.resultPool}).
 */
class CreateProcessingOutputSemanticsTest extends BootstrapTest {
    private static Item testFluidToken() {
        return InkFluidTestFixtures.tokenItem();
    }

    @Test
    void wheatMillingSeparatesGuaranteedPrimaryFromSameItemRandomExtraAndRandomSeeds() {
        // Wheat milling semantics: 1x wheat_flour (100%) + 2x wheat_flour (25%) + 1x wheat_seeds (25%).
        ResourceLocation id = new ResourceLocation("create", "milling/wheat");
        ItemStack flour = new ItemStack(Items.BREAD, 1);
        ItemStack extraFlour = new ItemStack(Items.BREAD, 2);
        ItemStack seeds = new ItemStack(Items.WHEAT_SEEDS, 1);

        List<ProcessingOutput> results = List.of(
                new ProcessingOutput(flour, 1.0F),
                new ProcessingOutput(extraFlour, 0.25F),
                new ProcessingOutput(seeds, 0.25F));

        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                id, results, List.of());

        assertEquals(3, declared.size());

        // Primary: 1x flour guaranteed
        RecipeOutputSpec primary = declared.get(0);
        assertEquals(OutputKind.PRIMARY, primary.kind());
        assertTrue(primary.probability().isGuaranteed());
        assertEquals(1L, primary.guaranteedMinimum());
        assertEquals(1L, primary.maximumAmount());

        // Secondary 1: 2x flour at 25% — guaranteedMinimum MUST be 0 (never enters deterministic supply)
        RecipeOutputSpec bonusFlour = declared.get(1);
        assertEquals(OutputKind.SECONDARY, bonusFlour.kind());
        assertFalse(bonusFlour.probability().isGuaranteed());
        assertEquals(0.25D, bonusFlour.probability().chance(), 1e-6);
        assertEquals(0L, bonusFlour.guaranteedMinimum());
        assertEquals(2L, bonusFlour.maximumAmount());

        // Secondary 2: 1x seeds at 25%
        RecipeOutputSpec bonusSeeds = declared.get(2);
        assertEquals(OutputKind.SECONDARY, bonusSeeds.kind());
        assertFalse(bonusSeeds.probability().isGuaranteed());
        assertEquals(0.25D, bonusSeeds.probability().chance(), 1e-6);
        assertEquals(0L, bonusSeeds.guaranteedMinimum());
        assertEquals(1L, bonusSeeds.maximumAmount());

        // Aggregate supply checks
        IntegrationResourceKey flourKey = IntegrationResourceKey.item(flour);
        IntegrationResourceKey seedsKey = IntegrationResourceKey.item(seeds);
        assertEquals(1L, CreateProcessingOutputSemantics.totalGuaranteedUnits(declared, flourKey));
        assertEquals(3L, CreateProcessingOutputSemantics.totalMaximumUnits(declared, flourKey));
        assertEquals(0L, CreateProcessingOutputSemantics.totalGuaranteedUnits(declared, seedsKey));
        assertEquals(1L, CreateProcessingOutputSemantics.totalMaximumUnits(declared, seedsKey));

        // Primary result stack carries ONLY guaranteed 1 (not 3)
        ItemStack primaryStack = CreateProcessingOutputSemantics.primaryResultStack(declared);
        assertEquals(Items.BREAD, primaryStack.getItem());
        assertEquals(1, primaryStack.getCount());

        // Guaranteed secondaries MUST be empty (neither 25% flour nor 25% seeds)
        assertTrue(CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(declared).isEmpty());

        // OutputSemantics queries
        assertTrue(OutputSemantics.hasDeterministicPrimary(declared));
        assertTrue(OutputSemantics.hasRandomizedOutputs(declared));
        assertFalse(OutputSemantics.requiresTargetedProduction(declared, flourKey));
        assertTrue(OutputSemantics.requiresTargetedProduction(declared, seedsKey));

        // OutputContract does NOT permit empty result because primary guarantees 1 flour
        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                id, declared, OutputContract.Source.SLOT);
        assertEquals(3, contract.ports().size());
        assertFalse(contract.permitsEmptyResult());
    }

    @Test
    void cobblestoneMillingIsFullyDeterministic() {
        ResourceLocation id = new ResourceLocation("create", "milling/cobblestone");
        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                id, List.of(new ProcessingOutput(new ItemStack(Items.GRAVEL, 1), 1.0F)), List.of());

        assertEquals(1, declared.size());
        assertTrue(OutputSemantics.hasDeterministicPrimary(declared));
        assertFalse(OutputSemantics.hasRandomizedOutputs(declared));
        assertFalse(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.GRAVEL))));
        assertTrue(CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(declared).isEmpty());

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                id, declared, OutputContract.Source.SLOT);
        assertFalse(contract.permitsEmptyResult());
    }

    @Test
    void crushingWheelMultiOutputMixedGuaranteedAndProbabilistic() {
        ResourceLocation id = new ResourceLocation("create", "crushing/ore_test");
        List<ProcessingOutput> results = List.of(
                new ProcessingOutput(new ItemStack(Items.RAW_IRON, 1), 1.0F),
                new ProcessingOutput(new ItemStack(Items.COBBLESTONE, 2), 1.0F),
                new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.12F),
                new ProcessingOutput(new ItemStack(Items.EXPERIENCE_BOTTLE, 1), 0.75F));

        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                id, results, List.of());

        assertEquals(4, declared.size());
        assertTrue(OutputSemantics.hasDeterministicPrimary(declared));
        assertTrue(OutputSemantics.hasRandomizedOutputs(declared));

        List<ItemStack> guaranteedSecondaries = CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(declared);
        assertEquals(1, guaranteedSecondaries.size());
        assertEquals(Items.COBBLESTONE, guaranteedSecondaries.get(0).getItem());
        assertEquals(2, guaranteedSecondaries.get(0).getCount());

        assertFalse(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.RAW_IRON))));
        assertFalse(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.COBBLESTONE))));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.FLINT))));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.EXPERIENCE_BOTTLE))));

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                id, declared, OutputContract.Source.WORLD);
        assertFalse(contract.permitsEmptyResult());
    }

    @Test
    void allProbabilisticCrushingPermitsLegalEmptyResult() {
        // Mirrors Create crushing/tuff where every single output has chance < 1.0
        ResourceLocation id = new ResourceLocation("create", "crushing/tuff");
        List<ProcessingOutput> results = List.of(
                new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.25F),
                new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET, 1), 0.10F),
                new ProcessingOutput(new ItemStack(Items.IRON_NUGGET, 1), 0.10F));

        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                id, results, List.of());

        assertEquals(3, declared.size());
        assertFalse(OutputSemantics.hasDeterministicPrimary(declared));
        assertTrue(OutputSemantics.hasRandomizedOutputs(declared));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.FLINT))));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.GOLD_NUGGET))));
        assertTrue(CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(declared).isEmpty());

        // Legal zero-drop completion MUST be permitted by OutputContract
        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                id, declared, OutputContract.Source.WORLD);
        assertEquals(3, contract.ports().size());
        assertTrue(contract.permitsEmptyResult());
    }

    @Test
    void precisionMechanismWeightedPoolUsesNormalizedWeightsAndSharedRollGroup() {
        // Exact weights from Create 6.0.8 precision_mechanism.json: 120+8+8+5+3+2+2+1+1 = 150.0
        ResourceLocation id = new ResourceLocation("create", "sequenced_assembly/precision_mechanism");
        List<ProcessingOutput> pool = List.of(
                new ProcessingOutput(new ItemStack(Items.COMPARATOR), 120.0F),     // precision_mechanism
                new ProcessingOutput(new ItemStack(Items.GOLD_INGOT), 8.0F),       // golden_sheet
                new ProcessingOutput(new ItemStack(Items.ANDESITE), 8.0F),         // andesite_alloy
                new ProcessingOutput(new ItemStack(Items.OAK_BUTTON), 5.0F),       // cogwheel
                new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 3.0F),      // gold_nugget
                new ProcessingOutput(new ItemStack(Items.STICK), 2.0F),            // shaft
                new ProcessingOutput(new ItemStack(Items.RAW_GOLD), 2.0F),         // crushed_raw_gold
                new ProcessingOutput(new ItemStack(Items.IRON_INGOT), 1.0F),       // iron_ingot
                new ProcessingOutput(new ItemStack(Items.CLOCK), 1.0F));           // clock

        assertFalse(CreateProcessingOutputSemantics.isWeightedPoolDeterministic(pool));
        assertEquals(120.0D / 150.0D, CreateProcessingOutputSemantics.weightedPoolProbability(pool, 0), 1e-9);
        assertEquals(1.0D / 150.0D, CreateProcessingOutputSemantics.weightedPoolProbability(pool, 8), 1e-9);

        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(id, pool);
        assertEquals(9, declared.size());

        // Weight 120.0 MUST NOT be misclassified as guaranteed (chance >= 1.0)
        RecipeOutputSpec primary = declared.get(0);
        assertEquals(OutputKind.PRIMARY, primary.kind());
        assertFalse(primary.probability().isGuaranteed());
        assertEquals(0.8D, primary.probability().chance(), 1e-9);
        assertEquals(0L, primary.guaranteedMinimum());
        assertEquals(1L, primary.maximumAmount());

        // All 9 entries share one mutually-exclusive rollGroup and probabilities sum to 1.0
        Set<String> rollGroups = declared.stream()
                .map(spec -> spec.probability().rollGroup())
                .collect(Collectors.toSet());
        assertEquals(Set.of("create:weighted:" + id), rollGroups);

        double probabilitySum = declared.stream()
                .mapToDouble(spec -> spec.probability().chance())
                .sum();
        assertEquals(1.0D, probabilitySum, 1e-9);

        assertFalse(OutputSemantics.hasDeterministicPrimary(declared));
        assertTrue(OutputSemantics.hasRandomizedOutputs(declared));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.COMPARATOR))));
        assertTrue(OutputSemantics.requiresTargetedProduction(
                declared, IntegrationResourceKey.item(new ItemStack(Items.CLOCK))));
        assertTrue(CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(declared).isEmpty());

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                id, declared, OutputContract.Source.SLOT);
        assertEquals(9, contract.ports().size());
        assertTrue(contract.permitsEmptyResult());
    }

    @Test
    void sturdySheetAndTrackWeightedPoolsAreFullyDeterministic() {
        ResourceLocation sturdyId = new ResourceLocation("create", "sequenced_assembly/sturdy_sheet");
        List<ProcessingOutput> sturdyPool = List.of(
                new ProcessingOutput(new ItemStack(Items.OBSIDIAN), 1.0F));
        assertTrue(CreateProcessingOutputSemantics.isWeightedPoolDeterministic(sturdyPool));
        List<RecipeOutputSpec> sturdyDeclared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(
                sturdyId, sturdyPool);
        assertEquals(1, sturdyDeclared.size());
        assertTrue(sturdyDeclared.get(0).probability().isGuaranteed());
        assertEquals(1L, sturdyDeclared.get(0).guaranteedMinimum());
        assertTrue(OutputSemantics.hasDeterministicPrimary(sturdyDeclared));
        assertFalse(OutputSemantics.hasRandomizedOutputs(sturdyDeclared));
        assertFalse(CreateProcessingOutputSemantics.buildOutputContract(
                sturdyId, sturdyDeclared, OutputContract.Source.SLOT).permitsEmptyResult());

        // Multi-entry pool where 100% of weight produces the exact same item+count is also deterministic
        ResourceLocation trackId = new ResourceLocation("create", "sequenced_assembly/track");
        List<ProcessingOutput> trackPool = List.of(
                new ProcessingOutput(new ItemStack(Items.RAIL, 1), 80.0F),
                new ProcessingOutput(new ItemStack(Items.RAIL, 1), 20.0F));
        assertTrue(CreateProcessingOutputSemantics.isWeightedPoolDeterministic(trackPool));
        List<RecipeOutputSpec> trackDeclared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(
                trackId, trackPool);
        assertEquals(1, trackDeclared.size());
        assertTrue(trackDeclared.get(0).probability().isGuaranteed());
        assertEquals(1L, trackDeclared.get(0).guaranteedMinimum());
        assertEquals(1L, trackDeclared.get(0).maximumAmount());
    }

    @Test
    void fluidPrimaryAndEmptyEntriesAreHandledCleanly() {
        ResourceLocation emptyingId = new ResourceLocation("create", "emptying/water_bottle");
        List<RecipeOutputSpec> emptyingDeclared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                emptyingId,
                List.of(
                        new ProcessingOutput(ItemStack.EMPTY, 0.5F),
                        new ProcessingOutput(new ItemStack(Items.GLASS_BOTTLE), 1.0F)),
                List.of(new FluidStack(Fluids.WATER, 250)),
                true);

        assertEquals(2, emptyingDeclared.size());
        assertEquals(OutputKind.PRIMARY, emptyingDeclared.get(0).kind());
        assertEquals(IntegrationResourceKey.ResourceKind.FLUID, emptyingDeclared.get(0).resource().kind());
        assertEquals(250L, emptyingDeclared.get(0).guaranteedMinimum());
        assertEquals(OutputKind.SECONDARY, emptyingDeclared.get(1).kind());
        assertEquals(Items.GLASS_BOTTLE, emptyingDeclared.get(1).material().toStack(1).getItem());

        assertEquals(250L, CreateProcessingOutputSemantics.primaryOutputUnits(emptyingDeclared));
        assertNotNull(CreateProcessingOutputSemantics.primaryOutputResource(emptyingDeclared));
        ItemStack fluidResult = CreateProcessingOutputSemantics.primaryResultStack(
                emptyingDeclared, testFluidToken());
        assertTrue(FluidTokenItem.isToken(fluidResult));
        assertEquals(250, FluidTokenItem.fluid(fluidResult).getAmount());

        OutputContract contract = CreateProcessingOutputSemantics.buildOutputContract(
                emptyingId, emptyingDeclared, OutputContract.Source.SLOT, testFluidToken());
        assertEquals(2, contract.ports().size());
        assertFalse(contract.permitsEmptyResult());
    }

    @Test
    void handlerBaseExposesStructuredContractAndTargetedProductionSemantics() {
        ProcessingRecipe<?> mockWheat = mock(ProcessingRecipe.class);
        when(mockWheat.getId()).thenReturn(new ResourceLocation("create", "milling/wheat"));
        when(mockWheat.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.WHEAT)));
        when(mockWheat.getFluidIngredients()).thenReturn(NonNullList.create());
        when(mockWheat.getRollableResults()).thenReturn(List.of(
                new ProcessingOutput(new ItemStack(Items.BREAD, 1), 1.0F),
                new ProcessingOutput(new ItemStack(Items.BREAD, 2), 0.25F),
                new ProcessingOutput(new ItemStack(Items.WHEAT_SEEDS, 1), 0.25F)));
        when(mockWheat.getFluidResults()).thenReturn(NonNullList.create());

        ModType testType = ModType.GENERIC;
        CreateProcessingRecipeHandlerBase handler = new CreateProcessingRecipeHandlerBase(testType) {
            @Override
            public boolean canHandle(Recipe<?> recipe) {
                return recipe == mockWheat;
            }
        };

        assertTrue(handler.hasCustomSecondaryOutputs(mockWheat));
        assertTrue(handler.hasStructuredOutputContract(mockWheat));
        assertTrue(handler.hasDeterministicPrimaryOutput(mockWheat));
        assertTrue(handler.hasRandomizedOutputs(mockWheat));
        assertTrue(handler.supportsDeterministicProjection(mockWheat));
        assertTrue(handler.usesFrozenTerminalPrefix(mockWheat));
        assertNull(handler.terminalMode(mockWheat));
        assertFalse(handler.hasFluidOutputs(mockWheat));
        assertEquals(1, handler.getResultItem(mockWheat, RegistryAccess.EMPTY).getCount());
        assertTrue(handler.getSecondaryOutputs(mockWheat, RegistryAccess.EMPTY).isEmpty());
        assertFalse(handler.requiresTargetedProduction(mockWheat, new ItemStack(Items.BREAD)));
        assertTrue(handler.requiresTargetedProduction(mockWheat, new ItemStack(Items.WHEAT_SEEDS)));
        assertEquals(1, handler.getIngredients(mockWheat).size());

        // All-probabilistic recipe returns TerminalMode.ACTUAL_OUTPUT
        ProcessingRecipe<?> mockAllRandom = mock(ProcessingRecipe.class);
        when(mockAllRandom.getId()).thenReturn(new ResourceLocation("create", "crushing/tuff"));
        when(mockAllRandom.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.TUFF)));
        when(mockAllRandom.getFluidIngredients()).thenReturn(NonNullList.create());
        when(mockAllRandom.getRollableResults()).thenReturn(List.of(
                new ProcessingOutput(new ItemStack(Items.FLINT, 1), 0.25F)));
        when(mockAllRandom.getFluidResults()).thenReturn(NonNullList.create());

        assertFalse(handler.hasDeterministicPrimaryOutput(mockAllRandom));
        assertFalse(handler.supportsDeterministicProjection(mockAllRandom));
        assertEquals(ModRecipeHandler.TerminalMode.ACTUAL_OUTPUT, handler.terminalMode(mockAllRandom));
        assertTrue(handler.requiresTargetedProduction(mockAllRandom, new ItemStack(Items.FLINT)));
    }

    @Test
    void buildIdentifiedHandoffAttributesMultiPortItemsFluidsWeightedPoolsAndSurplus() {
        // 1. 小麦磨粉 3 端口：1x 保底面粉 + 2x 25% 面粉 + 1x 25% 种子
        ResourceLocation wheatId = new ResourceLocation("create", "milling/wheat");
        List<RecipeOutputSpec> wheatDeclared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                wheatId,
                List.of(
                        new ProcessingOutput(new ItemStack(Items.BREAD, 1), 1.0F),
                        new ProcessingOutput(new ItemStack(Items.BREAD, 2), 0.25F),
                        new ProcessingOutput(new ItemStack(Items.WHEAT_SEEDS, 1), 0.25F)),
                List.of());
        OutputContract wheatContract = CreateProcessingOutputSemantics.buildOutputContract(
                wheatId, wheatDeclared, OutputContract.Source.SLOT);

        // 全额命中（3 面粉 + 1 种子）
        OperationOutputSource.Handoff fullRoll = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(new ItemStack(Items.BREAD, 3), new ItemStack(Items.WHEAT_SEEDS, 1)),
                wheatContract);
        assertEquals(2, fullRoll.stacks().size());
        assertEquals(3, fullRoll.ports().size());
        assertTrue(OutputAccounting.assess(wheatContract, 1L, fullRoll.ports()).complete());

        // 仅保底命中（1 面粉，且附带未声明的额外容器剩余物 3 个空桶 -> 必须保留在 stacks 中交付且结算通过）
        OperationOutputSource.Handoff baseWithSurplus = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(new ItemStack(Items.BREAD, 1), new ItemStack(Items.BUCKET, 3)),
                wheatContract);
        assertEquals(2, baseWithSurplus.stacks().size());
        assertEquals(Items.BUCKET, baseWithSurplus.stacks().get(1).getItem());
        assertEquals(3, baseWithSurplus.stacks().get(1).getCount());
        assertEquals(1, baseWithSurplus.ports().size());
        assertTrue(OutputAccounting.assess(wheatContract, 1L, baseWithSurplus.ports()).complete());

        // 保底面粉缺失（仅剩种子）-> 必须诚实判定未满足保底声明
        OperationOutputSource.Handoff missingPrimary = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(new ItemStack(Items.WHEAT_SEEDS, 1)),
                wheatContract);
        assertFalse(OutputAccounting.assess(wheatContract, 1L, missingPrimary.ports()).complete());

        // 2. 分液池 2 端口：250 mB 水流体凭据 + 1x 玻璃瓶
        ResourceLocation drainId = new ResourceLocation("create", "emptying/water_bottle");
        List<RecipeOutputSpec> drainDeclared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                drainId,
                List.of(new ProcessingOutput(new ItemStack(Items.GLASS_BOTTLE, 1), 1.0F)),
                List.of(new FluidStack(Fluids.WATER, 250)),
                true);
        OutputContract drainContract = CreateProcessingOutputSemantics.buildOutputContract(
                drainId, drainDeclared, OutputContract.Source.SLOT, testFluidToken());

        ItemStack waterToken = FluidTokenItem.token(testFluidToken(), new FluidStack(Fluids.WATER, 250));
        OperationOutputSource.Handoff drainHandoff = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(waterToken, new ItemStack(Items.GLASS_BOTTLE, 1)),
                drainContract);
        assertEquals(2, drainHandoff.stacks().size());
        assertEquals(2, drainHandoff.ports().size());
        assertTrue(OutputAccounting.assess(drainContract, 1L, drainHandoff.ports()).complete());

        // 缺少返还玻璃瓶 -> 结算失败
        OperationOutputSource.Handoff missingBottle = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(waterToken), drainContract);
        assertFalse(OutputAccounting.assess(drainContract, 1L, missingBottle.ports()).complete());

        // 3. 序列装配加权池（精密构件 9 端口，滚出废料金粒）
        ResourceLocation seqId = new ResourceLocation("create", "sequenced_assembly/precision_mechanism");
        List<RecipeOutputSpec> seqDeclared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(
                seqId,
                List.of(
                        new ProcessingOutput(new ItemStack(Items.COMPARATOR), 120.0F),
                        new ProcessingOutput(new ItemStack(Items.GOLD_NUGGET), 30.0F)));
        OutputContract seqContract = CreateProcessingOutputSemantics.buildOutputContract(
                seqId, seqDeclared, OutputContract.Source.SLOT);

        OperationOutputSource.Handoff scrapHandoff = CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                List.of(new ItemStack(Items.GOLD_NUGGET, 1)), seqContract);
        assertEquals(1, scrapHandoff.stacks().size());
        assertEquals(1, scrapHandoff.ports().size());
        assertTrue(OutputAccounting.assess(seqContract, 1L, scrapHandoff.ports()).complete());
    }
}
