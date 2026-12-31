package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Binding;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.aspect.VisCostSource;
import dev.tc4port.thaumcraft.api.machine.CrucibleApi;
import dev.tc4port.thaumcraft.api.machine.CrucibleWaterUse;
import dev.tc4port.thaumcraft.api.machine.InfusionMatrixApi;
import dev.tc4port.thaumcraft.api.machine.InfusionRunState;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingApi;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingRecipe;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.api.vis.VisStorage;
import dev.tc4port.thaumcraft.api.vis.VisStorageCapabilities;
import dev.tc4port.thaumcraft.api.wand.WandCapabilities;
import dev.tc4port.thaumcraft.api.wand.WandTool;
import dev.tc4port.thaumcraft.api.wand.WandView;
import dev.tc4port.thaumcraft.api.wand.WandVis;
import dev.tc4port.thaumcraft.block.entity.ArcaneWorktableBlockEntity;
import dev.tc4port.thaumcraft.block.entity.CrucibleBlockEntity;
import dev.tc4port.thaumcraft.block.entity.InfusionMatrixBlockEntity;
import dev.tc4port.thaumcraft.block.entity.ThaumatoriumBlockEntity;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Plan-time prerequisite & advisory checks for Thaumcraft 4R Arcane Worktable, Crucible /
 * Thaumatorium, and Infusion Altar crafts across all planned steps (including intermediate steps).
 */
public final class TcPlanWarnings {
    private static final int ESSENTIA_SEARCH_RANGE = 12;
    private static final int DEFAULT_CRUCIBLE_WATER_COST = 50;

