package com.huanghuang.rsintegration.mods.youkaishomecoming.cooking;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.BufferedSlotMachineDelegate;
import com.huanghuang.rsintegration.mods.youkaishomecoming.common.YoukaiRegistryIds;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.util.Reflect;
import dev.xkmc.youkaishomecoming.content.block.food.PotFoodBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/** Base batch delegate for Youkais Homecoming cooking pots (SmallPot / ShortPot / LargePot). */
public class CookingPotBatchDelegate extends BufferedSlotMachineDelegate {
    protected static final int SMALL = 0;
    protected static final int SHORT = 1;
    protected static final int LARGE = 2;
    private static final String[] BOWL_PATHS = { "small_iron_pot", "short_iron_pot", "stockpot" };
    private static final String[] POT_PATHS = { "cooking_small_iron_pot", "cooking_short_iron_pot", "cooking_stockpot" };

    protected final int potIndex;
    private String machineNamespace;
    private final List<ItemStack> placedInputs = new ArrayList<>();
    private final List<ItemStack> detachedRecoveredInputs = new ArrayList<>();

    public CookingPotBatchDelegate() { this(SMALL); }
    protected CookingPotBatchDelegate(int potIndex) { this.potIndex = potIndex; }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initBaseContext(player, recipeId, dim, pos, CookingPotBatchDelegate::isPotCookingRecipe)) return false;
        ResourceLocation machineId = BuiltInRegistries.BLOCK.getKey(myLevel.getBlockState(pos).getBlock());
        this.machineNamespace = YoukaiRegistryIds.isSupportedNamespace(machineId.getNamespace())
                ? machineId.getNamespace() : recipeId.getNamespace();
        this.placedInputs.clear();
        this.detachedRecoveredInputs.clear();
        return true;
    }

    @Override
    public boolean acceptsMachineWithoutBlockEntity(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock());
        return YoukaiRegistryIds.isSupportedNamespace(blockId.getNamespace())
                && CookingPotCompletionPolicy.isIdleBowl(level.getBlockState(pos), bowlKey(blockId.getNamespace(), potIndex));
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        List<Ingredient> ingredients = getRecipeInput(recipe);
        if (ingredients.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(ingredients.size() + 1);
        for (Ingredient ing : ingredients) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        if (isPotFoodRecipe(recipe)) {
            ItemStack bowls = computeServeBowls(recipe);
            if (bowls.isEmpty()) return null;
            specs.add(new IngredientSpec(Ingredient.of(bowls), bowls.getCount()));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.ownedWorldCapture(); }
    @Override public boolean supportsInputBuffer() { return false; }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return runSingleWithPrivateLedger(player, recipeSlots(),
                (p, materials) -> startPreparedOperation(p, materials, null));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         @Nullable ExtractionLedger sharedLedger) {
        this.player = player;
        this.craftDone = false;
        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = findCookingBE();
        if (be == null) return failWithError(player, "rsi.generic.error.machine_not_found");
        if (!hasStorageAccess() || !drainExistingContentsToNetwork(be)) return false;
        if (!isHeatedAt(be)) return failWithError(player, "rsi.youkaishomecoming.no_heat");
        if (!matchesContainer(be, recipe)) return failWithError(player, "rsi.youkaishomecoming.wrong_pot");

        Reflect.callWithArgs(Reflect.methodHandle(be.getClass(), "setLastPlayer", Player.class), be, player);

        ItemStack serveBowls = computeServeBowls(recipe);
        if (isPotFoodRecipe(recipe)) {
            if (serveBowls.isEmpty() || materials.isEmpty()) return abortStart();
            ItemStack suppliedBowls = materials.get(materials.size() - 1);
            if (!ItemStack.isSameItemSameTags(serveBowls, suppliedBowls)
                    || suppliedBowls.getCount() != serveBowls.getCount()) return abortStart();
        }

        List<ItemStack> placed = new ArrayList<>();
        for (int i = 0; i < materials.size(); i++) {
            ItemStack mat = materials.get(i);
            if (mat.isEmpty() || (!serveBowls.isEmpty() && i == materials.size() - 1)) continue;
            if (!tryAddItem(be, mat.copyWithCount(1))) {
                detachRecoveredInputs(be, placed);
                return abortStart();
            }
            placed.add(mat.copy());
            placedInputs.add(mat.copy());
        }
        be.setChanged();
        markCraftStarted();
        return true;
    }

    private boolean abortStart() {
        forceMachineChunk(myLevel, myPos, false);
        return false;
    }

    private boolean failWithError(ServerPlayer player, String key) {
        CraftChatNotifier.sendError(player, Component.translatable(key));
        return abortStart();
    }

    private void detachRecoveredInputs(BlockEntity be, List<ItemStack> placed) {
        IItemHandler handler = findItemHandler(be, "getInventory");
        if (handler != null) {
            for (ItemStack expected : placed) {
                if (expected.isEmpty()) continue;
                for (int slot = 0; slot < handler.getSlots(); slot++) {
                    ItemStack visible = handler.getStackInSlot(slot);
                    if (!sameNonEmpty(visible, expected)) continue;
                    ItemStack removed = handler.extractItem(slot, visible.getCount(), false);
                    if (!removed.isEmpty()) detachedRecoveredInputs.add(removed.copy());
                    break;
                }
            }
        }
        placedInputs.clear();
        if (be != null) be.setChanged();
    }

    @Nonnull @Override
    protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        if (CookingPotCompletionPolicy.isExpectedResultBlock(level.getBlockState(pos), getRecipeResult(recipe))) {
            return doneObservation();
        }
        return failObservation("machine block entity missing");
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (!isCookingBE(be)) {
            BlockState state = level.getBlockState(be.getBlockPos());
            if (!state.isAir()) {
                String key = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                if (!key.contains("cooking_") && !key.contains("iron_pot") && !key.contains("stockpot")) return true;
            }
            return false;
        }
        Container container = getItemsContainer(be);
        if (container != null) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                if (!container.getItem(i).isEmpty()) return false;
            }
            return true;
        }
        int progress = readIntField(be, -1, "recipeProgress");
        int total = readIntField(be, -1, "totalTime");
        return total > 0 && progress >= total;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        craftDone = true;
        ItemStack expected = getRecipeResult(recipe);
        ItemStack served = tryServePotFood();
        if (served != null) return served;

        BlockState stateAtPot = myLevel.getBlockState(myPos);
        if (!stateAtPot.isAir()) {
            if (stateAtPot.getBlock() instanceof PotFoodBlock) return ItemStack.EMPTY;
            String key = BuiltInRegistries.BLOCK.getKey(stateAtPot.getBlock()).toString();
            if (!key.contains("cooking_") && !key.contains("iron_pot") && !key.contains("stockpot")) {
                Item blockItem = stateAtPot.getBlock().asItem();
                if (blockItem != Items.AIR) {
                    myLevel.removeBlock(myPos, false);
                    return new ItemStack(blockItem);
                }
            }
        }
        BlockPos above = myPos.above();
        for (ItemEntity itemEntity : myLevel.getEntitiesOfClass(ItemEntity.class, new AABB(above).inflate(0.5))) {
            if (!itemEntity.isAlive()) continue;
            ItemStack s = itemEntity.getItem();
            if (!s.isEmpty() && (expected.isEmpty() || ItemStack.isSameItem(s, expected))) {
                ItemStack res = s.copy();
                itemEntity.discard();
                return res;
            }
        }
        BlockState stateAbove = myLevel.getBlockState(above);
        if (!stateAbove.isAir() && stateAbove.getBlock().asItem() != Items.AIR) {
            Item item = stateAbove.getBlock().asItem();
            myLevel.removeBlock(above, false);
            return new ItemStack(item);
        }
        return ItemStack.EMPTY;
    }

    @Override public ItemStack getExpectedOutput() {
        if (recipe == null) return null;
        ItemStack out = getRecipeResult(recipe);
        return out.isEmpty() ? null : out;
    }

    @Override public boolean canCollectResultWithoutWorldCapture() { return true; }

    @Nullable
    private ItemStack tryServePotFood() {
        BlockState state = myLevel.getBlockState(myPos);
        if (!(state.getBlock() instanceof PotFoodBlock potFood)) return null;
        ItemStack servings = potFood.asBowls();
        BlockState emptyPot = emptyPotState(potFood, state);
        if (servings.isEmpty() || emptyPot == null || !myLevel.setBlock(myPos, emptyPot, 3)) {
            RsiCore.LOGGER.error("[RSI-CookPot] Cannot safely serve PotFoodBlock at {}; preserving in-world", myPos);
            return ItemStack.EMPTY;
        }
        return servings.copy();
    }

    @Nullable
    private BlockState emptyPotState(PotFoodBlock potFood, BlockState foodState) {
        ItemStack potItem = new ItemStack(potFood.asItem());
        if (!potItem.hasCraftingRemainingItem()) return null;
        ItemStack rem = potItem.getCraftingRemainingItem();
        if (!(rem.getItem() instanceof BlockItem blockItem)) return null;
        ResourceLocation key = BuiltInRegistries.BLOCK.getKey(blockItem.getBlock());
        if (!machineNamespace.equals(key.getNamespace()) || !BOWL_PATHS[potIndex].equals(key.getPath())) return null;
        BlockState empty = blockItem.getBlock().defaultBlockState();
        var facing = BlockStateProperties.FACING;
        return foodState.hasProperty(facing) && empty.hasProperty(facing)
                ? empty.setValue(facing, foodState.getValue(facing)) : empty;
    }

    private static boolean isPotFoodRecipe(Recipe<?> recipe) {
        ItemStack result = getRecipeResult(recipe);
        return !result.isEmpty() && result.getItem() instanceof BlockItem bi && bi.getBlock() instanceof PotFoodBlock;
    }

    private static ItemStack computeServeBowls(Recipe<?> recipe) {
        ItemStack result = getRecipeResult(recipe);
        if (result.isEmpty() || !(result.getItem() instanceof BlockItem bi)
                || !(bi.getBlock() instanceof PotFoodBlock potFood)) return ItemStack.EMPTY;
        ItemStack servings = potFood.asBowls();
        if (servings.isEmpty()) return ItemStack.EMPTY;
        ItemStack foodUnit = servings.copyWithCount(1);
        if (!foodUnit.hasCraftingRemainingItem()) return ItemStack.EMPTY;
        ItemStack container = foodUnit.getCraftingRemainingItem();
        return container.isEmpty() ? ItemStack.EMPTY : container.copyWithCount(servings.getCount());
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        this.player = player == null ? this.player : player;
        recordFailureRecoveredInputs(clearAndRefund());
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        setStorageEndpoint(null);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        setStorageEndpoint(null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        warnings.add(Component.translatable("rsi.youkaishomecoming.cookpot_heat_warning"));
        ItemStack bowls = computeServeBowls(recipe);
        if (!bowls.isEmpty()) {
            warnings.add(Component.translatable("rsi.youkaishomecoming.cookpot_bowl_warning",
                    bowls.getCount(), bowls.getHoverName()));
        }
        return warnings;
    }

    static String bowlKey(String namespace, int potIndex) { return YoukaiRegistryIds.stringId(namespace, BOWL_PATHS[potIndex]); }
    static ResourceLocation cookingKey(String namespace, int potIndex) { return YoukaiRegistryIds.id(namespace, POT_PATHS[potIndex]); }

    @Nullable
    private BlockEntity findCookingBE() {
        if (!myLevel.hasChunkAt(myPos)) return null;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != null && isCookingBE(be)) return be;
        BlockState state = myLevel.getBlockState(myPos);
        if (!(state.getBlock() instanceof EntityBlock)) {
            ResourceLocation blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            if (machineNamespace.equals(blockId.getNamespace()) && BOWL_PATHS[potIndex].equals(blockId.getPath())) {
                var potBlock = BuiltInRegistries.BLOCK.get(cookingKey(machineNamespace, potIndex));
                if (potBlock != null) {
                    BlockState cooking = potBlock.defaultBlockState();
                    if (state.hasProperty(BlockStateProperties.FACING)) {
                        cooking = cooking.setValue(BlockStateProperties.FACING, state.getValue(BlockStateProperties.FACING));
                    }
                    myLevel.setBlock(myPos, cooking, 3);
                    be = myLevel.getBlockEntity(myPos);
                    if (be != null && isCookingBE(be)) return be;
                }
            }
        }
        return null;
    }

    // ── MethodHandle-backed YHK cooking pot accessors ───────────

    private static boolean matchesClass(@Nullable Class<?> expected, Object obj) {
        if (expected == null || obj == null) return false;
        if (expected.isAssignableFrom(obj.getClass())) return true;
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            if (expected.getName().equals(c.getName())) return true;
        }
        return false;
    }

    private static boolean isCookingBE(BlockEntity be) { return matchesClass(YHKReflection.cookingBEClass, be); }
    private static boolean isPotCookingRecipe(Recipe<?> r) { return matchesClass(YHKReflection.potCookingRecipeClass, r); }

    @Nullable private static Container getItemsContainer(BlockEntity be) {
        Object val = Reflect.read(Reflect.getterHandle(be.getClass(), "items"), be);
        return val instanceof Container c ? c : null;
    }

    private static boolean tryAddItem(BlockEntity be, ItemStack stack) {
        MethodHandle mh = Reflect.methodHandle(be.getClass(), "tryAddItem", ItemStack.class, boolean.class);
        return Boolean.TRUE.equals(Reflect.callWithArgs(mh, be, stack, false));
    }

    private static boolean matchesContainer(BlockEntity be, Recipe<?> recipe) {
        Object val = Reflect.call(Reflect.methodHandle(be.getClass(), "container"), be);
        if (!(val instanceof Item container)) return true;
        ItemStack result = getRecipeResult(recipe);
        return result.isEmpty() || !result.hasCraftingRemainingItem()
                || result.getCraftingRemainingItem().is(container);
    }

    @SuppressWarnings("unchecked")
    private static List<Ingredient> getRecipeInput(Recipe<?> recipe) {
        Object val = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getInput"), recipe);
        if (val instanceof List<?> list) return (List<Ingredient>) list;
        Object fieldVal = Reflect.read(Reflect.getterHandle(recipe.getClass(), "input"), recipe);
        if (fieldVal instanceof List<?> list) {
            List<Ingredient> out = new ArrayList<>(list.size());
            for (Object item : list) if (item instanceof Ingredient ing) out.add(ing);
            return out;
        }
        return List.of();
    }

    private static ItemStack getRecipeResult(Recipe<?> recipe) {
        Object val = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getResult"), recipe);
        return val instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    private List<ItemStack> clearAndRefund() {
        List<ItemStack> stranded = new ArrayList<>();
        for (ItemStack detached : new ArrayList<>(detachedRecoveredInputs)) returnOrStrand(detached, stranded);
        detachedRecoveredInputs.clear();
        placedInputs.clear();
        plannedOperations = 1;
        if (myLevel == null || myPos == null) return stranded;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isCookingBE(be)) return stranded;

        Container container = getItemsContainer(be);
        if (container != null) {
            for (int i = 0; i < container.getContainerSize(); i++) {
                ItemStack s = container.getItem(i);
                if (s.isEmpty()) continue;
                container.setItem(i, ItemStack.EMPTY);
                returnOrStrand(s, stranded);
            }
            be.setChanged();
            return stranded;
        }
        IItemHandler handler = findItemHandler(be);
        if (handler != null) {
            for (int i = 0; i < handler.getSlots(); i++) {
                ItemStack s = handler.extractItem(i, 64, false);
                if (!s.isEmpty()) returnOrStrand(s, stranded);
            }
            be.setChanged();
        }
        return stranded;
    }

    private void returnOrStrand(ItemStack stack, List<ItemStack> stranded) {
        if (stack.isEmpty()) return;
        ItemStack leftover = insertIntoStorage(player, stack.copy(), false);
        if (leftover.isEmpty()) return;
        if (player != null) { ItemHandlerHelper.giveItemToPlayer(player, leftover.copy()); return; }
        stranded.add(leftover.copy());
    }

    private boolean drainExistingContentsToNetwork(BlockEntity be) {
        Container container = getItemsContainer(be);
        if (container == null) {
            IItemHandler handler = findItemHandler(be);
            if (handler == null) return true;
            boolean ok = drainExistingContents(handler);
            be.setChanged();
            return ok;
        }
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack existing = container.getItem(i);
            if (existing.isEmpty()) continue;
            container.setItem(i, ItemStack.EMPTY);
            refundToStorageOrPlayer(existing.copy());
        }
        be.setChanged();
        return true;
    }
}
