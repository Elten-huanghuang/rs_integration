package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.wrapper.RecipeWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies {@code create:item_application} (real {@link ManualApplicationRecipe} vs
 * {@code LogStrippingFakeRecipes} exclusion, {@code _manual_only} rule, strict BlockItem+testBlock
 * check, Adventure/Protection permission gate, single rollResults, held-only remainders,
 * keepHeldItem, durability wear, offline recovery) and {@code create:sandpaper_polishing}
 * (rose quartz -> polished rose quartz, 1-durability wear, {@code projectFixedMachineWear},
 * Resonance Disk borrowing & return, offline recovery).
 */
class CreateManualApplicationAndSandPaperTest extends BootstrapTest {
    private MockedStatic<ProtectionChecker> protectionMock;

    @BeforeAll
    static void initRegistrations() {
        CreateDeployRegistration.registerModTypes();
        CreateDeployRegistration.registerHandlers();
    }

    @BeforeEach
    void allowProtectionByDefault() {
        protectionMock = mockStatic(ProtectionChecker.class);
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);
    }

    @AfterEach
    void closeProtectionMock() {
        if (protectionMock != null) {
            protectionMock.close();
            protectionMock = null;
        }
    }

    @Test
    void manualApplicationDistinguishesRealRecipesManualOnlyAndLogStrippingFakes() {
        ManualApplicationRecipeHandler handler = new ManualApplicationRecipeHandler();

        // 1) Real casing recipe (automatable by Deployer AND manual fallback)
        ManualApplicationRecipe andesiteCasing = mockRealManualRecipe(
                "create:item_application/andesite_casing_from_log",
                Ingredient.of(Items.STRIPPED_OAK_LOG),
                Ingredient.of(Items.ANDESITE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.SMOOTH_STONE), 1.0F)));
        assertTrue(handler.canHandle(andesiteCasing));
        assertTrue(ManualApplicationRecipeHandler.allowsDeployerAutomation(andesiteCasing));
        assertTrue(CreateDeployerSupport.isDeployerExecutableRecipe(andesiteCasing));
        assertEquals(ModType.byId(CreateModIds.ID_ITEM_APPLICATION), ModType.classifyRecipe(andesiteCasing));

        // 2) _manual_only recipe: ALLOWED by ManualApplicationRecipeHandler, EXCLUDED from Deployer automation!
        ManualApplicationRecipe manualOnly = mockRealManualRecipe(
                "create:item_application/custom_casing_manual_only",
                Ingredient.of(Items.OAK_PLANKS),
                Ingredient.of(Items.DIAMOND),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.DIAMOND_BLOCK), 1.0F)));
        assertTrue(handler.canHandle(manualOnly));
        assertFalse(ManualApplicationRecipeHandler.allowsDeployerAutomation(manualOnly));
        assertFalse(CreateDeployerSupport.isDeployerExecutableRecipe(manualOnly));
        assertNotNull(handler.getIngredients(manualOnly));
        assertEquals(Items.DIAMOND_BLOCK, handler.getResultItem(manualOnly, RegistryAccess.EMPTY).getItem());

        // 3) LogStrippingFakeRecipes (*_via_vanilla_stripping): STRICTLY REJECTED everywhere!
        ManualApplicationRecipe fakeLogStrip = mockRealManualRecipe(
                "minecraft:stripped_oak_log_via_vanilla_stripping",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_OAK_LOG), 1.0F)));
        assertTrue(CreateExclusionRules.isLogStrippingFakeRecipe(fakeLogStrip));
        assertFalse(handler.canHandle(fakeLogStrip));
        assertFalse(ManualApplicationRecipeHandler.allowsDeployerAutomation(fakeLogStrip));
        assertFalse(CreateDeployerSupport.isDeployerExecutableRecipe(fakeLogStrip));
        assertNull(ModType.classifyRecipe(fakeLogStrip)); // excluded so JEI/EMI never shows craft button!
        assertNull(handler.getIngredients(fakeLogStrip));
        assertTrue(handler.getResultItem(fakeLogStrip, RegistryAccess.EMPTY).isEmpty());
    }

    @Test
    void manualApplicationDelegateRejectsLogStrippingFakeAndExecutesRealManualOnceWithoutDoubleRolling() {
        TestEnv env = new TestEnv();

        // 1) Rejects LogStrippingFakeRecipes
        ManualApplicationRecipe fakeLogStrip = mockRealManualRecipe(
                "minecraft:stripped_oak_log_via_vanilla_stripping",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_OAK_LOG), 1.0F)));
        env.registerRecipe(fakeLogStrip);
        ItemApplicationBatchDelegate fakeDel = new ItemApplicationBatchDelegate();
        fakeDel.setStorageEndpoint(env.endpoint);
        IBatchDelegate.PreparationResult fakePrep = fakeDel.prepare(
                env.player, fakeLogStrip.getId(), Level.OVERWORLD.location(), BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.FATAL, fakePrep.state());
        assertTrue(fakePrep.userMessage().toString().contains("rsi.create.deploy.error.log_stripping_fake_recipe"));

        // 2) Real _manual_only recipe with BlockItem output + container remainder (water bucket -> empty bucket)
        DeployTestFixtures.CountingProcessingOutput bricksOut = new DeployTestFixtures.CountingProcessingOutput(
                new ItemStack(Items.BRICKS), 1.0F, new ItemStack(Items.BRICKS));
        DeployTestFixtures.CountingProcessingOutput clayOut = new DeployTestFixtures.CountingProcessingOutput(
                new ItemStack(Items.CLAY_BALL), 0.5F, ItemStack.EMPTY);
        List<ProcessingOutput> results = List.of(bricksOut, clayOut);
        ManualApplicationRecipe realManual = mockRealManualRecipe(
                "create:item_application/wet_brick_manual_only",
                Ingredient.of(Items.STONE),
                Ingredient.of(Items.WATER_BUCKET),
                false,
                results);
        env.registerRecipe(realManual);

        ItemApplicationBatchDelegate delegate = new ItemApplicationBatchDelegate();
        delegate.setStorageEndpoint(env.endpoint);
        IBatchDelegate.PreparationResult prep = delegate.prepare(
                env.player, realManual.getId(), Level.OVERWORLD.location(), BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.READY, prep.state());
        assertFalse(delegate.isUsingBoundDeployer());
        assertNull(delegate.getMachinePos()); // No fictional machine!

        assertTrue(delegate.startPreparedOperation(
                env.player,
                List.of(new ItemStack(Items.STONE), new ItemStack(Items.WATER_BUCKET)),
                ExtractionLedger.external()));
        assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(env.level).phase());

        // Single rollResults(getRollableResults()) call — NEVER double-rolled, NEVER skips BlockItem[0]!
        assertEquals(1, bricksOut.rollCount(), "BlockItem[0] must be rolled exactly once (never skipped via 0-arg rollResults)");
        assertEquals(1, clayOut.rollCount(), "Secondary entry must be rolled exactly once");

        List<ItemStack> outputs = delegate.outputSource().collectFinal(env.player).stacks();
        assertEquals(2, outputs.size());
        assertTrue(outputs.stream().anyMatch(s -> s.is(Items.BRICKS)));
        assertTrue(outputs.stream().anyMatch(s -> s.is(Items.BUCKET)));
        delegate.cleanup(env.player);
    }

    @Test
    void manualApplicationRejectsNonBlockItemBaseAdventureModeAndProtectionDenialAndRecoversUnclaimed() {
        TestEnv env = new TestEnv();

        // 1) Non-BlockItem base MUST be rejected (native ManualApplicationRecipe requires a real BlockItem!)
        ManualApplicationRecipe nonBlockRecipe = mockRealManualRecipe(
                "create:item_application/non_block_manual_only",
                Ingredient.of(Items.STICK),
                Ingredient.of(Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_SWORD), 1.0F)));
        assertFalse(ItemApplicationBatchDelegate.verifyManualRecipeMatches(
                nonBlockRecipe, env.level, new ItemStack(Items.STICK), new ItemStack(Items.IRON_INGOT)));
        env.registerRecipe(nonBlockRecipe);

        ItemApplicationBatchDelegate nonBlockDel = new ItemApplicationBatchDelegate();
        nonBlockDel.setStorageEndpoint(env.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                nonBlockDel.prepare(env.player, nonBlockRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
        assertFalse(nonBlockDel.startPreparedOperation(
                env.player,
                List.of(new ItemStack(Items.STICK), new ItemStack(Items.IRON_INGOT)),
                ExtractionLedger.external()));

        // 2) GameType.ADVENTURE MUST be rejected at prepare()!
        ManualApplicationRecipe blockRecipe = mockRealManualRecipe(
                "create:item_application/stone_casing_manual_only",
                Ingredient.of(Items.STONE),
                Ingredient.of(Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)));
        env.registerRecipe(blockRecipe);

        ServerPlayerGameMode adventureMode = mock(ServerPlayerGameMode.class);
        when(adventureMode.getGameModeForPlayer()).thenReturn(GameType.ADVENTURE);
        TestEnv.setFieldQuietly(env.player, "gameMode", adventureMode);

        ItemApplicationBatchDelegate advDel = new ItemApplicationBatchDelegate();
        advDel.setStorageEndpoint(env.endpoint);
        IBatchDelegate.PreparationResult advPrep = advDel.prepare(
                env.player, blockRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.FATAL, advPrep.state());
        assertTrue(advPrep.userMessage().toString().contains("rsi.create.deploy.error.manual_permission_denied"));

        ServerPlayerGameMode survivalMode = mock(ServerPlayerGameMode.class);
        when(survivalMode.getGameModeForPlayer()).thenReturn(GameType.SURVIVAL);
        TestEnv.setFieldQuietly(env.player, "gameMode", survivalMode);

        // 3) ProtectionChecker denial MUST reject manual application at prepare()!
        protectionMock.when(() -> ProtectionChecker.canInteract(eq(env.player), eq(env.level), any()))
                .thenReturn(false);
        ItemApplicationBatchDelegate protDel = new ItemApplicationBatchDelegate();
        protDel.setStorageEndpoint(env.endpoint);
        IBatchDelegate.PreparationResult protPrep = protDel.prepare(
                env.player, blockRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO);
        assertEquals(IBatchDelegate.PreparationState.FATAL, protPrep.state());
        assertTrue(protPrep.userMessage().toString().contains("rsi.create.deploy.error.manual_permission_denied"));
        protectionMock.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenReturn(true);

        // 4) Unclaimed pendingResults + reusable tool are NEVER silently discarded on offline cleanup(null)!
        ItemApplicationBatchDelegate unclaimedDel = new ItemApplicationBatchDelegate();
        unclaimedDel.setStorageEndpoint(env.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                unclaimedDel.prepare(env.player, blockRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
        assertTrue(unclaimedDel.startPreparedOperation(
                env.player,
                List.of(new ItemStack(Items.STONE), new ItemStack(Items.IRON_INGOT)),
                ExtractionLedger.external()));
        // Cancel/cleanup BEFORE outputSource().collectFinal() with player == null
        unclaimedDel.cleanup(null);
        verify(env.endpoint, atLeastOnce()).insert(
                ArgumentMatchers.argThat(s -> s != null && s.is(Items.IRON_BLOCK)),
                eq(false));
    }

    @Test
    void manualApplicationSupportsKeepHeldCatalystAndDurabilityToolWear() {
        TestEnv env = new TestEnv();

        // 1) keepHeldItem == true preserves catalyst and returns it via collectReusableMaterials
        List<ProcessingOutput> catResults = List.of(new ProcessingOutput(new ItemStack(Items.STONE_BRICKS), 1.0F));
        ManualApplicationRecipe keepHeldRecipe = mockRealManualRecipe(
                "create:item_application/chisel_stone_manual_only",
                Ingredient.of(Items.STONE),
                Ingredient.of(Items.IRON_INGOT),
                true,
                catResults);
        env.registerRecipe(keepHeldRecipe);

        ItemApplicationBatchDelegate catDel = new ItemApplicationBatchDelegate();
        catDel.setStorageEndpoint(env.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                catDel.prepare(env.player, keepHeldRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
        catDel.prepareGraphBatch(3);
        assertTrue(catDel.startPreparedOperation(
                env.player,
                List.of(new ItemStack(Items.STONE, 3), new ItemStack(Items.IRON_INGOT, 1)),
                ExtractionLedger.external()));

        List<ItemStack> catOut = catDel.outputSource().collectFinal(env.player).stacks();
        assertEquals(3, catOut.size());
        List<ItemStack> kept = catDel.collectReusableMaterials(env.player);
        assertEquals(1, kept.size());
        assertEquals(Items.IRON_INGOT, kept.get(0).getItem());

        // 2) Durability tool wears by 1 per op and projects into immutable graph via projectFixedMachineWear
        List<ProcessingOutput> axeResults = List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_OAK_LOG), 1.0F));
        ManualApplicationRecipe axeRecipe = mockRealManualRecipe(
                "create:item_application/bark_carve_manual_only",
                Ingredient.of(Items.OAK_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                axeResults);
        env.registerRecipe(axeRecipe);

        ManualApplicationRecipeHandler handler = new ManualApplicationRecipeHandler();
        List<RecipeNode> nodes = handler.projectImmutableRecipes(axeRecipe);
        assertNotNull(nodes);
        assertEquals(1, nodes.size());
        assertNotNull(nodes.get(0).inputs().get(1).transition());

        ItemStack axe = new ItemStack(Items.IRON_AXE);
        ItemApplicationBatchDelegate axeDel = new ItemApplicationBatchDelegate();
        axeDel.setStorageEndpoint(env.endpoint);
        assertEquals(IBatchDelegate.PreparationState.READY,
                axeDel.prepare(env.player, axeRecipe.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
        axeDel.prepareGraphBatch(2);
        assertTrue(axeDel.startPreparedOperation(
                env.player,
                List.of(new ItemStack(Items.OAK_LOG, 2), axe.copy()),
                ExtractionLedger.external()));
        List<ItemStack> wornReturned = axeDel.collectReusableMaterials(env.player);
        assertEquals(1, wornReturned.size());
        assertEquals(2, wornReturned.get(0).getDamageValue());
    }

    @Test
    void sandPaperPolishingProjectsWithFixedWearBorrowsFromResonanceAndRollsOnce() {
        TestEnv env = new TestEnv();
        SandPaperItem sandPaper = DeployTestFixtures.createSandPaperItem(8);
        Ingredient paperIng = Ingredient.of(sandPaper);

        // Rose quartz -> polished rose quartz semantics
        List<ProcessingOutput> polishOutputs = List.of(new ProcessingOutput(new ItemStack(Items.AMETHYST_SHARD), 1.0F));
        SandPaperPolishingRecipe roseQuartz = mock(SandPaperPolishingRecipe.class);
        when(roseQuartz.getId()).thenReturn(new ResourceLocation("create", "sandpaper_polishing/rose_quartz"));
        when(roseQuartz.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.QUARTZ)));
        when(roseQuartz.getFluidIngredients()).thenReturn(NonNullList.create());
        when(roseQuartz.getRollableResults()).thenReturn(polishOutputs);
        when(roseQuartz.getFluidResults()).thenReturn(NonNullList.create());
        when(roseQuartz.matches(any(SandPaperPolishingRecipe.SandPaperInv.class), eq(env.level))).thenReturn(true);
        when(roseQuartz.rollResults(polishOutputs)).thenReturn(List.of(new ItemStack(Items.AMETHYST_SHARD)));
        env.registerRecipe(roseQuartz);

        try (MockedStatic<CreateDeployToolSemantics> sem = mockStatic(CreateDeployToolSemantics.class,
                Mockito.CALLS_REAL_METHODS)) {
            sem.when(CreateDeployToolSemantics::sandPaperIngredient).thenReturn(paperIng);

            // 1) Handler declares DURABILITY(1L) & projects through projectFixedMachineWear
            SandPaperPolishingRecipeHandler handler = new SandPaperPolishingRecipeHandler();
            assertTrue(handler.canHandle(roseQuartz));
            assertTrue(handler.blocksDirectTerminalShortcut(roseQuartz));
            assertTrue(handler.usesFrozenTerminalPrefix(roseQuartz));

            List<IngredientSpec> specs = handler.getIngredients(roseQuartz);
            assertNotNull(specs);
            assertEquals(2, specs.size());
            assertEquals(DemandRole.CONSUMED, specs.get(0).role());
            assertEquals(DemandRole.DURABILITY, specs.get(1).role());
            assertEquals(1L, specs.get(1).consumption().unitsPerOperation());

            List<RecipeNode> projected = handler.projectImmutableRecipes(roseQuartz);
            assertNotNull(projected);
            assertEquals(1, projected.size());
            assertEquals(CreateModIds.ID_SANDPAPER, projected.get(0).modTypeId());
            assertNotNull(projected.get(0).inputs().get(1).transition());

            // 2) Resonance Disk priority selection in CreateDeployToolSemantics.selectTool
            ItemStack resPaper = new ItemStack(sandPaper);
            resPaper.setDamageValue(3); // 5 remaining durability
            ResonanceStorageView resonanceView = mock(ResonanceStorageView.class);
            when(resonanceView.storedStacks()).thenReturn(
                    List.of(new ResonanceStorageView.StoredStack(4, resPaper.copy())));
            when(resonanceView.insertView(eq(4), any(ItemStack.class), anyInt(), eq(false)))
                    .thenReturn(ItemStack.EMPTY);

            try (MockedStatic<ResonanceCraftingSource> resonanceSource = mockStatic(ResonanceCraftingSource.class)) {
                resonanceSource.when(() -> ResonanceCraftingSource.viewsFor(env.endpoint, env.player))
                        .thenReturn(List.of(resonanceView));
                var selected = CreateDeployToolSemantics.selectTool(
                        MaterialAccess.EXTERNAL, env.player, paperIng, env.endpoint);
                assertNotNull(selected);
                assertTrue(selected.fromResonance());
                assertEquals(3, selected.stack().getDamageValue());
            }

            // 3) Execution via SandPaperPolishingBatchDelegate (3 polishes -> damage 3 -> 6, single rollResults per op)
            ExtractionLedger ledger = mock(ExtractionLedger.class);
            when(ledger.storageEndpoint()).thenReturn(env.endpoint);
            when(ledger.resonanceReturnTarget(any(ItemStack.class), any(Ingredient.class)))
                    .thenReturn(new ExtractionLedger.ResonanceReturnTarget(resonanceView, 4));

            SandPaperPolishingBatchDelegate delegate = new SandPaperPolishingBatchDelegate();
            delegate.setStorageEndpoint(env.endpoint);
            assertEquals(IBatchDelegate.PreparationState.READY,
                    delegate.prepare(env.player, roseQuartz.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
            assertNull(delegate.getMachinePos()); // No fictional machine!
            delegate.prepareGraphBatch(3);
            assertTrue(delegate.supportsMixedReusableStock(1));
            assertTrue(delegate.acceptReusableStock(1, List.of(resPaper.copy()), ledger));
            assertTrue(delegate.startPreparedOperation(
                    env.player,
                    List.of(new ItemStack(Items.QUARTZ, 3), resPaper.copy()),
                    ledger));
            assertEquals(MachineOperation.CraftPhase.DONE, delegate.observe(env.level).phase());

            verify(roseQuartz, times(3)).rollResults(polishOutputs);

            List<ItemStack> polished = delegate.outputSource().collectFinal(env.player).stacks();
            assertEquals(3, polished.size());
            assertTrue(polished.stream().allMatch(s -> s.is(Items.AMETHYST_SHARD)));

            // Returns worn sandpaper (damage 3 + 3 = 6, 2 uses remaining) back into Resonance slot 4!
            delegate.releaseReusableMaterials(env.player);
            verify(resonanceView).insertView(eq(4),
                    ArgumentMatchers.argThat(s -> s.is(sandPaper) && s.getDamageValue() == 6),
                    eq(1), eq(false));
            verify(resonanceView).markDirty(env.player);

            // 4) Exhausting final 2 durability points breaks the sandpaper cleanly
            ItemStack nearlyBroken = new ItemStack(sandPaper);
            nearlyBroken.setDamageValue(6); // 2 uses left
            SandPaperPolishingBatchDelegate breakDel = new SandPaperPolishingBatchDelegate();
            breakDel.setStorageEndpoint(env.endpoint);
            assertEquals(IBatchDelegate.PreparationState.READY,
                    breakDel.prepare(env.player, roseQuartz.getId(), Level.OVERWORLD.location(), BlockPos.ZERO).state());
            breakDel.prepareGraphBatch(2);
            assertTrue(breakDel.startPreparedOperation(
                    env.player,
                    List.of(new ItemStack(Items.QUARTZ, 2), nearlyBroken.copy()),
                    ExtractionLedger.external()));
            assertTrue(breakDel.collectReusableMaterials(env.player).isEmpty());
        }
    }

    @Test
    void previewCheckBlocksLogStrippingFakeAndAnnotatesManualOnlyVsDeployerRoute() {
        TestEnv env = new TestEnv();
        ManualApplicationRecipe fake = mockRealManualRecipe(
                "minecraft:stripped_spruce_log_via_vanilla_stripping",
                Ingredient.of(Items.SPRUCE_LOG),
                Ingredient.of(Items.IRON_AXE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.STRIPPED_SPRUCE_LOG), 1.0F)));
        var fakePreview = CreateDeployRegistration.inspectItemApplicationPreview(
                new CraftPrerequisiteChecks.Binding(env.player, fake, Level.OVERWORLD.location(), BlockPos.ZERO, env.endpoint),
                List.of());
        assertTrue(fakePreview.blocked());

        ManualApplicationRecipe manualOnly = mockRealManualRecipe(
                "create:item_application/manual_test_manual_only",
                Ingredient.of(Items.STONE),
                Ingredient.of(Items.IRON_INGOT),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)));
        var manualPreview = CreateDeployRegistration.inspectItemApplicationPreview(
                new CraftPrerequisiteChecks.Binding(env.player, manualOnly, Level.OVERWORLD.location(), BlockPos.ZERO, env.endpoint),
                List.of());
        assertFalse(manualPreview.blocked());
        assertTrue(manualPreview.warnings().stream().anyMatch(
                c -> c.toString().contains("rsi.create.deploy.info.item_application_manual_only")));

        ManualApplicationRecipe automatable = mockRealManualRecipe(
                "create:item_application/andesite_casing",
                Ingredient.of(Items.STRIPPED_OAK_LOG),
                Ingredient.of(Items.ANDESITE),
                false,
                List.of(new ProcessingOutput(new ItemStack(Items.SMOOTH_STONE), 1.0F)));
        ModType deployerType = ModType.byId(CreateModIds.ID_DEPLOYER);
        try (MockedStatic<AltarBindingRegistry> bindings = mockStatic(AltarBindingRegistry.class)) {
            bindings.when(() -> AltarBindingRegistry.getBoundMachinesForRecipe(
                            env.player, deployerType, automatable.getId()))
                    .thenReturn(List.of(new AltarBindingRegistry.BoundMachine(
                            Level.OVERWORLD.location(), new BlockPos(1, 64, 1), deployerType, CreateModIds.ID_DEPLOYER)));
            var deployerPreview = CreateDeployRegistration.inspectItemApplicationPreview(
                    new CraftPrerequisiteChecks.Binding(env.player, automatable, Level.OVERWORLD.location(), BlockPos.ZERO, env.endpoint),
                    List.of());
            assertFalse(deployerPreview.blocked());
            assertTrue(deployerPreview.warnings().stream().anyMatch(
                    c -> c.toString().contains("rsi.create.deploy.info.item_application_via_deployer")));
        }
    }

    private static ManualApplicationRecipe mockRealManualRecipe(
            String id, Ingredient base, Ingredient held, boolean keepHeld, List<ProcessingOutput> results) {
        return DeployTestFixtures.createManualRecipe(id, base, held, keepHeld, results);
    }

    private static final class TestEnv {
        final MinecraftServer server = mock(MinecraftServer.class);
        final ServerLevel level = mock(ServerLevel.class);
        final ServerPlayer player = mock(ServerPlayer.class);
        final RecipeManager recipeManager = mock(RecipeManager.class);
        final CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);

        TestEnv() {
            setFieldQuietly(player, "server", server);
            when(player.getServer()).thenReturn(server);
            when(player.getUUID()).thenReturn(UUID.randomUUID());
            when(player.serverLevel()).thenReturn(level);
            when(player.blockPosition()).thenReturn(BlockPos.ZERO);
            when(player.isSpectator()).thenReturn(false);
            ServerPlayerGameMode survivalMode = mock(ServerPlayerGameMode.class);
            when(survivalMode.getGameModeForPlayer()).thenReturn(GameType.SURVIVAL);
            setFieldQuietly(player, "gameMode", survivalMode);
            when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
            when(level.dimension()).thenReturn(Level.OVERWORLD);
            when(level.getRecipeManager()).thenReturn(recipeManager);
            when(level.getRandom()).thenReturn(RandomSource.create(42L));

            StorageOperationResult ok = mock(StorageOperationResult.class);
            when(ok.remainder()).thenReturn(Optional.of(ItemStack.EMPTY));
            when(endpoint.insert(any(ServerPlayer.class), any(ItemStack.class), anyBoolean())).thenReturn(ok);
            when(endpoint.insert(any(ItemStack.class), anyBoolean())).thenReturn(ok);
        }

        void registerRecipe(Recipe<?> recipe) {
            ResourceLocation id = recipe.getId();
            doReturn(Optional.of(recipe)).when(recipeManager).byKey(id);
        }

        private static void setFieldQuietly(Object target, String name, Object value) {
            for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    f.set(target, value);
                    return;
                } catch (NoSuchFieldException ignored) {
                } catch (IllegalAccessException e) {
                    throw new RuntimeException(e);
                }
            }
        }
    }
}
