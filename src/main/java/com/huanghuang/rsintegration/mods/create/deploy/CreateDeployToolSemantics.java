package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.DurabilityMath;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceCraftingSource;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.simibubi.create.AllTags;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * Shared held-item, durability-wear, Resonance-disk tool selection, and pure-graph
 * projection semantics for Create Deployer, Manual Application, and Sandpaper Polishing.
 */
public final class CreateDeployToolSemantics {
    private CreateDeployToolSemantics() {}

    public record ToolSelection(ItemStack stack, boolean fromResonance) {}

    public record ToolPlanCheck(List<Component> warnings, boolean blocksExecution) {
        public ToolPlanCheck {
            warnings = List.copyOf(warnings);
        }
    }

    /**
     * Builds the sandpaper {@link Ingredient} backed by Create's {@code #create:sandpaper} tag.
     * Falls back to directly registered {@code create:sand_paper} / {@code create:red_sand_paper}
     * items if tags are unbound (e.g. lightweight unit tests).
     */
    public static Ingredient sandPaperIngredient() {
        Ingredient tagIngredient = Ingredient.of(AllTags.AllItemTags.SANDPAPER.tag);
        ItemStack[] tagged = safeItems(tagIngredient);
        if (tagged.length > 0) {
            return tagIngredient;
        }
        List<ItemStack> fallback = new ArrayList<>(2);
        addRegisteredItem(fallback, CreateModIds.ITEM_SAND_PAPER);
        addRegisteredItem(fallback, CreateModIds.ITEM_RED_SAND_PAPER);
        return fallback.isEmpty() ? tagIngredient : Ingredient.of(fallback.toArray(ItemStack[]::new));
    }

