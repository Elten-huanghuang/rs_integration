package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import dev.tc4port.thaumcraft.block.entity.InfusionMatrixBlockEntity;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import dev.tc4port.thaumcraft.recipe.WandAssemblyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/**
 * Thaumcraft 4R (1.20.1 Forge port) integration module:
 * Arcane Worktable, Crucible / Thaumatorium, and Infusion Altar.
 */
public final class ThaumcraftRSModule implements IModIntegration {
    public static final ThaumcraftRSModule INSTANCE = new ThaumcraftRSModule();

    private static final String ARCANE_RECIPE_CLASS = "dev.tc4port.thaumcraft.recipe.ArcaneRecipe";
    private static final String SHAPELESS_ARCANE_RECIPE_CLASS = "dev.tc4port.thaumcraft.recipe.ShapelessArcaneRecipe";
    private static final String CRUCIBLE_RECIPE_CLASS = "dev.tc4port.thaumcraft.recipe.CrucibleRecipe";
    private static final String INFUSION_RECIPE_CLASS = "dev.tc4port.thaumcraft.recipe.InfusionRecipe";

    private static final String ARCANE_WORKTABLE_BLOCK_CLASS = "dev.tc4port.thaumcraft.block.ArcaneWorktableBlock";
    private static final String CRUCIBLE_BLOCK_CLASS = "dev.tc4port.thaumcraft.block.CrucibleBlock";
    private static final String THAUMATORIUM_BLOCK_CLASS = "dev.tc4port.thaumcraft.block.ThaumatoriumBlock";
    private static final String THAUMATORIUM_TOP_BLOCK_CLASS = "dev.tc4port.thaumcraft.block.ThaumatoriumTopBlock";
    private static final String RUNIC_MATRIX_BLOCK_CLASS = "dev.tc4port.thaumcraft.block.RunicMatrixBlock";

    private static final ResourceLocation THAUMATORIUM_TOP_ID =
            new ResourceLocation(ModIds.THAUMCRAFT, "thaumatorium_top");
    private static final ResourceLocation THAUMATORIUM_ID =
            new ResourceLocation(ModIds.THAUMCRAFT, "thaumatorium");

