package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * {@link RecipeAliasHooks} bridges for Create 6.0.8's vanilla-derived basin categories:
 * <ul>
 *     <li>{@code create:automatic_shapeless} -&gt; {@link CreateModIds#ID_MIXER}</li>
 *     <li>{@code create:automatic_packing} -&gt; {@link CreateModIds#ID_COMPACTING}</li>
 * </ul>
 *
 * <p>Preserves vanilla crafting-table ({@code ModType.GENERIC}) priority for normal crafting
 * requests ({@code dimension == null || position == null}): routing switches to the Create
 * basin machine ONLY when the request explicitly targets a bound Mechanical Mixer or
 * Compacting Mechanical Press (for example from JEI's {@code create:automatic_shapeless} or
 * {@code create:automatic_packing} category).</p>
 */
public final class CreateBasinAliasSupport {
    private static final AtomicBoolean REGISTERED = new AtomicBoolean(false);

    static final RecipeAliasHooks.AliasSupport AUTOMATIC_SHAPELESS = new RecipeAliasHooks.AliasSupport() {
        @Override
        public String aliasModTypeId() {
            return CreateModIds.ID_MIXER;
        }

        @Override
        public boolean isCompatibleRecipe(@Nullable Recipe<?> recipe) {
            return CreateBasinRecipes.isAutomaticShapelessRecipe(recipe);
        }

        @Override
        public boolean isRequestedAlias(
                ServerPlayer player,
                Recipe<?> recipe,
                @Nullable ResourceLocation dimension,
                @Nullable BlockPos position) {
            return isRequestedMixerAlias(player, recipe, dimension, position);
        }

        @Override
        public ItemStack convertResult(ItemStack original) {
            return original == null ? ItemStack.EMPTY : original.copy();
        }

        @Nullable
        @Override
        public List<IngredientSpec> adaptIngredientSpecs(
                @Nullable ModType type,
                @Nullable List<IngredientSpec> specs,
                Recipe<?> recipe,
                RegistryAccess access) {
            return isType(type, CreateModIds.ID_MIXER) ? stripEmptySpecs(specs) : specs;
        }

        @Nullable
        @Override
        public List<IngredientSpec> adaptIngredientSpecs(
                @Nullable List<IngredientSpec> specs,
                Recipe<?> recipe,
                RegistryAccess access) {
            return stripEmptySpecs(specs);
        }
    };

    static final RecipeAliasHooks.AliasSupport AUTOMATIC_PACKING = new RecipeAliasHooks.AliasSupport() {
        @Override
        public String aliasModTypeId() {
            return CreateModIds.ID_COMPACTING;
        }

        @Override
        public boolean isCompatibleRecipe(@Nullable Recipe<?> recipe) {
            return CreateBasinRecipes.isAutomaticPackingRecipe(recipe);
        }

        @Override
        public boolean isRequestedAlias(
                ServerPlayer player,
                Recipe<?> recipe,
                @Nullable ResourceLocation dimension,
                @Nullable BlockPos position) {
            return isRequestedCompactingAlias(player, recipe, dimension, position);
        }

        @Override
        public ItemStack convertResult(ItemStack original) {
            return original == null ? ItemStack.EMPTY : original.copy();
        }

        @Nullable
        @Override
        public List<IngredientSpec> adaptIngredientSpecs(
                @Nullable ModType type,
                @Nullable List<IngredientSpec> specs,
                Recipe<?> recipe,
                RegistryAccess access) {
            return isType(type, CreateModIds.ID_COMPACTING) ? stripEmptySpecs(specs) : specs;
        }

        @Nullable
        @Override
        public List<IngredientSpec> adaptIngredientSpecs(
                @Nullable List<IngredientSpec> specs,
                Recipe<?> recipe,
                RegistryAccess access) {
            return stripEmptySpecs(specs);
        }
    };

    private CreateBasinAliasSupport() {}

    public static void register() {
        if (!REGISTERED.compareAndSet(false, true)) return;
        RecipeAliasHooks.register(AUTOMATIC_SHAPELESS);
        RecipeAliasHooks.register(AUTOMATIC_PACKING);
    }

    static boolean isRequestedMixerAlias(
            @Nullable ServerPlayer player,
            @Nullable Recipe<?> recipe,
            @Nullable ResourceLocation dimension,
            @Nullable BlockPos position) {
        if (player == null || dimension == null || position == null
                || !CreateBasinRecipes.isAutomaticShapelessRecipe(recipe)) {
            return false;
        }
        ModType mixerType = ModType.findById(CreateModIds.ID_MIXER);
        if (mixerType == null) return false;
        if (hasBoundMachineAt(player, mixerType, dimension, position)) return true;

        ServerLevel level = resolveLoadedLevel(player, dimension);
        return level != null && CreateBasinSupport.isMixerOverBasin(level, position);
    }

    static boolean isRequestedCompactingAlias(
            @Nullable ServerPlayer player,
            @Nullable Recipe<?> recipe,
            @Nullable ResourceLocation dimension,
            @Nullable BlockPos position) {
        if (player == null || dimension == null || position == null
                || !CreateBasinRecipes.isAutomaticPackingRecipe(recipe)) {
            return false;
        }
        ModType compactingType = ModType.findById(CreateModIds.ID_COMPACTING);
        if (compactingType == null) return false;
        if (hasBoundMachineAt(player, compactingType, dimension, position)) return true;

        ServerLevel level = resolveLoadedLevel(player, dimension);
        return level != null && CreateBasinSupport.isPressOverBasin(level, position);
    }

    private static boolean hasBoundMachineAt(
            ServerPlayer player, ModType type, ResourceLocation dim, BlockPos pos) {
        try {
            return AltarBindingRegistry.getBoundMachinesForType(player, type).stream()
                    .anyMatch(machine -> dim.equals(machine.dim()) && pos.equals(machine.pos()));
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Nullable
    private static ServerLevel resolveLoadedLevel(ServerPlayer player, ResourceLocation dim) {
        if (player.getServer() == null) return null;
        return player.getServer().getLevel(ResourceKey.create(Registries.DIMENSION, dim));
    }

    private static boolean isType(@Nullable ModType type, String id) {
        return type != null && id.equals(type.id());
    }

    @Nullable
    static List<IngredientSpec> stripEmptySpecs(@Nullable List<IngredientSpec> specs) {
        if (specs == null) return null;
        List<IngredientSpec> cleaned = new ArrayList<>(specs.size());
        for (IngredientSpec spec : specs) {
            if (spec != null && !spec.isEmpty()) cleaned.add(spec);
        }
        return cleaned.isEmpty() ? null : List.copyOf(cleaned);
    }
}
