package com.huanghuang.rsintegration.mods.ironsspellbooks;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class IronSpellBooksRSModule implements IModIntegration {
    public static final IronSpellBooksRSModule INSTANCE = new IronSpellBooksRSModule();
    public static final String SCROLL_FORGE_TYPE = IronSpellBooksRecipeHandler.SCROLL_FORGE_TYPE;
    public static final String ARCANE_ANVIL_TYPE = IronSpellBooksRecipeHandler.ARCANE_ANVIL_TYPE;
    public static final String ALCHEMIST_CAULDRON_TYPE = IronSpellBooksRecipeHandler.ALCHEMIST_CAULDRON_TYPE;
    private IronSpellBooksRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS; }
    @Override public String modId() { return "irons_spellbooks"; }

    @Override
    public void registerModType() {
        String recipe = IronSpellBooksRecipe.class.getName();
        var sharedDelegate = delegateSupplier("com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksBatchDelegate");
        typeJei(ALCHEMIST_CAULDRON_TYPE, s(recipe), s("alchemist_cauldron"),
                delegateSupplier("com.huanghuang.rsintegration.mods.ironsspellbooks.IronAlchemistBatchDelegate"),
                pairs("rs_integration:alchemist_cauldron", ALCHEMIST_CAULDRON_TYPE), singles());
        typeJei(SCROLL_FORGE_TYPE, s(recipe), s("scroll_forge", "scrollforge"), sharedDelegate,
                pairs("irons_spellbooks:scroll_forge", SCROLL_FORGE_TYPE),
                pairs("io.redspace.ironsspellbooks.jei.ScrollForgeRecipe", SCROLL_FORGE_TYPE));
        typeJei(ARCANE_ANVIL_TYPE, s(recipe), s("arcane_anvil", "arcaneanvil"), sharedDelegate,
                pairs("irons_spellbooks:arcane_anvil", ARCANE_ANVIL_TYPE),
                pairs("io.redspace.ironsspellbooks.jei.ArcaneAnvilRecipe", ARCANE_ANVIL_TYPE,
                        "io.redspace.ironsspellbooks.jei.ArcaneAnvilJeiRecipe", ARCANE_ANVIL_TYPE));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS;
        String bp = "io.redspace.ironsspellbooks.block.";
        bindIds("irons_spellbooks", ALCHEMIST_CAULDRON_TYPE, flag,
                List.of(bp + "alchemist_cauldron.AlchemistCauldronBlock"),
                List.of("irons_spellbooks:alchemist_cauldron"), ALCHEMIST_CAULDRON_TYPE, false);
        bindIds("irons_spellbooks", SCROLL_FORGE_TYPE, flag,
                List.of(bp + "scroll_forge.ScrollForgeBlock"),
                List.of("irons_spellbooks:scroll_forge"), SCROLL_FORGE_TYPE, true);
        bindIds("irons_spellbooks", "custom_gui", RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS,
                List.of("irons_spellbooks:inscription_table"), true);
        bindIds("irons_spellbooks", ARCANE_ANVIL_TYPE, flag,
                List.of(bp + "arcane_anvil.ArcaneAnvilBlock"),
                List.of("irons_spellbooks:arcane_anvil"), ARCANE_ANVIL_TYPE, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new IronSpellBooksRecipeHandler()); }

    @Override
    public void initCommon() {
        InkBottleFluidHandler.register();
        AlchemistBottleSupport.register();
        IronSpellBooksRecipeCatalog.registerHooks();
        registerCatalog(VirtualRecipeCatalogs.server());
    }

    public static void registerCatalog(VirtualRecipeCatalogs registry) {
        registry.register("iron spell catalog", 30, IronSpellBooksRecipeCatalog::openCatalog,
                IronSpellBooksRecipeCatalog::invalidate, IronSpellBooksRecipeCatalog::openRuntimeDriftProbe);
    }
}
