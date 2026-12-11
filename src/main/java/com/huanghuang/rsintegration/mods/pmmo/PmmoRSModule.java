package com.huanghuang.rsintegration.mods.pmmo;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import java.util.ArrayList;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Binding;
import net.minecraft.network.chat.Component;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class PmmoRSModule implements IModIntegration {
    public static final PmmoRSModule INSTANCE = new PmmoRSModule();
    public static final String TYPE_ID = PmmoSalvageRecipeHandler.TYPE_ID;

    private PmmoRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_PMMO; }
    @Override public String modId() { return ModIds.PMMO; }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register(TYPE_ID,
                new String[]{PmmoSalvageRecipeWrapper.class.getName()},
                new String[]{TYPE_ID}, new String[]{TYPE_ID},
                PmmoSalvageBatchDelegate::new)
                .rejectPureProjection("salvage output is probabilistic and each selected count is one attempt");
        ModType.configureJei(TYPE_ID,
                new String[][]{{"rs_integration:pmmo_salvage", TYPE_ID}},
                new String[][]{{"com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe", TYPE_ID}});
    }

    @Override
    public void registerBindingTargets() {
        com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.registerDynamicTypeMatcher(
                ModIds.ID_PMMO_SALVAGE, entry -> {
                    if (!net.minecraftforge.fml.ModList.get().isLoaded(ModIds.PMMO)) return false;
                    ResourceLocation configured = PmmoSalvageCatalog.salvageBlockId();
                    return configured != null && configured.toString().equals(entry.blockRegKey());
                });
        BindingEventHandler.registerDynamicBlockMatcher(ModIds.ID_PMMO_SALVAGE, PmmoSalvageStructure::isBindingBlock);
        BindingEventHandler.registerCustomRootPosResolver((level, pos, block, className) ->
                net.minecraftforge.fml.ModList.get().isLoaded(ModIds.PMMO)
                        ? PmmoSalvageStructure.resolveRoot(level, pos) : null);
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.PMMO, ModType.byId(TYPE_ID), RSIntegrationConfig.ENABLE_PMMO,
                List.of(), List.of(), TYPE_ID, false));
    }

    @Override public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerPreview((binding, steps) -> salvagePreview(binding), false, TYPE_ID);
        ModRecipeHandlers.register(new PmmoSalvageRecipeHandler());
    }
    @Override public void registerNetworkPackets() {}
    @Override
    public void initCommon() {
        VirtualRecipeCatalogs.server().register("pmmo salvage", 50, capture ->
                VirtualRecipeCatalogs.entries(() -> PmmoSalvageCatalog.refresh().iterator(), recipe -> {
                    if (!capture.seen().add(recipe.getId())) return;
                    var output = recipe.getResultItem(RegistryAccess.EMPTY);
                    if (output.isEmpty()) return;
                    var entry = new RecipeCatalogEntry(recipe, ModType.byId(TYPE_ID),
                            ResourceLocation.fromNamespaceAndPath("rs_integration", "pmmo_salvage"), true);
                    capture.entries().computeIfAbsent(output.getItem(), ignored -> new ArrayList<>()).add(entry);
                }), PmmoSalvageCatalog::invalidate, null);
        PmmoSalvageCatalog.refresh();
    }

    @Override
    public java.util.function.Supplier<net.minecraftforge.fml.DistExecutor.SafeRunnable> clientInitSupplier() {
        return null; // Client hooks registered in ClientEventBootstrap.
    }

    private static Preview salvagePreview(Binding binding) {
        if (!(binding.recipe() instanceof PmmoSalvageRecipeWrapper salvage)) return Preview.info(List.of());
        var eligibility = PmmoSalvageRuntime.eligibility(binding.player(), salvage);
        return Preview.info(switch (eligibility.state()) {
            case LEVEL_TOO_LOW -> List.of(Component.translatable("rsi.pmmo.warn.level_required",
                    PmmoSalvageRuntime.requirementSummary(eligibility)));
            case LOOKUP_FAILED -> List.of(Component.translatable("rsi.pmmo.warn.level_lookup_failed"));
            default -> List.of();
        });
    }
}
