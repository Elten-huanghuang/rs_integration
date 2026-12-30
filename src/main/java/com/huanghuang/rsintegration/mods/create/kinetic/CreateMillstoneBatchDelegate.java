package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Physical execution delegate for Create 6.0.8 {@link MillstoneBlockEntity} ({@code create:milling}).
 *
 * <p>Bytecode-verified guarantees:</p>
 * <ul>
 *     <li>Verifies non-zero rotational speed and no overstress.</li>
 *     <li>Verifies {@code inputInv} is empty, {@code timer <= 0}, and {@code outputInv} is completely
 *     clear (because any single full slot in {@code outputInv} halts {@code MillstoneBlockEntity.tick()}
 *     and insufficient free slots silently discard rolled byproducts/remainders).</li>
 *     <li>Inserts directly into {@code inputInv} without skipping native {@code timer} progression;
 *     reports real cycle progress via {@code observedCycle}.</li>
 *     <li>Collects all primary outputs, probabilistic byproducts, and {@code getCraftingRemainingItem()}
 *     container returns from {@code outputInv}.</li>
 *     <li>On cancel/failure before consumption, extracts unconsumed input directly from
 *     {@code public millstone.inputInv} because {@code MillstoneInventoryHandler} forbids extracting
 *     from {@code inputInv}.</li>
 * </ul>
 */
public final class CreateMillstoneBatchDelegate extends CreateAbstractBatchDelegate {
    static final int DEFAULT_DURATION = 100;

