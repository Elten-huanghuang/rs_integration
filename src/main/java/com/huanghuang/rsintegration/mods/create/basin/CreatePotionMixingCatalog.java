package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.tree.RecipePreviewHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.fluids.potion.PotionMixingRecipes;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Server-authoritative catalog bridging Create 6.0.8's dynamic {@link PotionMixingRecipes#ALL}
 * ({@code create:automatic_brewing}) into RSI's {@link VirtualRecipeCatalogs} and
 * {@link RecipePreviewHooks}.
 *
 * <p>Each dynamic brewing recipe consumes {@code 1000 mB} input fluid (vanilla
 * {@code minecraft:water} for plain water bottles, or {@code create:potion} carrying
 * {@code Potion}/{@code Bottle}/{@code CustomPotionEffects} NBT) plus {@code 1} brewing
 * reagent under {@code HeatCondition.HEATED} to produce {@code 1000 mB} output potion fluid.
 * Lookups always resolve the server-authoritative {@link MixingRecipe} by ID and never trust
 * client-supplied outputs.</p>
 */
public final class CreatePotionMixingCatalog {
    public static final String CATALOG_ID = "create_potion_mixing";
    public static final int BREWING_BATCH_AMOUNT_MB = 1000;
    public static final int BOTTLES_PER_BATCH =
            BREWING_BATCH_AMOUNT_MB / CreateFluidIngredients.POTION_BOTTLE_AMOUNT;

