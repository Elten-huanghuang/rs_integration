package com.huanghuang.rsintegration.mods.jei.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingCatalog;
import com.huanghuang.rsintegration.mods.crockpot.BirdcageEggCatalog;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.recipe.viewer.RecipeIdNormalizer;
import com.huanghuang.rsintegration.recipe.viewer.SophisticatedStorageRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.StandardRecipeIdResolver;
import com.huanghuang.rsintegration.recipe.viewer.WishingFountainRecipeIdResolver;
import com.huanghuang.rsintegration.reflection.probes.TLMReflection;
import com.huanghuang.rsintegration.util.Reflect;

import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** 将 JEI 原生及包装配方解析为可请求的配方 ID。 */
final class JeiRecipeIdentity {
    private JeiRecipeIdentity() {}

    /**
     * Strip JEI pagination wrapper from recipe IDs.
     * JEI pagination creates pseudo-IDs like {@code mod:jei.real_path/page}
     * whose {@code getId()} doesn't match any real recipe.  Recover the
     * original ID by removing the {@code jei.} prefix and {@code /N} suffix.
     */
    private static ResourceLocation unwrapJeiId(ResourceLocation id) {
        ResourceLocation normalized = RecipeIdNormalizer.normalize(id);
        if (id != null && !id.equals(normalized)) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] unwrapJeiId: {} -> {}", id, normalized);
        }
        return normalized;
    }

    static ResourceLocation getRecipeId(Object recipe) {
        String className = recipe.getClass().getName();

        ResourceLocation birdcageEggId = birdcageEggRecipeId(recipe);
        if (birdcageEggId != null) return birdcageEggId;

        ResourceLocation wishingFountainId = WishingFountainRecipeIdResolver.resolve(recipe);
        if (wishingFountainId != null) return wishingFountainId;

        // Sophisticated Storage's grouped JEI records use a synthetic ID, but
        // retain the real server-side crafting recipe in recipe(). Resolve that
        // nested recipe so StorageTierUpgradeRecipe can assemble and preserve
        // the source chest's NBT on the server.
        ResourceLocation groupedStorageId = SophisticatedStorageRecipeIdResolver.resolve(recipe);
        if (groupedStorageId != null) return groupedStorageId;

        // Iron's Spell Books exposes these as JEI-only records with no recipe ID.
        // Resolve the concrete NBT output shown by JEI to the matching runtime
        // catalog entry, so recursive planning gets a stable server-side ID.
        if (className.equals("io.redspace.ironsspellbooks.jei.ScrollForgeRecipe")) {
            try {
                Object outputs = recipe.getClass().getMethod("scrollOutputs").invoke(recipe);
                ItemStack output = firstStack(outputs);
                if (!output.isEmpty()) {
                    Object machine = Enum.valueOf(
                            (Class<Enum>) Class.forName(
                                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe$Machine"),
                            "SCROLL_FORGE");
                    Object found = Class.forName(
                            "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog")
                            .getMethod("recipeForTarget", machine.getClass(), ItemStack.class)
                            .invoke(null, machine, output);
                    if (found instanceof Recipe<?> r) return r.getId();
                }
            } catch (Throwable e) {
                RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] Scroll Forge ID recovery failed", e);
            }
            return null;
        }
        if (isIronSpellBooksArcaneAnvilRecipe(className)) {
            try {
                Object tuple = recipe.getClass().getMethod("getRecipeItems").invoke(recipe);
                Object outputs = tuple.getClass().getMethod("c").invoke(tuple);
                ItemStack output = firstStack(outputs);
                if (!output.isEmpty()) {
                    Object machine = Enum.valueOf(
                            (Class<Enum>) Class.forName(
                                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe$Machine"),
                            "ARCANE_ANVIL");
                    Object found = Class.forName(
                            "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog")
                            .getMethod("recipeForTarget", machine.getClass(), ItemStack.class)
                            .invoke(null, machine, output);
                    if (found instanceof Recipe<?> r) return r.getId();
                }
            } catch (Throwable e) {
                RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] Arcane Anvil ID recovery failed", e);
            }
            return null;
        }

        if (recipe instanceof PmmoSalvageRecipe salvage) {
            return salvage.recipeId();
        }

        if (className.equals("dev.shadowsoffire.apotheosis.adventure.compat.GemCuttingCategory$GemCuttingRecipe")) {
            ItemStack output = readGemCuttingOutput(recipe);
            var virtualRecipe = output.isEmpty() ? null
                    : ApotheosisGemCuttingCatalog
                    .recipeForTarget(output);
            return virtualRecipe == null ? null : virtualRecipe.getId();
        }

        // Third-party recipes commonly expose an unmapped getId(), while
        // vanilla recipes may expose the SRG/mapped name in production.
        ResourceLocation standardId = StandardRecipeIdResolver.resolve(recipe);
        if (standardId != null) return unwrapJeiId(standardId);

        // getResourceLocation() fallback (common in non-Recipe objects)
        try {
            Method getRL = Reflect.findMethod(recipe.getClass(), "getResourceLocation", new Class<?>[0]);
            if (getRL != null) {
                Object result = getRL.invoke(recipe);
                if (result instanceof ResourceLocation id) return unwrapJeiId(id);
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] getResourceLocation failed", e); }

        // FA-specific: Ritual is a Java Record stored in FARegistries.RITUAL custom registry
        if (className.startsWith("com.stal111.forbidden_arcanus")) {
            ResourceLocation id = JeiForbiddenRitualIdentity.getFARitualId(recipe);
            if (id != null) return unwrapJeiId(id);
        }

        // TLM-specific: AltarRecipeWrapper wraps AltarRecipe but loses the ID
        if (className.equals("com.github.tartaricacid.touhoulittlemaid.compat.jei.altar.AltarRecipeWrapper")) {
            ResourceLocation id = getTlmWrapperRecipeId(recipe);
            if (id != null) return id;
        }

        // FarmingForBlockheads Market: IMarketEntry → UUID → ResourceLocation
        if (className.startsWith("net.blay09.mods.farmingforblockheads.")) {
            ResourceLocation id = getMarketEntryId(recipe);
            if (id != null) return id;
        }

        // CrabbersDelight: CrabTrapRecipeWrapper has no getId(), use input item as synthetic ID
        if (className.equals("alabaster.crabbersdelight.integration.jei.CrabTrapRecipeWrapper")) {
            try {
                Method getInput = recipe.getClass().getMethod("getInput");
                ItemStack input = (ItemStack) getInput.invoke(recipe);
                if (!input.isEmpty()) {
                    ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(input.getItem());
                    if (itemId != null) return new ResourceLocation("crabbersdelight", "crab_trap_loot/" + itemId.getNamespace() + "/" + itemId.getPath());
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] CrabTrapRecipeWrapper getId failed", e);
            }
            return null;
        }

        // JEI AnvilRecipe (repair, enchantment combine, rename)
        if (recipe instanceof IJeiAnvilRecipe anvilRecipe) {
            // JEI may omit the UID for non-craftable anvil pages. Returning
            // null here is an intentional unsupported result, not a resolver
            // failure, and must not emit a warning.
            return anvilRecipe.getUid();
        }

        // JEI's vanilla brewing display is not a Recipe and has no stable ID.
        // Resolve it against the server-side Forge brewing catalog by exact
        // input, reagent and output stacks (including potion NBT).
        if (className.toLowerCase(Locale.ROOT).contains("brewing")) {
            ResourceLocation brewingId = findBrewingCatalogId(recipe);
            if (brewingId != null) return brewingId;
        }

        RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] getRecipeId failed for {} — no strategy succeeded", className);
        return null;
    }

    static boolean isIronSpellBooksJeiRecipe(String className) {
        return className.equals("io.redspace.ironsspellbooks.jei.ScrollForgeRecipe")
                || isIronSpellBooksArcaneAnvilRecipe(className);
    }

    private static boolean isIronSpellBooksArcaneAnvilRecipe(String className) {
        return className.equals("io.redspace.ironsspellbooks.jei.ArcaneAnvilRecipe")
                || className.equals("io.redspace.ironsspellbooks.jei.ArcaneAnvilJeiRecipe");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static ResourceLocation ironSpellBooksRecipeId(String className, ItemStack output) {
        if (output == null || output.isEmpty()) return null;
        try {
            String machineName = className.endsWith("ScrollForgeRecipe")
                    ? "SCROLL_FORGE" : "ARCANE_ANVIL";
            Class<?> machineClass = Class.forName(
                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe$Machine");
            Object machine = Enum.valueOf((Class<Enum>) machineClass, machineName);
            Object found = Class.forName(
                    "com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog")
                    .getMethod("recipeForTarget", machineClass, ItemStack.class)
                    .invoke(null, machine, output);
            return found instanceof Recipe<?> recipe ? recipe.getId() : null;
        } catch (Throwable e) {
            RSIntegrationMod.LOGGER.debug(
                    "[RSI-JEI-Mixin] Iron's Spell Books displayed-output ID recovery failed", e);
            return null;
        }
    }

    private static ItemStack readGemCuttingOutput(Object recipe) {
        try {
            Field output = recipe.getClass().getDeclaredField("out");
            output.setAccessible(true);
            Object value = output.get(recipe);
            if (value instanceof ItemStack stack && !stack.isEmpty()) return stack.copy();
        } catch (ReflectiveOperationException ignored) {
        }
        for (Field field : recipe.getClass().getDeclaredFields()) {
            if (!ItemStack.class.isAssignableFrom(field.getType())) continue;
            try {
                field.setAccessible(true);
                ItemStack stack = (ItemStack) field.get(recipe);
                if (stack != null && !stack.isEmpty()) {
                    if (ApotheosisGemCuttingCatalog
                            .isUnsocketedGem(stack)) return stack.copy();
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
        return ItemStack.EMPTY;
    }

    private static ResourceLocation findBrewingCatalogId(Object display) {
        try {
            if (display instanceof mezz.jei.api.recipe.vanilla.IJeiBrewingRecipe brewing) {
                ItemStack output = brewing.getPotionOutput();
                for (ItemStack input : brewing.getPotionInputs()) {
                    for (ItemStack reagent : brewing.getIngredients()) {
                        ResourceLocation id = findBrewingCatalogId(input, reagent, output);
                        if (id != null) return id;
                    }
                }
                return null;
            }
            ItemStack input = firstStack(display, "getInput", "getInputs");
            ItemStack reagent = firstStack(display, "getIngredient", "getReagent");
            ItemStack output = firstStack(display, "getOutput", "getResult");
            return findBrewingCatalogId(input, reagent, output);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] brewing catalog ID lookup failed", e);
            return null;
        }
    }

    private static ResourceLocation findBrewingCatalogId(ItemStack input, ItemStack reagent,
                                                               ItemStack output) {
        if (input.isEmpty() || reagent.isEmpty() || output.isEmpty()) return null;
        if (Minecraft.getInstance().level != null) {
            VanillaBrewingCatalog
                    .ensureBuilt(Minecraft.getInstance().level);
        }
        return VanillaBrewingCatalog
                .findId(input, reagent, output);
    }

    private static ItemStack firstStack(Object object, String... methods) throws Exception {
        for (String name : methods) {
            try {
                Object value = object.getClass().getMethod(name).invoke(object);
                if (value instanceof ItemStack stack) return stack;
                if (value instanceof Iterable<?> iterable) {
                    for (Object element : iterable) if (element instanceof ItemStack stack) return stack;
                }
            } catch (NoSuchMethodException ignored) {}
        }
        return ItemStack.EMPTY;
    }

    // ── FA fingerprint cache (built once, like betterjei) ──────────────

    private static ResourceLocation getTlmWrapperRecipeId(Object wrapper) {
        try {
            // Get output from wrapper
            Method getOutput = wrapper.getClass().getMethod("getOutput");
            ItemStack output = (ItemStack) getOutput.invoke(wrapper);
            if (output.isEmpty()) return null;

            var level = Minecraft.getInstance().level;
            if (level == null) return null;

            // Access InitRecipes.ALTAR_CRAFTING recipe type
            Field f = TLMReflection.initRecipesClass.getField("ALTAR_CRAFTING");
            var recipeType = (RecipeType<?>) f.get(null);

            var access = level.registryAccess();
            @SuppressWarnings({"unchecked", "rawtypes"})
            List<Recipe<?>> recipes = (List) level.getRecipeManager().getAllRecipesFor((RecipeType) recipeType);
            for (Recipe<?> r : recipes) {
                if (ItemStack.isSameItemSameTags(r.getResultItem(access), output)) {
                    return r.getId();
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-JEI-Mixin] TLM altar recipe ID lookup failed", e);
        }
        return null;
    }

    static String getRecipeIdSafe(Object recipe) {
        ResourceLocation id = getRecipeId(recipe);
        return id != null ? id.toString() : "<null>";
    }

    static boolean isBirdcageEggDisplay(Object recipe) {
        return recipe != null && recipe.getClass().getName().equals(
                "com.sihenzhang.crockpot.integration.jei.ParrotLayingEggsRecipeCategory$ParrotLayingEggsRecipeWrapper");
    }

    /**
     * CrockPot exposes meat-to-egg entries only as JEI wrappers. Their minimum
     * output distinguishes ordinary meat (1..1) from monster meat (0..1).
     */
    private static ResourceLocation birdcageEggRecipeId(Object recipe) {
        if (!isBirdcageEggDisplay(recipe)) return null;
        try {
            Field min = recipe.getClass().getDeclaredField("min");
            min.setAccessible(true);
            return min.getInt(recipe) > 0
                    ? BirdcageEggCatalog.MEAT_EGG_ID
                    : BirdcageEggCatalog.MONSTER_MEAT_EGG_ID;
        } catch (ReflectiveOperationException e) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] Birdcage egg display ID recovery failed", e);
            return null;
        }
    }

    private static ResourceLocation getMarketEntryId(Object recipe) {
        try {
            Method getEntryId = Reflect.findMethod(recipe.getClass(),
                    "getEntryId", new Class<?>[0]);
            if (getEntryId != null) {
                Object result = getEntryId.invoke(recipe);
                if (result instanceof UUID uuid) {
                    return new ResourceLocation("farmingforblockheads", "market/" + uuid);
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-JEI-Mixin] getMarketEntryId failed", e);
        }
        return null;
    }
}