    private MillstoneBlockEntity millstone;
    private MillingRecipe millingRecipe;
    private OperationInputRecovery inputRecovery;
    private List<RecipeOutputSpec> declaredOutputs = List.of();
    private int expectedDuration = DEFAULT_DURATION;
    private int lastObservedTimer = -1;
    @Nullable
    private Component customFailureMessage;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || declaredOutputs.isEmpty()) return OutputContract.none();
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declaredOutputs, OutputContract.Source.SLOT);
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof MillingRecipe;
    }

    @Override
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof MillingRecipe mr) || !mr.getFluidIngredients().isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : mr.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Override
    protected boolean bindMachine(ServerLevel level, BlockEntity root) {
        if (!(root instanceof MillstoneBlockEntity found)) return false;
        this.millstone = found;
        return true;
    }

    @Override
    protected boolean structureValid() {
        if (millstone == null || millstone.isRemoved() || level == null) return false;
        BlockPos targetPos = pos != null ? pos : millstone.getBlockPos();
        return CreateKineticSupport.isPosLoaded(level, targetPos)
                && level.getBlockEntity(targetPos) == millstone;
    }

    @Override
    protected boolean inputsIdle() {
        if (millstone == null || millstone.inputInv == null || millstone.outputInv == null) return false;
        return millstone.inputInv.getStackInSlot(0).isEmpty()
                && millstone.timer <= 0
                && !hasAnyFullOutputSlot(millstone.outputInv)
                && isOutputInventoryEmpty(millstone.outputInv);
    }

    @Override
    protected boolean isPowered() {
        return CreateKineticSupport.isPowered(millstone, false);
    }

    @Override
    protected Component unpoweredMessage() {
        if (millstone != null && CreateKineticSupport.isOverstressed(millstone)) {
            return Component.translatable("rsi.create.error.overstressed");
        }
        return super.unpoweredMessage();
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!(recipe instanceof MillingRecipe mr)) {
            return PreparationResult.fatal("not a milling recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        if (hasAnyFullOutputSlot(millstone.outputInv)) {
            return PreparationResult.retry("millstone has full output slot",
                    Component.translatable("rsi.create.error.millstone_output_full"));
        }
        this.millingRecipe = mr;
        this.declaredOutputs = CreateProcessingOutputSemantics.declareProcessingOutputs(mr, false);
        this.expectedDuration = effectiveDuration(mr);
        int neededSlots = requiredOutputSlots(mr);
        if (emptyOutputSlotCount(millstone.outputInv) < neededSlots) {
            return PreparationResult.retry("millstone lacks free output slots",
                    Component.translatable("rsi.create.error.inputs_occupied"));
        }
        return PreparationResult.ready();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (millstone == null || millingRecipe == null || materials.size() != 1) return false;
        ItemStack input = materials.get(0);
        if (input == null || input.isEmpty() || input.getCount() != 1) return false;

        // Verify the millstone's native recipe lookup selects the requested milling recipe.
        Optional<MillingRecipe> nativeMatch = findNativeMillingRecipe(level, input);
        if (nativeMatch.isPresent() && !nativeMatch.get().getId().equals(millingRecipe.getId())) {
            customFailureMessage = Component.translatable("rsi.create.error.millstone_recipe_conflict");
            return false;
        }
        if (nativeMatch.isEmpty() && !matchesSingleInput(millingRecipe, input, level)) {
            customFailureMessage = Component.translatable("rsi.create.error.recipe");
            return false;
        }

        ItemStack leftover = millstone.inputInv.insertItem(0, input.copy(), false);
        if (!leftover.isEmpty()) {
            if (leftover.getCount() < input.getCount()) {
                millstone.inputInv.extractItem(0, input.getCount() - leftover.getCount(), false);
            }
            return false;
        }
        inputRecovery = new OperationInputRecovery();
        inputRecovery.hold(input).place(millstone, millstone.inputInv, 0);
        placed(0);
        lastObservedTimer = -1;
        millstone.setChanged();
        millstone.sendData();
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (millstone == null || millstone.inputInv == null) return false;
        // 原生石磨每轮只消耗一件。外部续料时，已有产物同样证明本轮已结束。
        return !isOutputInventoryEmpty(millstone.outputInv)
                || (millstone.inputInv.getStackInSlot(0).isEmpty() && millstone.timer <= 0);
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || consumed || millstone == null
                || millstone.inputInv == null || millstone.outputInv == null) {
            return false;
        }
        // 原生石磨仅在 timer 归零的 process() 中消耗原料并写入输出槽；
        // 若 timer > 0 但输入槽被外部抽空且尚无任何产物，说明原料被外部移走。
        return millstone.timer > 0
                && millstone.inputInv.getStackInSlot(0).isEmpty()
                && isOutputInventoryEmpty(millstone.outputInv);
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (millstone == null) return false;
        int currentTimer = millstone.timer;
        if (currentTimer > 0 && (lastObservedTimer < 0 || currentTimer < lastObservedTimer)) {
            lastObservedTimer = currentTimer;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (millstone == null) return MachineCycleProgress.UNKNOWN;
        return computeProgress(millstone.timer, expectedDuration);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (millstone == null || millstone.outputInv == null) return List.of();
        List<ItemStack> outputs = drainInventory(millstone.outputInv);
        millstone.setChanged();
        millstone.sendData();
        return outputs;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (inputRecovery == null) return List.of();
        // 仅从投料时的原机器取回匹配的那一件，保留管道续料和被替换的槽位。
        List<ItemStack> recovered = inputRecovery.recover(level);
        if (!recovered.isEmpty()) {
            millstone.timer = 0;
            millstone.sendData();
        }
        return recovered;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        // 若取消到达时石磨已加工完成，通过 CreatePhysicalRecovery 安全归还全部成品，
        // 即使 player == null 或离线也绝不吞物，且不误报为未消耗原料退款。
        if (structureValid() && (consumed || isMachineCraftFinished(level, be))) {
            consumed = true;
            returnPhysicalItemsSafely(player, collectPhysicalOutputs(player), pos);
        }
        super.clearMachineState(be, player);
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected void onResetSubclassState() {
        if (inputRecovery != null) inputRecovery.release();
        inputRecovery = null;
        millstone = null;
        millingRecipe = null;
        declaredOutputs = List.of();
        expectedDuration = DEFAULT_DURATION;
        lastObservedTimer = -1;
        customFailureMessage = null;
    }

    // -------------------------------------------------------------------------
    // Pure / testable helper methods
    // -------------------------------------------------------------------------

    static int effectiveDuration(@Nullable MillingRecipe recipe) {
        if (recipe == null) return DEFAULT_DURATION;
        int duration = recipe.getProcessingDuration();
        return duration > 0 ? duration : DEFAULT_DURATION;
    }

    static int requiredOutputSlots(@Nullable MillingRecipe recipe) {
        if (recipe == null) return 1;
        // Reserve 1 slot per declared output entry plus 1 for any crafting remaining container.
        return Math.min(9, Math.max(1, recipe.getRollableResults().size() + 1));
    }

    /**
     * Returns true if ANY slot in {@code outputInv} is at its stack/slot limit.
     * In Create 6.0.8, {@code MillstoneBlockEntity.tick()} immediately returns and halts milling
     * whenever any single output slot reaches its slot limit.
     */
    public static boolean hasAnyFullOutputSlot(@Nullable ItemStackHandler outputInv) {
        if (outputInv == null) return true;
        for (int i = 0; i < outputInv.getSlots(); i++) {
            ItemStack stack = outputInv.getStackInSlot(i);
            if (!stack.isEmpty()) {
                int limit = Math.min(outputInv.getSlotLimit(i), stack.getMaxStackSize());
                if (stack.getCount() >= limit) return true;
            }
        }
        return false;
    }

    public static boolean isOutputInventoryEmpty(@Nullable ItemStackHandler outputInv) {
        if (outputInv == null) return false;
        for (int i = 0; i < outputInv.getSlots(); i++) {
            if (!outputInv.getStackInSlot(i).isEmpty()) return false;
        }
        return true;
    }

    public static int emptyOutputSlotCount(@Nullable ItemStackHandler outputInv) {
        if (outputInv == null) return 0;
        int empty = 0;
        for (int i = 0; i < outputInv.getSlots(); i++) {
            if (outputInv.getStackInSlot(i).isEmpty()) empty++;
        }
        return empty;
    }

    public static MachineCycleProgress computeProgress(int timer, int totalDuration) {
        if (totalDuration <= 0 || timer <= 0) return MachineCycleProgress.UNKNOWN;
        long clamped = Math.min(timer, totalDuration);
        long completed = Math.max(0L, totalDuration - clamped);
        return MachineCycleProgress.of(completed, totalDuration);
    }

    static List<ItemStack> drainInventory(ItemStackHandler handler) {
        List<ItemStack> collected = new ArrayList<>();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack extracted = handler.extractItem(i, Integer.MAX_VALUE, false);
            if (!extracted.isEmpty()) collected.add(extracted);
        }
        return collected;
    }

    static Optional<MillingRecipe> findNativeMillingRecipe(@Nullable Level level, ItemStack input) {
        if (level == null || input == null || input.isEmpty()) return Optional.empty();
        ItemStackHandler single = new ItemStackHandler(1);
        single.setStackInSlot(0, input.copyWithCount(1));
        RecipeWrapper wrapper = new RecipeWrapper(single);
        try {
            return AllRecipeTypes.MILLING.find(wrapper, level);
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without bound Create RegistryObjects: scan RecipeManager directly.
            var manager = level.getRecipeManager();
            if (manager == null) return Optional.empty();
            for (Recipe<?> candidate : manager.getRecipes()) {
                if (candidate instanceof MillingRecipe mr && mr.matches(wrapper, level)) {
                    return Optional.of(mr);
                }
            }
            return Optional.empty();
        }
    }

    private static boolean matchesSingleInput(MillingRecipe recipe, ItemStack input, @Nullable Level level) {
        ItemStackHandler single = new ItemStackHandler(1);
        single.setStackInSlot(0, input.copyWithCount(1));
        return recipe.matches(new RecipeWrapper(single), level);
    }
}