    private static final String VANILLA_PREFIX = "potion_mixing_vanilla_";
    private static final String MODDED_PREFIX = "potion_mixing_modded_";

    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);
    @Nullable
    private static volatile List<MixingRecipe> testOverrideRecipes;
    @Nullable
    private static volatile Map<ResourceLocation, MixingRecipe> cachedById;

    private CreatePotionMixingCatalog() {}

    /**
     * Installs both incremental indexing (for {@code RecipeIndex} / recursive planning) and
     * live on-demand lookup (for {@code CraftRecipeResolver}) plus preview recipe resolution.
     */
    public static void registerCatalog(VirtualRecipeCatalogs registry) {
        if (registry == null) return;
        if (registry == VirtualRecipeCatalogs.server() && !REGISTERED.compareAndSet(false, true)) {
            return;
        }
        RecipePreviewHooks.registerProvider(new RecipePreviewHooks.Provider() {
            @Override
            public boolean handles(ResourceLocation recipeId) {
                return isPotionMixingId(recipeId);
            }

            @Override
            @Nullable
            public Recipe<?> resolveRecipe(Level level, ResourceLocation recipeId) {
                return resolve(level, recipeId);
            }
        });
        registry.register(
                CATALOG_ID,
                65,
                CreatePotionMixingCatalog::openCatalog,
                CreatePotionMixingCatalog::invalidate,
                null);
        registry.registerLookup(CATALOG_ID, CreatePotionMixingCatalog::resolve);
    }

    public static boolean isPotionMixingId(@Nullable ResourceLocation id) {
        return isPotionMixingId(id, CreateKineticSupport.allowBrewingInMixer());
    }

    /** 带显式 {@code allowBrewingInMixer} 开关的纯逻辑重载，供配置热切与单元测试验证。 */
    public static boolean isPotionMixingId(@Nullable ResourceLocation id, boolean allowBrewingInMixer) {
        if (id == null || !allowBrewingInMixer) return false;
        if (CreateModIds.MOD_ID.equals(id.getNamespace())) {
            String path = id.getPath();
            if (path.startsWith(VANILLA_PREFIX) || path.startsWith(MODDED_PREFIX)) {
                return true;
            }
        }
        return byIdMap().containsKey(id);
    }

    /** Returns all server-authoritative dynamic potion mixing recipes when enabled by config. */
    public static List<MixingRecipe> allRecipes() {
        return allRecipes(CreateKineticSupport.allowBrewingInMixer());
    }

    /** Pure overload taking an explicit {@code allowBrewingInMixer} flag for unit tests. */
    public static List<MixingRecipe> allRecipes(boolean allowBrewingInMixer) {
        if (!allowBrewingInMixer) return List.of();
        List<MixingRecipe> override = testOverrideRecipes;
        if (override != null) return override;
        try {
            List<MixingRecipe> nativeAll = PotionMixingRecipes.ALL;
            return nativeAll == null ? List.of() : List.copyOf(nativeAll);
        } catch (RuntimeException | LinkageError ignored) {
            return List.of();
        }
    }

    /** Resolves a server-authoritative potion mixing recipe by ID when brewing is enabled. */
    @Nullable
    public static MixingRecipe resolve(@Nullable Level level, @Nullable ResourceLocation id) {
        return resolve(id, CreateKineticSupport.allowBrewingInMixer());
    }

    /** Pure overload for unit testing config gating and server-authoritative lookup. */
    @Nullable
    public static MixingRecipe resolve(@Nullable ResourceLocation id, boolean allowBrewingInMixer) {
        if (id == null || !allowBrewingInMixer) return null;
        MixingRecipe found = byIdMap().get(id);
        return (found == null || CreateExclusionRules.isExcludedRecipe(found)) ? null : found;
    }

    /** Converts 1 potion bottle to its exact 250 mB Create fluid representation. */
    public static FluidStack bottleToFluid(@Nullable ItemStack bottle) {
        return CreateFluidIngredients.fluidFromPotionBottle(bottle);
    }

    /** Converts 4 identical potion bottles (= 1000 mB) to a full brewing-batch fluid stack. */
    public static FluidStack bottleToBrewingBatchFluid(@Nullable ItemStack bottle) {
        FluidStack single = CreateFluidIngredients.fluidFromPotionBottle(bottle);
        if (single.isEmpty()) return FluidStack.EMPTY;
        FluidStack batch = single.copy();
        batch.setAmount(BREWING_BATCH_AMOUNT_MB);
        return batch;
    }

    /** Returns the primary 1000 mB output fluid of a potion mixing recipe, or EMPTY if invalid. */
    public static FluidStack outputFluidOf(@Nullable MixingRecipe recipe) {
        if (recipe == null || recipe.getFluidResults().isEmpty()) return FluidStack.EMPTY;
        FluidStack out = recipe.getFluidResults().get(0);
        return out == null ? FluidStack.EMPTY : out.copy();
    }

    public static synchronized void invalidate() {
        cachedById = null;
    }

    /** Package-private test hook allowing headless unit tests to supply synthetic potion recipes. */
    static synchronized void setTestRecipes(@Nullable List<MixingRecipe> recipes) {
        testOverrideRecipes = recipes == null ? null : List.copyOf(recipes);
        cachedById = null;
    }

    private static Map<ResourceLocation, MixingRecipe> byIdMap() {
        Map<ResourceLocation, MixingRecipe> existing = cachedById;
        if (existing != null) return existing;
        synchronized (CreatePotionMixingCatalog.class) {
            existing = cachedById;
            if (existing != null) return existing;
            List<MixingRecipe> all = allRecipes(true);
            if (all.isEmpty()) {
                cachedById = Map.of();
                return cachedById;
            }
            Map<ResourceLocation, MixingRecipe> map = new LinkedHashMap<>(all.size());
            for (MixingRecipe recipe : all) {
                if (recipe != null && recipe.getId() != null) {
                    map.putIfAbsent(recipe.getId(), recipe);
                }
            }
            cachedById = Collections.unmodifiableMap(map);
            return cachedById;
        }
    }

    private static VirtualRecipeCatalogs.Work openCatalog(VirtualRecipeCatalogs.Capture capture) {
        List<MixingRecipe> recipes = allRecipes();
        if (recipes.isEmpty()) {
            return shouldYield -> true;
        }
        ModType mixerType = ModType.byId(CreateModIds.ID_MIXER);
        return VirtualRecipeCatalogs.entries(recipes::iterator, recipe -> {
            if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)) return;
            FluidStack outFluid = outputFluidOf(recipe);
            if (outFluid.isEmpty()) return;
            ItemStack token = CreateFluidIngredients.tokenFromFluid(outFluid);
            if (token.isEmpty()) return;
            RecipeCatalogEntry entry = new RecipeCatalogEntry(
                    recipe, mixerType, CreateModIds.RECIPE_TYPE_MIXING, true);
            capture.addDeterministicEntry(entry, token);
        });
    }
}
