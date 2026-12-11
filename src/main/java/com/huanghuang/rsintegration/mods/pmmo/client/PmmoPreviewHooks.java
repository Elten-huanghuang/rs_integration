package com.huanghuang.rsintegration.mods.pmmo.client;

import com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks;
import com.huanghuang.rsintegration.mods.pmmo.PmmoSalvageCatalog;
import com.huanghuang.rsintegration.mods.pmmo.PmmoSalvageRecipeHandler;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;

/** PMMO 拆解客户端合成树预览扩展。 */
@OnlyIn(Dist.CLIENT)
public final class PmmoPreviewHooks {
    private static final RecipePreviewHooks.Provider PROVIDER = new RecipePreviewHooks.Provider() {
        @Override
        public boolean handles(ResourceLocation recipeId) {
            return recipeId != null
                    && "rs_integration".equals(recipeId.getNamespace())
                    && recipeId.getPath().startsWith("pmmo_salvage/");
        }

        @Override
        public ItemStack workstationStack(ResourceLocation recipeId) {
            return PmmoSalvageAccess.salvageBlock();
        }

        @Override
        public Component categoryTitle(ResourceLocation recipeId) {
            return Component.translatable(SharedText.machineTypeKey(PmmoSalvageRecipeHandler.TYPE_ID));
        }

        @Override
        @Nullable
        public Recipe<?> resolveRecipe(Level level, ResourceLocation recipeId) {
            return PmmoSalvageCatalog.byId(recipeId);
        }
    };

    private PmmoPreviewHooks() {}

    public static void register() {
        RecipePreviewHooks.registerProvider(PROVIDER);
    }
}