    private static void addRegisteredItem(List<ItemStack> target, ResourceLocation itemId) {
        try {
            Item item = BuiltInRegistries.ITEM.get(itemId);
            if (item != Items.AIR) {
                target.add(new ItemStack(item));
            }
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    /**
     * Classifies a Deployer / Manual Application held-item ingredient:
     * <ul>
     *     <li>{@code keepHeldItem == true} -> {@link DemandRole#CATALYST}</li>
     *     <li>{@code keepHeldItem == false} &amp; all candidate items are damageable -> {@link InputConsumption#durability(long) durability(1L)}</li>
     *     <li>Otherwise -> {@link DemandRole#CONSUMED}</li>
     * </ul>
     */
    public static IngredientSpec heldItemSpec(Ingredient heldIngredient, boolean keepHeldItem) {
        if (heldIngredient == null || heldIngredient.isEmpty()) {
            return IngredientSpec.EMPTY;
        }
        if (keepHeldItem) {
            return new IngredientSpec(heldIngredient, 1, DemandRole.CATALYST);
        }
        if (isDamageableToolIngredient(heldIngredient)) {
            return new IngredientSpec(heldIngredient, 1, InputConsumption.durability(1L));
        }
        return new IngredientSpec(heldIngredient, 1, DemandRole.CONSUMED);
    }

    /** Returns true iff the ingredient has at least one candidate and every non-empty candidate has {@code maxDamage > 0}. */
    public static boolean isDamageableToolIngredient(@Nullable Ingredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) return false;
        ItemStack[] items = safeItems(ingredient);
        if (items.length == 0) return false;
        boolean sawNonEmpty = false;
        for (ItemStack stack : items) {
            if (stack == null || stack.isEmpty()) continue;
            sawNonEmpty = true;
            if (stack.getMaxDamage() <= 0) return false;
        }
        return sawNonEmpty;
    }

    public static boolean isDamageableToolStack(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getMaxDamage() > 0;
    }

    public static int remainingDurability(@Nullable ItemStack tool) {
        if (tool == null || tool.isEmpty()) return 0;
        if (!tool.isDamageableItem()) return Integer.MAX_VALUE;
        return Math.max(0, tool.getMaxDamage() - tool.getDamageValue());
    }

    public static boolean canPerformOperations(@Nullable ItemStack tool, int operations) {
        if (tool == null || tool.isEmpty() || operations <= 0) return false;
        return !tool.isDamageableItem()
                || DurabilityMath.usesForRemainingDurability(remainingDurability(tool), 1L) >= operations;
    }

    /**
     * Applies 1 point of durability wear (respecting Unbreaking).
     * Returns {@code true} if the tool broke and shrank to empty.
     */
    public static boolean damageOnce(ItemStack tool, RandomSource random, @Nullable ServerPlayer player) {
        if (tool == null || tool.isEmpty() || !tool.isDamageableItem()) return false;
        if (tool.hurt(1, random, player)) {
            tool.shrink(1);
            return true;
        }
        return false;
    }

    public static long totalAvailableUses(List<ItemStack> stock) {
        long total = 0L;
        for (ItemStack stack : stock) {
            if (stack == null || stack.isEmpty()) continue;
            int rem = remainingDurability(stack);
            if (rem == Integer.MAX_VALUE) return Long.MAX_VALUE;
            long uses = (long) rem * stack.getCount();
            total = Long.MAX_VALUE - total < uses ? Long.MAX_VALUE : total + uses;
        }
        return total;
    }

    /**
     * Selects a usable tool matching {@code toolIngredient}, prioritizing Resonance Disks
     * before the general storage snapshot.
     */
    @Nullable
    public static ToolSelection selectTool(
            MaterialAccess access,
            @Nullable ServerPlayer player,
            @Nullable Ingredient toolIngredient,
            @Nullable CraftStorageEndpoint endpoint) {
        if (player == null || toolIngredient == null || toolIngredient.isEmpty() || endpoint == null) {
            return null;
        }
        for (ResonanceStorageView view : ResonanceCraftingSource.viewsFor(endpoint, player)) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (!stack.isEmpty()
                        && IngredientMatcher.test(toolIngredient, stack)
                        && remainingDurability(stack) > 0) {
                    return new ToolSelection(stack.copyWithCount(1), true);
                }
            }
        }
        var snapshot = access.snapshot(player, endpoint).snapshot().orElse(null);
        if (snapshot == null) return null;
        for (var stored : snapshot.match(toolIngredient).items()) {
            ItemStack stack = stored.stack();
            if (!stack.isEmpty()
                    && IngredientMatcher.test(toolIngredient, stack)
                    && remainingDurability(stack) > 0) {
                return new ToolSelection(stack.copyWithCount(1), false);
            }
        }
        return null;
    }

    public static ToolPlanCheck evaluateToolPlan(
            @Nullable ServerPlayer player,
            @Nullable Ingredient toolIngredient,
            @Nullable CraftStorageEndpoint endpoint,
            List<PlanStep> plannedSteps,
            String missingLangKey) {
        ToolSelection selection = selectTool(MaterialAccess.EXTERNAL, player, toolIngredient, endpoint);
        if (selection == null) {
            ItemStack planned = findPlannedTool(toolIngredient, plannedSteps);
            if (planned != null) {
                return new ToolPlanCheck(List.of(
                        Component.translatable("rsi.create.deploy.info.tool_planned", planned.getHoverName())),
                        false);
            }
            return new ToolPlanCheck(List.of(Component.translatable(missingLangKey)), true);
        }
        ItemStack tool = selection.stack();
        Component source = Component.translatable(selection.fromResonance()
                ? "rsi.create.deploy.info.tool_source_resonance"
                : "rsi.create.deploy.info.tool_source_storage");
        Component durability = tool.isDamageableItem()
                ? Component.literal(remainingDurability(tool) + "/" + tool.getMaxDamage())
                : Component.translatable("rsi.create.deploy.info.tool_unbreakable");
        int unbreaking = EnchantmentHelper.getItemEnchantmentLevel(Enchantments.UNBREAKING, tool);
        return new ToolPlanCheck(List.of(
                Component.translatable("rsi.create.deploy.info.tool_selected",
                        tool.getHoverName(), source, durability, unbreaking)),
                false);
    }

    @Nullable
    public static ItemStack findPlannedTool(@Nullable Ingredient toolIngredient, @Nullable List<PlanStep> plannedSteps) {
        if (toolIngredient == null || toolIngredient.isEmpty() || plannedSteps == null) return null;
        for (PlanStep step : plannedSteps) {
            if (step != null
                    && !step.output().isEmpty()
                    && IngredientMatcher.test(toolIngredient, step.output())
                    && remainingDurability(step.output()) > 0) {
                return step.output().copyWithCount(1);
            }
        }
        return null;
    }

    /**
     * Projects a deterministic recipe containing at least one {@link DemandRole#DURABILITY}
     * ingredient into an immutable {@link RecipeNode} via
     * {@link ImmutableRecipeGraphProjector#projectFixedMachineWear(IngredientSpec)}.
     */
    public static List<RecipeNode> projectWithWear(
            Recipe<?> recipe,
            @Nullable List<IngredientSpec> specs,
            ItemStack primaryOutput,
            List<ItemStack> guaranteedSecondaries,
            String modTypeId,
            ResourceLocation recipeTypeId) {
        if (recipe == null || specs == null || specs.isEmpty() || primaryOutput == null || primaryOutput.isEmpty()) {
            return List.of();
        }
        List<IngredientRef> projectedInputs = new ArrayList<>(specs.size());
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty()) continue;
            IngredientRef ref = spec.role() == DemandRole.DURABILITY
                    ? ImmutableRecipeGraphProjector.projectFixedMachineWear(spec)
                    : ImmutableRecipeGraphProjector.projectIngredient(spec);
            if (ref == null) {
                return List.of();
            }
            projectedInputs.add(ref);
        }
        if (projectedInputs.isEmpty()) {
            return List.of();
        }
        MaterialRef primary = ImmutableRecipeGraphProjector.material(primaryOutput, true);
        LinkedHashMap<MaterialRef, Long> guaranteed = new LinkedHashMap<>();
        guaranteed.put(primary, (long) primaryOutput.getCount());
        if (guaranteedSecondaries != null) {
            for (ItemStack secondary : guaranteedSecondaries) {
                if (secondary == null || secondary.isEmpty()) continue;
                guaranteed.merge(
                        ImmutableRecipeGraphProjector.material(secondary, true),
                        (long) secondary.getCount(),
                        Math::addExact);
            }
        }
        return List.of(new RecipeNode(
                recipe.getId(),
                primary,
                guaranteed.get(primary),
                List.copyOf(projectedInputs),
                modTypeId,
                recipeTypeId,
                List.of(),
                false,
                false,
                guaranteed));
    }

    public static boolean containsDurabilitySpec(@Nullable List<IngredientSpec> specs) {
        if (specs == null) return false;
        for (IngredientSpec spec : specs) {
            if (spec != null && spec.role() == DemandRole.DURABILITY) return true;
        }
        return false;
    }

    public static ItemStack[] safeItems(@Nullable Ingredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) return new ItemStack[0];
        try {
            ItemStack[] items = ingredient.getItems();
            return items == null ? new ItemStack[0] : items;
        } catch (RuntimeException | LinkageError ignored) {
            return new ItemStack[0];
        }
    }
}
