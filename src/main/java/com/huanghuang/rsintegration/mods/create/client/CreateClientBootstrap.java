package com.huanghuang.rsintegration.mods.create.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.recipe.viewer.StandardRecipeIdResolver;
import com.huanghuang.rsintegration.util.Reflect;
import com.simibubi.create.content.equipment.toolbox.ToolboxDyeingRecipe;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Physical client-only bootstrap for Create 6.0.8 JEI/EMI recipe viewer integration.
 *
 * <p>Intentionally keeps ZERO bytecode references to {@code com.simibubi.create.compat.jei.*}
 * or {@code mezz.jei.*} so Create + EMI clients without JEI never hit {@code NoClassDefFoundError}.</p>
 *
 * <p>Bridges three Create 6.0.8 client-only synthetic viewer display wrappers to real server-resolvable IDs:</p>
 * <ol>
 *     <li>Dynamic potion filling/emptying recipes that all share literal ID {@code create:potions}
 *         -&gt; {@code create:rsi_spout_potion/<bottle>/<ns>/<path>} and
 *         {@code create:rsi_drain_potion/<bottle>/<ns>/<path>}.</li>
 *     <li>{@code BlockCuttingCategory.CondensedBlockCuttingRecipe} ({@code create:block_cutting}, empty ID
 *         {@code minecraft:}) -&gt; matching real {@link StonecutterRecipe} ID by focused/displayed output.</li>
 *     <li>{@code ToolboxColoringRecipeMaker} synthetic {@code "create.toolbox.color"} recipes
 *         -&gt; real server {@link ToolboxDyeingRecipe} ID.</li>
 * </ol>
 */
@OnlyIn(Dist.CLIENT)
public final class CreateClientBootstrap {
    private static final ResourceLocation SHARED_POTIONS_ID = CreateModIds.id("potions");
    private static final String TOOLBOX_COLOR_GROUP = "create.toolbox.color";
    private static final String CONDENSED_BLOCK_CUTTING_CLASS =
            "com.simibubi.create.compat.jei.category.BlockCuttingCategory$CondensedBlockCuttingRecipe";
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean(false);

    private CreateClientBootstrap() {}

    public static void init() {
        if (!INITIALIZED.compareAndSet(false, true)) return;
        StandardRecipeIdResolver.registerOverride(CreateClientBootstrap::resolveSyntheticRecipeId);
    }

    @Nullable
    static ResourceLocation resolveSyntheticRecipeId(Object recipe) {
        if (recipe == null) return null;
        if (recipe instanceof FillingRecipe filling && SHARED_POTIONS_ID.equals(filling.getId())) {
            ItemStack bottle = firstOutputStack(filling.getRollableResults());
            return deterministicPotionId("rsi_spout_potion", bottle);
        }
        if (recipe instanceof EmptyingRecipe emptying && SHARED_POTIONS_ID.equals(emptying.getId())) {
            if (emptying.getIngredients().isEmpty()) return null;
            ItemStack[] inputs = emptying.getIngredients().get(0).getItems();
            if (inputs.length == 0) return null;
            return deterministicPotionId("rsi_drain_potion", inputs[0]);
        }
        if (recipe instanceof Recipe<?> condensed && isCondensedBlockCuttingRecipe(condensed)) {
            return resolveCondensedBlockCuttingId(condensed);
        }
        if (recipe instanceof CraftingRecipe crafting
                && !(crafting instanceof ToolboxDyeingRecipe)
                && TOOLBOX_COLOR_GROUP.equals(crafting.getGroup())) {
            return resolveToolboxDyeingRecipeId();
        }
        return null;
    }

    static boolean isCondensedBlockCuttingRecipe(@Nullable Object recipe) {
        if (recipe == null) return false;
        String className = recipe.getClass().getName();
        return CONDENSED_BLOCK_CUTTING_CLASS.equals(className)
                || className.endsWith("$CondensedBlockCuttingRecipe")
                || className.endsWith(".CondensedBlockCuttingRecipe");
    }

