package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MaterialLocks;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ExternalItemProgressHooks;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.progress.model.BatchMaterialDiagnostic;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仅处理可证明稳定的原版工作台配方。
 *
 * <p>材料锁先按当前配方收窄输入；动态配方、余料和催化剂仍走逐次执行。</p>
 */
public final class StableRecipeBatch {
    public enum Outcome {
        NOT_APPLICABLE,
        SUCCESS,
        DEFERRED,
        FAILURE
    }

    private StableRecipeBatch() {}

    public static boolean isEligible(ServerLevel level, ResolutionStep step,
                              @Nullable ItemStack targetOutput,
                              Map<String, ItemStack> materialLocks) {
        return analyze(level, step, targetOutput, materialLocks) != null;
    }

    public static Outcome tryExecute(ServerLevel level, ResolutionStep step,
                              ServerPlayer player, List<ItemStack> workingInventory,
                              FlatCraftRunContext context) {
        return tryExecuteDetailed(level, step, player, workingInventory, context).outcome();
    }

    public static Result tryExecuteDetailed(
            ServerLevel level, ResolutionStep step,
            ServerPlayer player, List<ItemStack> workingInventory,
            FlatCraftRunContext context) {
        BatchPlan plan = analyze(level, step, context.targetOutput(), context.materialLocks());
        if (plan == null) return new Result(Outcome.NOT_APPLICABLE, "recipe is not stable batchable");

        long requested = Math.max(1, step.executions());
        Availability availability = inspectAvailableCrafts(plan, requested, workingInventory);
        if (availability.availableCrafts() < requested) {
            logBatch(context, step, "insufficient", requested, availability);
            String detail = new BatchMaterialDiagnostic(
                    requested, availability.availableCrafts(), availability.bottleneck()).technicalDetail();
            return new Result(Outcome.DEFERRED, CraftFailureCode.WAITING_MATERIALS, detail);
        }

        long maxChunk = requested;
        long outputPerCraft = Math.max(1, plan.output().getCount());
        maxChunk = Math.min(maxChunk, Integer.MAX_VALUE / outputPerCraft);
        long totalInputPerCraft = 0L;
        for (SlotRequirement slot : plan.slots()) {
            if (slot.perCraft() > Integer.MAX_VALUE) {
                return new Result(Outcome.NOT_APPLICABLE, "input count exceeds chunk limit");
            }
            maxChunk = Math.min(maxChunk, Integer.MAX_VALUE / slot.perCraft());
            totalInputPerCraft = saturatedAdd(totalInputPerCraft, slot.perCraft());
        }
        maxChunk = Math.min(maxChunk, Integer.MAX_VALUE / totalInputPerCraft);
        if (maxChunk < 1) return new Result(Outcome.NOT_APPLICABLE, "batch chunk is empty");

        List<ItemStack> inventoryBefore = copyInventory(workingInventory);
        long remainingBatch = requested;
        while (remainingBatch > 0) {
            int chunk = (int) Math.min(remainingBatch, maxChunk);
            List<Requirement> requirements = resolveChunkRequirements(
                    plan, chunk, workingInventory);
            if (requirements == null) {
                restoreInventory(workingInventory, inventoryBefore);
                return new Result(Outcome.FAILURE, "stable stock changed during chunk planning");
            }
            if (!executeChunk(plan, requirements, chunk, player, workingInventory)) {
                restoreInventory(workingInventory, inventoryBefore);
                return new Result(Outcome.FAILURE, "assigned stock changed during chunk execution");
            }
            remainingBatch -= chunk;
        }
        context.reportCrafted(plan.output(), requested * outputPerCraft);
        return new Result(Outcome.SUCCESS, "completed=" + requested);
    }

    private static boolean executeChunk(BatchPlan plan, List<Requirement> requirements,
                                        int crafts, ServerPlayer player,
                                        List<ItemStack> workingInventory) {
        for (Requirement requirement : requirements) {
            if (consumeFromWorkingInventory(workingInventory, requirement.template(),
                    requirement.count()) != requirement.count()) return false;
        }

        long producedCount = (long) plan.output().getCount() * crafts;
        if (producedCount > Integer.MAX_VALUE) return false;
        ItemStack produced = plan.output().copyWithCount((int) producedCount);
        addToWorkingInventory(workingInventory, produced);
        ExternalItemProgressHooks.enqueueCrafted(player, produced);
        return true;
    }

