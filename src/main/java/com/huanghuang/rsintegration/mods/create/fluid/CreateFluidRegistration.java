package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.fluids.drain.ItemDrainBlockEntity;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.bindIds;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.registerHandler;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.typeJei;

/**
 * Unified registration facade for the Create 6.0.8 fluid machine family
 * ({@code create_spout} / Spout filling &amp; {@code create_drain} / Item Drain emptying).
 *
 * <p>Consumed by Phase 2 {@code CreateRSModule} to wire ModTypes, block bindings, recipe handlers,
 * dynamic lookup recipes, live machine state rules, preview prerequisite checks, and plan tree
 * hints without touching any shared core or sibling subpackage files.</p>
 */
public final class CreateFluidRegistration {
    private static final String FILLING_RECIPE_CLASS =
            "com.simibubi.create.content.fluids.transfer.FillingRecipe";
    private static final String EMPTYING_RECIPE_CLASS =
            "com.simibubi.create.content.fluids.transfer.EmptyingRecipe";
    private static final String SPOUT_BLOCK_CLASS =
            "com.simibubi.create.content.fluids.spout.SpoutBlock";
    private static final String ITEM_DRAIN_BLOCK_CLASS =
            "com.simibubi.create.content.fluids.drain.ItemDrainBlock";

    private CreateFluidRegistration() {}

    public static void registerModTypes() {
        typeJei(CreateModIds.ID_SPOUT,
                s(FILLING_RECIPE_CLASS),
                s("spout"),
                s(CreateModIds.ID_SPOUT),
                delegateSupplier(SpoutBatchDelegate.class.getName()),
                pairs(CreateModIds.JEI_SPOUT_FILLING, CreateModIds.ID_SPOUT),
                pairs(FILLING_RECIPE_CLASS, CreateModIds.ID_SPOUT))
                .rejectPureProjection(
                        "Create Spout relies on Depot placement and shared internal fluid tank state; "
                                + "deterministic static recipes opt in via supportsIntermediateProjection");

        typeJei(CreateModIds.ID_DRAIN,
                s(EMPTYING_RECIPE_CLASS),
                s("item_drain"),
                s(CreateModIds.ID_DRAIN),
                delegateSupplier(ItemDrainBatchDelegate.class.getName()),
                pairs(CreateModIds.JEI_DRAINING, CreateModIds.ID_DRAIN),
                pairs(EMPTYING_RECIPE_CLASS, CreateModIds.ID_DRAIN))
                .rejectPureProjection(
                        "Create Item Drain relies on internal tank capacity and horizontal container IO; "
                                + "deterministic static recipes opt in via supportsIntermediateProjection");
    }

    public static void registerBindings() {
        bindIds(CreateModIds.MOD_ID,
                CreateModIds.ID_SPOUT,
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(SPOUT_BLOCK_CLASS),
                List.of(CreateModIds.BLOCK_SPOUT.toString()),
                CreateModIds.ID_SPOUT,
                false);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_SPOUT, CreateFluidStructureSupport::validateSpoutBinding);

