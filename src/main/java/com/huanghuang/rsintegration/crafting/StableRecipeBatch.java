package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.ExtractionLedger.BatchStock;
import com.huanghuang.rsintegration.feature.ftbquests.ExternalItemProgressBridge;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.progress.BatchMaterialDiagnostic;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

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
final class StableRecipeBatch {
    enum Outcome {
        NOT_APPLICABLE,
        SUCCESS,
        DEFERRED,
        FAILURE
    }

    private StableRecipeBatch() {}

    static boolean isEligible(ServerLevel level, ResolutionStep step,
                              @Nullable ItemStack targetOutput,
                              Map<String, ItemStack> materialLocks) {
        return analyze(level, step, targetOutput, materialLocks) != null;
    }

    static Outcome tryExecute(ServerLevel level, ResolutionStep step,
                              ServerPlayer player, List<ItemStack> workingInventory,
                              ExtractionLedger ledger, FlatCraftExecutor.Context context) {
        return tryExecuteDetailed(level, step, player, workingInventory, ledger, context).outcome();
    }

    static Result tryExecuteDetailed(
            ServerLevel level, ResolutionStep step,
            ServerPlayer player, List<ItemStack> workingInventory,
            ExtractionLedger ledger, FlatCraftExecutor.Context context) {
        if (ledger.hasPreferredResonanceReservations()) {
            return new Result(Outcome.NOT_APPLICABLE, "resonance reservation preferred");
        }
        BatchPlan plan = analyze(level, step, context.targetOutput(), context.materialLocks());
        if (plan == null) return new Result(Outcome.NOT_APPLICABLE, "recipe is not stable batchable");

        long requested = Math.max(1, step.executions());
        Availability availability = maximumAvailableCrafts(
                plan, requested, workingInventory, ledger, player);
        if (!availability.snapshotReadable()) {
            logBatch(context, step, "deferred", requested, availability);
            return new Result(Outcome.DEFERRED, CraftFailureCode.NETWORK_UNAVAILABLE,
                    "storage snapshot unavailable (" + availability.detail() + ")");
        }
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
                    plan, chunk, workingInventory, ledger, player);
            if (requirements == null) {
                restoreInventory(workingInventory, inventoryBefore);
                return new Result(Outcome.FAILURE, "stable stock changed during chunk planning");
            }
            int reservationMark = ledger.reservationMark();
            if (!executeChunk(plan, requirements, chunk, player, workingInventory, ledger)) {
                ledger.cancelReservationsSince(reservationMark);
                restoreInventory(workingInventory, inventoryBefore);
                logBatch(context, step, "reservation changed", requested, availability);
                return new Result(Outcome.DEFERRED, CraftFailureCode.MATERIAL_EXTRACTION_FAILED,
                        "exact reservation changed during chunk execution");
            }
            remainingBatch -= chunk;
        }
        context.host().logVirtualInventory("after stable batch");
        context.host().onCrafted(plan.output(), requested * outputPerCraft);
        return new Result(Outcome.SUCCESS, "completed=" + requested);
    }

    private static boolean executeChunk(BatchPlan plan, List<Requirement> requirements,
                                        int crafts, ServerPlayer player,
                                        List<ItemStack> workingInventory,
                                        ExtractionLedger ledger) {
        for (Requirement requirement : requirements) {
            long needed = requirement.count();
            long fromVirtual = consumeFromWorkingInventory(
                    workingInventory, requirement.template(), needed);
            long remaining = needed - fromVirtual;
            if (remaining <= 0) continue;

            int amount = Math.toIntExact(remaining);
            var endpoint = ledger.storageEndpoint();
            ItemStack reserved = ledger.reserveExactAcrossNetworkAndInventory(
                    requirement.template(), amount, endpoint, player);
            if (reserved.isEmpty() || reserved.getCount() != amount) {
                return false;
            }
        }

        long producedCount = (long) plan.output().getCount() * crafts;
        if (producedCount > Integer.MAX_VALUE) return false;
        ItemStack produced = plan.output().copyWithCount((int) producedCount);
        addToWorkingInventory(workingInventory, produced);
        ExternalItemProgressBridge.enqueueCrafted(player, produced);
        return true;
    }

    @Nullable
    private static BatchPlan analyze(ServerLevel level, ResolutionStep step,
                                     @Nullable ItemStack targetOutput,
                                     Map<String, ItemStack> materialLocks) {
        if (step.modType() != ModType.GENERIC) return null;
        Recipe<?> recipe = level.getRecipeManager().byKey(step.recipeId()).orElse(null);
        if (recipe == null) return null;
        boolean explicitContract = recipe instanceof StableBatchRecipe;
        boolean trustedCrafting = recipe instanceof CraftingRecipe
                && (recipe.getClass() == ShapedRecipe.class
                || recipe.getClass() == ShapelessRecipe.class
                || explicitContract);
        boolean trustedInstantRecipe = recipe instanceof StonecutterRecipe || explicitContract;
        if (!trustedCrafting && !trustedInstantRecipe) return null;

        List<IngredientSpec> specs = recipe instanceof CraftingRecipe craftingRecipe
                ? RecipeIngredients.extractCraftingIngredientSpecs(craftingRecipe)
                : RecipeIngredients.extractIngredientSpecs(recipe);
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

        ItemStack output;
        if (recipe instanceof CraftingRecipe craftingRecipe) {
            ItemStack[] sampleGrid = new ItemStack[Math.min(samples.size(), 9)];
            for (int index = 0; index < sampleGrid.length; index++) {
                sampleGrid[index] = samples.get(index);
            }
            for (ItemStack remainder : CraftingGridOperations.getRecipeRemaindersBySpec(
                    craftingRecipe, sampleGrid)) {
                if (!remainder.isEmpty()) return null;
            }
            output = CraftingGridOperations.assembleCraftingOutput(
                    craftingRecipe, sampleGrid, level.registryAccess());
        } else {
            output = ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());
        }
        if (output.isEmpty()) return null;
        // 递归链的前置步骤会产出低阶物品，不能拿最终点击的 9x 产物拒绝它们。
        // 目标只用于约束同一种物品之间的 NBT 变体选择。
        if (targetOutput != null && !targetOutput.isEmpty()
                && ItemStack.isSameItem(output, targetOutput)
                && !ItemStack.isSameItemSameTags(
                output.copyWithCount(1), targetOutput.copyWithCount(1))) {
            return null;
        }
        // Keep the recipe's real yield. Batch execution multiplies this count
        // by the number of crafts; reducing it to one silently deletes surplus
        // such as the remaining three planks from a log-to-planks recipe.
        return new BatchPlan(output.copy(),
                List.copyOf(slots));
    }

    @Nullable
    private static List<Requirement> resolveChunkRequirements(
            BatchPlan plan, long crafts, List<ItemStack> workingInventory,
            ExtractionLedger ledger, ServerPlayer player) {
        LinkedHashMap<StackKey, Requirement> selected = new LinkedHashMap<>();
        Map<StackKey, Long> assigned = new LinkedHashMap<>();
        for (SlotRequirement slot : plan.slots()) {
            long remaining = slot.perCraft() * crafts;
            Map<StackKey, BatchStock> available =
                    matchingAvailable(slot.spec().ingredient(), workingInventory, ledger, player);
            for (Map.Entry<StackKey, BatchStock> entry : available.entrySet()) {
                if (remaining <= 0) break;
                StackKey key = entry.getKey();
                BatchStock candidate = entry.getValue();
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

    private static Availability maximumAvailableCrafts(
            BatchPlan plan, long requested, List<ItemStack> workingInventory,
            ExtractionLedger ledger, ServerPlayer player) {
        List<CraftStorageEndpoint> endpoints = batchEndpoints(ledger, player);
        if (endpoints.isEmpty()) {
            ledger.setStorageEndpoint(null);
            return inspectMaximumAvailableCrafts(
                    plan, requested, workingInventory, ledger, player, null);
        }

        Availability best = null;
        CraftStorageEndpoint bestEndpoint = null;
        for (CraftStorageEndpoint endpoint : endpoints) {
            ledger.setStorageEndpoint(endpoint);
            Availability candidate;
            try {
                candidate = inspectMaximumAvailableCrafts(
                        plan, requested, workingInventory, ledger, player, endpoint);
            } catch (RuntimeException | LinkageError failure) {
                candidate = new Availability(0L, false,
                        "snapshot exception " + failure.getClass().getSimpleName(),
                        endpoint, null);
            }
            if (best == null || preferredAvailability(candidate, best)) {
                best = candidate;
                bestEndpoint = endpoint;
            }
            if (candidate.snapshotReadable()
                    && candidate.availableCrafts() >= requested) {
                break;
            }
        }
        ledger.setStorageEndpoint(bestEndpoint);
        return best;
    }

    private static Availability inspectMaximumAvailableCrafts(
            BatchPlan plan, long requested, List<ItemStack> workingInventory,
            ExtractionLedger ledger, ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint) {
        long upperBound = Long.MAX_VALUE;
        long bottleneckCrafts = Long.MAX_VALUE;
        String bottleneck = null;
        for (SlotRequirement slot : plan.slots()) {
            ExtractionLedger.BatchMatch backing =
                    ledger.inspectBatchMatching(slot.spec().ingredient(), player);
            if (!backing.snapshotReadable()) {
                return new Availability(0L, false, backing.detail(), endpoint, null);
            }
            long slotAvailable = backing.available();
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
            return new Availability(
                    bounded, true, "slot upper bound", endpoint, bottleneck);
        }
        // 同一物品可能出现在多个输入槽。各槽独立看都有库存并不代表总量足够，
        // 因此用真实批量分配再确认一次，避免把硬缺料误报成执行期库存变化。
        long available = maximumAllocatableCrafts(
                plan, requestedCrafts, workingInventory, ledger, player);
        return new Availability(
                available, true, "allocation aware", endpoint, bottleneck);
    }

    private static List<CraftStorageEndpoint> batchEndpoints(
            ExtractionLedger ledger, ServerPlayer player) {
        List<CraftStorageEndpoint> endpoints = new ArrayList<>();
        CraftStorageEndpoint current = ledger.storageEndpoint();
        if (current != null) endpoints.add(current);
        try {
            for (CraftStorageEndpoint candidate :
                    CraftEndpointSelection.resolveEndpointCandidatesForCraft(player, null, null)) {
                boolean duplicate = endpoints.stream()
                        .anyMatch(existing -> sameEndpoint(existing, candidate));
                if (!duplicate) endpoints.add(candidate);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 当前端点仍然可用于批量预检，候选解析失败不应让已知库存失效。
        }
        return List.copyOf(endpoints);
    }

    private static boolean sameEndpoint(
            CraftStorageEndpoint left, CraftStorageEndpoint right) {
        if (left == right) return true;
        try {
            return left.session().reference().equals(right.session().reference());
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean preferredAvailability(
            Availability candidate, Availability current) {
        if (candidate.snapshotReadable() != current.snapshotReadable()) {
            return candidate.snapshotReadable();
        }
        return candidate.availableCrafts() > current.availableCrafts();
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
            BatchPlan plan, long requested, List<ItemStack> workingInventory,
            ExtractionLedger ledger, ServerPlayer player) {
        if (resolveChunkRequirements(
                plan, requested, workingInventory, ledger, player) != null) {
            return requested;
        }
        long low = 0L;
        long high = requested - 1L;
        while (low < high) {
            long middle = low + (high - low + 1L) / 2L;
            if (resolveChunkRequirements(
                    plan, middle, workingInventory, ledger, player) != null) {
                low = middle;
            } else {
                high = middle - 1L;
            }
        }
        return low;
    }

    private static Map<StackKey, BatchStock> matchingAvailable(
            Ingredient ingredient, List<ItemStack> workingInventory,
            ExtractionLedger ledger, ServerPlayer player) {
        Map<StackKey, BatchStock> available = new LinkedHashMap<>();
        for (ItemStack stack : workingInventory) {
            if (matchesWorkingStack(ingredient, stack)) {
                mergeAvailable(available, stack, stack.getCount());
            }
        }
        ExtractionLedger.BatchMatch stored = ledger.inspectBatchMatching(ingredient, player);
        for (BatchStock stock : stored.stocks()) {
            mergeAvailable(available, stock.template(), stock.count());
        }
        return available;
    }

    private static boolean matchesWorkingStack(Ingredient ingredient, ItemStack stack) {
        return stack != null && !stack.isEmpty() && IngredientMatcher.test(ingredient, stack);
    }

    private static void mergeAvailable(Map<StackKey, BatchStock> available,
                                       ItemStack template, long count) {
        StackKey key = StackKey.of(template, true);
        BatchStock existing = available.get(key);
        available.put(key, existing == null
                ? new BatchStock(template.copyWithCount(1), count)
                : new BatchStock(existing.template(), saturatedAdd(existing.count(), count)));
    }

    private static void logBatch(FlatCraftExecutor.Context context,
                                 ResolutionStep step,
                                 String outcome, long requested,
                                 Availability availability) {
        String message = context.logContext().format(
                "Stable batch {} for {}: requested={} availableCrafts={} snapshot={}");
        RSIntegrationMod.LOGGER.debug(message, outcome, step.recipeId(), requested,
                availability.availableCrafts(), availability.detail());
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
    private record Availability(long availableCrafts, boolean snapshotReadable,
                                String detail, @Nullable CraftStorageEndpoint endpoint,
                                @Nullable String bottleneck) {}
    record Result(Outcome outcome, CraftFailureCode failureCode, String detail) {
        Result(Outcome outcome, String detail) {
            this(outcome, outcome == Outcome.FAILURE
                    ? CraftFailureCode.MATERIAL_EXTRACTION_FAILED : CraftFailureCode.NONE, detail);
        }

        Result {
            detail = detail == null ? "" : detail;
        }
    }
}