    @Nullable
    private static BatchPlan analyze(ServerLevel level, ResolutionStep step,
                                     @Nullable ItemStack targetOutput,
                                     Map<String, ItemStack> materialLocks) {
        if (step.modType() != ModType.GENERIC) return null;
        if (!(level.getRecipeManager().byKey(step.recipeId()).orElse(null) instanceof CraftingRecipe recipe)) return null;
        if (recipe.getClass() != ShapedRecipe.class && recipe.getClass() != ShapelessRecipe.class
                && !(recipe instanceof StableBatchRecipe)) return null;

        List<IngredientSpec> specs = RecipeIngredients.extractCraftingIngredientSpecs(recipe);
        if (specs == null || specs.isEmpty()) return null;
        try {
            specs = MaterialLocks.narrowSpecs(step.recipeId(), specs, materialLocks);
        } catch (IllegalArgumentException invalidLock) {
            // 资格检查不能让无效锁抢到整批预算；执行入口仍会拒绝无效选材。
            return null;
        }
        List<ItemStack> samples = new ArrayList<>(specs.size());
        List<SlotRequirement> slots = new ArrayList<>();
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) {
                samples.add(ItemStack.EMPTY);
                continue;
            }
            if (spec.role() != DemandRole.CONSUMED) return null;
            ItemStack[] options = spec.ingredient().getItems();
            if (options.length == 0) return null;
            List<ItemStack> candidates = new ArrayList<>(options.length);
            for (ItemStack option : options) {
                if (option.isEmpty()) continue;
                ItemStack candidate = option.copyWithCount(1);
                if (!candidate.getCraftingRemainingItem().isEmpty()) return null;
                candidates.add(candidate);
            }
            if (candidates.isEmpty()) return null;
            ItemStack sample = candidates.get(0);
            samples.add(sample);
            int perCraft = RecipeConsumption.requiredCount(spec, 1);
            if (perCraft <= 0) return null;
            slots.add(new SlotRequirement(spec, perCraft));
        }
        if (slots.isEmpty()) return null;

        ItemStack[] sampleGrid = new ItemStack[Math.min(samples.size(), 9)];
        for (int index = 0; index < sampleGrid.length; index++) {
            sampleGrid[index] = samples.get(index);
        }
        for (ItemStack remainder : CraftingGridOperations.getRecipeRemaindersBySpec(recipe, sampleGrid)) {
            if (!remainder.isEmpty()) return null;
        }
        ItemStack output = CraftingGridOperations.assembleCraftingOutput(recipe, sampleGrid, level.registryAccess());
        if (output.isEmpty()) return null;
        // 递归链的前置步骤会产出低阶物品，不能拿最终点击的 9x 产物拒绝它们。
        // 目标只用于约束同一种物品之间的 NBT 变体选择。
        if (targetOutput != null && !targetOutput.isEmpty()
                && ItemStack.isSameItem(output, targetOutput)
                && !ItemStack.isSameItemSameTags(
                output.copyWithCount(1), targetOutput.copyWithCount(1))) {
            return null;
        }
        // 按配方实际产量结算，保留一次合成产生的多余产物。
        return new BatchPlan(output.copy(),
                List.copyOf(slots));
    }

    @Nullable
    private static List<Requirement> resolveChunkRequirements(
            BatchPlan plan, long crafts, List<ItemStack> workingInventory) {
        LinkedHashMap<StackKey, Requirement> selected = new LinkedHashMap<>();
        Map<StackKey, Long> assigned = new LinkedHashMap<>();
        for (SlotRequirement slot : plan.slots()) {
            long remaining = slot.perCraft() * crafts;
            Map<StackKey, AssignedStock> available =
                    matchingAvailable(slot.spec().ingredient(), workingInventory);
            for (Map.Entry<StackKey, AssignedStock> entry : available.entrySet()) {
                if (remaining <= 0) break;
                StackKey key = entry.getKey();
                AssignedStock candidate = entry.getValue();
                long alreadyAssigned = assigned.getOrDefault(key, 0L);
                long take = Math.min(remaining, Math.max(0L, candidate.count() - alreadyAssigned));
                if (take <= 0) continue;
                assigned.merge(key, take, StableRecipeBatch::saturatedAdd);
                Requirement previous = selected.get(key);
                selected.put(key, previous == null
                        ? new Requirement(candidate.template(), take)
                        : new Requirement(previous.template(), saturatedAdd(previous.count(), take)));
                remaining -= take;
            }
            if (remaining > 0) return null;
        }
        return List.copyOf(selected.values());
    }

    private static Availability inspectAvailableCrafts(
            BatchPlan plan, long requested, List<ItemStack> workingInventory) {
        long upperBound = Long.MAX_VALUE;
        long bottleneckCrafts = Long.MAX_VALUE;
        String bottleneck = null;
        for (SlotRequirement slot : plan.slots()) {
            long slotAvailable = 0L;
            for (ItemStack stack : workingInventory) {
                if (matchesWorkingStack(slot.spec().ingredient(), stack)) {
                    slotAvailable = saturatedAdd(slotAvailable, stack.getCount());
                }
            }
            long craftsForSlot = slotAvailable / slot.perCraft();
            if (craftsForSlot < bottleneckCrafts) {
                bottleneckCrafts = craftsForSlot;
                bottleneck = ingredientLabel(slot.spec().ingredient());
            }
            upperBound = Math.min(upperBound, craftsForSlot);
        }
        long requestedCrafts = Math.max(1L, requested);
        long bounded = upperBound == Long.MAX_VALUE
                ? requestedCrafts : Math.min(upperBound, requestedCrafts);
        if (bounded < requestedCrafts) {
            return new Availability(bounded, bottleneck);
        }
        // 同一物品可能出现在多个输入槽。各槽独立看都有库存并不代表总量足够，
        // 因此用真实批量分配再确认一次，避免把硬缺料误报成执行期库存变化。
        return new Availability(maximumAllocatableCrafts(plan, requestedCrafts, workingInventory), bottleneck);
    }

    private static String ingredientLabel(Ingredient ingredient) {
        for (ItemStack candidate : ingredient.getItems()) {
            if (candidate.isEmpty()) continue;
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(candidate.getItem());
            if (itemId != null) return itemId.toString();
        }
        return null;
    }

    private static long maximumAllocatableCrafts(
            BatchPlan plan, long requested, List<ItemStack> workingInventory) {
        if (resolveChunkRequirements(
                plan, requested, workingInventory) != null) {
            return requested;
        }
        long low = 0L;
        long high = requested - 1L;
        while (low < high) {
            long middle = low + (high - low + 1L) / 2L;
            if (resolveChunkRequirements(
                    plan, middle, workingInventory) != null) {
                low = middle;
            } else {
                high = middle - 1L;
            }
        }
        return low;
    }

    private static Map<StackKey, AssignedStock> matchingAvailable(
            Ingredient ingredient, List<ItemStack> workingInventory) {
        Map<StackKey, AssignedStock> available = new LinkedHashMap<>();
        for (ItemStack stack : workingInventory) {
            if (matchesWorkingStack(ingredient, stack)) {
                mergeAvailable(available, stack, stack.getCount());
            }
        }
        return available;
    }

    private static boolean matchesWorkingStack(Ingredient ingredient, ItemStack stack) {
        return stack != null && !stack.isEmpty() && IngredientMatcher.test(ingredient, stack);
    }

    private static void mergeAvailable(Map<StackKey, AssignedStock> available,
                                       ItemStack template, long count) {
        StackKey key = StackKey.of(template, true);
        AssignedStock existing = available.get(key);
        available.put(key, existing == null
                ? new AssignedStock(template.copyWithCount(1), count)
                : new AssignedStock(existing.template(), saturatedAdd(existing.count(), count)));
    }

    private static void logBatch(FlatCraftRunContext context,
                                 ResolutionStep step,
                                 String outcome, long requested,
                                 Availability availability) {
        String message = context.logContext().format(
                "Stable batch {} for {}: requested={} assignedCrafts={}");
        RsiCore.LOGGER.debug(message, outcome, step.recipeId(), requested,
                availability.availableCrafts());
    }

    private static long consumeFromWorkingInventory(List<ItemStack> inventory,
                                                   ItemStack template, long needed) {
        StackKey key = StackKey.of(template, true);
        long consumed = 0L;
        var iterator = inventory.iterator();
        while (iterator.hasNext() && consumed < needed) {
            ItemStack stack = iterator.next();
            if (stack.isEmpty() || !StackKey.of(stack, true).equals(key)) continue;
            int take = (int) Math.min(needed - consumed, stack.getCount());
            stack.shrink(take);
            consumed += take;
            if (stack.isEmpty()) iterator.remove();
        }
        return consumed;
    }

    private static void addToWorkingInventory(List<ItemStack> inventory, ItemStack addition) {
        if (addition.isEmpty()) return;
        for (ItemStack existing : inventory) {
            if (!ItemStack.isSameItemSameTags(existing, addition)) continue;
            long combined = (long) existing.getCount() + addition.getCount();
            if (combined <= Integer.MAX_VALUE) {
                existing.setCount((int) combined);
                return;
            }
        }
        inventory.add(addition.copy());
    }

    private static List<ItemStack> copyInventory(List<ItemStack> inventory) {
        List<ItemStack> copy = new ArrayList<>(inventory.size());
        for (ItemStack stack : inventory) {
            if (!stack.isEmpty()) copy.add(stack.copy());
        }
        return copy;
    }

    private static void restoreInventory(List<ItemStack> target, List<ItemStack> snapshot) {
        target.clear();
        for (ItemStack stack : snapshot) target.add(stack.copy());
    }

    private static long saturatedAdd(long left, long right) {
        return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right;
    }

    private record Requirement(ItemStack template, long count) {}
    private record SlotRequirement(IngredientSpec spec, long perCraft) {}
    private record BatchPlan(ItemStack output, List<SlotRequirement> slots) {}
    private record AssignedStock(ItemStack template, long count) {}
    private record Availability(long availableCrafts, @Nullable String bottleneck) {}
    public record Result(Outcome outcome, CraftFailureCode failureCode, String detail) {
        public Result(Outcome outcome, String detail) {
            this(outcome, outcome == Outcome.FAILURE
                    ? CraftFailureCode.MATERIAL_EXTRACTION_FAILED : CraftFailureCode.NONE, detail);
        }

        public Result {
            detail = detail == null ? "" : detail;
        }
    }
}