        bindIds(CreateModIds.MOD_ID,
                CreateModIds.ID_DRAIN,
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(ITEM_DRAIN_BLOCK_CLASS),
                List.of(CreateModIds.BLOCK_ITEM_DRAIN.toString()),
                CreateModIds.ID_DRAIN,
                false);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_DRAIN, CreateFluidStructureSupport::validateDrainBinding);
    }

    public static void registerHandlers() {
        registerHandler(new CreateFillingRecipeHandler());
        registerHandler(new CreateEmptyingRecipeHandler());
    }

    public static void registerVirtualRecipes() {
        CreateFluidDynamicRecipeResolver.registerLookup(VirtualRecipeCatalogs.server());
    }

    public static void registerStateRules() {
        AltarBindingRegistry.registerRecipeMachineStateRule(new AltarBindingRegistry.RecipeMachineStateRule() {
            @Override
            public boolean requiresLiveState(Recipe<?> recipe) {
                return recipe instanceof FillingRecipe || recipe instanceof EmptyingRecipe;
            }

            @Override
            public boolean accepts(BlockEntity be, Recipe<?> recipe) {
                if (be == null || be.isRemoved()) return false;
                Level level = be.getLevel();
                if (recipe instanceof FillingRecipe filling && be instanceof SpoutBlockEntity spout) {
                    return acceptsSpout(level, spout, filling);
                }
                if (recipe instanceof EmptyingRecipe emptying && be instanceof ItemDrainBlockEntity drain) {
                    return acceptsDrain(drain, emptying);
                }
                return true;
            }
        });
    }

    public static void registerPrerequisiteChecks() {
        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectSpoutPreview(binding),
                false,
                CreateModIds.ID_SPOUT);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                (binding, steps) -> inspectDrainPreview(binding),
                false,
                CreateModIds.ID_DRAIN);
    }

    public static void registerHints() {
        CreateMachineHints.registerHints(
                CreateModIds.ID_SPOUT,
                "rsi.create.fluid.hint.spout_depot",
                "rsi.create.fluid.hint.spout_tank",
                "rsi.create.fluid.hint.spout_fluid_storage");
        CreateMachineHints.registerHints(
                CreateModIds.ID_DRAIN,
                "rsi.create.fluid.hint.drain_tank",
                "rsi.create.fluid.hint.drain_fluid_storage",
                "rsi.create.fluid.hint.drain_no_pipes");
    }

    // -------------------------------------------------------------------------
    // Live state rule & preview inspection helpers
    // -------------------------------------------------------------------------

    static boolean acceptsSpout(@Nullable Level level, SpoutBlockEntity spout, FillingRecipe filling) {
        if (!CreateFillingRecipeHandler.hasValidSpoutFluidRequirement(filling)) {
            return false;
        }
        CreateFluidStructureSupport.SpoutStructure structure =
                CreateFluidStructureSupport.inspectSpoutStructure(level, spout.getBlockPos());
        if (!structure.isValid()) return false;

        SmartFluidTank tank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
        if (tank == null) return false;
        FluidStack current = tank.getFluid();
        if (current.isEmpty()) return true;

        FluidIngredient req = filling.getRequiredFluid();
        int requiredAmount = req.getRequiredAmount();
        // 若储罐已有残余流体，必须与配方 FluidIngredient 同类同 NBT 且剩余容量足够本次注液。
        return CreateFluidIngredients.matchesTypeOnly(req, current)
                && (tank.getCapacity() - current.getAmount() >= requiredAmount);
    }

    static boolean acceptsDrain(ItemDrainBlockEntity drain, EmptyingRecipe emptying) {
        if (!CreateEmptyingRecipeHandler.hasValidDrainFluidOutput(emptying)) {
            return false;
        }
        SmartFluidTank tank = CreateFluidStructureSupport.drainPrimaryTank(drain);
        if (tank == null) return false;
        FluidStack out = emptying.getResultingFluid();
        return CreateFluidStructureSupport.checkTankCanAccept(tank.getFluid(), tank.getCapacity(), out)
                == CreateFluidStructureSupport.TankCompatibility.COMPATIBLE;
    }

    static Preview inspectSpoutPreview(CraftPrerequisiteChecks.Binding binding) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        if (binding.recipe() instanceof FillingRecipe filling) {
            try {
                FluidIngredient req = filling.getRequiredFluid();
                if (req == null || req == FluidIngredient.EMPTY || req.getRequiredAmount() <= 0) {
                    warnings.add(Component.translatable("rsi.create.error.recipe"));
                    blocked = true;
                } else if (req.getRequiredAmount() > CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY) {
                    warnings.add(Component.translatable("rsi.create.fluid.error.spout_capacity_exceeded"));
                    blocked = true;
                }
            } catch (RuntimeException invalid) {
                warnings.add(Component.translatable("rsi.create.error.recipe"));
                blocked = true;
            }
        }
        if (binding.position() != null && binding.player() != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(
                    binding.player().server, binding.dimension(), binding.player());
            if (CreateKineticSupport.isPosLoaded(level, binding.position())) {
                CreateFluidStructureSupport.SpoutStructure structure =
                        CreateFluidStructureSupport.inspectSpoutStructure(level, binding.position());
                if (!structure.isValid() && structure.errorMessage() != null) {
                    warnings.add(structure.errorMessage());
                    if (structure.status() != CreateFluidStructureSupport.SpoutStructureStatus.CHUNK_UNLOADED) {
                        blocked = true;
                    }
                }
            }
        }
        CraftStorageEndpoint endpoint = binding.endpoint();
        if (endpoint != null && !MachineWaterSupply.supportsFluidStorage(endpoint)) {
            warnings.add(Component.translatable("rsi.create.fluid.warn.fluid_storage_required"));
        }
        return Preview.of(warnings, blocked);
    }

    static Preview inspectDrainPreview(CraftPrerequisiteChecks.Binding binding) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        FluidStack outFluid = FluidStack.EMPTY;
        if (binding.recipe() instanceof EmptyingRecipe emptying) {
            try {
                outFluid = emptying.getResultingFluid().copy();
            } catch (RuntimeException ignored) {
                outFluid = FluidStack.EMPTY;
            }
            if (outFluid.isEmpty()) {
                warnings.add(Component.translatable("rsi.create.error.recipe"));
                blocked = true;
            } else if (outFluid.getAmount() > CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY) {
                warnings.add(Component.translatable("rsi.create.fluid.error.drain_capacity_exceeded"));
                blocked = true;
            }
        }
        CraftStorageEndpoint endpoint = binding.endpoint();
        if (!outFluid.isEmpty() && endpoint != null && binding.player() != null) {
            if (!MachineWaterSupply.supportsFluidStorage(endpoint)) {
                warnings.add(Component.translatable("rsi.create.error.fluid_storage"));
                blocked = true;
            } else {
                ItemStack token = FluidTokenItem.token(outFluid);
                if (!token.isEmpty()
                        && endpoint.insert(binding.player(), token, true).status() != StorageOperationStatus.SUCCESS) {
                    warnings.add(Component.translatable("rsi.create.error.fluid_storage"));
                    blocked = true;
                }
            }
        }
        return Preview.of(warnings, blocked);
    }
}
