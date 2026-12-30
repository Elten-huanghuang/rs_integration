package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridLayout;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.equipment.toolbox.ToolboxBlock;
import com.simibubi.create.content.equipment.toolbox.ToolboxDyeingRecipe;
import com.simibubi.create.foundation.recipe.ItemCopyingRecipe;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.DyeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/**
 * Server-side validation, target-ingredient resolution, and {@link DynamicTargetRecipeProvider}
 * wiring for Create 6.0.8's two special {@code CustomRecipe} crafting recipes:
 * <ul>
 *     <li>{@link ToolboxDyeingRecipe} ({@code create:toolbox_dyeing}): any colored toolbox +
 *         {@code #forge:dyes} -> target-colored toolbox with full deep-copied NBT and standard
 *         container remainders.</li>
 *     <li>{@link ItemCopyingRecipe} ({@code create:item_copying}): all 5 Create 6.0.8
 *         {@link ItemCopyingRecipe.SupportsItemCopying} items ({@code clipboard}, {@code filter},
 *         {@code attribute_filter}, {@code package_filter}, {@code schedule}); 1 tagged source +
 *         {@code N} blanks ({@code 1..8}) -> {@code N+1} copies with {@code "Enchantments"}
 *         stripped and ALL-EMPTY {@code getRemainingItems} (source is consumed with blanks).</li>
 * </ul>
 */
public final class CreateSpecialCraftingSupport {
    /** Canonical registry IDs of all 5 Create 6.0.8 {@code SupportsItemCopying} items. */
    public static final Set<ResourceLocation> KNOWN_COPYABLE_ITEM_IDS = Set.of(
            CreateModIds.id("clipboard"),
            CreateModIds.id("filter"),
            CreateModIds.id("attribute_filter"),
            CreateModIds.id("package_filter"),
            CreateModIds.id("schedule")
    );

    public static final int MAX_COPY_BLANKS = 8;
    private static final AtomicBoolean DYNAMIC_TARGETS_REGISTERED = new AtomicBoolean(false);

    private CreateSpecialCraftingSupport() {}

    public record SpecialCraftingResult(boolean matched, ItemStack output, List<ItemStack> remainders) {
        public SpecialCraftingResult {
            output = output == null ? ItemStack.EMPTY : output.copy();
            remainders = remainders == null ? List.of() : List.copyOf(remainders);
        }

        public static SpecialCraftingResult rejected() {
            return new SpecialCraftingResult(false, ItemStack.EMPTY, List.of());
        }
    }

    /** Idempotently registers {@link DynamicTargetRecipeProvider} entries for both special recipes. */
    public static void registerDynamicTargets() {
        if (!DYNAMIC_TARGETS_REGISTERED.compareAndSet(false, true)) return;

        DynamicTargetRecipeProvider.register(
                recipe -> recipe instanceof ToolboxDyeingRecipe,
                CreateSpecialCraftingSupport::freezeToolboxDyeing,
                (recipe, registries, shownOutputs, carried) -> collectToolboxVariants(shownOutputs, carried));

        DynamicTargetRecipeProvider.register(
                recipe -> recipe instanceof ItemCopyingRecipe,
                CreateSpecialCraftingSupport::freezeItemCopying,
                (recipe, registries, shownOutputs, carried) -> collectCopyingVariants(shownOutputs, carried));
    }

    // -------------------------------------------------------------------------
    // ToolboxDyeingRecipe helpers
    // -------------------------------------------------------------------------

    @Nullable
    public static DyeColor toolboxColor(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        Block block = Block.byItem(stack.getItem());
        return block instanceof ToolboxBlock toolbox ? toolbox.getColor() : null;
    }

    public static boolean isToolboxStack(@Nullable ItemStack stack) {
        return toolboxColor(stack) != null;
    }