    @Nullable
    private static ResourceLocation resolveCondensedBlockCuttingId(Recipe<?> condensed) {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        RegistryAccess access = level.registryAccess();
        List<ItemStack> outputs = extractCondensedOutputs(condensed, access);
        if (outputs.isEmpty()) return null;

        ItemStack selected = RecipeBrowserBridge.focusedJeiOutput(
                        stack -> outputs.stream().anyMatch(out ->
                                out != null && !out.isEmpty() && ItemStack.isSameItemSameTags(out, stack)))
                .orElseGet(() -> outputs.stream()
                        .filter(out -> out != null && !out.isEmpty())
                        .findFirst()
                        .orElse(ItemStack.EMPTY));
        if (selected.isEmpty()) return null;

        Ingredient condensedInput = condensed.getIngredients().isEmpty()
                ? Ingredient.EMPTY : condensed.getIngredients().get(0);
        ItemStack[] inputSamples = condensedInput.getItems();

        for (StonecutterRecipe candidate : level.getRecipeManager().getAllRecipesFor(RecipeType.STONECUTTING)) {
            if (!ItemStack.isSameItemSameTags(candidate.getResultItem(access), selected)) continue;
            if (candidate.getIngredients().isEmpty()) continue;
            if (inputSamples.length == 0 || matchesAnyInput(candidate.getIngredients().get(0), inputSamples)) {
                return candidate.getId();
            }
        }
        return null;
    }

    static List<ItemStack> extractCondensedOutputs(Recipe<?> condensed, RegistryAccess access) {
        List<?> raw = Reflect.<List<?>>invoke(condensed, "getOutputs").orElse(null);
        if (raw != null && !raw.isEmpty()) {
            List<ItemStack> stacks = new ArrayList<>(raw.size());
            for (Object entry : raw) {
                if (entry instanceof ItemStack stack && !stack.isEmpty()) {
                    stacks.add(stack);
                }
            }
            if (!stacks.isEmpty()) {
                return stacks;
            }
        }
        ItemStack fallback = condensed.getResultItem(access);
        return fallback == null || fallback.isEmpty() ? List.of() : List.of(fallback);
    }

    private static boolean matchesAnyInput(Ingredient candidateInput, ItemStack[] samples) {
        for (ItemStack sample : samples) {
            if (sample != null && !sample.isEmpty() && candidateInput.test(sample)) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    private static ResourceLocation resolveToolboxDyeingRecipeId() {
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        for (CraftingRecipe candidate : level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            if (candidate instanceof ToolboxDyeingRecipe) {
                return candidate.getId();
            }
        }
        return null;
    }

    private static ItemStack firstOutputStack(List<ProcessingOutput> results) {
        if (results == null) return ItemStack.EMPTY;
        for (ProcessingOutput output : results) {
            if (output != null && !output.getStack().isEmpty()) {
                return output.getStack();
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    private static ResourceLocation deterministicPotionId(String prefix, @Nullable ItemStack bottle) {
        if (bottle == null || bottle.isEmpty()) return null;
        if (!PotionUtils.getCustomEffects(bottle).isEmpty()) return null;
        String bottleKind = bottleKind(bottle.getItem());
        if (bottleKind == null) return null;
        Potion potion = PotionUtils.getPotion(bottle);
        if (potion == null || potion == Potions.EMPTY) return null;
        ResourceLocation potionId = BuiltInRegistries.POTION.getKey(potion);
        if (potionId == null) return null;
        return CreateModIds.id(prefix + "/" + bottleKind + "/"
                + potionId.getNamespace() + "/" + potionId.getPath());
    }

    @Nullable
    private static String bottleKind(Item item) {
        if (item == Items.POTION) return "regular";
        if (item == Items.SPLASH_POTION) return "splash";
        if (item == Items.LINGERING_POTION) return "lingering";
        return null;
    }
}
