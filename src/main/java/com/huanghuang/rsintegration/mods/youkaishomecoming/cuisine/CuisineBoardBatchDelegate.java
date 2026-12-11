package com.huanghuang.rsintegration.mods.youkaishomecoming.cuisine;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.service.DrivenMachineDelegate;
import com.huanghuang.rsintegration.reflection.probes.YHKReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Batch delegate for Youkais Homecoming Cuisine Board (MethodHandle-backed). */
public final class CuisineBoardBatchDelegate extends DrivenMachineDelegate {

    private ServerPlayer player;
    private ServerLevel myLevel;
    private ResourceKey<Level> myDim;
    private BlockPos myPos;
    private Recipe<?> recipe;
    private boolean craftDone;
    private ItemStack resultItem = ItemStack.EMPTY;

    @Override public BatchConcurrencyCapabilities concurrencyCapabilities() { return BatchConcurrencyCapabilities.delegateResult(); }
    @Override public MaterialPlan materialPlan() { return MaterialPlan.graphSlots(recipeSlots()); }
    @Override public BlockPos getMachinePos() { return myPos; }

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
        if (found == null || !matchesClass(YHKReflection.cuisineRecipeClass, found)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.craftDone = false;
        this.resultItem = ItemStack.EMPTY;
        return true;
    }

    List<IngredientSpec> recipeSlots() {
        List<Ingredient> ingredients = CuisineRecipeMaterials.collect(recipe);
        if (ingredients.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(ingredients.size());
        for (Ingredient ing : ingredients) if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>(specs.size());
        try (ExtractionLedger ledger = materialAccess().newLedger()) {
            if (storageEndpoint() == null) {
                setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
            }
            if (storageEndpoint() == null && !hasStorageAccess()) return false;
            ledger.setStorageEndpoint(storageEndpoint());
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                ItemStack reserved = MaterialAccess.ensureMaterialAvailable(
                        player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
            if (!startPreparedOperation(player, materials, ledger)) {
                for (ItemStack mat : materials) {
                    if (mat.isEmpty()) continue;
                    ItemStack rem = insertIntoStorage(player, mat, false);
                    if (!rem.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, rem);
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
        forceMachineChunk(myLevel, myPos, true);
        if (!myLevel.hasChunkAt(myPos)) return false;

        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be == null || !matchesClass(YHKReflection.cuisineBoardBEClass, be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.machine_not_found"));
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        if (getModel(be) != null) addToPlayer(be, player);

        List<ItemStack> pending = new ArrayList<>(materials.size());
        for (ItemStack mat : materials) if (!mat.isEmpty()) pending.add(mat.copyWithCount(1));
        int stuck = 0, maxSteps = pending.size() * 3 + 10;
        while (!pending.isEmpty() && stuck < 10 && maxSteps-- > 0) {
            boolean progress = false;
            for (var it = pending.iterator(); it.hasNext(); ) {
                if (addItem(be, it.next()) > 0) { it.remove(); progress = true; }
            }
            if (pending.isEmpty()) break;
            if (addItem(be, ItemStack.EMPTY) > 0) progress = true;
            stuck = progress ? 0 : stuck + 1;
        }
        for (int i = 0; i < 20 && getModel(be) != null; i++) {
            if (addItem(be, ItemStack.EMPTY) <= 0) break;
        }
        if (!pending.isEmpty()) {
            addToPlayer(be, player);
            forceMachineChunk(myLevel, myPos, false);
            return false;
        }
        be.setChanged();
        return true;
    }

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (craftDone) return true;
        if (!matchesClass(YHKReflection.cuisineBoardBEClass, be)) return false;
        for (int i = 0; i < 20; i++) {
            if (getModel(be) == null) { craftDone = true; return true; }
            if (addItem(be, ItemStack.EMPTY) <= 0) break;
        }
        Object model = getModel(be);
        if (model == null) { craftDone = true; return true; }
        resultItem = completeModelGetResult(model, myLevel);
        if (!resultItem.isEmpty()) { be.setChanged(); return true; }
        return false;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (!resultItem.isEmpty()) {
            ItemStack r = resultItem.copy();
            craftDone = true;
            resultItem = ItemStack.EMPTY;
            if (be != null && matchesClass(YHKReflection.cuisineBoardBEClass, be)) { clearModel(be); be.setChanged(); }
            return r;
        }
        if (be != null && matchesClass(YHKReflection.cuisineBoardBEClass, be)) {
            Object model = getModel(be);
            if (model == null) { craftDone = true; return ItemStack.EMPTY; }
            ItemStack s = completeModelGetResult(model, myLevel);
            if (!s.isEmpty()) { be.setChanged(); craftDone = true; return s.copy(); }
        }
        craftDone = true;
        return ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (myLevel.hasChunkAt(myPos)) {
            BlockEntity cur = myLevel.getBlockEntity(myPos);
            if (cur != null && matchesClass(YHKReflection.cuisineBoardBEClass, cur) && getModel(cur) != null) {
                if (usingSharedLedger) clearModel(cur);
                else if (this.player != null && !this.player.isRemoved()) addToPlayer(cur, this.player);
                cur.setChanged();
            }
        }
        forceMachineChunk(myLevel, myPos, false);
        craftDone = false;
        resultItem = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        forceMachineChunk(myLevel, myPos, false);
        BlockEntity be = myLevel.getBlockEntity(myPos);
        if (be != null && matchesClass(YHKReflection.cuisineBoardBEClass, be)) { clearModel(be); be.setChanged(); }
        craftDone = false;
        resultItem = ItemStack.EMPTY;
        setStorageEndpoint(null);
    }

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        return new ArrayList<>();
    }

    // ── MethodHandle-backed YHK cuisine board accessors ─────────

    private static boolean matchesClass(@Nullable Class<?> expected, Object obj) {
        if (expected == null || obj == null) return false;
        if (expected.isAssignableFrom(obj.getClass())) return true;
        for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
            if (expected.getName().equals(c.getName())) return true;
        }
        return false;
    }

    private static int addItem(BlockEntity be, ItemStack stack) {
        Object r = Reflect.callWithArgs(Reflect.methodHandle(be.getClass(), "addItem", ItemStack.class), be, stack);
        return r instanceof Integer n ? n : -1;
    }

    private static void addToPlayer(BlockEntity be, ServerPlayer player) {
        Reflect.callWithArgs(Reflect.methodHandle(be.getClass(), "addToPlayer", Player.class), be, player);
    }

    @Nullable private static Object getModel(BlockEntity be) {
        return Reflect.call(Reflect.methodHandle(be.getClass(), "getModel"), be);
    }

    private static void clearModel(BlockEntity be) {
        Reflect.call(Reflect.methodHandle(be.getClass(), "clear"), be);
    }

    private static ItemStack completeModelGetResult(Object model, Level level) {
        Object res = Reflect.callWithArgs(Reflect.methodHandle(model.getClass(), "complete", Level.class), model, level);
        return res instanceof Optional<?> opt && opt.isPresent() && opt.get() instanceof ItemStack s ? s : ItemStack.EMPTY;
    }
}