    /**
     * Resolves {@code [anyToolbox(matchingTargetNbt), matchingDye]} for dyeing into {@code targetOutput}.
     * Returns an empty list if {@code targetOutput} is not a valid {@link ToolboxBlock} stack.
     */
    public static List<IngredientSpec> toolboxDyeingTargetIngredients(@Nullable ItemStack targetOutput) {
        DyeColor targetColor = toolboxColor(targetOutput);
        if (targetColor == null) return List.of();
        Ingredient toolboxIngredient = toolboxIngredientMatchingTag(targetOutput);
        if (toolboxIngredient.isEmpty()) return List.of();
        Ingredient dyeIngredient = dyeIngredientForColor(targetColor);
        return List.of(
                new IngredientSpec(toolboxIngredient, 1, DemandRole.CONSUMED),
                new IngredientSpec(dyeIngredient, 1, DemandRole.CONSUMED));
    }

    public static Ingredient dyeIngredientForColor(DyeColor color) {
        ItemStack dyeItem = new ItemStack(DyeItem.byColor(color));
        return Ingredient.fromValues(Stream.of(
                new Ingredient.ItemValue(dyeItem),
                new Ingredient.TagValue(color.getTag())));
    }

    /**
     * Builds an ingredient matching any registered {@link ToolboxBlock} whose NBT matches
     * {@code targetOutput}'s tag (preserving full deep-copied NBT for tagged toolboxes, and
     * requiring tagless toolboxes for plain outputs so player-filled toolboxes are not mismatched).
     */
    public static Ingredient toolboxIngredientMatchingTag(ItemStack targetOutput) {
        List<ItemStack> allToolboxes = collectAllToolboxStacks(targetOutput);
        if (allToolboxes.isEmpty()) return Ingredient.EMPTY;

        boolean hasTag = targetOutput.hasTag();
        CompoundTag requiredTag = hasTag ? targetOutput.getTag() : null;
        List<Ingredient> strictChoices = new ArrayList<>(allToolboxes.size());
        for (ItemStack base : allToolboxes) {
            ItemStack candidate = base.copyWithCount(1);
            if (hasTag && requiredTag != null) {
                candidate.setTag(requiredTag.copy());
            } else {
                candidate.setTag(null);
            }
            strictChoices.add(StrictNBTIngredient.of(candidate));
        }
        return strictChoices.size() == 1
                ? strictChoices.get(0)
                : CompoundIngredient.of(strictChoices.toArray(Ingredient[]::new));
    }

