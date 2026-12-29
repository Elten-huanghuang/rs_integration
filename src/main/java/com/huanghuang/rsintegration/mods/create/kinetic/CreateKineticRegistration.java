package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.bind;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.typeJei;

/**
 * Unified registration entrypoint for Create 6.0.8 single-machine solid kinetic family
 * ({@code mods.create.kinetic}):
 * <ul>
 *     <li>{@code create_millstone} ({@code create:milling})</li>
 *     <li>{@code create_crushing_wheel} ({@code create:crushing} + {@code milling} fallback)</li>
 *     <li>{@code create_press} ({@code create:pressing} over Depot)</li>
 *     <li>{@code create_saw} ({@code create:sawing} + {@code create:block_cutting})</li>
 * </ul>
 *
 * <p>Strictly excludes all fan-processing recipes and categories.</p>
 */
public final class CreateKineticRegistration {
    private static final String MILLSTONE_BLOCK =
            "com.simibubi.create.content.kinetics.millstone.MillstoneBlock";
    private static final String CRUSHING_WHEEL_BLOCK =
            "com.simibubi.create.content.kinetics.crusher.CrushingWheelBlock";
    private static final String CRUSHING_WHEEL_CONTROLLER_BLOCK =
            "com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock";
    private static final String MECHANICAL_PRESS_BLOCK =
            "com.simibubi.create.content.kinetics.press.MechanicalPressBlock";
    private static final String SAW_BLOCK =
            "com.simibubi.create.content.kinetics.saw.SawBlock";

    private static final String MILLING_RECIPE =
            "com.simibubi.create.content.kinetics.millstone.MillingRecipe";
    private static final String CRUSHING_RECIPE =
            "com.simibubi.create.content.kinetics.crusher.CrushingRecipe";
    private static final String PRESSING_RECIPE =
            "com.simibubi.create.content.kinetics.press.PressingRecipe";
    private static final String CUTTING_RECIPE =
            "com.simibubi.create.content.kinetics.saw.CuttingRecipe";

    private static final AtomicBoolean STATE_RULES_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean PREREQUISITE_CHECKS_REGISTERED = new AtomicBoolean(false);