    private ThaumcraftRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_THAUMCRAFT;
    }

    @Override
    public String modId() {
        return ModIds.THAUMCRAFT;
    }

    @Override
    public void registerModType() {
        // Class hints ("arcane_worktable", "crucible", "runic_matrix") intentionally differ from the
        // ModType IDs while remaining substrings of our blockKey prefixes/description IDs, so
        // AltarBindingRegistry#recipeMachineSubType resolves directly by recipe class and works
        // cleanly for any subfolder recipe ID (TC4, Thaumic Tinkerer, Thaumic Bases, datapacks).
        typeJei(ModIds.THAUMCRAFT_ARCANE,
                s(ARCANE_RECIPE_CLASS, SHAPELESS_ARCANE_RECIPE_CLASS),
                s("arcane_worktable", ModIds.THAUMCRAFT_ARCANE),
                s(ModIds.THAUMCRAFT_ARCANE),
                delegateSupplier("com.huanghuang.rsintegration.mods.thaumcraft.TcArcaneWorktableBatchDelegate"),
                pairs("thaumcraft:arcane", ModIds.THAUMCRAFT_ARCANE),
                pairs(ARCANE_RECIPE_CLASS, "arcane_worktable",
                        SHAPELESS_ARCANE_RECIPE_CLASS, "arcane_worktable"))
                .confirmPureProjection("Thaumcraft Arcane Worktable uses standard material transactions, research & Vis validation");

        typeJei(ModIds.THAUMCRAFT_CRUCIBLE,
                s(CRUCIBLE_RECIPE_CLASS),
                s("crucible", "thaumatorium", ModIds.THAUMCRAFT_CRUCIBLE),
                s(ModIds.THAUMCRAFT_CRUCIBLE),
                delegateSupplier("com.huanghuang.rsintegration.mods.thaumcraft.TcCrucibleBatchDelegate"),
                pairs("thaumcraft:crucible", ModIds.THAUMCRAFT_CRUCIBLE),
                pairs(CRUCIBLE_RECIPE_CLASS, "crucible"))
                .confirmPureProjection("Thaumcraft Crucible/Thaumatorium uses standard material transactions, heat/water & Essentia validation");

        typeJei(ModIds.THAUMCRAFT_INFUSION,
                s(INFUSION_RECIPE_CLASS),
                s("runic_matrix", ModIds.THAUMCRAFT_INFUSION),
                s(ModIds.THAUMCRAFT_INFUSION),
                delegateSupplier("com.huanghuang.rsintegration.mods.thaumcraft.TcInfusionBatchDelegate"),
                pairs("thaumcraft:infusion", ModIds.THAUMCRAFT_INFUSION),
                pairs(INFUSION_RECIPE_CLASS, "runic_matrix"))
                .confirmPureProjection("Thaumcraft Infusion Altar uses standard pedestal lease, material transaction and central output capture");

        ModType.registerRecipeExclusion("thaumcraft_wand_assembly",
                recipe -> recipe instanceof WandAssemblyRecipe);
        ModType.registerRecipeExclusion("thaumcraft_dynamic_infusion",
                recipe -> recipe instanceof InfusionRecipe infusion && infusion.result().isEmpty());
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_THAUMCRAFT;

        bindIds(ModIds.THAUMCRAFT, ModIds.THAUMCRAFT_ARCANE, flag,
                List.of(ARCANE_WORKTABLE_BLOCK_CLASS),
                List.of("thaumcraft:arcane_worktable"),
                ModIds.THAUMCRAFT_ARCANE, true);

        bindIds(ModIds.THAUMCRAFT, ModIds.THAUMCRAFT_CRUCIBLE, flag,
                List.of(CRUCIBLE_BLOCK_CLASS),
                List.of("thaumcraft:crucible"),
                ModIds.THAUMCRAFT_CRUCIBLE, false);

        bindIds(ModIds.THAUMCRAFT, ModIds.THAUMCRAFT_CRUCIBLE, flag,
                List.of(THAUMATORIUM_BLOCK_CLASS, THAUMATORIUM_TOP_BLOCK_CLASS),
                List.of("thaumcraft:thaumatorium", "thaumcraft:thaumatorium_top"),
                ModIds.THAUMCRAFT_CRUCIBLE, true);

        BindingEventHandler.registerCustomRootPosResolver((level, pos, block, className) -> {
            if (THAUMATORIUM_TOP_BLOCK_CLASS.equals(className)
                    || THAUMATORIUM_TOP_ID.equals(ForgeRegistries.BLOCKS.getKey(block))) {
                BlockPos below = pos.below();
                if (level.isLoaded(below)
                        && THAUMATORIUM_ID.equals(ForgeRegistries.BLOCKS.getKey(level.getBlockState(below).getBlock()))) {
                    return below;
                }
            }
            return null;
        });

        bindIds(ModIds.THAUMCRAFT, ModIds.THAUMCRAFT_INFUSION, flag,
                List.of(RUNIC_MATRIX_BLOCK_CLASS),
                List.of("thaumcraft:runic_matrix"),
                ModIds.THAUMCRAFT_INFUSION, false);

        BindingEventHandler.registerBindingValidator(ModIds.THAUMCRAFT_INFUSION,
                ThaumcraftRSModule::validateInfusionBinding);
    }

    @Nullable
    private static Component validateInfusionBinding(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return null;
        if (level.getBlockEntity(pos) instanceof InfusionMatrixBlockEntity matrix && matrix.validLocation()) {
            return null;
        }
        return Component.translatable("error.rs_integration.thaumcraft.infusion_not_ready");
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(TcRecipeHandler.INSTANCE);
        TcPlanWarnings.register();
    }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Thaumcraft 4R RS integration module common init done.");
    }
}