    private static final AbstractContainerMenu DUMMY_MENU = new AbstractContainerMenu(null, -1) {
        @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player player) { return false; }
    };

    private TcPlanWarnings() {}

    public static void register() {
        CraftPrerequisiteChecks.SERVER.registerPreview(
                TcPlanWarnings::previewArcane, true, ModIds.THAUMCRAFT_ARCANE);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                TcPlanWarnings::previewCrucible, true, ModIds.THAUMCRAFT_CRUCIBLE);
        CraftPrerequisiteChecks.SERVER.registerPreview(
                TcPlanWarnings::previewInfusion, true, ModIds.THAUMCRAFT_INFUSION);
    }

    // ── Arcane Worktable preview ────────────────────────────────

    static Preview previewArcane(Binding binding, List<PlanStep> steps) {
        ServerPlayer player = binding.player();
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        List<StepRecipe<ArcaneCraftingRecipe>> arcaneSteps = collectTypedSteps(
                player, binding.recipe(), steps, ArcaneCraftingRecipe.class);
        if (checkMissingResearch(player, arcaneSteps, warnings)) {
            blocked = true;
        }

        ServerLevel level = resolveLoadedLevel(player, binding.dimension(), binding.position());
        if (level == null || binding.position() == null) {
            return Preview.of(warnings, blocked);
        }

        BlockEntity be = level.getBlockEntity(binding.position());
        if (!(be instanceof ArcaneWorktableBlockEntity worktable)) {
            return Preview.of(warnings, blocked);
        }

        ItemStack wand = worktable.getItem(ArcaneWorktableBlockEntity.WAND_SLOT);
        if (!isValidArcaneWand(wand)) {
            warnings.add(Component.translatable("warning.rs_integration.thaumcraft.missing_wand"));
            return Preview.of(warnings, true);
        }

        Map<AspectId, Long> totalRequiredCentivis = new LinkedHashMap<>();
        for (StepRecipe<ArcaneCraftingRecipe> entry : arcaneSteps) {
            Map<AspectId, Integer> perCraft = estimateEffectiveCentivis(entry.recipe(), wand, player);
            accumulateScaledCentivis(totalRequiredCentivis, perCraft, entry.batches());
        }

        if (!totalRequiredCentivis.isEmpty()) {
            Map<AspectId, Integer> availableCentivis = readWandCentivis(wand);
            Map<AspectId, Long> missing = computeMissingCentivis(availableCentivis, totalRequiredCentivis);
            if (!missing.isEmpty()) {
                warnings.add(Component.translatable(
                        "warning.rs_integration.thaumcraft.insufficient_vis",
                        TcResearchHelper.formatMissingCentivis(missing)));
                blocked = true;
            }
        }
        return Preview.of(warnings, blocked);
    }

    // ── Crucible / Thaumatorium preview ─────────────────────────

    static Preview previewCrucible(Binding binding, List<PlanStep> steps) {
        ServerPlayer player = binding.player();
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        List<StepRecipe<CrucibleRecipe>> crucibleSteps = collectTypedSteps(
                player, binding.recipe(), steps, CrucibleRecipe.class);
        if (checkMissingResearch(player, crucibleSteps, warnings)) {
            blocked = true;
        }

        ServerLevel level = resolveLoadedLevel(player, binding.dimension(), binding.position());
        BlockPos pos = binding.position();
        if (level == null || pos == null) {
            return Preview.of(warnings, blocked);
        }

        Map<AspectId, Integer> totalRequiredAspects = new LinkedHashMap<>();
        for (StepRecipe<CrucibleRecipe> entry : crucibleSteps) {
            accumulateScaledAspects(totalRequiredAspects, entry.recipe().aspects(), entry.batches());
        }

        BlockEntity be = level.getBlockEntity(pos);
        Object rsNetwork = TcResearchHelper.resolveBoundRsNetwork(player, level.dimension(), pos);

        if (be instanceof CrucibleBlockEntity crucible) {
            if (!crucible.boiling()) {
                warnings.add(Component.translatable("warning.rs_integration.thaumcraft.crucible_not_boiling"));
                blocked = true;
            }
            long totalWaterNeeded = 0L;
            for (StepRecipe<CrucibleRecipe> entry : crucibleSteps) {
                int perCraftWater = CrucibleApi.previewWaterCost(
                        level, pos, CrucibleWaterUse.CRAFT, entry.recipe().getId(), null)
                        .orElse(DEFAULT_CRUCIBLE_WATER_COST);
                totalWaterNeeded = SaturatingLongMath.add(
                        totalWaterNeeded,
                        SaturatingLongMath.multiply(Math.max(0, perCraftWater), entry.batches()));
            }
            if (totalWaterNeeded > 0L && crucible.water() < totalWaterNeeded) {
                warnings.add(Component.translatable(
                        "warning.rs_integration.thaumcraft.crucible_insufficient_water",
                        crucible.water(), totalWaterNeeded));
                blocked = true;
            }
            if (!totalRequiredAspects.isEmpty()) {
                Map<AspectId, Long> available = TcEssentiaProbe.scanAvailable(
                        level, pos, ESSENTIA_SEARCH_RANGE, rsNetwork, crucible.aspects());
                Map<AspectId, Integer> missing = TcEssentiaProbe.missing(available, totalRequiredAspects);
                if (!missing.isEmpty()) {
                    warnings.add(Component.translatable(
                            "warning.rs_integration.thaumcraft.insufficient_essentia",
                            TcResearchHelper.formatMissingAspects(missing)));
                    blocked = true;
                }
            }
        } else if (be instanceof ThaumatoriumBlockEntity thaumatorium) {
            if (!thaumatorium.heated()) {
                warnings.add(Component.translatable("warning.rs_integration.thaumcraft.thaumatorium_not_heated"));
                blocked = true;
            }
            if (thaumatorium.poweredForDisplay()) {
                warnings.add(Component.translatable("warning.rs_integration.thaumcraft.thaumatorium_redstone_paused"));
                blocked = true;
            }
            if (!totalRequiredAspects.isEmpty()) {
                Map<AspectId, Long> available = TcEssentiaProbe.scanAvailable(
                        level, pos, ESSENTIA_SEARCH_RANGE, rsNetwork, thaumatorium.essentia());
                Map<AspectId, Integer> missing = TcEssentiaProbe.missing(available, totalRequiredAspects);
                if (!missing.isEmpty()) {
                    warnings.add(Component.translatable(
                            "warning.rs_integration.thaumcraft.insufficient_essentia",
                            TcResearchHelper.formatMissingAspects(missing)));
                    blocked = true;
                }
            }
        }
        return Preview.of(warnings, blocked);
    }

    // ── Infusion Altar preview ──────────────────────────────────

    static Preview previewInfusion(Binding binding, List<PlanStep> steps) {
        ServerPlayer player = binding.player();
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;

        List<StepRecipe<InfusionRecipe>> infusionSteps = collectTypedSteps(
                player, binding.recipe(), steps, InfusionRecipe.class);
        if (checkMissingResearch(player, infusionSteps, warnings)) {
            blocked = true;
        }

        ServerLevel level = resolveLoadedLevel(player, binding.dimension(), binding.position());
        BlockPos pos = binding.position();
        if (level == null || pos == null) {
            return Preview.of(warnings, blocked);
        }

        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof InfusionMatrixBlockEntity matrix)) {
            return Preview.of(warnings, blocked);
        }

        if (!matrix.validLocation()) {
            warnings.add(Component.translatable("warning.rs_integration.thaumcraft.infusion_invalid_structure"));
            blocked = true;
        }

        Optional<InfusionRunState> stateOpt = InfusionMatrixApi.state(level, pos);
        if (stateOpt.isEmpty() || !stateOpt.get().active()) {
            warnings.add(Component.translatable("warning.rs_integration.thaumcraft.infusion_not_active"));
            blocked = true;
        }

        int maxComponents = 0;
        int maxInstability = 0;
        Map<AspectId, Integer> totalRequiredAspects = new LinkedHashMap<>();
        int symmetry = matrix.symmetry();

        for (StepRecipe<InfusionRecipe> entry : infusionSteps) {
            InfusionRecipe inf = entry.recipe();
            maxComponents = Math.max(maxComponents, inf.pedestalComponents().size());
            int effectiveInstability = effectiveInfusionInstability(symmetry, inf.instability());
            maxInstability = Math.max(maxInstability, effectiveInstability);
            accumulateScaledAspects(totalRequiredAspects, inf.aspects(), entry.batches());
        }

        TcInfusionPedestalLayout layout = TcInfusionPedestalLayout.scan(level, pos);
        int emptyPedestals = layout.emptySurroundingPedestals(level).size();
        if (emptyPedestals < maxComponents) {
            warnings.add(Component.translatable(
                    "warning.rs_integration.thaumcraft.infusion_insufficient_pedestals",
                    maxComponents, emptyPedestals));
            blocked = true;
        }

        if (!totalRequiredAspects.isEmpty()) {
            // InfusionMatrixBlockEntity only draws from physical EssentiaCapabilities.SOURCE blocks
            // within range 12 (e.g., Resonant Essentia Jar or adjacent infusion_provider); pass null
            // for rsNetwork so remote RS fluids without a nearby provider are never falsely counted.
            Map<AspectId, Long> available = TcEssentiaProbe.scanAvailable(
                    level, pos, ESSENTIA_SEARCH_RANGE, null, null);
            Map<AspectId, Integer> missing = TcEssentiaProbe.missing(available, totalRequiredAspects);
            if (!missing.isEmpty()) {
                warnings.add(Component.translatable(
                        "warning.rs_integration.thaumcraft.insufficient_essentia",
                        TcResearchHelper.formatMissingAspects(missing)));
                blocked = true;
            }
        }

        // Non-blocking advisory when predicted instability > 0.
        if (maxInstability > 0) {
            warnings.add(Component.translatable(
                    "warning.rs_integration.thaumcraft.infusion_instability_advisory",
                    maxInstability));
        }

        return Preview.of(warnings, blocked);
    }

    // ── Shared pure / testable helpers ──────────────────────────

    public static boolean isValidArcaneWand(@Nullable ItemStack wand) {
        if (wand == null || wand.isEmpty()) return false;
        WandTool tool = wand.getCapability(WandCapabilities.TOOL).resolve().orElse(null);
        return tool != null && !tool.requiresBothHands() && tool.supportsArcaneCrafting();
    }

    public static Map<AspectId, Integer> readWandCentivis(@Nullable ItemStack wand) {
        if (wand == null || wand.isEmpty()) return Map.of();
        VisStorage storage = wand.getCapability(VisStorageCapabilities.ITEM).resolve().orElse(null);
        if (storage != null) {
            return storage.snapshot().currentCentivis();
        }
        WandTool tool = wand.getCapability(WandCapabilities.TOOL).resolve().orElse(null);
        if (tool != null) {
            Optional<WandView> view = tool.view();
            if (view.isPresent()) return view.get().visCentivis();
        }
        return Map.of();
    }

    public static Map<AspectId, Integer> estimateEffectiveCentivis(ArcaneCraftingRecipe recipe,
                                                                   ItemStack wand,
                                                                   @Nullable Player player) {
        TransientCraftingContainer grid = new TransientCraftingContainer(DUMMY_MENU, 3, 3);
        Map<AspectId, Integer> wholeVis = recipe.vis();
        Optional<Map<AspectId, Integer>> quoted = ArcaneCraftingApi.quote(recipe, grid, wholeVis);
        if (quoted.isPresent()) {
            return WandVis.cost(wand, player, quoted.get(), VisCostSource.ARCANE_WORKTABLE);
        }
        return WandVis.craftingCost(wand, player, wholeVis, VisCostSource.ARCANE_WORKTABLE);
    }

    /** Whole Vis -> centivis scaling ({@code 1 Vis = 100 cv}) with saturation. */
    static Map<AspectId, Long> wholeVisToCentivis(Map<AspectId, Integer> wholeVis, long batches) {
        Map<AspectId, Long> out = new LinkedHashMap<>();
        if (wholeVis == null || wholeVis.isEmpty()) return out;
        long mult = Math.max(1L, batches);
        for (Map.Entry<AspectId, Integer> entry : wholeVis.entrySet()) {
            Integer v = entry.getValue();
            if (v == null || v <= 0) continue;
            long cv = SaturatingLongMath.multiply(SaturatingLongMath.multiply(v, 100L), mult);
            out.merge(entry.getKey(), cv, SaturatingLongMath::add);
        }
        return out;
    }

    static void accumulateScaledCentivis(Map<AspectId, Long> target,
                                         @Nullable Map<AspectId, Integer> perCraftCentivis,
                                         long batches) {
        if (perCraftCentivis == null || perCraftCentivis.isEmpty()) return;
        long mult = Math.max(1L, batches);
        for (Map.Entry<AspectId, Integer> entry : perCraftCentivis.entrySet()) {
            Integer cv = entry.getValue();
            if (cv == null || cv <= 0) continue;
            long total = SaturatingLongMath.multiply(cv, mult);
            target.merge(entry.getKey(), total, SaturatingLongMath::add);
        }
    }

    static void accumulateScaledAspects(Map<AspectId, Integer> target,
                                        @Nullable Map<AspectId, Integer> perCraftAspects,
                                        long batches) {
        if (perCraftAspects == null || perCraftAspects.isEmpty()) return;
        long mult = Math.max(1L, batches);
        for (Map.Entry<AspectId, Integer> entry : perCraftAspects.entrySet()) {
            Integer amt = entry.getValue();
            if (amt == null || amt <= 0) continue;
            long scaled = SaturatingLongMath.multiply(amt, mult);
            long prev = target.getOrDefault(entry.getKey(), 0);
            int clamped = (int) Math.min(Integer.MAX_VALUE, SaturatingLongMath.add(prev, scaled));
            target.put(entry.getKey(), clamped);
        }
    }

    static Map<AspectId, Long> computeMissingCentivis(Map<AspectId, Integer> availableCentivis,
                                                      Map<AspectId, Long> requiredCentivis) {
        Map<AspectId, Long> missing = new LinkedHashMap<>();
        for (Map.Entry<AspectId, Long> entry : requiredCentivis.entrySet()) {
            long need = entry.getValue() == null ? 0L : entry.getValue();
            if (need <= 0L) continue;
            long have = availableCentivis == null ? 0L
                    : Math.max(0, availableCentivis.getOrDefault(entry.getKey(), 0));
            if (have < need) {
                missing.put(entry.getKey(), need - have);
            }
        }
        return missing;
    }

    /** Matches {@code InfusionMatrixBlockEntity#beginCraft}: {@code max(0, symmetry + recipeInstability)}. */
    static int effectiveInfusionInstability(int matrixSymmetry, int recipeInstability) {
        long sum = (long) matrixSymmetry + (long) recipeInstability;
        if (sum <= 0L) return 0;
        return (int) Math.min(Integer.MAX_VALUE, sum);
    }

    @Nullable
    private static ServerLevel resolveLoadedLevel(ServerPlayer player,
                                                  @Nullable ResourceLocation dim,
                                                  @Nullable BlockPos pos) {
        if (player == null || dim == null || pos == null) return null;
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        return level != null && level.isLoaded(pos) ? level : null;
    }

    private static <R extends Recipe<?>> List<StepRecipe<R>> collectTypedSteps(
            ServerPlayer player,
            @Nullable Recipe<?> rootRecipe,
            @Nullable List<PlanStep> steps,
            Class<R> type) {
        List<StepRecipe<R>> result = new ArrayList<>();
        boolean rootSeen = false;
        if (steps != null && !steps.isEmpty()) {
            var manager = player.serverLevel().getRecipeManager();
            for (PlanStep step : steps) {
                Recipe<?> r = manager.byKey(step.recipeId()).orElse(null);
                if (type.isInstance(r) && TcRecipeHandler.isSupportedRecipe(r)) {
                    result.add(new StepRecipe<>(type.cast(r), Math.max(1L, step.batches())));
                    if (rootRecipe != null && rootRecipe.getId().equals(r.getId())) {
                        rootSeen = true;
                    }
                }
            }
        }
        if (!rootSeen && type.isInstance(rootRecipe) && TcRecipeHandler.isSupportedRecipe(rootRecipe)) {
            result.add(new StepRecipe<>(type.cast(rootRecipe), 1L));
        }
        return result;
    }

    private static <R extends Recipe<?>> boolean checkMissingResearch(
            ServerPlayer player,
            List<StepRecipe<R>> stepRecipes,
            List<Component> warnings) {
        Set<ResearchKey> missing = new LinkedHashSet<>();
        for (StepRecipe<R> entry : stepRecipes) {
            Optional<ResearchKey> key = TcResearchHelper.requiredKey(entry.recipe());
            if (key.isPresent() && !TcResearchHelper.isComplete(player, key.get())) {
                missing.add(key.get());
            }
        }
        for (ResearchKey key : missing) {
            warnings.add(Component.translatable(
                    "warning.rs_integration.thaumcraft.missing_research",
                    TcResearchHelper.displayName(key)));
        }
        return !missing.isEmpty();
    }

    private record StepRecipe<R extends Recipe<?>>(R recipe, long batches) {}
}