    private static final AltarBindingRegistry.RecipeMachineStateRule PRESS_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof PressingRecipe;
                }

                @Override
                public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                    return CreatePressSupport.acceptsPressingRecipe(be, recipe);
                }
            };

    private static final AltarBindingRegistry.RecipeMachineStateRule SAW_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof CuttingRecipe || recipe instanceof StonecutterRecipe;
                }

                @Override
                public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                    return CreateSawSupport.acceptsSawRecipe(be, recipe);
                }
            };

    private static final AltarBindingRegistry.RecipeMachineStateRule CRUSHING_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof CrushingRecipe || recipe instanceof MillingRecipe;
                }

                @Override
                public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                    if (recipe instanceof MillingRecipe) {
                        if (be instanceof MillstoneBlockEntity) return true;
                        if (be instanceof CrushingWheelControllerBlockEntity ctrl) {
                            return ctrl.getLevel() != null
                                    && CreateCrushingWheelSupport.findPairedWheels(
                                            ctrl.getLevel(), ctrl.getBlockPos()) != null;
                        }
                        return false;
                    }
                    if (recipe instanceof CrushingRecipe) {
                        return be instanceof CrushingWheelControllerBlockEntity ctrl
                                && ctrl.getLevel() != null
                                && CreateCrushingWheelSupport.findPairedWheels(
                                        ctrl.getLevel(), ctrl.getBlockPos()) != null;
                    }
                    return true;
                }
            };

    private CreateKineticRegistration() {}

    /** Registers all four kinetic ModTypes, JEI category mappings, and deterministic projection policies. */
    public static void registerModTypes() {
        typeJei(
                CreateModIds.ID_MILLSTONE,
                s(MILLING_RECIPE),
                s("millstone"),
                s(CreateModIds.ID_MILLSTONE),
                delegateSupplier(CreateMillstoneBatchDelegate.class.getName()),
                pairs(CreateModIds.JEI_MILLING, CreateModIds.ID_MILLSTONE),
                pairs(MILLING_RECIPE, CreateModIds.ID_MILLSTONE)
        ).allowDeterministicProjection(
                "Create millstone recipes with guaranteed primary output project deterministically; probabilistic bonuses remain non-supply");

        typeJei(
                CreateModIds.ID_CRUSHING_WHEEL,
                s(CRUSHING_RECIPE),
                s("crushing_wheel"),
                s(CreateModIds.ID_CRUSHING_WHEEL),
                delegateSupplier(CreateCrushingWheelBatchDelegate.class.getName()),
                pairs(CreateModIds.JEI_CRUSHING, CreateModIds.ID_CRUSHING_WHEEL),
                pairs(CRUSHING_RECIPE, CreateModIds.ID_CRUSHING_WHEEL)
        ).allowDeterministicProjection(
                "Create crushing wheel recipes with guaranteed primary output project deterministically; probabilistic bonuses remain non-supply");

        typeJei(
                CreateModIds.ID_PRESS,
                s(PRESSING_RECIPE),
                s(CreateModIds.ID_PRESS),
                s(CreateModIds.ID_PRESS),
                delegateSupplier(CreatePressBatchDelegate.class.getName()),
                pairs(CreateModIds.JEI_PRESSING, CreateModIds.ID_PRESS),
                pairs(PRESSING_RECIPE, CreateModIds.ID_PRESS)
        ).allowDeterministicProjection(
                "Create single-item pressing recipes project deterministically over an isolated Depot workstation");

        typeJei(
                CreateModIds.ID_SAW,
                s(CUTTING_RECIPE),
                s("mechanical_saw"),
                s(CreateModIds.ID_SAW),
                delegateSupplier(CreateSawBatchDelegate.class.getName()),
                pairs(
                        CreateModIds.JEI_SAWING, CreateModIds.ID_SAW,
                        CreateModIds.JEI_BLOCK_CUTTING, CreateModIds.ID_SAW),
                pairs(CUTTING_RECIPE, CreateModIds.ID_SAW)
        ).allowDeterministicProjection(
                "Create upward mechanical saw recipes project deterministically when output selection is unambiguous");
    }

    /** Registers bindable machine blocks, crushing wheel canonical root resolver, and binding validators. */
    public static void registerBindings() {
        bind(CreateModIds.MOD_ID, CreateModIds.ID_MILLSTONE, RSIntegrationConfig.ENABLE_CREATE,
                MILLSTONE_BLOCK, false);

        bind(CreateModIds.MOD_ID, CreateModIds.ID_CRUSHING_WHEEL, RSIntegrationConfig.ENABLE_CREATE,
                List.of(CRUSHING_WHEEL_BLOCK, CRUSHING_WHEEL_CONTROLLER_BLOCK),
                CreateModIds.ID_CRUSHING_WHEEL, false);

        bind(CreateModIds.MOD_ID, CreateModIds.ID_PRESS, RSIntegrationConfig.ENABLE_CREATE,
                MECHANICAL_PRESS_BLOCK, false);

        bind(CreateModIds.MOD_ID, CreateModIds.ID_SAW, RSIntegrationConfig.ENABLE_CREATE,
                SAW_BLOCK, false);

        BindingEventHandler.registerCustomRootPosResolver(
                CreateCrushingWheelSupport::resolveCanonicalControllerPos);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_CRUSHING_WHEEL, CreateCrushingWheelSupport::validateBindingTarget);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_PRESS, CreatePressSupport::validatePressBinding);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_SAW, CreateSawSupport::validateSawBinding);
    }

    /** Registers recipe handlers and alias hooks (Milling -> Crushing Wheel, Stonecutting -> Saw). */
    public static void registerHandlers() {
        ModRecipeHandlers.registerIfAbsent(new CreateMillstoneRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new CreateCrushingRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new CreatePressRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new CreateSawRecipeHandler());

        CreateCrushingWheelSupport.registerMillingFallbackAlias();
        CreateSawSupport.registerStonecuttingAlias();
    }

    /** Registers live machine-state filtering rules (Depot vs Basin, Saw UP + filter, Crushing pair). */
    public static void registerStateRules() {
        if (!STATE_RULES_REGISTERED.compareAndSet(false, true)) return;
        AltarBindingRegistry.registerRecipeMachineStateRule(PRESS_STATE_RULE);
        AltarBindingRegistry.registerRecipeMachineStateRule(SAW_STATE_RULE);
        AltarBindingRegistry.registerRecipeMachineStateRule(CRUSHING_STATE_RULE);
    }

    /** Registers server-side preview prerequisite checks for actionable pre-craft feedback. */
    public static void registerPrerequisiteChecks() {
        if (!PREREQUISITE_CHECKS_REGISTERED.compareAndSet(false, true)) return;

        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectMillstonePreview(binding), false, CreateModIds.ID_MILLSTONE);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectCrushingPreview(binding), false, CreateModIds.ID_CRUSHING_WHEEL);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectPressPreview(binding), false, CreateModIds.ID_PRESS);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectSawPreview(binding), false, CreateModIds.ID_SAW);
    }

    /** Registers machine hint translation keys into {@link CreateMachineHints}. */
    public static void registerHints() {
        CreateMachineHints.registerHints(
                CreateModIds.ID_MILLSTONE,
                "rsi.create.hint.kinetic_power",
                "rsi.create.hint.millstone_output");
        CreateMachineHints.registerHints(
                CreateModIds.ID_CRUSHING_WHEEL,
                "rsi.create.hint.kinetic_power",
                "rsi.create.hint.crushing_wheels");
        CreateMachineHints.registerHints(
                CreateModIds.ID_PRESS,
                "rsi.create.hint.kinetic_power",
                "rsi.create.hint.press_depot");
        CreateMachineHints.registerHints(
                CreateModIds.ID_SAW,
                "rsi.create.hint.kinetic_power",
                "rsi.create.hint.saw_upward_filter");
    }

    /** Convenience method registering all kinetic components in canonical order. */
    public static void registerAll() {
        registerModTypes();
        registerBindings();
        registerHandlers();
        registerStateRules();
        registerPrerequisiteChecks();
        registerHints();
    }

    // -------------------------------------------------------------------------
    // Preview prerequisite inspectors (strictly chunk-safe, no forced chunk loads)
    // -------------------------------------------------------------------------

    static CraftPrerequisiteChecks.Preview inspectMillstonePreview(CraftPrerequisiteChecks.Binding binding) {
        ServerLevel level = resolveLoadedLevel(binding);
        BlockPos pos = binding.position();
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        MillstoneBlockEntity millstone = CreateKineticSupport.loadedBlockEntity(
                level, pos, MillstoneBlockEntity.class);
        if (millstone == null) return CraftPrerequisiteChecks.Preview.info(List.of());

        List<Component> warnings = new ArrayList<>();
        if (CreateMillstoneBatchDelegate.hasAnyFullOutputSlot(millstone.outputInv)) {
            warnings.add(Component.translatable("rsi.create.error.millstone_output_full"));
        }
        if (CreateKineticSupport.isOverstressed(millstone)) {
            warnings.add(Component.translatable("rsi.create.error.overstressed"));
        } else if (!CreateKineticSupport.isPowered(millstone, false)) {
            warnings.add(Component.translatable("rsi.create.error.no_power"));
        }
        return CraftPrerequisiteChecks.Preview.info(warnings);
    }

    static CraftPrerequisiteChecks.Preview inspectCrushingPreview(CraftPrerequisiteChecks.Binding binding) {
        ServerLevel level = resolveLoadedLevel(binding);
        BlockPos pos = binding.position();
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        CrushingWheelControllerBlockEntity controller = CreateKineticSupport.loadedBlockEntity(
                level, pos, CrushingWheelControllerBlockEntity.class);
        if (controller == null) return CraftPrerequisiteChecks.Preview.info(List.of());

        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        if (!CreateCrushingWheelSupport.isControllerValidAndPowered(
                level, pos, level.getBlockState(pos), controller)) {
            warnings.add(Component.translatable("rsi.create.error.crushing_wheels_not_powered"));
        }
        if (binding.recipe() instanceof MillingRecipe mr && !mr.getIngredients().isEmpty()) {
            ItemStack[] samples = mr.getIngredients().get(0).getItems();
            if (samples.length > 0) {
                boolean allShadowed = true;
                for (ItemStack sample : samples) {
                    if (sample == null || sample.isEmpty()) continue;
                    var match = CreateCrushingWheelSupport.resolveNativeRecipe(level, sample);
                    if (match.isEmpty() || mr.getId().equals(match.get().getId())) {
                        allShadowed = false;
                        break;
                    }
                }
                if (allShadowed) {
                    warnings.add(Component.translatable("rsi.create.error.crushing_recipe_conflict"));
                    blocked = true;
                }
            }
        }
        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    static CraftPrerequisiteChecks.Preview inspectPressPreview(CraftPrerequisiteChecks.Binding binding) {
        ServerLevel level = resolveLoadedLevel(binding);
        BlockPos pos = binding.position();
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        CreatePressSupport.BaseInspection inspection = CreatePressSupport.inspectPressBase(level, pos);
        if (!inspection.isReadyForPressing() && inspection.errorMessage() != null) {
            return CraftPrerequisiteChecks.Preview.of(List.of(inspection.errorMessage()), true);
        }
        return CraftPrerequisiteChecks.Preview.info(List.of());
    }

    static CraftPrerequisiteChecks.Preview inspectSawPreview(CraftPrerequisiteChecks.Binding binding) {
        Recipe<?> recipe = binding.recipe();
        if (recipe instanceof StonecutterRecipe && !CreateKineticSupport.allowStonecuttingOnSaw()) {
            return CraftPrerequisiteChecks.Preview.of(
                    List.of(Component.translatable("rsi.create.error.saw_stonecutting_disabled")), true);
        }
        ServerLevel level = resolveLoadedLevel(binding);
        BlockPos pos = binding.position();
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(level, pos, SawBlockEntity.class);
        if (saw == null) return CraftPrerequisiteChecks.Preview.info(List.of());
        if (!CreateSawSupport.isUpwardSaw(saw)) {
            return CraftPrerequisiteChecks.Preview.of(
                    List.of(Component.translatable("rsi.create.error.saw_must_face_up")), true);
        }
        if (recipe == null || recipe.getIngredients().isEmpty()) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        ItemStack[] samples = recipe.getIngredients().get(0).getItems();
        if (samples.length == 0) return CraftPrerequisiteChecks.Preview.info(List.of());

        CreateSawSupport.SelectionReport firstFailure = null;
        for (ItemStack sample : samples) {
            if (sample == null || sample.isEmpty()) continue;
            CreateSawSupport.SelectionReport report =
                    CreateSawSupport.evaluateSelection(level, saw, recipe, sample);
            if (report.isMatched()) {
                return CraftPrerequisiteChecks.Preview.info(List.of());
            }
            if (firstFailure == null) firstFailure = report;
        }
        if (firstFailure != null && firstFailure.errorMessage() != null) {
            return CraftPrerequisiteChecks.Preview.of(List.of(firstFailure.errorMessage()), true);
        }
        return CraftPrerequisiteChecks.Preview.info(List.of());
    }

    private static ServerLevel resolveLoadedLevel(CraftPrerequisiteChecks.Binding binding) {
        if (binding == null || binding.player() == null) return null;
        var server = binding.player().getServer();
        if (server == null) return binding.player().serverLevel();
        return ServerLevelLookup.resolveLevel(server, binding.dimension(), binding.player());
    }
}
