package com.huanghuang.rsintegration.mods.youkaishomecoming.steamer;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.InputBufferContract;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.youkaishomecoming.common.YoukaiRegistryIds;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Youkais Homecoming Steamer (backed by {@link BufferedSlotMachineDelegate} + MethodHandles). */
public final class SteamerBatchDelegate extends BufferedSlotMachineDelegate {
    private static final String OUTPUT_PORT_ID = "youkaishomecoming:steamer:output";
    private record OwnedRack(BlockEntity owner, Object rack) {}
    private record OwnedItem(BlockEntity owner, Object data) {}

    private BlockPos potBasePos;
    private String machineNamespace;
    private AbstractCookingRecipe cookingRecipe;
    private final List<ItemStack> placedInputs = new ArrayList<>();

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, r -> r instanceof AbstractCookingRecipe)) return false;
        ResourceLocation machineId = blockIdAt(pos);
        this.machineNamespace = YoukaiRegistryIds.isSupportedNamespace(machineId.getNamespace())
                ? machineId.getNamespace() : recipeId.getNamespace();
        this.cookingRecipe = (AbstractCookingRecipe) recipe;
        this.placedInputs.clear();
        findPotBase();
        return true;
    }

    @Override protected List<IngredientSpec> recipeSlots() {
        if (cookingRecipe == null || cookingRecipe.getIngredients().isEmpty()) return null;
        Ingredient ing = cookingRecipe.getIngredients().get(0);
        return ing.isEmpty() ? null : List.of(new IngredientSpec(ing, 1));
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.machineSlot(); }
    @Override protected int inputBufferLimit() { return localOperationLimit(); }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        int operations = Math.max(1, totalOperations);
        int capacity = Math.max(1, inputBufferPlan(operations).operations());
        return ParallelBatchSizing.boundedEvenShare(operations, operations, capacity);
    }

    private int localOperationLimit() {
        return SteamerBatchConfig.bufferedOperationCapacity(rackLayers(), processTime(), SteamerBatchConfig.inputBufferLimit());
    }

    @Override
    public boolean supportsInputBuffer() {
        if (!SteamerBatchConfig.inputBufferEnabled() || cookingRecipe == null
                || myLevel == null || myPos == null || !myLevel.hasChunkAt(myPos)) return false;
        List<IngredientSpec> slots = recipeSlots();
        if (slots == null || slots.isEmpty()) return false;
        IngredientSpec spec = slots.get(0);
        if (spec == null || spec.isEmpty() || spec.count() != 1 || spec.role() != DemandRole.CONSUMED
                || hasCraftingRemainder(spec)) return false;
        return findPotBase() != null && hasRackStructure() && localOperationLimit() > 0;
    }

    private static boolean hasCraftingRemainder(IngredientSpec spec) {
        ItemStack[] candidates = spec.ingredient().getItems();
        if (candidates.length == 0) return true;
        for (ItemStack c : candidates) if (c == null || c.isEmpty() || c.hasCraftingRemainingItem()) return true;
        return false;
    }

    @Override
    public InputBufferContract inputBufferContract() {
        if (!supportsInputBuffer()) return InputBufferContract.none();
        BlockEntity be = myLevel.getBlockEntity(potPos());
        if (be == null || !isSteamerBE(be) || structureRacks(be).isEmpty()) return InputBufferContract.none();
        ItemStack proto = ingredientProto();
        int operations = localOperationLimit();
        if (proto.isEmpty() || operations <= 0) return InputBufferContract.none();
        int capacity = Math.min(SteamerBatchConfig.slotCapacity(rackLayers()),
                SteamerBatchConfig.effectiveSlotCapacity(proto.getMaxStackSize()));
        ItemStack output = getRecipeResult();
        if (capacity <= 0 || output.isEmpty()) return InputBufferContract.none();
        MaterialPlan.Entry material = materialPlan().entries().get(0);
        return new InputBufferContract(operations,
                List.of(new InputBufferContract.InputSlot(material.id(), material.inputSlot(), proto,
                        material.spec().count(), capacity, material.spec().consumption())),
                List.of(new OutputContract.Port(OUTPUT_PORT_ID, null, output, Math.max(1, output.getCount()),
                        OutputContract.Kind.PRIMARY, OutputContract.Source.VIRTUAL)));
    }

    @Override
    public List<IngredientSpec> getFlatBatchRequiredMaterials(int executions) {
        if (executions <= 0) return null;
        List<IngredientSpec> base = recipeSlots();
        if (base == null || base.isEmpty() || base.get(0).ingredient().isEmpty()) return null;
        return List.of(new IngredientSpec(base.get(0).ingredient(), executions, base.get(0).consumption()));
    }

    @Override
    public boolean startBufferedOperation(@NotNull ServerPlayer player, @NotNull InputBufferPlan plan,
                                           @NotNull ExtractionLedger sharedLedger) {
        if (!supportsInputBuffer() || plan == null || !plan.enabled()
                || plan.inputs().size() != 1 || plan.outputs().size() != 1) return false;
        InputBufferPlan.InputSlot input = plan.inputs().get(0);
        long required = plan.operations();
        if (input.consumption().reusableWithinWorkerBatch() || required > Integer.MAX_VALUE
                || input.stack().getCount() != (int) required
                || !cookingRecipe.getIngredients().get(0).test(input.stack())) return false;
        InputBufferPlan expected = inputBufferPlan(plan.operations());
        if (!expected.enabled() || expected.operations() != plan.operations()) return false;
        plannedOperations = plan.operations();
        List<ItemStack> perSlot = new ArrayList<>(plan.operations());
        for (int i = 0; i < plan.operations(); i++) perSlot.add(input.stack().copyWithCount(1));
        return startPreparedOperation(player, perSlot, sharedLedger);
    }

    @Override
    public OutputContract outputContract() {
        if (!supportsInputBuffer()) return OutputContract.none();
        ItemStack output = getRecipeResult();
        return output.isEmpty() ? OutputContract.none()
                : new OutputContract(List.of(new OutputContract.Port(OUTPUT_PORT_ID, null, output,
                        Math.max(1, output.getCount()), OutputContract.Kind.PRIMARY, OutputContract.Source.VIRTUAL)));
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         @Nullable ExtractionLedger sharedLedger) {
        this.player = player;
        if (sharedLedger != null && sharedLedger.storageEndpoint() != null) {
            setStorageEndpoint(sharedLedger.storageEndpoint());
        }
        this.craftDone = false;
        if (!usingSharedLedger) plannedOperations = 1;
        if (materials.isEmpty()) return false;

        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;
        BlockEntity be = findPotBase();
        if (be == null) return failWithError(player, "rsi.generic.error.machine_not_found");
        if (!isHeatedSteamer(be)) return failWithError(player, "rsi.youkaishomecoming.no_heat");
        if (!hasWater() && !MachineWaterSupply.fillProperty(materialAccess(), "youkaishomecoming_steamer", 1000,
                storageEndpoint(), player, () -> setWaterProperty(myLevel.getBlockState(potPos()), true))) {
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        List<OwnedRack> racks = structureRacks(be);
        if (racks.isEmpty()) return failWithError(player, "rsi.youkaishomecoming.rack_invalid");
        if (!hasLid(be)) return failWithError(player, "rsi.youkaishomecoming.lid_missing");

        List<ItemStack> placed = new ArrayList<>(materials.size());
        boolean inserted = true;
        for (ItemStack portion : materials) {
            if (portion.isEmpty()) continue;
            ItemStack single = portion.copyWithCount(1);
            if (tryAddItemToAnyRack(racks, single)) {
                placed.add(single);
                placedInputs.add(single);
            } else {
                inserted = false;
                break;
            }
        }
        if (!inserted) {
            detachRecoveredInputs(be, placed);
            return failWithError(player, "rsi.youkaishomecoming.steamer_full");
        }
        be.setChanged();
        return true;
    }

    private boolean failWithError(ServerPlayer player, String key) {
        CraftChatNotifier.sendError(player, Component.translatable(key));
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    private boolean tryAddItemToAnyRack(List<OwnedRack> racks, ItemStack portion) {
        for (OwnedRack rack : racks) if (tryAddItemToRack(rack.rack(), rack.owner(), portion)) return true;
        return false;
    }

    private void detachRecoveredInputs(BlockEntity be, List<ItemStack> placed) {
        List<OwnedRack> racks = structureRacks(be);
        for (ItemStack expected : placed) {
            if (expected.isEmpty()) continue;
            search:
            for (OwnedRack rack : racks) {
                Object[] items = getRackItems(rack.rack());
                if (items == null) continue;
                for (Object itemData : items) {
                    if (itemData == null || !mayExtract(itemData)) continue;
                    if (!sameNonEmpty(getStack(itemData), expected)) continue;
                    clearRackItem(itemData, rack.owner());
                    break search;
                }
            }
        }
        placedInputs.clear();
        be.setChanged();
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        return isSteamerBE(be) && getReadyItemData(be).size() >= Math.max(1, plannedOperations);
    }

    private List<OwnedItem> getReadyItemData(BlockEntity be) {
        List<OwnedItem> ready = new ArrayList<>();
        for (OwnedRack rack : structureRacks(be)) {
            Object[] items = getRackItems(rack.rack());
            if (items == null) continue;
            for (Object itemData : items) if (itemData != null && mayExtract(itemData)) ready.add(new OwnedItem(rack.owner(), itemData));
        }
        return ready;
    }

    @Override public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeResults(), outputContract());
    }

    private List<ItemStack> takeResults() {
        BlockEntity be = myLevel.getBlockEntity(potPos());
        if (be == null || !isSteamerBE(be)) return List.of();
        List<ItemStack> results = new ArrayList<>();
        for (OwnedItem item : getReadyItemData(be)) {
            ItemStack s = getStack(item.data());
            if (s.isEmpty()) continue;
            clearRackItem(item.data(), item.owner());
            results.add(s.copy());
        }
        if (!results.isEmpty()) be.setChanged();
        craftDone = true;
        return List.copyOf(results);
    }

    @Override public boolean canCollectResultWithoutWorldCapture() { return true; }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        this.player = player == null ? this.player : player;
        recordFailureRecoveredInputs(extractRackItemsMatching(ingredientProto()));
        resetEndState(false);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        extractRackItemsMatching(ItemStack.EMPTY);
        resetEndState(true);
    }

    private void resetEndState(boolean clearEndpoint) {
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        plannedOperations = 1;
        potBasePos = null;
        placedInputs.clear();
        if (clearEndpoint) setStorageEndpoint(null);
    }

    private List<ItemStack> extractRackItemsMatching(ItemStack filter) {
        List<ItemStack> extracted = new ArrayList<>();
        BlockPos pos = potPos();
        if (myLevel == null || pos == null || !myLevel.hasChunkAt(pos)) return extracted;
        BlockEntity be = myLevel.getBlockEntity(pos);
        if (be == null || !isSteamerBE(be)) return extracted;
        for (OwnedRack rack : structureRacks(be)) {
            Object[] items = getRackItems(rack.rack());
            if (items == null) continue;
            for (Object itemData : items) {
                if (itemData == null || !mayExtract(itemData)) continue;
                ItemStack s = getStack(itemData);
                if (s.isEmpty()) continue;
                if (!filter.isEmpty() && !ItemStack.isSameItemSameTags(s, filter)) continue;
                clearRackItem(itemData, rack.owner());
                extracted.add(s.copy());
            }
        }
        if (!extracted.isEmpty()) be.setChanged();
        placedInputs.clear();
        return extracted;
    }

    @Override public BlockPos getMachinePos() { return potPos(); }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return List.of(
                Component.translatable("rsi.youkaishomecoming.heat_warning"),
                Component.translatable("rsi.youkaishomecoming.steamer_rack_warning"),
                Component.translatable("rsi.youkaishomecoming.lid_warning"));
    }

    // ── Multi-block structure ───────────────────────────────────

    private List<OwnedRack> structureRacks(BlockEntity base) {
        List<OwnedRack> racks = new ArrayList<>();
        BlockPos pos = potPos();
        for (int i = 0; i < SteamerBatchConfig.MAX_STRUCTURE_BLOCKS; i++) {
            if (!myLevel.hasChunkAt(pos)) break;
            if (i > 0 && !matchesMachineBlock(blockIdAt(pos), "steamer_rack")) break;
            BlockEntity owner = i == 0 ? base : myLevel.getBlockEntity(pos);
            if (owner == null || !isSteamerBE(owner)) break;
            List<?> localRacks = getRacks(owner);
            if (localRacks == null) break;
            for (Object rack : localRacks) racks.add(new OwnedRack(owner, rack));
            pos = pos.above();
        }
        return racks;
    }

    private int rackLayers() {
        if (myLevel == null || potBasePos == null) return 0;
        BlockEntity base = myLevel.getBlockEntity(potBasePos);
        return base == null ? 0 : structureRacks(base).size();
    }

    private boolean hasRackStructure() {
        if (rackLayers() <= 0) return false;
        BlockEntity be = myLevel.getBlockEntity(potPos());
        return be != null && isSteamerBE(be) && hasLid(be);
    }

    private int processTime() {
        int time = cookingRecipe == null ? 0 : cookingRecipe.getCookingTime();
        return time > 0 ? time : SteamerBatchConfig.BASE_STEAM_TIME;
    }

    private ItemStack getRecipeResult() {
        if (cookingRecipe == null || myLevel == null) return ItemStack.EMPTY;
        ItemStack out = ModRecipeHandlers.tryGetUncachedResultItem(cookingRecipe, myLevel.registryAccess());
        return out == null ? ItemStack.EMPTY : out;
    }

    private ItemStack ingredientProto() {
        if (cookingRecipe == null || cookingRecipe.getIngredients().isEmpty()) return ItemStack.EMPTY;
        for (ItemStack c : cookingRecipe.getIngredients().get(0).getItems()) {
            if (c != null && !c.isEmpty()) return c.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    private BlockEntity findPotBase() {
        BlockPos pos = myPos;
        for (int i = 0; i <= SteamerBatchConfig.MAX_STRUCTURE_BLOCKS; i++) {
            if (!myLevel.hasChunkAt(pos)) return null;
            ResourceLocation key = blockIdAt(pos);
            if (matchesMachineBlock(key, "steamer_pot")) {
                BlockEntity be = myLevel.getBlockEntity(pos);
                if (be != null && isSteamerBE(be)) {
                    this.potBasePos = pos.immutable();
                    return be;
                }
            }
            if (!matchesMachineBlock(key, "steamer_rack") && !matchesMachineBlock(key, "steamer_lid")) return null;
            pos = pos.below();
        }
        return null;
    }

    private boolean hasLid(BlockEntity be) {
        if (getRacks(be) == null) return false;
        List<SteamerStructurePolicy.Layer> layers = new ArrayList<>();
        BlockPos checkPos = potBasePos;
        for (int i = 0; i <= SteamerBatchConfig.MAX_STRUCTURE_BLOCKS; i++) {
            BlockState state = myLevel.getBlockState(checkPos);
            ResourceLocation key = blockIdAt(checkPos);
            boolean structural = matchesMachineBlock(key, "steamer_pot") || matchesMachineBlock(key, "steamer_rack");
            layers.add(new SteamerStructurePolicy.Layer(structural, matchesMachineBlock(key, "steamer_lid"),
                    structural && isCapped(state)));
            if (!structural) break;
            checkPos = checkPos.above();
        }
        return SteamerStructurePolicy.hasLid(layers);
    }

    private boolean matchesMachineBlock(ResourceLocation id, String path) {
        return id != null && machineNamespace.equals(id.getNamespace()) && path.equals(id.getPath());
    }

    ResourceLocation blockIdAt(BlockPos pos) { return BuiltInRegistries.BLOCK.getKey(myLevel.getBlockState(pos).getBlock()); }

    private static boolean isCapped(BlockState state) {
        for (var p : state.getProperties()) {
            if (p instanceof BooleanProperty bp && "capped".equalsIgnoreCase(p.getName())) return state.getValue(bp);
        }
        return false;
    }

    // ── MethodHandle-backed YHK steamer accessors ───────────────

    private static boolean isSteamerBE(BlockEntity be) {
        if (YHKReflection.steamerBEClass == null) return false;
        if (YHKReflection.steamerBEClass.isAssignableFrom(be.getClass())) return true;
        for (Class<?> c = be.getClass(); c != null; c = c.getSuperclass()) {
            if (YHKReflection.steamerBEClass.getName().equals(c.getName())) return true;
        }
        return false;
    }

    @Nullable private static List<?> getRacks(BlockEntity be) {
        return Reflect.read(Reflect.getterHandle(be.getClass(), "racks"), be);
    }

    private boolean tryAddItemToRack(Object rack, BlockEntity be, ItemStack stack) {
        if (rack == null || YHKReflection.steamerBEClass == null) return false;
        MethodHandle mh = Reflect.methodHandle(rack.getClass(), "tryAddItem",
                YHKReflection.steamerBEClass, Level.class, ItemStack.class);
        return Boolean.TRUE.equals(Reflect.callWithArgs(mh, rack, be, myLevel, stack));
    }

    @Nullable private static Object[] getRackItems(Object rack) {
        return rack == null ? null : Reflect.read(Reflect.getterHandle(rack.getClass(), "list"), rack);
    }

    private static boolean mayExtract(Object itemData) { return callBooleanMethod(itemData, "mayExtract"); }

    private static ItemStack getStack(Object itemData) {
        ItemStack s = Reflect.read(Reflect.getterHandle(itemData.getClass(), "stack"), itemData);
        return s != null ? s : ItemStack.EMPTY;
    }

    private static void clearRackItem(Object itemData, BlockEntity owner) {
        MethodHandle setStack = YHKReflection.steamerBEClass == null ? null
                : Reflect.methodHandle(itemData.getClass(), "setStack", YHKReflection.steamerBEClass, ItemStack.class);
        if (setStack != null) Reflect.callWithArgs(setStack, itemData, owner, ItemStack.EMPTY);
        else Reflect.write(Reflect.setterHandle(itemData.getClass(), "stack"), itemData, ItemStack.EMPTY);
        Reflect.call(Reflect.methodHandle(itemData.getClass(), "setChanged"), itemData);
        owner.setChanged();
    }

    private BlockPos potPos() { return potBasePos != null ? potBasePos : myPos; }

    private boolean isHeatedSteamer(BlockEntity be) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "isHeated", Level.class, BlockPos.class);
        if (mh == null) return true;
        Object r = Reflect.callWithArgs(mh, be, myLevel, potPos());
        return !(r instanceof Boolean b) || b;
    }

    @Nullable
    private static BooleanProperty waterProp(BlockState state) {
        for (var p : state.getProperties()) {
            if (p instanceof BooleanProperty bp
                    && (p.getName().equalsIgnoreCase("water") || p.getName().equalsIgnoreCase("waterlogged"))) {
                return bp;
            }
        }
        return null;
    }

    private boolean hasWater() {
        BlockState state = myLevel.getBlockState(potPos());
        BooleanProperty bp = waterProp(state);
        return bp == null || state.getValue(bp);
    }

    private boolean setWaterProperty(BlockState state, boolean value) {
        BooleanProperty bp = waterProp(state);
        return bp != null && myLevel.setBlock(potPos(), state.setValue(bp, value), 3);
    }
}
