package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import net.minecraft.resources.ResourceLocation;
import com.huanghuang.rsintegration.crafting.batch.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.ModCraftNetworkHandlers;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.mods.forbidden.ClibanoRecipeHandler;
import com.huanghuang.rsintegration.mods.forbidden.FaRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class FARSModule implements IModIntegration {

    public static final FARSModule INSTANCE = new FARSModule();

    private FARSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS;
    }

    @Override
    public String modId() {
        return "forbidden_arcanus";
    }

    @Override
    public void registerModType() {
        ModType.register("forbidden_arcanus",
                new String[]{"com.stal111.forbidden_arcanus."},
                new String[]{"forbidden_arcanus"},
                new String[0],
                ModType.delegateSupplier("com.huanghuang.rsintegration.mods.forbidden.FaBatchDelegate"));
        ModType.configureJei("forbidden_arcanus",
                new String[][]{{"forbidden_arcanus:hephaestus_smithing", "hephaestus_forge"}, {"forbidden_arcanus:hephaestus_forge_upgrading", "hephaestus_forge"}, {"forbidden_arcanus:hephaestus_forge", "hephaestus_forge"}},
                new String[][]{{"com.stal111.forbidden_arcanus.", "hephaestus_forge"}});

        ModType.register(ModIds.ID_FA_CLIBANO,
                new String[]{"com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe"},
                new String[]{"clibano"},
                new String[]{ModIds.ID_FA_CLIBANO},
                ModType.delegateSupplier("com.huanghuang.rsintegration.mods.forbidden.ClibanoBatchDelegate"));
        ModType.configureJei(ModIds.ID_FA_CLIBANO,
                new String[][]{{"forbidden_arcanus:clibano_combustion", ModIds.ID_FA_CLIBANO}},
                new String[][]{{"com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe", ModIds.ID_FA_CLIBANO}});
    }

    @Override
    public void registerBindingTargets() {
        // Hephaestus Forge: has an interactive GUI (essence, rituals, tier info)
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "forbidden_arcanus", ModType.byId("forbidden_arcanus"),
                RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS, List.of(
                "com.stal111.forbidden_arcanus.common.block.HephaestusForgeBlock"
        ), "forbidden_arcanus", true));

        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "forbidden_arcanus", ModType.byId(ModIds.ID_FA_CLIBANO),
                RSIntegrationConfig.ENABLE_FORBIDDEN_ARCANUS, List.of(
                "com.stal111.forbidden_arcanus.common.block.ClibanoCenterBlock",
                "com.stal111.forbidden_arcanus.common.block.ClibanoCornerBlock",
                "com.stal111.forbidden_arcanus.common.block.ClibanoHorizontalSideBlock",
                "com.stal111.forbidden_arcanus.common.block.ClibanoVerticalSideBlock",
                "com.stal111.forbidden_arcanus.common.block.ClibanoMainPartBlock"
        ), ModIds.ID_FA_CLIBANO, true));
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(FaBatchDelegate::getPlanWarnings, ModIds.FORBIDDEN_ARCANUS);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(ClibanoBatchDelegate::getPlanWarnings, ModIds.ID_FA_CLIBANO);
        ModRecipeHandlers.register(new FaRecipeHandler());
        FaRecipeHandler.registerTargets();
        ModRecipeHandlers.register(new ClibanoRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {
        ModCraftNetworkHandlers.registerFa();
    }

    @Override
    public void initCommon() {
        VirtualRecipeCatalogs.server().register("forbidden rituals", 0, FaVirtualRecipeSource::open);
        VirtualRecipeCatalogs.server().registerLookup("forbidden smithing aliases", (level, id) ->
                ModIds.FORBIDDEN_ARCANUS.equals(id.getNamespace()) ? level.getRecipeManager().byKey(
                        ResourceLocation.fromNamespaceAndPath(id.getNamespace(), "smithing/" + id.getPath()))
                        .orElse(null) : null);
        RSIntegrationMod.LOGGER.debug("Forbidden & Arcanus RS module common init done.");
    }
}