    private static List<ItemStack> collectAllToolboxStacks(ItemStack fallbackTarget) {
        List<ItemStack> stacks = new ArrayList<>(DyeColor.values().length);
        try {
            for (DyeColor color : DyeColor.values()) {
                var entry = AllBlocks.TOOLBOXES.get(color);
                if (entry != null && entry.isPresent()) {
                    ItemStack stack = entry.asStack();
                    if (!stack.isEmpty()) stacks.add(stack);
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without Registrate block entries initialized.
        }
        if (stacks.isEmpty()) {
            try {
                for (Block block : BuiltInRegistries.BLOCK) {
                    if (block instanceof ToolboxBlock && block.asItem() != Items.AIR) {
                        stacks.add(new ItemStack(block.asItem()));
                    }
                }
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
        if (stacks.isEmpty() && !fallbackTarget.isEmpty()) {
            stacks.add(new ItemStack(fallbackTarget.getItem()));
        }
        return stacks;
    }

    @Nullable
    static DynamicTargetRecipeProvider.Target freezeToolboxDyeing(
            Recipe<?> recipe, @Nullable ItemStack output,
            @Nullable ServerLevel level, @Nullable ItemStack base) {
        if (!(recipe instanceof ToolboxDyeingRecipe) || output == null || output.isEmpty()) {
            return null;
        }
        if (!isToolboxStack(output)) return null;
        ItemStack canonical = output.copyWithCount(1);
        List<IngredientSpec> inputs = toolboxDyeingTargetIngredients(canonical);
        if (inputs.isEmpty()) return null;
        return new DynamicTargetRecipeProvider.Target(canonical, inputs, List.of());
    }

    private static List<DynamicTargetRecipeProvider.Variant> collectToolboxVariants(
            List<ItemStack> shownOutputs, List<ItemStack> carried) {
        List<DynamicTargetRecipeProvider.Variant> variants = new ArrayList<>();
        for (ItemStack shown : shownOutputs) {
            if (isToolboxStack(shown)) {
                variants.add(new DynamicTargetRecipeProvider.Variant(shown.copyWithCount(1)));
            }
        }
        for (ItemStack carriedStack : carried) {
            if (!isToolboxStack(carriedStack) || !carriedStack.hasTag()) continue;
            for (ItemStack toolbox : collectAllToolboxStacks(carriedStack)) {
                if (toolbox.getItem() == carriedStack.getItem()) continue;
                ItemStack dyed = toolbox.copyWithCount(1);
                dyed.setTag(carriedStack.getTag().copy());
                variants.add(new DynamicTargetRecipeProvider.Variant(carriedStack.copyWithCount(1), dyed));
            }
        }
        return variants;
    }

    /**
     * Strictly verifies {@link ToolboxDyeingRecipe#matches} before executing
     * {@link ToolboxDyeingRecipe#assemble} and collecting {@code getRemainingItems}, ensuring
     * deep NBT preservation and preventing unvalidated invalid-grid assembly.
     */
    public static SpecialCraftingResult verifyAndAssembleToolboxDyeing(
            ToolboxDyeingRecipe recipe, ItemStack[] grid, Level level) {
        if (recipe == null || grid == null || level == null) {
            return SpecialCraftingResult.rejected();
        }
        TransientCraftingContainer container = buildContainer(grid);
        if (!recipe.matches(container, level)) {
            return SpecialCraftingResult.rejected();
        }
        ItemStack assembled = recipe.assemble(container, level.registryAccess());
        if (assembled.isEmpty()) {
            return SpecialCraftingResult.rejected();
        }
        List<ItemStack> remainders = extractNonEmptyRemainders(recipe.getRemainingItems(container));
        return new SpecialCraftingResult(true, assembled, remainders);
    }

    // -------------------------------------------------------------------------
    // ItemCopyingRecipe helpers (all 5 SupportsItemCopying items)
    // -------------------------------------------------------------------------

    public static boolean supportsItemCopying(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem() instanceof ItemCopyingRecipe.SupportsItemCopying;
    }

    public static boolean canCopyFrom(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem() instanceof ItemCopyingRecipe.SupportsItemCopying copyable
                && copyable.canCopyFromItem(stack);
    }

    public static boolean canCopyTo(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && stack.getItem() instanceof ItemCopyingRecipe.SupportsItemCopying copyable
                && copyable.canCopyToItem(stack);
    }

    /**
     * Computes how many blank items ({@code 1..8}) are needed to produce {@code targetOutput}.
     * Output count is {@code blankCount + 1} (defaulting to {@code 1} blank -> {@code 2} output copies
     * when {@code targetOutput.getCount() <= 1}).
     */
    public static int blankCountForTarget(@Nullable ItemStack targetOutput) {
        if (targetOutput == null || targetOutput.isEmpty()) return 0;
        int requested = targetOutput.getCount();
        if (requested <= 1) return 1;
        return Math.max(1, Math.min(MAX_COPY_BLANKS, requested - 1));
    }

    /**
     * Resolves {@code [taggedSource(1), blankTarget(1) x blankCount]} for {@link ItemCopyingRecipe}.
     * All slots are {@link DemandRole#CONSUMED} because {@link ItemCopyingRecipe#getRemainingItems}
     * returns ALL EMPTY (the source item is consumed and returned inside the {@code N+1} output count).
     */
    public static List<IngredientSpec> itemCopyingTargetIngredients(@Nullable ItemStack targetOutput) {
        if (!canCopyFrom(targetOutput)) return List.of();
        int blankCount = blankCountForTarget(targetOutput);
        if (blankCount <= 0) return List.of();

        ItemStack source = targetOutput.copyWithCount(1);
        ItemStack blank = new ItemStack(targetOutput.getItem());
        blank.setTag(null);

        List<IngredientSpec> specs = new ArrayList<>(1 + blankCount);
        specs.add(new IngredientSpec(StrictNBTIngredient.of(source), 1, DemandRole.CONSUMED));
        Ingredient blankIngredient = StrictNBTIngredient.of(blank);
        for (int i = 0; i < blankCount; i++) {
            specs.add(new IngredientSpec(blankIngredient, 1, DemandRole.CONSUMED));
        }
        return List.copyOf(specs);
    }

    @Nullable
    static DynamicTargetRecipeProvider.Target freezeItemCopying(
            Recipe<?> recipe, @Nullable ItemStack output,
            @Nullable ServerLevel level, @Nullable ItemStack base) {
        if (!(recipe instanceof ItemCopyingRecipe) || !canCopyFrom(output)) {
            return null;
        }
        ItemCopyingRecipe.SupportsItemCopying copyable =
                (ItemCopyingRecipe.SupportsItemCopying) output.getItem();
        int blankCount = blankCountForTarget(output);
        // Strip "Enchantments" on the canonical output to match SupportsItemCopying.createCopy exactly.
        ItemStack canonicalOutput = copyable.createCopy(output, blankCount + 1);
        if (canonicalOutput.isEmpty()) return null;
        List<IngredientSpec> inputs = itemCopyingTargetIngredients(output);
        if (inputs.isEmpty()) return null;
        return new DynamicTargetRecipeProvider.Target(canonicalOutput, inputs, List.of());
    }

    private static List<DynamicTargetRecipeProvider.Variant> collectCopyingVariants(
            List<ItemStack> shownOutputs, List<ItemStack> carried) {
        List<DynamicTargetRecipeProvider.Variant> variants = new ArrayList<>();
        for (ItemStack carriedStack : carried) {
            if (!canCopyFrom(carriedStack)) continue;
            ItemCopyingRecipe.SupportsItemCopying copyable =
                    (ItemCopyingRecipe.SupportsItemCopying) carriedStack.getItem();
            ItemStack copied = copyable.createCopy(carriedStack, 2);
            if (!copied.isEmpty()) {
                variants.add(new DynamicTargetRecipeProvider.Variant(carriedStack.copyWithCount(1), copied));
            }
        }
        for (ItemStack shown : shownOutputs) {
            if (!canCopyFrom(shown)) continue;
            ItemCopyingRecipe.SupportsItemCopying copyable =
                    (ItemCopyingRecipe.SupportsItemCopying) shown.getItem();
            int blanks = blankCountForTarget(shown);
            ItemStack copied = copyable.createCopy(shown, blanks + 1);
            if (!copied.isEmpty()) {
                variants.add(new DynamicTargetRecipeProvider.Variant(copied));
            }
        }
        return variants;
    }

    /**
     * Strictly verifies {@link ItemCopyingRecipe#matches}, executes {@link ItemCopyingRecipe#assemble},
     * and collects {@link ItemCopyingRecipe#getRemainingItems} (which must be completely empty).
     */
    public static SpecialCraftingResult verifyAndAssembleItemCopying(
            ItemCopyingRecipe recipe, ItemStack[] grid, Level level) {
        if (recipe == null || grid == null || level == null) {
            return SpecialCraftingResult.rejected();
        }
        TransientCraftingContainer container = buildContainer(grid);
        if (!recipe.matches(container, level)) {
            return SpecialCraftingResult.rejected();
        }
        ItemStack assembled = recipe.assemble(container, level.registryAccess());
        if (assembled.isEmpty()) {
            return SpecialCraftingResult.rejected();
        }
        List<ItemStack> remainders = extractNonEmptyRemainders(recipe.getRemainingItems(container));
        return new SpecialCraftingResult(true, assembled, remainders);
    }

    private static TransientCraftingContainer buildContainer(ItemStack[] grid) {
        TransientCraftingContainer container =
                new TransientCraftingContainer(CraftingGridLayout.dummyMenu(), 3, 3);
        int limit = Math.min(grid.length, 9);
        for (int i = 0; i < limit; i++) {
            ItemStack stack = grid[i];
            if (stack != null && !stack.isEmpty()) {
                container.setItem(i, stack.copy());
            }
        }
        return container;
    }

    private static List<ItemStack> extractNonEmptyRemainders(NonNullList<ItemStack> raw) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : raw) {
            if (stack != null && !stack.isEmpty()) {
                out.add(stack.copy());
            }
        }
        return out;
    }
}
