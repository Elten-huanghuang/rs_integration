package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipeBuilder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Server-safe on-demand lookup for Create JEI's synthetic {@code *_using_deployer} recipe IDs.
 *
 * <p>Create's JEI integration converts {@link ManualApplicationRecipe} (via
 * {@code ManualApplicationRecipe.asDeploying}) and {@link SandPaperPolishingRecipe} (via
 * {@code DeployerApplicationRecipe.convert}, which calls {@code Minecraft.getInstance()}!)
 * into synthetic {@link DeployerApplicationRecipe} instances carrying a {@code _using_deployer}
 * suffix that does not exist in {@code RecipeManager}. This resolver reconstructs those recipes
 * purely on the server side without touching any client classes, preserving every probability
 * entry and {@code keepHeldItem} flag.</p>
 */
public final class CreateDeployRecipeLookup {
    public static final String USING_DEPLOYER_SUFFIX = "_using_deployer";
    private static final String LOOKUP_ID = "create_deployer_converted";
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    private CreateDeployRecipeLookup() {}

    public static void registerLookups() {
        if (REGISTERED.compareAndSet(false, true)) {
            VirtualRecipeCatalogs.server().registerLookup(LOOKUP_ID, CreateDeployRecipeLookup::resolve);
        }
    }

    public static boolean isSyntheticDeployingId(@Nullable ResourceLocation id) {
        return id != null && id.getPath().endsWith(USING_DEPLOYER_SUFFIX)
                && id.getPath().length() > USING_DEPLOYER_SUFFIX.length();
    }

    @Nullable
    public static ResourceLocation stripUsingDeployerSuffix(@Nullable ResourceLocation id) {
        if (!isSyntheticDeployingId(id)) return null;
        String basePath = id.getPath().substring(0, id.getPath().length() - USING_DEPLOYER_SUFFIX.length());
        return new ResourceLocation(id.getNamespace(), basePath);
    }

    @Nullable
    public static Recipe<?> resolve(@Nullable Level level, @Nullable ResourceLocation id) {
        if (level == null || !isSyntheticDeployingId(id)) return null;
        ResourceLocation baseId = stripUsingDeployerSuffix(id);
        if (baseId == null) return null;
        Recipe<?> source = level.getRecipeManager().byKey(baseId).orElse(null);
        return convertServerSafe(source, id);
    }

    /**
     * Resolves either a real {@code RecipeManager} entry or a synthetic {@code *_using_deployer}
     * ID back to the authoritative backing {@link Recipe} in {@code RecipeManager}.
     */
    @Nullable
    public static Recipe<?> resolveBackingRecipe(@Nullable Level level, @Nullable ResourceLocation id) {
        if (level == null || id == null) return null;
        Recipe<?> direct = level.getRecipeManager().byKey(id).orElse(null);
        if (direct != null) return direct;
        ResourceLocation baseId = stripUsingDeployerSuffix(id);
        if (baseId == null) return null;
        Recipe<?> backing = level.getRecipeManager().byKey(baseId).orElse(null);
        if (backing == null || CreateExclusionRules.isExcludedRecipe(backing)) return null;
        return (backing instanceof ManualApplicationRecipe || backing instanceof SandPaperPolishingRecipe)
                ? backing : null;
    }

    /**
     * Server-safe equivalent of Create's {@code DeployerApplicationRecipe.convert} and
     * {@code ManualApplicationRecipe.asDeploying} with zero client class references.
     */
    @Nullable
    public static DeployerApplicationRecipe convertServerSafe(
            @Nullable Recipe<?> source, ResourceLocation syntheticId) {
        return convertServerSafe(source, syntheticId, DeployerApplicationRecipe::new);
    }

    @Nullable
    static DeployerApplicationRecipe convertServerSafe(
            @Nullable Recipe<?> source,
            ResourceLocation syntheticId,
            ProcessingRecipeBuilder.ProcessingRecipeFactory<DeployerApplicationRecipe> factory) {
        if (source == null || syntheticId == null || factory == null || CreateExclusionRules.isExcludedRecipe(source)) {
            return null;
        }
        if (source instanceof ManualApplicationRecipe manual) {
            return buildDeployingCopy(
                    syntheticId,
                    manual.getProcessedItem(),
                    manual.getRequiredHeldItem(),
                    manual.shouldKeepHeldItem(),
                    manual,
                    factory);
        }
        if (source instanceof SandPaperPolishingRecipe polishing) {
            if (polishing.getIngredients().isEmpty()) return null;
            return buildDeployingCopy(
                    syntheticId,
                    polishing.getIngredients().get(0),
                    CreateDeployToolSemantics.sandPaperIngredient(),
                    false,
                    polishing,
                    factory);
        }
        return null;
    }

    @Nullable
    private static DeployerApplicationRecipe buildDeployingCopy(
            ResourceLocation syntheticId,
            @Nullable Ingredient base,
            @Nullable Ingredient held,
            boolean keepHeldItem,
            ProcessingRecipe<?> source,
            ProcessingRecipeBuilder.ProcessingRecipeFactory<DeployerApplicationRecipe> factory) {
        if (base == null || base.isEmpty() || held == null || held.isEmpty()) return null;
        ProcessingRecipeBuilder<DeployerApplicationRecipe> builder =
                new ProcessingRecipeBuilder<>(factory, syntheticId)
                        .require(base)
                        .require(held);
        if (keepHeldItem) {
            builder.toolNotConsumed();
        }
        boolean addedOutput = false;
        for (ProcessingOutput output : source.getRollableResults()) {
            if (output == null || output.getStack().isEmpty()) continue;
            builder.output(output);
            addedOutput = true;
        }
        return addedOutput ? builder.build() : null;
    }
}
