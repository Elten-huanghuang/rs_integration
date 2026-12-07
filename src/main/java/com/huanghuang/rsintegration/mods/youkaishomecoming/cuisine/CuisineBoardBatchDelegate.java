package com.huanghuang.rsintegration.mods.youkaishomecoming.cuisine;

import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.DrivenMachineDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;
import java.util.Optional;
import net.minecraft.world.entity.player.Player;
import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Youkais Homecoming Cuisine Board. */
public final class CuisineBoardBatchDelegate extends DrivenMachineDelegate {

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.delegateResult();
    }

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private boolean craftDone;
    private ItemStack resultItem = ItemStack.EMPTY;

    private static volatile Method addItemMethod;
    private static volatile Method addToPlayerMethod;
    private static volatile Method clearMethod;
    private static volatile Method performToolActionMethod;
    private static volatile Method getModelMethod;
    private static volatile Method completeMethod;
    private static volatile Method doTransformMethod;
    private static volatile boolean reflectionProbed;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || !isCuisineRecipe(found)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.craftDone = false;
        this.resultItem = ItemStack.EMPTY;
        return true;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    List<IngredientSpec> recipeSlots() {
        List<Ingredient> ingredients = CuisineRecipeMaterials.collect(recipe);
        if (ingredients.isEmpty()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] No ingredients found for {}", recipe.getId());
            return null;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;

        List<ItemStack> materials = new ArrayList<>();
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            if (storageEndpoint() == null) setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            if (storageEndpoint() == null && !hasStorageAccess()) return false;
            ledger.setStorageEndpoint(storageEndpoint());

            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) {
                    return false;
                }
                materials.add(reserved.copy());
            }

            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;

            if (!startPreparedOperation(player, materials, ledger)) {
                for (ItemStack mat : materials) {
                    if (!mat.isEmpty()) {
                        ItemStack leftover = insertIntoStorage(player, mat, false);
                        if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
                    }
                }
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.player = player;
        this.craftDone = false;
        this.resultItem = ItemStack.EMPTY;

        forceChunkLoad(true);
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isCuisineBE(be)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] BE not found or not CuisineBE at {} class={}",
                    myPos, be != null ? be.getClass().getName() : "null");
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found"));
            forceChunkLoad(false);
            return false;
        }

        probeReflection();

        // Clear any previous items still on the board
        if (getModel(be) != null) {
            addToPlayer(be, player);
        }

        // Place items via addItem().  The model tree has transition states
        // with EMPTY ingredient (RICE->SUSHI->GUNKAN etc.) that require
        // empty-hand clicks to advance through.  When a material fails to
        // place, try an empty click to advance the model; when all materials
        // are placed, continue empty-clicking until the model stops changing.
        List<ItemStack> pending = new ArrayList<>();
        for (ItemStack mat : materials) {
            if (!mat.isEmpty()) pending.add(mat.copyWithCount(1));
        }
        int stuck = 0;
        int maxSteps = pending.size() * 3 + 10; // generous upper bound
        while (!pending.isEmpty() && stuck < 10 && maxSteps-- > 0) {
            boolean progress = false;

            // Try placing each pending material
            var it = pending.iterator();
            while (it.hasNext()) {
                ItemStack single = it.next();
                int result = addItem(be, single);
                if (result <= 0) continue;
                it.remove();
                progress = true;
                RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] addItem ok, consumed {} of {}",
                        result, single.getHoverName().getString());
            }

            if (pending.isEmpty()) break;

            // Material placement failed -- try empty click to advance model
            int er = addItem(be, ItemStack.EMPTY);
            if (er > 0) {
                progress = true;
                RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] empty click advanced model");
            }

            if (!progress) stuck++;
            else stuck = 0;
        }

        // Advance through remaining transition states with empty clicks
        for (int i = 0; i < 20 && getModel(be) != null; i++) {
            int r = addItem(be, ItemStack.EMPTY);
            if (r <= 0) break;
        }

        if (!pending.isEmpty()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] {} items could not be placed:",
                    pending.size());
            for (ItemStack left : pending) {
                RSIntegrationMod.LOGGER.warn("[RSI-Cuisine]   - {}", left.getHoverName().getString());
            }
            addToPlayer(be, player);
            forceChunkLoad(false);
            return false;
        }

        be.setChanged();
        RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] {} items placed on board", materials.size());
        return true;
    }

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (craftDone) return true;

        if (!isCuisineBE(be)) return false;

        // Keep advancing the model with empty clicks.  The model tree has
        // transition states (EMPTY ingredient) that require empty-hand
        // right-clicks to pass through; each addItem(EMPTY) simulates that.
        for (int i = 0; i < 20; i++) {
            Object model = getModel(be);
            if (model == null) {
                craftDone = true;
                return true;
            }
            int r = addItem(be, ItemStack.EMPTY);
            if (r <= 0) break;
            RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] empty click advanced model (step {})", i);
        }

        // Try complete -- returns result when model is fully assembled
        Object model = getModel(be);
        if (model == null) {
            craftDone = true;
            return true;
        }

        resultItem = completeModelGetResult(model, myLevel);
        if (!resultItem.isEmpty()) {
            RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] Assembly complete, result={}",
                    resultItem.getHoverName().getString());
            be.setChanged();
            return true;
        }

        return false;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);

        if (!resultItem.isEmpty()) {
            ItemStack r = resultItem.copy();
            RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] collectResult: returning {}",
                    r.getHoverName().getString());
            craftDone = true;
            resultItem = ItemStack.EMPTY;
            // Remove the completed dish model from the board
            if (be != null && isCuisineBE(be)) {
                clearModel(be);
                be.setChanged();
            }
            return r;
        }

        if (be != null && isCuisineBE(be)) {
            Object model = getModel(be);
            if (model == null) {
                // Board is empty -- nothing to collect, craft was manually completed
                RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] collectResult: board empty, already taken");
                craftDone = true;
                return ItemStack.EMPTY;
            }
            // Last-resort: try complete one final time
            ItemStack s = completeModelGetResult(model, myLevel);
            if (!s.isEmpty()) {
                be.setChanged();
                craftDone = true;
                return s.copy();
            }
        }

        craftDone = true;
        RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] collectResult: no result available");
        return ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        clearAndRefund();
        forceChunkLoad(false);
        craftDone = false;
        resultItem = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceChunkLoad(false);
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != null && isCuisineBE(be)) {
            clearModel(be);
            be.setChanged();
        }
        craftDone = false;
        resultItem = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }

    @Override
    public BlockPos getMachinePos() { return myPos; }

    // -- plan helpers --

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                @Nullable ResourceLocation dim,
                                                @Nullable BlockPos pos) {
        return new ArrayList<>();
    }

    // -- reflection --

    private static void probeReflection() {
        if (reflectionProbed) return;
        reflectionProbed = true;
        if (YHKReflection.cuisineBoardBEClass == null) {
            RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] YHKReflection cuisine probe not ready");
            return;
        }
        try {
            addItemMethod = YHKReflection.cuisineBoardBEClass.getMethod("addItem", ItemStack.class);
            addItemMethod.setAccessible(true);

            addToPlayerMethod = YHKReflection.cuisineBoardBEClass.getMethod("addToPlayer",
                    Player.class);
            addToPlayerMethod.setAccessible(true);

            clearMethod = YHKReflection.cuisineBoardBEClass.getMethod("clear");
            clearMethod.setAccessible(true);

            performToolActionMethod = YHKReflection.cuisineBoardBEClass.getMethod("performToolAction", ItemStack.class);
            performToolActionMethod.setAccessible(true);

            getModelMethod = YHKReflection.cuisineBoardBEClass.getMethod("getModel");
            getModelMethod.setAccessible(true);

            if (YHKReflection.tableItemClass != null) {
                completeMethod = YHKReflection.tableItemClass.getMethod("complete", Level.class);
                doTransformMethod = YHKReflection.tableItemClass.getMethod("doTransform");
            }

        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Cuisine] Reflection probe failed", e);
        }
    }

    private static Method findMethodInHierarchy(Class<?> clazz, String name, Class<?>... paramTypes) {
        Class<?> current = clazz;
        while (current != null && current != Object.class) {
            try {
                return current.getDeclaredMethod(name, paramTypes);
            } catch (NoSuchMethodException e) {
                current = current.getSuperclass();
            }
        }
        return null;
    }

    private static boolean isCuisineBE(BlockEntity be) {
        probeReflection();
        if (YHKReflection.cuisineBoardBEClass != null && YHKReflection.cuisineBoardBEClass.isAssignableFrom(be.getClass())) return true;
        Class<?> clazz = be.getClass();
        while (clazz != null) {
            if (YHKReflection.cuisineBoardBEClass != null && YHKReflection.cuisineBoardBEClass.getName().equals(clazz.getName())) return true;
            clazz = clazz.getSuperclass();
        }
        return false;
    }

    private static int addItem(BlockEntity be, ItemStack stack) {
        if (addItemMethod != null) {
            try {
                return (int) addItemMethod.invoke(be, stack);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] addItem reflection failed", e);
            }
        }
        return -1;
    }

    private static boolean addToPlayer(BlockEntity be, ServerPlayer player) {
        if (addToPlayerMethod != null) {
            try {
                return (boolean) addToPlayerMethod.invoke(be, player);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] addToPlayer reflection failed", e);
            }
        }
        return false;
    }

    private static boolean performToolAction(BlockEntity be, ItemStack tool) {
        if (performToolActionMethod != null) {
            try {
                return (boolean) performToolActionMethod.invoke(be, tool);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] performToolAction reflection failed", e);
            }
        }
        return false;
    }

    private static Object getModel(BlockEntity be) {
        if (getModelMethod != null) {
            try {
                return getModelMethod.invoke(be);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] getModel reflection failed", e);
            }
        }
        return null;
    }

    private static ItemStack completeModelGetResult(Object model, Level level) {
        if (completeMethod != null && model != null) {
            try {
                Object result = completeMethod.invoke(model, level);
                if (result instanceof Optional<?> opt && opt.isPresent()) {
                    if (opt.get() instanceof ItemStack s && !s.isEmpty()) {
                        return s;
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] completeModelGetResult reflection failed", e);
            }
        }
        return ItemStack.EMPTY;
    }

    private static void clearModel(BlockEntity be) {
        if (clearMethod != null) {
            try {
                clearMethod.invoke(be);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-CuisineBoard] clearModel reflection failed", e);
            }
        }
    }

    private static boolean isCuisineRecipe(Recipe<?> recipe) {
        if (YHKReflection.cuisineRecipeClass == null) return false;
        if (YHKReflection.cuisineRecipeClass.isAssignableFrom(recipe.getClass())) return true;
        Class<?> clazz = recipe.getClass();
        while (clazz != null) {
            if (YHKReflection.cuisineRecipeClass.getName().equals(clazz.getName())) return true;
            clazz = clazz.getSuperclass();
        }
        return false;
    }

    // -- cleanup --

    private void clearAndRefund() {
        if (!myLevel.hasChunkAt(myPos)) return;
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !isCuisineBE(be)) return;

        // If the model is gone (player manually completed the craft and took
        // the result), don't refund anything -- that would duplicate items.
        Object model = getModel(be);
        if (model == null) {
            RSIntegrationMod.LOGGER.debug("[RSI-Cuisine] clearAndRefund: board empty, skipping refund");
            return;
        }

        // In the shared-ledger (chain) path the chain already refunds the
        // committed materials via refundOrRollbackLedger(). Returning the board
        // items to the player here as well would double-refund (dupe), so only
        // void the board. addToPlayer refunds solely on the private-ledger path.
        if (usingSharedLedger) {
            clearModel(be);
            be.setChanged();
            return;
        }

        if (player != null && !player.isRemoved()) {
            addToPlayer(be, player);
        }
        be.setChanged();
    }

    private void forceChunkLoad(boolean load) {
        forceMachineChunk(myLevel, myPos, load);
    }
}
