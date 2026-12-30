package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputAccounting;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Unified output semantics for Create's two distinct probabilistic models without double-rolling:
 *
 * <ol>
 *     <li><b>Independent {@link ProcessingOutput} model</b> ({@code milling}, {@code crushing},
 *     {@code pressing}, {@code compacting}, {@code mixing}, {@code cutting}, {@code deploying},
 *     {@code item_application}, {@code sandpaper_polishing}, {@code filling}, {@code emptying}):
 *     entries with {@code chance >= 1.0f} are {@link OutputProbability#guaranteed()}; entries with
 *     {@code 0 < chance < 1.0f} are independent binomial draws per item count with
 *     {@code guaranteedMinimum = 0} and {@code maximum = stack.getCount()}. Same-item guaranteed
 *     and random entries (e.g. wheat milling: {@code 1x flour 100% + 2x flour 25% + 1x seeds 25%})
 *     keep ONLY the guaranteed amount in deterministic supply while preserving all random ports
 *     for targeted production and {@link OutputContract}.</li>
 *     <li><b>Mutually exclusive weighted pool model</b> ({@link SequencedAssemblyRecipe#resultPool}):
 *     {@link ProcessingOutput#getChance()} is a <i>weight</i>, never an independent probability.
 *     Each outcome has probability {@code w_i / sum(w)} sharing one {@code rollGroup}; the result
 *     is guaranteed if and only if 100% of total weight yields the same item stack.
 *     NEVER calls {@link ProcessingOutput#rollOutput()} on weighted pool entries.</li>
 * </ol>
 */
public final class CreateProcessingOutputSemantics {
    public static final int DEFAULT_MAX_ATTEMPTS = 16;

    private CreateProcessingOutputSemantics() {}

    // -------------------------------------------------------------------------
    // Model 1: Independent ProcessingOutput + deterministic FluidStack results
    // -------------------------------------------------------------------------

    public static List<RecipeOutputSpec> declareProcessingOutputs(ProcessingRecipe<?> recipe) {
        return declareProcessingOutputs(recipe, false);
    }

    public static List<RecipeOutputSpec> declareProcessingOutputs(
            ProcessingRecipe<?> recipe, boolean fluidPrimary) {
        Objects.requireNonNull(recipe, "recipe");
        return declareProcessingOutputs(
                recipe.getId(),
                recipe.getRollableResults(),
                recipe.getFluidResults(),
                fluidPrimary);
    }

    public static List<RecipeOutputSpec> declareProcessingOutputs(
            ResourceLocation recipeId,
            @Nullable List<ProcessingOutput> itemOutputs,
            @Nullable List<FluidStack> fluidOutputs) {
        return declareProcessingOutputs(recipeId, itemOutputs, fluidOutputs, false);
    }

    public static List<RecipeOutputSpec> declareProcessingOutputs(
            ResourceLocation recipeId,
            @Nullable List<ProcessingOutput> itemOutputs,
            @Nullable List<FluidStack> fluidOutputs,
            boolean fluidPrimary) {
        Objects.requireNonNull(recipeId, "recipeId");
        List<RecipeOutputSpec> declared = new ArrayList<>();
        boolean[] assignedPrimary = {false};

        if (fluidPrimary) {
            appendFluidOutputs(declared, fluidOutputs, assignedPrimary);
            appendIndependentItemOutputs(declared, recipeId, itemOutputs, assignedPrimary);
        } else {
            appendIndependentItemOutputs(declared, recipeId, itemOutputs, assignedPrimary);
            appendFluidOutputs(declared, fluidOutputs, assignedPrimary);
        }
        return List.copyOf(declared);
    }

    private static void appendIndependentItemOutputs(
            List<RecipeOutputSpec> declared,
            ResourceLocation recipeId,
            @Nullable List<ProcessingOutput> itemOutputs,
            boolean[] assignedPrimary) {
        if (itemOutputs == null || itemOutputs.isEmpty()) return;
        for (int index = 0; index < itemOutputs.size(); index++) {
            ProcessingOutput output = itemOutputs.get(index);
            if (output == null) continue;
            ItemStack stack = output.getStack();
            float chance = output.getChance();
            if (stack == null || stack.isEmpty() || !Float.isFinite(chance) || chance <= 0.0F) {
                continue;
            }
            int count = stack.getCount();
            OutputKind kind = assignedPrimary[0] ? OutputKind.SECONDARY : OutputKind.PRIMARY;
            assignedPrimary[0] = true;

            OutputProbability probability = chance >= 1.0F
                    ? OutputProbability.guaranteed()
                    : OutputProbability.probabilistic(
                            Math.min(1.0D, Math.max(0.0D, chance)),
                            DEFAULT_MAX_ATTEMPTS,
                            "create:" + recipeId + ":item:" + index);
            int guaranteed = probability.isGuaranteed() ? count : 0;
            declared.add(RecipeOutputSpec.item(
                    MaterialKey.of(stack),
                    guaranteed,
                    guaranteed,
                    count,
                    kind,
                    probability,
                    false,
                    null));
        }
    }

    private static void appendFluidOutputs(
            List<RecipeOutputSpec> declared,
            @Nullable List<FluidStack> fluidOutputs,
            boolean[] assignedPrimary) {
        if (fluidOutputs == null || fluidOutputs.isEmpty()) return;
        for (FluidStack fluid : fluidOutputs) {
            if (fluid == null || fluid.isEmpty()) continue;
            int amount = fluid.getAmount();
            if (amount <= 0) continue;
            OutputKind kind = assignedPrimary[0] ? OutputKind.SECONDARY : OutputKind.PRIMARY;
            assignedPrimary[0] = true;
            declared.add(RecipeOutputSpec.fluid(
                    IntegrationResourceKey.fluid(fluid),
                    amount,
                    amount,
                    amount,
                    kind,
                    OutputProbability.guaranteed(),
                    false,
                    null));
        }
    }

    // -------------------------------------------------------------------------
    // Model 2: Mutually exclusive weighted single-draw pool (SequencedAssembly)
    // -------------------------------------------------------------------------

    public static List<RecipeOutputSpec> declareWeightedPoolOutputs(SequencedAssemblyRecipe recipe) {
        Objects.requireNonNull(recipe, "recipe");
        return declareWeightedPoolOutputs(recipe.getId(), recipe.resultPool);
    }

    public static List<RecipeOutputSpec> declareWeightedPoolOutputs(
            ResourceLocation recipeId,
            @Nullable List<ProcessingOutput> resultPool) {
        Objects.requireNonNull(recipeId, "recipeId");
        if (resultPool == null || resultPool.isEmpty()) return List.of();

        List<WeightedEntry> valid = new ArrayList<>();
        double totalWeight = 0.0D;
        for (ProcessingOutput entry : resultPool) {
            if (entry == null) continue;
            ItemStack stack = entry.getStack();
            float weight = entry.getChance();
            if (stack == null || stack.isEmpty() || !Float.isFinite(weight) || weight <= 0.0F) {
                continue;
            }
            valid.add(new WeightedEntry(stack.copy(), weight));
            totalWeight += weight;
        }
        if (valid.isEmpty() || totalWeight <= 0.0D) return List.of();

        // Check whether 100% of total weight yields the exact same item+NBT.
        ItemStack first = valid.get(0).stack();
        boolean allSameIdentity = true;
        int minCount = first.getCount();
        int maxCount = first.getCount();
        for (int i = 1; i < valid.size(); i++) {
            ItemStack current = valid.get(i).stack();
            if (!ItemStack.isSameItemSameTags(first, current)) {
                allSameIdentity = false;
                break;
            }
            minCount = Math.min(minCount, current.getCount());
            maxCount = Math.max(maxCount, current.getCount());
        }
        if (allSameIdentity) {
            return List.of(RecipeOutputSpec.item(
                    MaterialKey.of(first),
                    minCount,
                    minCount,
                    maxCount,
                    OutputKind.PRIMARY,
                    OutputProbability.guaranteed(),
                    false,
                    null));
        }

        // Merge identical (item + NBT + count) entries in weight order while preserving first-seen ordering.
        List<MergedWeight> merged = new ArrayList<>();
        for (WeightedEntry entry : valid) {
            boolean combined = false;
            for (int i = 0; i < merged.size(); i++) {
                MergedWeight existing = merged.get(i);
                if (existing.stack().getCount() == entry.stack().getCount()
                        && ItemStack.isSameItemSameTags(existing.stack(), entry.stack())) {
                    merged.set(i, new MergedWeight(existing.stack(), existing.weight() + entry.weight()));
                    combined = true;
                    break;
                }
            }
            if (!combined) {
                merged.add(new MergedWeight(entry.stack(), entry.weight()));
            }
        }

        String rollGroup = "create:weighted:" + recipeId;
        List<RecipeOutputSpec> declared = new ArrayList<>(merged.size());
        for (int i = 0; i < merged.size(); i++) {
            MergedWeight entry = merged.get(i);
            double probabilityValue = entry.weight() / totalWeight;
            // Mutually exclusive multi-item pool: strictly < 1.0 even under floating-point rounding.
            double clamped = Math.min(Math.nextDown(1.0D), Math.max(0.0D, probabilityValue));
            OutputProbability probability = OutputProbability.probabilistic(
                    clamped, DEFAULT_MAX_ATTEMPTS, rollGroup);
            int count = entry.stack().getCount();
            declared.add(RecipeOutputSpec.item(
                    MaterialKey.of(entry.stack()),
                    0,
                    0,
                    count,
                    i == 0 ? OutputKind.PRIMARY : OutputKind.SECONDARY,
                    probability,
                    false,
                    null));
        }
        return List.copyOf(declared);
    }

    /** Computes the normalized probability {@code w_i / sum(w)} of entry {@code index} in a weighted pool. */
    public static double weightedPoolProbability(@Nullable List<ProcessingOutput> resultPool, int index) {
        if (resultPool == null || index < 0 || index >= resultPool.size()) return 0.0D;
        double totalWeight = 0.0D;
        double targetWeight = 0.0D;
        for (int i = 0; i < resultPool.size(); i++) {
            ProcessingOutput entry = resultPool.get(i);
            if (entry == null || entry.getStack().isEmpty()) continue;
            float weight = entry.getChance();
            if (!Float.isFinite(weight) || weight <= 0.0F) continue;
            totalWeight += weight;
            if (i == index) targetWeight = weight;
        }
        return totalWeight <= 0.0D ? 0.0D : targetWeight / totalWeight;
    }

    /** Returns true iff 100% of total weight in {@code resultPool} yields the exact same item+NBT. */
    public static boolean isWeightedPoolDeterministic(@Nullable List<ProcessingOutput> resultPool) {
        if (resultPool == null || resultPool.isEmpty()) return false;
        ItemStack first = ItemStack.EMPTY;
        for (ProcessingOutput entry : resultPool) {
            if (entry == null || entry.getStack().isEmpty()) continue;
            float weight = entry.getChance();
            if (!Float.isFinite(weight) || weight <= 0.0F) continue;
            if (first.isEmpty()) {
                first = entry.getStack();
            } else if (!ItemStack.isSameItemSameTags(first, entry.getStack())) {
                return false;
            }
        }
        return !first.isEmpty();
    }

    // -------------------------------------------------------------------------
    // Projections, guaranteed secondaries, and OutputContract construction
    // -------------------------------------------------------------------------

    /**
     * Returns ONLY guaranteed secondary item outputs ({@code guaranteedMinimum > 0}).
     * Probabilistic byproducts and probabilistic same-item extras are excluded so RSI
     * never treats unrolled random drops as missing required outputs.
     */
    public static List<ItemStack> guaranteedSecondaryOutputs(@Nullable List<RecipeOutputSpec> declared) {
        if (declared == null || declared.isEmpty()) return List.of();
        List<ItemStack> secondaries = new ArrayList<>();
        for (RecipeOutputSpec spec : declared) {
            if (spec.kind() != OutputKind.SECONDARY) continue;
            if (spec.guaranteedMinimum() <= 0L) continue;
            if (spec.resource().kind() == IntegrationResourceKey.ResourceKind.ITEM && spec.material() != null) {
                secondaries.add(spec.material().toStack((int) spec.guaranteedMinimum()));
            }
        }
        return List.copyOf(secondaries);
    }

    /**
     * Extracts the display/result stack for {@code ModRecipeHandler#getResultItem}.
     * Uses guaranteed count when primary is guaranteed, otherwise nominal maximum count
     * (never adding probabilistic secondary counts onto the primary stack).
     */
    public static ItemStack primaryResultStack(@Nullable List<RecipeOutputSpec> declared) {
        return primaryResultStack(declared, null);
    }

    public static ItemStack primaryResultStack(
            @Nullable List<RecipeOutputSpec> declared, @Nullable Item fluidTokenItem) {
        RecipeOutputSpec primary = findPrimary(declared);
        if (primary == null) return ItemStack.EMPTY;
        int count = primary.guaranteedMinimum() > 0L
                ? (int) primary.guaranteedMinimum()
                : primary.maximumPerOperation();
        if (count <= 0) return ItemStack.EMPTY;
        if (primary.resource().kind() == IntegrationResourceKey.ResourceKind.ITEM && primary.material() != null) {
            return primary.material().toStack(count);
        }
        if (primary.resource().kind() == IntegrationResourceKey.ResourceKind.FLUID) {
            return fluidTokenForResource(primary.resource(), count, fluidTokenItem);
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    public static IntegrationResourceKey primaryOutputResource(@Nullable List<RecipeOutputSpec> declared) {
        RecipeOutputSpec primary = findPrimary(declared);
        return primary == null ? null : primary.resource();
    }

    public static long primaryOutputUnits(@Nullable List<RecipeOutputSpec> declared) {
        RecipeOutputSpec primary = findPrimary(declared);
        if (primary == null) return 0L;
        return primary.guaranteedMinimum() > 0L ? primary.guaranteedMinimum() : primary.maximumAmount();
    }

    /** Sums guaranteed minimum output for a specific resource (ignores probabilistic bonus entries). */
    public static long totalGuaranteedUnits(
            @Nullable List<RecipeOutputSpec> declared, IntegrationResourceKey resource) {
        if (declared == null || resource == null) return 0L;
        long total = 0L;
        for (RecipeOutputSpec spec : declared) {
            if (spec.matchesTarget(resource)) {
                total = Math.addExact(total, spec.guaranteedMinimum());
            }
        }
        return total;
    }

    /** Sums maximum possible output for a specific resource across guaranteed + random entries. */
    public static long totalMaximumUnits(
            @Nullable List<RecipeOutputSpec> declared, IntegrationResourceKey resource) {
        if (declared == null || resource == null) return 0L;
        long total = 0L;
        for (RecipeOutputSpec spec : declared) {
            if (spec.matchesTarget(resource)) {
                total = Math.addExact(total, spec.maximumAmount());
            }
        }
        return total;
    }

    /**
     * Builds an execution-time {@link OutputContract} preserving every guaranteed and
     * probabilistic port. When every port has {@code guaranteedMinimum == 0},
     * {@link OutputContract#permitsEmptyResult()} returns {@code true} so a legal
     * zero-drop roll completes without failing output accounting.
     */
    public static OutputContract buildOutputContract(
            ResourceLocation recipeId,
            @Nullable List<RecipeOutputSpec> declared,
            OutputContract.Source source) {
        return buildOutputContract(recipeId, declared, source, null);
    }

    public static OutputContract buildOutputContract(
            ResourceLocation recipeId,
            @Nullable List<RecipeOutputSpec> declared,
            OutputContract.Source source,
            @Nullable Item fluidTokenItem) {
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(source, "source");
        if (declared == null || declared.isEmpty()) return OutputContract.none();

        List<OutputContract.Port> ports = new ArrayList<>(declared.size());
        int itemIdx = 0;
        int fluidIdx = 0;
        for (RecipeOutputSpec spec : declared) {
            ItemStack prototype;
            String portId;
            if (spec.resource().kind() == IntegrationResourceKey.ResourceKind.ITEM && spec.material() != null) {
                prototype = spec.material().toStack(1);
                portId = recipeId + ":item:" + (itemIdx++);
            } else if (spec.resource().kind() == IntegrationResourceKey.ResourceKind.FLUID) {
                prototype = fluidTokenForResource(spec.resource(), 1, fluidTokenItem);
                portId = recipeId + ":fluid:" + (fluidIdx++);
            } else {
                continue;
            }
            if (prototype.isEmpty() && spec.expectedPerOperation() > 0) continue;
            OutputContract.Kind kind = spec.kind() == OutputKind.PRIMARY
                    ? OutputContract.Kind.PRIMARY
                    : OutputContract.Kind.SECONDARY;
            ports.add(new OutputContract.Port(
                    portId,
                    null,
                    prototype,
                    spec.expectedPerOperation(),
                    kind,
                    source,
                    spec.minimumPerOperation(),
                    spec.maximumPerOperation(),
                    spec.probability(),
                    spec.dynamicIdentity(),
                    null));
        }
        return OutputContract.fromPorts(ports);
    }

    /**
     * 将真实从机器收取的物理产物列表按 {@link OutputContract} 的全部端口进行两遍归属
     * （第一遍优先填满各端口保底量，第二遍填充至各端口最大上限），生成带完整 {@code ports} 记录的
     * {@link OperationOutputSource.Handoff}。
     *
     * <p>解决 {@link OperationOutputSource.Handoff#physical(List, OutputContract)} 仅在单端口时填写
     * {@code ports}、导致多端口配方（如小麦磨粉、分液池流体+空瓶、工作盆多产物、序列装配加权池）在
     * {@link OutputAccounting#assess} 中必判短缺的问题。超出声明或未匹配的附加实物（如容器剩余物）
     * 仍完整保留在 {@link OperationOutputSource.Handoff#stacks()} 中交付，绝不丢物。</p>
     */
    public static OperationOutputSource.Handoff buildIdentifiedHandoff(
            @Nullable List<ItemStack> stacks, @Nullable OutputContract contract) {
        return buildIdentifiedHandoff(stacks, contract, 1L);
    }

    /** 支持显式操作次数（如手部/虚拟多连批）的多端口实物归属重载。 */
    public static OperationOutputSource.Handoff buildIdentifiedHandoff(
            @Nullable List<ItemStack> stacks, @Nullable OutputContract contract, long operations) {
        if (stacks == null || stacks.isEmpty()) {
            return new OperationOutputSource.Handoff(List.of(), List.of());
        }
        List<ItemStack> physical = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            if (stack != null && !stack.isEmpty()) {
                physical.add(stack.copy());
            }
        }
        if (physical.isEmpty()) {
            return new OperationOutputSource.Handoff(List.of(), List.of());
        }
        if (contract == null || contract.ports().isEmpty()) {
            return new OperationOutputSource.Handoff(physical, List.of());
        }
        long safeOps = Math.max(1L, operations);
        List<OutputAccounting.CollectedOutput> records =
                OutputAccounting.attributeReceived(contract, safeOps, physical);
        return new OperationOutputSource.Handoff(physical, records);
    }

    @Nullable
    private static RecipeOutputSpec findPrimary(@Nullable List<RecipeOutputSpec> declared) {
        if (declared == null || declared.isEmpty()) return null;
        for (RecipeOutputSpec spec : declared) {
            if (spec.kind() == OutputKind.PRIMARY) return spec;
        }
        return declared.get(0);
    }

    private static ItemStack fluidTokenForResource(
            IntegrationResourceKey resource, int amount, @Nullable Item fluidTokenItem) {
        if (fluidTokenItem != null) {
            FluidStack stack = CreateFluidIngredients.fluidStackFromResource(resource, amount);
            return stack.isEmpty() ? ItemStack.EMPTY : FluidTokenItem.token(fluidTokenItem, stack);
        }
        return FluidTokenItem.tokenFor(resource, amount);
    }

    private record WeightedEntry(ItemStack stack, double weight) {}

    private record MergedWeight(ItemStack stack, double weight) {}
}
