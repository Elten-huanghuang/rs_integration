package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery.Input;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.goetydelight.GoetyDelightCookingPotSupport;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.FarmersDelightReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Batch delegate for Farmer's Delight Cooking Pot and derivative cooking pots. */
public class CookingPotBatchDelegate extends BufferedSlotMachineDelegate {

    private static final int INPUT_SLOTS = 6;
    private static final int MEAL_DISPLAY_SLOT = 6;
    private static final int CONTAINER_SLOT = 7;
    private static final int OUTPUT_SLOT = 8;

    private boolean arcaneCookingPot;
    private boolean goetyDelightCookingPot;
    private BlockEntity spellPotEntity;
    private FarmersSpellPotAccess spellPot;
    private ItemStack placedScroll = ItemStack.EMPTY;
    @Nullable private OperationInputRecovery inputRecovery;

    @Nullable @Override
    protected Recipe<?> resolveRecipe(ServerLevel level, ResourceLocation recipeId) {
        Recipe<?> found = super.resolveRecipe(level, recipeId);
        return found != null ? found : CosmopolitanTisaneRecipeResolver.resolve(recipeId);
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, this::isSupportedRecipe)) return false;
        this.arcaneCookingPot = false;
        this.inputRecovery = null;
        BlockEntity existing = myLevel.getBlockEntity(pos);
        this.spellPotEntity = existing instanceof FarmersSpellPotAccess ? existing : null;
        this.spellPot = existing instanceof FarmersSpellPotAccess pot ? pot : null;
        if (FarmersSpellPotSupport.isRecipe(recipe) && spellPot == null) return false;
        if (!GoetyDelightCookingPotSupport.acceptsRecipe(existing, recipe)) return false;
        this.goetyDelightCookingPot = GoetyDelightCookingPotSupport.isCookingPot(existing);
        this.arcaneCookingPot = ArcaneStoveSupport.isArcaneCookingPot(existing);
        IItemHandler existingInv = existing != null && isSupportedBlockEntity(existing) ? getInventory(existing) : null;
        return existingInv != null && existingInv.getSlots() >= inventorySize();
    }

    @Override
    public PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim, BlockPos pos) {
        PreparationResult result = super.prepare(player, recipeId, dim, pos);
        if (result.state() != PreparationState.READY || spellPot != null || arcaneStoveBelow() != null) return result;
        Component requirement = missingCookingRequirement(myLevel.getBlockEntity(pos));
        return requirement == null ? result
                : PreparationResult.waiting("cooking pot lacks its required heat or soul energy at " + pos, requirement);
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        List<IngredientSpec> raw = handler != null
                ? handler.getIngredients(recipe) : RecipeIngredients.extractIngredientSpecs(recipe);
        List<IngredientSpec> specs = raw == null ? new ArrayList<>() : new ArrayList<>(raw);

        ItemStack declared = getDeclaredContainerItem(recipe);
        ItemStack container = getRequiredContainer(recipe, myLevel != null ? myLevel.registryAccess() : null);
        if (!declared.isEmpty() && !container.isEmpty()
                && (!ItemStack.isSameItemSameTags(declared, container) || declared.getCount() != container.getCount())) {
            for (int i = specs.size() - 1; i >= 0; i--) {
                IngredientSpec spec = specs.get(i);
                if (spec.count() == declared.getCount() && spec.ingredient().test(declared)) {
                    specs.remove(i);
                    break;
                }
            }
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), container.getCount()));
        } else if (declared.isEmpty() && !container.isEmpty() && !FarmersSpellPotSupport.isRecipe(recipe)) {
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), container.getCount()));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlotWithLocalWorldItems();
    }

    @Override
    public void prepareGraphBatch(int executions) {
        int requested = Math.max(1, executions);
        plannedOperations = supportsInputBuffer() ? Math.max(1, inputBufferPlan(requested).operations()) : 1;
    }

    @Override
    public boolean supportsInputBuffer() {
        if (spellPot != null || !inputBufferEnabled() || arcaneCookingPot || goetyDelightCookingPot
                || recipe == null || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        BlockEntity machine = myLevel.getBlockEntity(myPos);
        if (machine == null || !supportsBufferedMachine(machine)) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty() || specs.size() > inputSlots() + 1) return false;
        ItemStack requiredContainer = getRequiredContainer(recipe, myLevel.registryAccess());
        if (!supportsBufferedContainer(requiredContainer, getDeclaredContainerItem(recipe))) return false;
        int ingredientCount = specs.size() - (requiredContainer.isEmpty() ? 0 : 1);
        if (ingredientCount <= 0 || ingredientCount > inputSlots()) return false;
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            ItemStack proto = ingredientPrototype(spec);
            if (spec == null || spec.isEmpty() || spec.role() != DemandRole.CONSUMED
                    || spec.count() <= 0 || proto.isEmpty()) return false;
            if (i < ingredientCount && hasIngredientRemainderRisk(machine, spec)) return false;
        }
        return !getExpectedRecipeResult(recipe, myLevel.registryAccess()).isEmpty();
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null || handler.getSlots() < inventorySize()) return InputBufferContract.none();
        List<IngredientSpec> specs = recipeSlots();
        ItemStack container = getRequiredContainer(recipe, myLevel.registryAccess());
        int ingredientCount = specs.size() - (container.isEmpty() ? 0 : 1);
        List<InputBufferContract.InputSlot> inputs = new ArrayList<>(specs.size());
        for (int i = 0; i < ingredientCount; i++) {
            IngredientSpec spec = specs.get(i);
            ItemStack proto = ingredientPrototype(spec);
            inputs.add(new InputBufferContract.InputSlot("slot:" + i, i, proto, spec.count(),
                    slotCapacity(handler, i, proto), spec.consumption()));
        }
        if (!container.isEmpty()) {
            IngredientSpec spec = specs.get(specs.size() - 1);
            ItemStack proto = ingredientPrototype(spec);
            inputs.add(new InputBufferContract.InputSlot("slot:" + (specs.size() - 1), containerSlot(), proto,
                    spec.count(), slotCapacity(handler, containerSlot(), proto), spec.consumption()));
        }
        ItemStack output = getExpectedRecipeResult(recipe, myLevel.registryAccess());
        int operations = bufferedOperationCapacity(inputBufferLimit(), inputs,
                output.getCount(), slotCapacity(handler, outputSlot(), output));
        if (operations <= 0) return InputBufferContract.none();
        return new InputBufferContract(operations, inputs, List.of(new OutputContract.Port(
                outputPortId(), outputSlot(), output, output.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player, @NotNull InputBufferPlan plan,
                                          @NotNull ExtractionLedger sharedLedger) {
        if (plan != null && plan.enabled()) {
            List<ItemStack> stacks = new ArrayList<>(plan.inputs().size());
            for (InputBufferPlan.InputSlot in : plan.inputs()) stacks.add(in.stack());
            holdInputs(player, stacks);
        }
        if (!supportsInputBuffer() || plan == null || !plan.enabled()) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || plan.inputs().size() != specs.size()) return false;
        boolean hasContainer = !getRequiredContainer(recipe, myLevel.registryAccess()).isEmpty();
        List<ItemStack> ordered = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            InputBufferPlan.InputSlot input = inputByEntryId(plan, "slot:" + i);
            IngredientSpec spec = specs.get(i);
            int expectedSlot = (i == specs.size() - 1 && hasContainer) ? containerSlot() : i;
            long required = (long) spec.count() * plan.operations();
            if (input == null || input.slot() != expectedSlot
                    || input.consumption().reusableWithinWorkerBatch()
                    || input.perOperation() != spec.count() || required > Integer.MAX_VALUE
                    || input.stack().getCount() != (int) required
                    || !spec.ingredient().test(input.stack())) return false;
            ordered.add(input.stack().copy());
        }
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        return startPreparedOperation(player, ordered, sharedLedger);
    }

    @Override
    public OutputContract outputContract() {
        if (!supportsInputBuffer()) return OutputContract.none();
        ItemStack output = getExpectedRecipeResult(recipe, myLevel.registryAccess());
        return output.isEmpty() ? OutputContract.none() : new OutputContract(List.of(new OutputContract.Port(
                outputPortId(), outputSlot(), output, output.getCount(),
                OutputContract.Kind.PRIMARY, OutputContract.Source.SLOT)));
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            CraftStorageEndpoint endpoint = storageEndpoint();
            if (endpoint == null) return false;
            ledger.setStorageEndpoint(endpoint);
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = ledger.reserve(spec.ingredient(), spec.count(), endpoint, player, myDim, myPos);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            boolean started = false;
            try {
                started = startPreparedOperation(player, materials, ledger);
                return started;
            } finally {
                if (started) {
                    usingSharedLedger = false;
                } else {
                    recover(player, "cooking pot start failed");
                    List<ItemStack> recovered = failureRecoveredInputs();
                    if (recovered != null) {
                        ledger.retainCommittedRefunds(recovered);
                        ledger.refundCommittedToEndpoint(endpoint, player);
                    }
                }
            }
        }
    }

    private List<Input> holdInputs(ServerPlayer player, List<ItemStack> materials) {
        this.player = player;
        this.usingSharedLedger = true;
        this.craftDone = false;
        this.startFailureDetail = null;
        this.inputRecovery = new OperationInputRecovery();
        List<Input> held = new ArrayList<>(materials.size());
        for (ItemStack m : materials) held.add(inputRecovery.hold(m));
        return held;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        List<Input> inputs = holdInputs(player, materials);
        boolean started = false;
        try {
            started = startPreparedInternal(player, materials, inputs);
            return started;
        } finally {
            if (!started) inputRecovery.recover(myLevel);
        }
    }

    private boolean startPreparedInternal(ServerPlayer player, List<ItemStack> materials, List<Input> inputs) {
        int scrollIndex = -1;
        if (spellPot != null) {
            scrollIndex = 0;
            for (Ingredient ing : recipe.getIngredients()) if (!ing.isEmpty()) scrollIndex++;
        }
        if (!placedScroll.isEmpty() && scrollIndex >= 0 && scrollIndex < materials.size()
                && ItemStack.matches(placedScroll, materials.get(scrollIndex))) {
            inputs.get(scrollIndex).release();
        }
        if (!myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isSupportedBlockEntity(be)) return false;
        if ((be instanceof FarmersSpellPotAccess || spellPot != null) && be != spellPotEntity) return false;
        if (!GoetyDelightCookingPotSupport.acceptsRecipe(be, recipe)) return false;

        IItemHandler itemHandler = getInventory(be);
        if (itemHandler == null || itemHandler.getSlots() < inventorySize() || storageEndpoint() == null) return false;

        List<IngredientSpec> requiredSpecs = recipeSlots();
        ItemStack requiredContainer = getRequiredContainer(recipe, myLevel.registryAccess());
        if (goetyDelightCookingPot && !GoetyDelightCookingPotSupport.matchesNativeChoice(
                be, recipe, materials, !requiredContainer.isEmpty())) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.goetydelight.recipe_conflict"));
            return false;
        }

        ItemStack selectedScroll = ItemStack.EMPTY;
        Input scrollInput = null;
        if (spellPot != null) {
            ResourceLocation school = FarmersSpellPotSupport.requiredSchool(recipe);
            if (school != null) {
                if (requiredSpecs == null || materials.size() != requiredSpecs.size()
                        || scrollIndex >= materials.size()
                        || requiredSpecs.get(scrollIndex).role() != DemandRole.CATALYST) return false;
                selectedScroll = materials.get(scrollIndex);
                if (selectedScroll.getCount() != 1 || !school.equals(FarmersSpellPotSupport.schoolOf(selectedScroll))
                        || !spellPot.rsi$scrollInventory().isItemValid(0, selectedScroll)) {
                    CraftChatNotifier.sendWarn(player, Component.translatable("rsi.farmers_spell.scroll_required", school.toString()));
                    return false;
                }
                materials = new ArrayList<>(materials);
                materials.remove(scrollIndex);
                scrollInput = inputs.remove(scrollIndex);
                requiredSpecs = new ArrayList<>(requiredSpecs);
                requiredSpecs.remove(scrollIndex);
            }
            if (!FarmersSpellPotSupport.matchesNativeChoice(myLevel, recipe, materials, selectedScroll, !requiredContainer.isEmpty())) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.farmers_spell.recipe_conflict"));
                return false;
            }
            if (!FarmersSpellPotSupport.hasHeat(be, myLevel, myPos, selectedScroll)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.farmersdelight.no_heat"));
                return false;
            }
            if (!prepareScrollSlot(selectedScroll)) return false;
        }

        BlockEntity heatSource = arcaneStoveBelow();
        if (spellPot == null && heatSource == null && !checkCookingRequirement(player, be)) return false;
        if (!drainExistingContentsAndNotify(itemHandler)) return false;

        forceMachineChunk(myLevel, myPos, true);
        if (heatSource != null && !ArcaneStoveSupport.ensureBurning(player, heatSource,
                FarmersDelightRecipeHandler.getCookTime(recipe), new ArcaneStoveSupport.FuelAccess() {
                    @Override public ItemStack extract(ItemStack template) { return extractExactFromStorage(player, template, 1, false); }
                    @Override public void refund(ItemStack stack) { refundToStorageOrPlayer(stack); }
                })) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        if (heatSource != null && spellPot == null && !checkCookingRequirement(player, be)) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }

        ItemStack containerMaterial = ItemStack.EMPTY;
        int inputEnd = materials.size();
        if (!requiredContainer.isEmpty()) {
            ItemStack supplied = inputEnd == 0 ? ItemStack.EMPTY : materials.get(inputEnd - 1);
            if (supplied.isEmpty() || !ItemStack.isSameItem(supplied, requiredContainer)) {
                startFailureDetail = "invalid serving container for recipe " + recipe.getId();
                return false;
            }
            long requiredCount = (long) requiredContainer.getCount() * plannedOperations;
            if (requiredCount > Integer.MAX_VALUE || supplied.getCount() != (int) requiredCount) {
                startFailureDetail = "wrong serving container count for recipe " + recipe.getId();
                return false;
            }
            containerMaterial = supplied.copy();
            inputEnd--;
        }

        List<Integer> ingredientIndices = new ArrayList<>(inputEnd);
        for (int i = 0; i < inputEnd; i++) if (!materials.get(i).isEmpty()) ingredientIndices.add(i);
        int materialCount = ingredientIndices.size();
        int requiredInputCount = requiredSpecs == null ? 0 : requiredSpecs.size() - (requiredContainer.isEmpty() ? 0 : 1);
        if (materialCount > inputSlots() || requiredInputCount != materialCount) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }

        for (int slot = 0; slot < materialCount; slot++) {
            int materialIndex = ingredientIndices.get(slot);
            ItemStack mat = materials.get(materialIndex);
            IngredientSpec spec = requiredSpecs.get(slot);
            long requiredCount = (long) spec.count() * plannedOperations;
            if (requiredCount > Integer.MAX_VALUE || mat.getCount() != (int) requiredCount || !spec.ingredient().test(mat)) {
                RsiCore.LOGGER.warn("[RSI-Batch-CookingPot] ingredient mismatch recipe={} slot={} need={}",
                        recipe.getId(), slot, CraftingText.describeIngredient(spec.ingredient()).getString());
                forceMachineChunk(myLevel, myPos, false);
                return false;
            }
            if (!placeInput(inputs.get(materialIndex), be, itemHandler, slot, mat).isEmpty()) return false;
        }
        be.setChanged();

        if (!requiredContainer.isEmpty()) {
            if (!itemHandler.getStackInSlot(containerSlot()).isEmpty()
                    || !itemHandler.insertItem(containerSlot(), containerMaterial, true).isEmpty()
                    || !placeInput(inputs.get(inputEnd), be, itemHandler, containerSlot(), containerMaterial).isEmpty()) {
                return false;
            }
            be.setChanged();
        }
        if (spellPot != null) {
            if (scrollInput != null && !installScroll(selectedScroll, scrollInput)) return false;
            spellPot.rsi$setManagedCooking(true);
        }
        markCraftStarted();
        return true;
    }

    private ItemStack placeInput(Input input, BlockEntity be, IItemHandler handler, int slot, ItemStack stack) {
        if (!handler.getStackInSlot(slot).isEmpty()) return stack;
        input.place(be, handler, slot);
        ItemStack remainder = handler.insertItem(slot, stack.copy(), false);
        if (!remainder.isEmpty()) inputRecovery.hold(remainder);
        return remainder;
    }

    @Override
    protected CraftObservation observeMachineCraft(ServerLevel level, BlockEntity be) {
        if (spellPot != null) {
            if (be != spellPotEntity) return failObservation("Arcane Cooking Pot replaced");
            if (!ItemStack.matches(placedScroll, spellPot.rsi$scrollInventory().getStackInSlot(0))
                    && !isMachineCraftFinished(level, be)) {
                return failObservation("Arcane Cooking Pot scroll changed during cooking");
            }
        }
        return super.observeMachineCraft(level, be);
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!isSupportedBlockEntity(be)) return false;
        IItemHandler handler = getInventory(be);
        if (handler == null) return false;
        int expectedCount = expectedOutputCount();
        ItemStack output = handler.getStackInSlot(outputSlot());
        if (!output.isEmpty()) return matchesRecipeOutput(output) && output.getCount() >= expectedCount;
        if (!getDeclaredContainerItem(recipe).isEmpty()) return false;
        ItemStack inferred = getRequiredContainer(recipe, level.registryAccess());
        ItemStack storedContainer = handler.getStackInSlot(containerSlot());
        ItemStack meal = handler.getStackInSlot(mealDisplaySlot());
        return !inferred.isEmpty() && storedContainer.getCount() >= inferred.getCount()
                && ItemStack.isSameItem(inferred, storedContainer)
                && matchesRecipeOutput(meal) && meal.getCount() >= expectedCount;
    }

    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        IItemHandler handler = be == null ? null : getInventory(be);
        if (handler == null) return ItemStack.EMPTY;
        ItemStack result = handler.extractItem(outputSlot(), 64, false);
        if (result.isEmpty()) {
            ItemStack meal = handler.getStackInSlot(mealDisplaySlot());
            ItemStack inferred = getRequiredContainer(recipe, myLevel.registryAccess());
            ItemStack storedContainer = handler.getStackInSlot(containerSlot());
            if (getDeclaredContainerItem(recipe).isEmpty() && !inferred.isEmpty()
                    && storedContainer.getCount() >= inferred.getCount()
                    && ItemStack.isSameItem(inferred, storedContainer) && matchesRecipeOutput(meal)) {
                result = handler.extractItem(mealDisplaySlot(), meal.getCount(), false);
                handler.extractItem(containerSlot(), inferred.getCount(), false);
            }
        }
        be.setChanged();
        craftDone = true;
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        recoverFailureInputs(myLevel);
        stopManagedCooking();
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        plannedOperations = 1;
    }

    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        if (inputRecovery != null) recoverFailureInputs(null);
        stopManagedCooking();
    }

    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        if (inputRecovery != null) recoverFailureInputs(null);
        stopManagedCooking();
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        stopManagedCooking();
        forceMachineChunk(myLevel, myPos, false);
        clearMachineSlotsAndRefund();
        if (inputRecovery != null) inputRecovery.release();
        inputRecovery = null;
        craftDone = false;
        plannedOperations = 1;
        if (placedScroll.isEmpty()) setStorageEndpoint(null);
    }

    private boolean prepareScrollSlot(ItemStack selectedScroll) {
        var slot = spellPot.rsi$scrollInventory();
        if (!placedScroll.isEmpty()) {
            return ItemStack.matches(placedScroll, selectedScroll)
                    && ItemStack.matches(placedScroll, slot.getStackInSlot(0));
        }
        ItemStack previous = slot.getStackInSlot(0);
        if (!previous.isEmpty()) {
            ItemStack extracted = slot.extractItem(0, previous.getCount(), false);
            if (!extracted.isEmpty()) refundToStorageOrPlayer(extracted);
        }
        return slot.getStackInSlot(0).isEmpty();
    }

    private boolean installScroll(ItemStack selectedScroll, Input scrollInput) {
        if (!placedScroll.isEmpty()) return true;
        var slot = spellPot.rsi$scrollInventory();
        if (!slot.getStackInSlot(0).isEmpty()
                || !placeInput(scrollInput, spellPotEntity, slot, 0, selectedScroll).isEmpty()) return false;
        scrollInput.release();
        placedScroll = selectedScroll.copy();
        return true;
    }

    private void stopManagedCooking() { if (spellPot != null) spellPot.rsi$setManagedCooking(false); }

    private boolean isSameSpellPotLoaded() {
        return spellPot != null && myLevel.hasChunkAt(myPos) && !spellPotEntity.isRemoved()
                && myLevel.getBlockEntity(myPos) == spellPotEntity;
    }

    private ItemStack takeOwnedScroll() {
        if (placedScroll.isEmpty() || !isSameSpellPotLoaded()) return ItemStack.EMPTY;
        var slot = spellPot.rsi$scrollInventory();
        if (!ItemStack.matches(placedScroll, slot.getStackInSlot(0))) return ItemStack.EMPTY;
        ItemStack recovered = slot.extractItem(0, placedScroll.getCount(), false);
        if (!recovered.isEmpty()) placedScroll = ItemStack.EMPTY;
        return recovered;
    }

    @Override public List<ItemStack> collectReusableMaterials(ServerPlayer player) {
        ItemStack scroll = takeOwnedScroll();
        return scroll.isEmpty() ? List.of() : List.of(scroll);
    }

    @Override public void releaseReusableMaterials(ServerPlayer player) {
        for (ItemStack scroll : collectReusableMaterials(player)) {
            ItemStack leftover = insertIntoStorage(player, scroll, false);
            if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    @Override
    public boolean transferReusableMaterialsTo(IBatchDelegate successor) {
        if (placedScroll.isEmpty()) return true;
        if (!(successor instanceof CookingPotBatchDelegate next) || !isSameSpellPotLoaded()
                || next.spellPotEntity != spellPotEntity || !next.placedScroll.isEmpty()) return false;
        next.placedScroll = placedScroll;
        placedScroll = ItemStack.EMPTY;
        return true;
    }

    @Nullable @Override
    public ExpectedProduction getExpectedProduction() {
        ItemStack result = getExpectedRecipeResult(recipe, myLevel != null ? myLevel.registryAccess() : null);
        return result.isEmpty() ? null : new ExpectedProduction(result, expectedOutputCount());
    }

    @Override protected int expectedOutputCount() {
        ItemStack result = getExpectedRecipeResult(recipe, myLevel != null ? myLevel.registryAccess() : null);
        if (result.isEmpty()) return 0;
        long count = (long) result.getCount() * Math.max(1, plannedOperations);
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
    }

    protected boolean hasIngredientRemainderRisk(BlockEntity machine, IngredientSpec spec) {
        if (spec == null || spec.ingredient() == null) return true;
        Class<?> beClass = ingredientRemainderOverridesClass(machine);
        if (beClass == null) return true;
        Object val = Reflect.read(Reflect.getterHandle(beClass, "INGREDIENT_REMAINDER_OVERRIDES"), null);
        if (!(val instanceof Map<?, ?> map)) return true;
        ItemStack[] candidates = spec.ingredient().getItems();
        if (candidates.length == 0) return true;
        for (ItemStack c : candidates) {
            if (c == null || c.isEmpty() || c.hasCraftingRemainingItem() || map.containsKey(c.getItem())) return true;
        }
        return false;
    }

    protected boolean inputBufferEnabled() { return RSIntegrationConfig.ENABLE_FARMERS_DELIGHT_COOKING_POT_INPUT_BUFFER.get(); }
    @Nullable protected Class<?> ingredientRemainderOverridesClass(BlockEntity machine) { return FarmersDelightReflection.cookingPotBEClass; }
    @Override protected int inputBufferLimit() { return Math.max(1, RSIntegrationConfig.FARMERS_DELIGHT_COOKING_POT_INPUT_BUFFER_LIMIT.get()); }
    protected boolean supportsBufferedMachine(BlockEntity machine) {
        return FarmersDelightReflection.cookingPotBEClass != null && FarmersDelightReflection.cookingPotBEClass.isInstance(machine);
    }
    protected boolean supportsBufferedContainer(ItemStack required, ItemStack declared) {
        return required.isEmpty() || ItemStack.isSameItemSameTags(required, declared);
    }
    protected String outputPortId() { return "farmersdelight:cooking_pot:output"; }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        ItemStack container = getContainerItem(recipe, player.level().registryAccess());
        if (!container.isEmpty()) {
            warnings.add(Component.translatable("rsi.farmersdelight.container_needed", container.getHoverName()));
        }
        ResourceLocation school = FarmersSpellPotSupport.requiredSchool(recipe);
        if (school != null) {
            warnings.add(Component.translatable("rsi.farmers_spell.scroll_required", school.toString()));
            warnings.add(Component.translatable("rsi.farmers_spell.heat_warning"));
            return warnings;
        }
        boolean arcaneCombination = false;
        if (pos != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
            if (level != null && level.hasChunkAt(pos) && level.hasChunkAt(pos.below())) {
                BlockEntity pot = level.getBlockEntity(pos);
                if (GoetyDelightCookingPotSupport.usesNecroticCooking(pot, recipe)) {
                    if (!GoetyDelightCookingPotSupport.canPowerNecroticCooking(pot)) {
                        warnings.add(Component.translatable("rsi.goetydelight.soul_required"));
                    }
                    return warnings;
                }
                arcaneCombination = ArcaneStoveSupport.isArcaneCookingPot(pot)
                        && ArcaneStoveSupport.isArcaneStove(level.getBlockEntity(pos.below()));
            }
        }
        warnings.add(Component.translatable(arcaneCombination
                ? "rsi.farmersdelight.arcane_pot.plan_fuel" : "rsi.farmersdelight.heat_warning"));
        return warnings;
    }

    protected IItemHandler getInventory(BlockEntity be) {
        if (be instanceof FarmersSpellPotAccess pot) return pot.rsi$foodInventory();
        if (GoetyDelightCookingPotSupport.isCookingPot(be)) return GoetyDelightCookingPotSupport.getInventory(be);
        Object inv = Reflect.read(Reflect.getterHandle(be.getClass(), "inventory"), be);
        if (inv instanceof IItemHandler h) return h;
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER).resolve().orElse(null);
    }

    @Nullable private BlockEntity arcaneStoveBelow() {
        if (!arcaneCookingPot) return null;
        BlockEntity stove = myLevel.getBlockEntity(myPos.below());
        return ArcaneStoveSupport.isArcaneStove(stove) ? stove : null;
    }

    private boolean checkCookingRequirement(ServerPlayer player, BlockEntity pot) {
        Component req = missingCookingRequirement(pot);
        if (req == null) return true;
        CraftChatNotifier.sendError(player, req);
        return false;
    }

    @Nullable private Component missingCookingRequirement(@Nullable BlockEntity pot) {
        if (GoetyDelightCookingPotSupport.usesNecroticCooking(pot, recipe)) {
            return GoetyDelightCookingPotSupport.canPowerNecroticCooking(pot) ? null
                    : Component.translatable("rsi.goetydelight.soul_required");
        }
        return pot != null && isHeated(pot) ? null : Component.translatable("rsi.farmersdelight.no_heat");
    }

    protected boolean isHeated(BlockEntity be) { return isHeatedAt(be); }

    private static ItemStack getDeclaredContainerItem(Recipe<?> recipe) {
        return FarmersDelightRecipeHandler.getOutputContainer(recipe);
    }

    public static ItemStack getContainerItem(Recipe<?> recipe, @Nullable RegistryAccess access) {
        ItemStack declared = getDeclaredContainerItem(recipe);
        if (!declared.isEmpty()) return declared;
        try {
            ItemStack result = getRecipeResult(recipe, access);
            if (!result.isEmpty() && result.hasCraftingRemainingItem()) {
                ItemStack rem = result.getCraftingRemainingItem();
                if (!rem.isEmpty()) return rem.copyWithCount(Math.max(1, result.getCount()));
            }
        } catch (Exception ignored) { }
        return ItemStack.EMPTY;
    }

    private boolean matchesRecipeOutput(ItemStack stack) {
        ItemStack expected = getExpectedRecipeResult(recipe, myLevel != null ? myLevel.registryAccess() : null);
        return goetyDelightCookingPot
                ? GoetyDelightCookingPotSupport.matchesOutputIgnoringNbt(stack, expected)
                : matchesRecipeOutputStack(stack, expected, arcaneCookingPot);
    }

    static boolean matchesRecipeOutputStack(ItemStack stack, ItemStack expected, boolean arcaneCookingPot) {
        if (stack.isEmpty() || expected.isEmpty() || !ItemStack.isSameItem(stack, expected)
                || stack.getCount() < expected.getCount()) return false;
        if (ItemStack.isSameItemSameTags(stack, expected)) return true;
        if (!arcaneCookingPot) return false;
        ItemStack normalized = stack.copy();
        if (normalized.hasTag()) {
            normalized.getTag().remove("IronsSpellsDelightArcaneCooked");
            if (normalized.getTag().isEmpty()) normalized.setTag(null);
        }
        return ItemStack.isSameItemSameTags(normalized, expected);
    }

    protected static ItemStack getRecipeResult(Recipe<?> recipe, @Nullable RegistryAccess access) {
        if (recipe instanceof CraftingRecipe) return ItemStack.EMPTY;
        try { return ModRecipeHandlers.tryGetResultItem(recipe, access); }
        catch (Exception e) { return ItemStack.EMPTY; }
    }

    private void recoverFailureInputs(@Nullable ServerLevel level) {
        List<ItemStack> recovered = new ArrayList<>();
        if (inputRecovery != null) {
            recovered.addAll(inputRecovery.recover(level));
            inputRecovery = null;
        }
        ItemStack scroll = level == null ? ItemStack.EMPTY : takeOwnedScroll();
        if (!scroll.isEmpty()) recovered.add(scroll);
        recordFailureRecoveredInputs(recovered);
        if (!usingSharedLedger) recovered.forEach(this::refundToStorageOrPlayer);
    }

    private void clearMachineSlotsAndRefund() {
        if (!myLevel.hasChunkAt(myPos)) return;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isSupportedBlockEntity(be)) return;
        IItemHandler handler = getInventory(be);
        if (handler == null || handler.getSlots() < inventorySize()) return;
        for (int slot = 0; slot < inputSlots(); slot++) {
            ItemStack s = handler.extractItem(slot, 64, false);
            if (!s.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(s);
        }
        ItemStack meal = handler.extractItem(mealDisplaySlot(), 64, false);
        if (!meal.isEmpty()) refundToStorageOrPlayer(meal);
        ItemStack container = handler.extractItem(containerSlot(), 64, false);
        if (!container.isEmpty() && !usingSharedLedger) refundToStorageOrPlayer(container);
        ItemStack out = handler.extractItem(outputSlot(), 64, false);
        if (!out.isEmpty()) refundToStorageOrPlayer(out);
        be.setChanged();
    }

    private boolean drainExistingContentsAndNotify(IItemHandler handler) {
        boolean drained = drainExistingContents(handler);
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != null) be.setChanged();
        return drained;
    }

    protected boolean isSupportedRecipe(Recipe<?> candidate) {
        return GoetyDelightCookingPotSupport.isWorkstationRecipe(candidate)
                || (FarmersDelightReflection.cookingPotRecipeClass != null
                && FarmersDelightReflection.cookingPotRecipeClass.isInstance(candidate));
    }

    protected boolean isSupportedBlockEntity(BlockEntity be) {
        return be instanceof FarmersSpellPotAccess || GoetyDelightCookingPotSupport.isCookingPot(be)
                || (FarmersDelightReflection.cookingPotBEClass != null
                && FarmersDelightReflection.cookingPotBEClass.isInstance(be));
    }

    protected int inputSlots() { return INPUT_SLOTS; }
    protected int mealDisplaySlot() { return MEAL_DISPLAY_SLOT; }
    protected int containerSlot() { return CONTAINER_SLOT; }
    protected int outputSlot() { return OUTPUT_SLOT; }
    protected int inventorySize() { return OUTPUT_SLOT + 1; }
    protected ItemStack getRequiredContainer(Recipe<?> recipe, @Nullable RegistryAccess access) { return getContainerItem(recipe, access); }
    protected ItemStack getExpectedRecipeResult(Recipe<?> recipe, @Nullable RegistryAccess access) { return getRecipeResult(recipe, access); }
}
