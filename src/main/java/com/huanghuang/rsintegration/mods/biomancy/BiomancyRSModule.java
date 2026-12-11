package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class BiomancyRSModule implements IModIntegration {
    public static final BiomancyRSModule INSTANCE = new BiomancyRSModule();
    private BiomancyRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_BIOMANCY; }
    @Override public String modId() { return ModIds.BIOMANCY; }

    @Override
    public void registerModType() {
        registerType(ModIds.ID_BIOMANCY_DIGESTER, "DigestingRecipe", "digesting", "digester");
        registerType(ModIds.ID_BIOMANCY_BIO_LAB, "BioBrewingRecipe", "bio_brewing", "bio_lab");
        registerType(ModIds.ID_BIOMANCY_DECOMPOSER, "DecomposingRecipe", "decomposing", "decomposer");
        registerType(ModIds.ID_BIOMANCY_BIO_FORGE, "BioForgingRecipe", "bio_forging", "bio_forge");
    }

    private static void registerType(String typeId, String recipeClass, String categoryId, String blockId) {
        String rp = "com.github.elenterius.biomancy.crafting.recipe.";
        String[] recipes = "DigestingRecipe".equals(recipeClass)
                ? s(rp + recipeClass, rp + "FoodDigestingRecipe", rp + "StaticDigestingRecipe")
                : s(rp + recipeClass);
        typeJei(typeId, recipes, s("block.biomancy." + blockId), BiomancyBatchDelegate::new,
                singles("biomancy:" + categoryId), singles(recipes))
                .rejectPureProjection("全局目录没有机器实例与营养预算；确定性终端使用请求级冻结投影");
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_BIOMANCY;
        String bp = "com.github.elenterius.biomancy.block.";
        bind(ModIds.BIOMANCY, ModIds.ID_BIOMANCY_DIGESTER, flag, bp + "digester.DigesterBlock", true);
        bind(ModIds.BIOMANCY, ModIds.ID_BIOMANCY_BIO_LAB, flag, bp + "biolab.BioLabBlock", true);
        bind(ModIds.BIOMANCY, ModIds.ID_BIOMANCY_DECOMPOSER, flag, bp + "decomposer.DecomposerBlock", true);
        bind(ModIds.BIOMANCY, ModIds.ID_BIOMANCY_BIO_FORGE, flag, bp + "bioforge.BioForgeBlock", true);
    }

    @Override
    public void registerRecipeHandler() {
        VirtualRecipeCatalogs.server().registerLookup("biomancy digesting", (level, id) ->
                level instanceof ServerLevel server ? BiomancyDigestingRecipeResolver.resolve(server, id) : null);
        registerHandler(new BiomancyRecipeHandler(ModIds.ID_BIOMANCY_DIGESTER, BiomancyRecipeHandler.Kind.DIGESTER));
        registerHandler(new BiomancyRecipeHandler(ModIds.ID_BIOMANCY_BIO_LAB, BiomancyRecipeHandler.Kind.BIO_LAB));
        registerHandler(new BiomancyRecipeHandler(ModIds.ID_BIOMANCY_DECOMPOSER, BiomancyRecipeHandler.Kind.DECOMPOSER));
        registerHandler(new BiomancyRecipeHandler(ModIds.ID_BIOMANCY_BIO_FORGE, BiomancyRecipeHandler.Kind.BIO_FORGE));
    }
}
