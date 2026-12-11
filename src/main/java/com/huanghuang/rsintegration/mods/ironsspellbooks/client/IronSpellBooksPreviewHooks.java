package com.huanghuang.rsintegration.mods.ironsspellbooks.client;

import com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.List;

/** 铁魔法客户端合成树预览扩展。 */
@OnlyIn(Dist.CLIENT)
public final class IronSpellBooksPreviewHooks {
    private static final RecipePreviewHooks.Provider PROVIDER = new RecipePreviewHooks.Provider() {
        @Override
        public boolean handles(ResourceLocation recipeId) {
            return recipeId != null
                    && "rs_integration".equals(recipeId.getNamespace())
                    && recipeId.getPath().startsWith("irons_spellbooks/");
        }

        @Override
        public ItemStack workstationStack(ResourceLocation recipeId) {
            String path = recipeId.getPath();
            String id = (path.startsWith("irons_spellbooks/recycle/") || path.startsWith("irons_spellbooks/bottle/"))
                    ? "alchemist_cauldron"
                    : path.startsWith("irons_spellbooks/scroll_forge/") ? "scroll_forge" : "arcane_anvil";
            Item item = ForgeRegistries.ITEMS.getValue(new ResourceLocation("irons_spellbooks", id));
            return item != null && item != Items.AIR ? new ItemStack(item) : ItemStack.EMPTY;
        }

        @Override
        public Component categoryTitle(ResourceLocation recipeId) {
            String path = recipeId.getPath();
            String key = path.startsWith("irons_spellbooks/scroll_forge/")
                    ? "rsi.batch.mod.irons_spellbooks_scroll_forge"
                    : path.startsWith("irons_spellbooks/recycle/") || path.startsWith("irons_spellbooks/bottle/")
                    ? "gui.rs_integration.jei.irons_spellbooks_alchemist_cauldron"
                    : "rsi.batch.mod.irons_spellbooks_arcane_anvil";
            return Component.translatable(key);
        }

        @Override
        @Nullable
        public Recipe<?> resolveRecipe(Level level, ResourceLocation recipeId) {
            return IronSpellBooksRecipeCatalog.byId(level, recipeId);
        }

        @Override
        @Nullable
        public String customCandidateName(ResourceLocation id, Recipe<?> recipe) {
            if (recipe instanceof IronSpellBooksRecipe iron && iron.isScrollRecycling()) {
                ResourceLocation spell = ResourceLocation.tryParse(iron.spellId());
                if (spell != null) {
                    String key = "spell." + spell.getNamespace() + "." + spell.getPath();
                    String spellName = I18n.exists(key) ? I18n.get(key) : spell.getPath();
                    String level = id.getPath().substring(id.getPath().lastIndexOf('/') + 1);
                    return Component.translatable("rsi.plan.recipe_picker.spell_level",
                            spellName, level).getString();
                }
            }
            return null;
        }

        @Override
        @Nullable
        public List<ItemStack> customPreviewInputs(Recipe<?> recipe) {
            return recipe instanceof IronSpellBooksRecipe iron ? iron.previewInputs() : null;
        }
    };

    private IronSpellBooksPreviewHooks() {}

    public static void register() {
        RecipePreviewHooks.registerProvider(PROVIDER);
    }
}
