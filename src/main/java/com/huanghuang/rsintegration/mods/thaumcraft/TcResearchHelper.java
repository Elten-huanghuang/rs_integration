package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.util.ModIds;
import dev.tc4port.thaumcraft.api.aspect.AspectApi;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.player.PlayerKnowledgeApi;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingRecipe;
import dev.tc4port.thaumcraft.api.research.ResearchApi;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.api.research.ResearchRequirement;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared Thaumcraft 4R research unlock, aspect formatting, and bound RS network lookup helpers.
 *
 * <p>Research gating uses Thaumcraft's {@link ResearchApi} (online players) and
 * {@link PlayerKnowledgeApi#savedView(MinecraftServer, UUID)} (offline owner UUID fallback)
 * without touching {@code RecipeStageGate}.</p>
 */
public final class TcResearchHelper {
    private TcResearchHelper() {}

    public static Optional<ResearchKey> requiredKey(@Nullable Recipe<?> recipe) {
        if (recipe instanceof ArcaneCraftingRecipe arcane) {
            return extractKey(arcane.research());
        }
        if (recipe instanceof CrucibleRecipe crucible) {
            return extractKey(crucible.research());
        }
        if (recipe instanceof InfusionRecipe infusion) {
            return extractKey(infusion.research());
        }
        return Optional.empty();
    }

    public static Optional<ResearchKey> extractKey(@Nullable ResearchRequirement requirement) {
        if (requirement == null || !requirement.isRequired()) {
            return Optional.empty();
        }
        return requirement.key();
    }

    public static boolean isComplete(@Nullable Player player, @Nullable ResearchRequirement requirement) {
        Optional<ResearchKey> key = extractKey(requirement);
        return key.isEmpty() || isComplete(player, key.get());
    }

    public static boolean isComplete(@Nullable Player player, @Nullable ResearchKey key) {
        if (key == null) return true;
        if (player == null) return false;
        return ResearchApi.isComplete(player, key);
    }

    public static boolean isComplete(@Nullable ServerPlayer onlinePlayer,
                                     @Nullable MinecraftServer server,
                                     @Nullable UUID ownerId,
                                     @Nullable ResearchRequirement requirement) {
        Optional<ResearchKey> key = extractKey(requirement);
        return key.isEmpty() || isComplete(onlinePlayer, server, ownerId, key.get());
    }

    public static boolean isComplete(@Nullable ServerPlayer onlinePlayer,
                                     @Nullable MinecraftServer server,
                                     @Nullable UUID ownerId,
                                     @Nullable ResearchKey key) {
        if (key == null) return true;
        if (onlinePlayer != null) {
            return ResearchApi.isComplete(onlinePlayer, key);
        }
        if (server == null || ownerId == null) {
            return false;
        }
        ServerPlayer resolved = server.getPlayerList().getPlayer(ownerId);
        if (resolved != null) {
            return ResearchApi.isComplete(resolved, key);
        }
        return PlayerKnowledgeApi.savedView(server, ownerId)
                .map(view -> view.completedResearch().contains(key))
                .orElse(false);
    }

    public static boolean isRecipeUnlocked(@Nullable Player player, @Nullable Recipe<?> recipe) {
        Optional<ResearchKey> key = requiredKey(recipe);
        return key.isEmpty() || isComplete(player, key.get());
    }

    public static boolean isRecipeUnlocked(@Nullable ServerPlayer onlinePlayer,
                                           @Nullable MinecraftServer server,
                                           @Nullable UUID ownerId,
                                           @Nullable Recipe<?> recipe) {
        Optional<ResearchKey> key = requiredKey(recipe);
        return key.isEmpty() || isComplete(onlinePlayer, server, ownerId, key.get());
    }

    /** Localized research display name with a readable serialized-key fallback. */
    public static Component displayName(@Nullable ResearchKey key) {
        if (key == null) return Component.empty();
        return Component.translatableWithFallback(key.nameTranslationKey(), key.serialized());
    }

    /** Readable aspect label (safe in both runtime and headless unit tests). */
    public static String aspectLabel(AspectId aspect) {
        if (aspect == null) return "";
        try {
            if (AspectApi.contains(aspect)) {
                String text = AspectApi.tooltipName(aspect).getString();
                if (text != null && !text.isBlank()) return text;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test or unloaded registry fallback.
        }
        String path = aspect.value().getPath();
        if (path.isEmpty()) return aspect.serialized();
        return Character.toUpperCase(path.charAt(0)) + path.substring(1);
    }

    /** Formats missing whole essentia amounts, e.g. {@code "Ignis x8, Ordo x4"}. */
    public static String formatMissingAspects(Map<AspectId, Integer> missing) {
        if (missing == null || missing.isEmpty()) return "";
        List<Map.Entry<AspectId, Integer>> entries = new ArrayList<>(missing.entrySet());
        entries.sort(Comparator.comparing(e -> e.getKey().serialized()));
        List<String> parts = new ArrayList<>(entries.size());
        for (Map.Entry<AspectId, Integer> entry : entries) {
            if (entry.getValue() == null || entry.getValue() <= 0) continue;
            parts.add(aspectLabel(entry.getKey()) + " x" + entry.getValue());
        }
        return String.join(", ", parts);
    }

    /** Formats missing centivis amounts as whole/decimal Vis, e.g. {@code "Aer x2.50, Ordo x5"}. */
    public static String formatMissingCentivis(Map<AspectId, Long> missingCentivis) {
        if (missingCentivis == null || missingCentivis.isEmpty()) return "";
        List<Map.Entry<AspectId, Long>> entries = new ArrayList<>(missingCentivis.entrySet());
        entries.sort(Comparator.comparing(e -> e.getKey().serialized()));
        List<String> parts = new ArrayList<>(entries.size());
        for (Map.Entry<AspectId, Long> entry : entries) {
            Long cv = entry.getValue();
            if (cv == null || cv <= 0L) continue;
            parts.add(aspectLabel(entry.getKey()) + " x" + formatCentivisAsVis(cv));
        }
        return String.join(", ", parts);
    }

    public static String formatCentivisAsVis(long centivis) {
        if (centivis <= 0L) return "0";
        if (centivis % 100L == 0L) {
            return Long.toString(centivis / 100L);
        }
        return String.format(Locale.ROOT, "%.2f", centivis / 100.0D);
    }

    /**
     * Safely resolves the bound RS network (opaque {@code INetwork}) without linking any
     * Refined Storage classes when Refined Storage is absent (e.g., Beyond Dimensions-only setups).
     */
    @Nullable
    public static Object resolveBoundRsNetwork(@Nullable ServerPlayer player,
                                               @Nullable ResourceKey<Level> dimension,
                                               @Nullable BlockPos pos) {
        if (player == null) return null;
        ModList mods = ModList.get();
        if (mods == null || !mods.isLoaded(ModIds.REFINED_STORAGE)) return null;
        try {
            return RsNetworkBridge.resolve(player, dimension, pos);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** Isolated nested helper so RS classes are never verified when Refined Storage is absent. */
    private static final class RsNetworkBridge {
        @Nullable
        static Object resolve(ServerPlayer player,
                              @Nullable ResourceKey<Level> dimension,
                              @Nullable BlockPos pos) {
            if (dimension != null && pos != null) {
                Object bound = com.huanghuang.rsintegration.network.binding.RSAltarBindingResolver
                        .resolveNetworkForAltar(player, dimension, pos);
                if (bound != null) return bound;
            }
            return com.huanghuang.rsintegration.network.RSIntegrationNetwork
                    .resolveNetworkFromPlayer(player);
        }
    }
}
