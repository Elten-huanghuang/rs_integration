package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlock;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Verifies {@link CreateBasinSupport} live machine-state rules (press-over-basin vs
 * press-over-depot, mixer heat {@code SMOULDERING} rejection &amp; {@code SUPERHEATED}
 * strictness, basin filter rejection), binding validators, preview checks, and
 * {@link CreateBasinRegistration} wiring.
 */
class CreateBasinSupportTest extends BootstrapTest {

    private static BlockState mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel heat) {
        BlockState state = mock(BlockState.class);
        when(state.hasProperty(BlazeBurnerBlock.HEAT_LEVEL)).thenReturn(true);
        when(state.getValue(BlazeBurnerBlock.HEAT_LEVEL)).thenReturn(heat);
        return state;
    }

    private static BlockState mockBasinState(Direction facing) {
        BasinBlock block = mock(BasinBlock.class);
        BlockState state = mock(BlockState.class);
        when(state.getBlock()).thenReturn(block);
        when(state.hasProperty(BasinBlock.FACING)).thenReturn(true);
        when(state.getValue(BasinBlock.FACING)).thenReturn(facing);
        return state;
    }

    private static List<String> warningKeys(CraftPrerequisiteChecks.Preview preview) {
        return preview.warnings().stream()
                .map(component -> component.getContents() instanceof TranslatableContents tc ? tc.getKey() : "")
                .toList();
    }

    @Test
    void basinFacingCheckAcceptsDownOnlyAndRejectsSideSpouts() {
        assertTrue(CreateBasinSupport.hasDownwardFacing(mockBasinState(Direction.DOWN)));
        assertFalse(CreateBasinSupport.hasDownwardFacing(mockBasinState(Direction.NORTH)));
        assertFalse(CreateBasinSupport.hasDownwardFacing(mockBasinState(Direction.SOUTH)));
        assertFalse(CreateBasinSupport.hasDownwardFacing(mockBasinState(Direction.EAST)));
        assertFalse(CreateBasinSupport.hasDownwardFacing(mockBasinState(Direction.WEST)));
    }

    @Test
    void liveStateRuleSeparatesPressOverBasinFromPressOverDepotAndValidatesHeatAndFilter() {
        BlockPos operatorPos = new BlockPos(10, 66, 10);
        BlockPos basinPos = operatorPos.below(2);
        BlockPos heatPos = basinPos.below();

        Level level = mock(Level.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(operatorPos)).thenReturn(true);
        when(level.isLoaded(basinPos)).thenReturn(true);
        when(level.isLoaded(heatPos)).thenReturn(true);

        BasinBlockEntity basin = mock(BasinBlockEntity.class);
        when(basin.getBlockPos()).thenReturn(basinPos);
        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(filter.isActive()).thenReturn(false);
        when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
        when(basin.getFilter()).thenReturn(filter);

        // Press over Basin vs Press over Depot (null BasinBlockEntity)
        MechanicalPressBlockEntity press = mock(MechanicalPressBlockEntity.class);
        when(press.getLevel()).thenReturn(level);
        when(press.getBlockPos()).thenReturn(operatorPos);
        when(press.isRemoved()).thenReturn(false);

        CompactingRecipe compacting = CreateBasinRecipesTest.mockCompacting(
                new ResourceLocation("create", "compacting/iron_plate_block"),
                List.of(Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.IRON_BLOCK), 1.0F)),
                List.of(),
                HeatCondition.NONE);

        // No basin below press (e.g. Depot at pos.below(2)) -> rejected for compacting
        when(level.getBlockEntity(basinPos)).thenReturn(null);
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(press, compacting));
        assertNotNull(CreateBasinSupport.validateCompactingBinding(level, operatorPos));

        // Basin present below press -> accepted for compacting
        when(level.getBlockEntity(operatorPos)).thenReturn(press);
        when(level.getBlockEntity(basinPos)).thenReturn(basin);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(press, compacting));
        assertNull(CreateBasinSupport.validateCompactingBinding(level, operatorPos));

        // Mixer with HEATED brass recipe: SMOULDERING rejected, FADING/KINDLED/SEETHING accepted
        MechanicalMixerBlockEntity mixer = mock(MechanicalMixerBlockEntity.class);
        when(mixer.getLevel()).thenReturn(level);
        when(mixer.getBlockPos()).thenReturn(operatorPos);
        when(mixer.isRemoved()).thenReturn(false);
        when(level.getBlockEntity(operatorPos)).thenReturn(mixer);

        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);

        BlockState smouldering = mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel.SMOULDERING);
        BlockState fading = mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel.FADING);
        BlockState kindled = mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel.KINDLED);
        BlockState seething = mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel.SEETHING);

        when(level.getBlockState(heatPos)).thenReturn(smouldering);
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(mixer, brass));

        when(level.getBlockState(heatPos)).thenReturn(fading);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(mixer, brass));

        when(level.getBlockState(heatPos)).thenReturn(kindled);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(mixer, brass));

        when(level.getBlockState(heatPos)).thenReturn(seething);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(mixer, brass));

        // SUPERHEATED mixing recipe: KINDLED rejected, SEETHING accepted
        MixingRecipe superheated = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/superheated_alloy"),
                List.of(Ingredient.of(Items.NETHERITE_SCRAP)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.NETHERITE_INGOT), 1.0F)),
                List.of(),
                HeatCondition.SUPERHEATED);
        when(level.getBlockState(heatPos)).thenReturn(kindled);
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(mixer, superheated));
        when(level.getBlockState(heatPos)).thenReturn(seething);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(mixer, superheated));

        // Active filter rejecting brass output -> live state rejects mixer
        when(filter.isActive()).thenReturn(true);
        when(filter.getFilter()).thenReturn(new ItemStack(Items.DIAMOND));
        when(filter.test(any(ItemStack.class))).thenReturn(false);
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(mixer, brass));

        // Press cannot accept MixingRecipe; Mixer cannot accept CompactingRecipe
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(press, brass));
        assertFalse(CreateBasinSupport.acceptsLiveMachineState(mixer, compacting));

        // Non-basin machine (e.g. Mechanical Crafter) is never blocked on automatic_shapeless/packing
        BlockEntity otherMachine = mock(BlockEntity.class);
        when(otherMachine.getLevel()).thenReturn(level);
        when(otherMachine.isRemoved()).thenReturn(false);
        assertTrue(CreateBasinSupport.acceptsLiveMachineState(otherMachine,
                new ShapelessRecipe(
                        new ResourceLocation("minecraft", "fermented_spider_eye"),
                        "", CraftingBookCategory.MISC,
                        new ItemStack(Items.FERMENTED_SPIDER_EYE),
                        NonNullList.of(Ingredient.EMPTY,
                                Ingredient.of(Items.SPIDER_EYE), Ingredient.of(Items.SUGAR)))));
    }

    @Test
    void previewEvaluationBlocksSideSpoutFilterAndMissingBasinWhileWarningOnHeatAndLowSpeed() {
        // Side spout (FACING != DOWN) hard-blocks preview with actionable key
        CraftPrerequisiteChecks.Preview sideSpout = CreateBasinSupport.evaluatePreviewState(
                HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.KINDLED,
                true, true, false, true, true, true);
        assertTrue(sideSpout.blocked());
        assertTrue(warningKeys(sideSpout).contains("rsi.create.basin.error.side_spout"));

        // Filter mismatch hard-blocks preview
        CraftPrerequisiteChecks.Preview filterMismatch = CreateBasinSupport.evaluatePreviewState(
                HeatCondition.NONE, BlazeBurnerBlock.HeatLevel.NONE,
                true, false, true, true, false, true);
        assertTrue(filterMismatch.blocked());
        assertTrue(warningKeys(filterMismatch).contains("rsi.create.basin.error.filter_mismatch"));

        // Spoutput buffer blocked hard-blocks preview
        CraftPrerequisiteChecks.Preview spoutputBlocked = CreateBasinSupport.evaluatePreviewState(
                HeatCondition.NONE, BlazeBurnerBlock.HeatLevel.NONE,
                true, true, true, false, true, true);
        assertTrue(spoutputBlocked.blocked());
        assertTrue(warningKeys(spoutputBlocked).contains("rsi.create.basin.error.spoutput_blocked"));

        // HEATED recipe over SMOULDERING + mixer < 30 RPM -> advisory warnings (not hard-blocked)
        CraftPrerequisiteChecks.Preview coldSlow = CreateBasinSupport.evaluatePreviewState(
                HeatCondition.HEATED, BlazeBurnerBlock.HeatLevel.SMOULDERING,
                true, true, true, true, true, false);
        assertFalse(coldSlow.blocked());
        List<String> keys = warningKeys(coldSlow);
        assertTrue(keys.contains("rsi.create.basin.warn.heat_required"));
        assertTrue(keys.contains("rsi.create.basin.warn.heat_insufficient"));
        assertTrue(keys.contains("rsi.create.mixer.warn.speed_low"));

        // SUPERHEATED recipe over KINDLED -> superheat insufficient advisory
        CraftPrerequisiteChecks.Preview notSuperheated = CreateBasinSupport.evaluatePreviewState(
                HeatCondition.SUPERHEATED, BlazeBurnerBlock.HeatLevel.KINDLED,
                true, true, true, true, true, true);
        assertFalse(notSuperheated.blocked());
        List<String> superKeys = warningKeys(notSuperheated);
        assertTrue(superKeys.contains("rsi.create.basin.warn.superheat_required"));
        assertTrue(superKeys.contains("rsi.create.basin.warn.superheat_insufficient"));
    }

    @Test
    void registrationWiresModTypesJeiCategoriesProjectionAndHints() {
        CreateBasinRegistration.registerModTypes();
        CreateBasinRegistration.registerHints();

        ModType mixer = ModType.findById(CreateModIds.ID_MIXER);
        ModType compacting = ModType.findById(CreateModIds.ID_COMPACTING);
        assertNotNull(mixer);
        assertNotNull(compacting);
        assertEquals(ModType.PureProjectionAudit.CONDITIONAL, mixer.pureProjectionAudit());
        assertEquals(ModType.PureProjectionAudit.CONDITIONAL, compacting.pureProjectionAudit());

        assertEquals(CreateModIds.ID_MIXER, ModType.filterForJeiUid(CreateModIds.JEI_MIXING));
        assertEquals(CreateModIds.ID_MIXER, ModType.filterForJeiUid(CreateModIds.JEI_AUTOMATIC_SHAPELESS));
        assertEquals(CreateModIds.ID_MIXER, ModType.filterForJeiUid(CreateModIds.JEI_AUTOMATIC_BREWING));
        assertEquals(CreateModIds.ID_COMPACTING, ModType.filterForJeiUid(CreateModIds.JEI_PACKING));
        assertEquals(CreateModIds.ID_COMPACTING, ModType.filterForJeiUid(CreateModIds.JEI_AUTOMATIC_PACKING));

        // Hints registered for both mixer and compacting
        assertTrue(CreateMachineHints.tooltipKeys(CreateModIds.ID_MIXER).contains("rsi.create.hint.mixer.speed"));
        assertTrue(CreateMachineHints.tooltipKeys(CreateModIds.ID_MIXER).contains("rsi.create.hint.basin.heat"));
        assertTrue(CreateMachineHints.tooltipKeys(CreateModIds.ID_COMPACTING).contains("rsi.create.hint.compacting.basin"));
        assertTrue(CreateMachineHints.tooltipKeys(CreateModIds.ID_COMPACTING).contains("rsi.create.hint.basin.no_spout"));
    }

    @Test
    void inspectPreviewAndClusterPermissionCheckEnforceProtectionOnOperatorAndBasin() {
        BlockPos operatorPos = new BlockPos(4, 66, 4);
        BlockPos basinPos = operatorPos.below(2);
        BlockPos heatPos = basinPos.below();
        ResourceLocation overworld = new ResourceLocation("minecraft", "overworld");

        ServerLevel level = mock(ServerLevel.class);
        MinecraftServer server = mock(MinecraftServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.isLoaded(operatorPos)).thenReturn(true);
        when(level.isLoaded(basinPos)).thenReturn(true);
        when(level.isLoaded(heatPos)).thenReturn(true);
        when(server.getLevel(Level.OVERWORLD)).thenReturn(level);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.hasDisconnected()).thenReturn(false);

        MechanicalMixerBlockEntity mixer = mock(MechanicalMixerBlockEntity.class);
        when(mixer.getBlockPos()).thenReturn(operatorPos);
        when(mixer.isRemoved()).thenReturn(false);
        when(mixer.getSpeed()).thenReturn(64.0F);
        when(mixer.isOverStressed()).thenReturn(false);

        BasinBlockEntity basin = mock(BasinBlockEntity.class);
        when(basin.getBlockPos()).thenReturn(basinPos);
        when(basin.isRemoved()).thenReturn(false);
        BlockState downBasinState = mockBasinState(Direction.DOWN);
        when(basin.getBlockState()).thenReturn(downBasinState);
        when(basin.canContinueProcessing()).thenReturn(true);
        FilteringBehaviour filter = mock(FilteringBehaviour.class);
        when(filter.isActive()).thenReturn(false);
        when(filter.getFilter()).thenReturn(ItemStack.EMPTY);
        when(basin.getFilter()).thenReturn(filter);

        BlockState kindled = mockBlazeBurnerState(BlazeBurnerBlock.HeatLevel.KINDLED);
        when(level.getBlockEntity(operatorPos)).thenReturn(mixer);
        when(level.getBlockEntity(basinPos)).thenReturn(basin);
        when(level.getBlockState(heatPos)).thenReturn(kindled);

        MixingRecipe brass = CreateBasinRecipesTest.mockMixing(
                new ResourceLocation("create", "mixing/brass_ingot"),
                List.of(Ingredient.of(Items.COPPER_INGOT), Ingredient.of(Items.IRON_INGOT)),
                List.of(),
                List.of(new ProcessingOutput(new ItemStack(Items.GOLD_INGOT, 2), 1.0F)),
                List.of(),
                HeatCondition.HEATED);
        CraftPrerequisiteChecks.Binding binding = new CraftPrerequisiteChecks.Binding(
                player, brass, overworld, operatorPos, null);

        AtomicBoolean allowOperator = new AtomicBoolean(false);
        AtomicBoolean allowBasin = new AtomicBoolean(true);

        try (MockedStatic<ProtectionChecker> protection = mockStatic(ProtectionChecker.class)) {
            protection.when(() -> ProtectionChecker.canInteract(any(), any(), any())).thenAnswer(inv -> {
                BlockPos queried = inv.getArgument(2);
                if (operatorPos.equals(queried)) return allowOperator.get();
                if (basinPos.equals(queried)) return allowBasin.get();
                return true;
            });

            // 1) 操作机无权限 -> 集群校验 false 且预览阻断
            assertFalse(CreateBasinSupport.canPlayerInteractBasinCluster(player, level, operatorPos));
            CraftPrerequisiteChecks.Preview deniedOp = CreateBasinSupport.inspectPreview(binding, List.of());
            assertTrue(deniedOp.blocked());
            assertTrue(warningKeys(deniedOp).contains("rsi.create.error.structure"));

            // 2) 操作机有权限、工作盆无权限 -> 集群校验 false 且预览阻断
            allowOperator.set(true);
            allowBasin.set(false);
            assertFalse(CreateBasinSupport.canPlayerInteractBasinCluster(player, level, operatorPos));
            CraftPrerequisiteChecks.Preview deniedBasin = CreateBasinSupport.inspectPreview(binding, List.of());
            assertTrue(deniedBasin.blocked());
            assertTrue(warningKeys(deniedBasin).contains("rsi.create.error.structure"));

            // 3) 两者皆有权限 -> 集群校验 true 且预览放行
            allowBasin.set(true);
            assertTrue(CreateBasinSupport.canPlayerInteractBasinCluster(player, level, operatorPos));
            CraftPrerequisiteChecks.Preview allowed = CreateBasinSupport.inspectPreview(binding, List.of());
            assertFalse(allowed.blocked());
            assertFalse(warningKeys(allowed).contains("rsi.create.error.structure"));
        }
    }
}
