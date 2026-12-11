package com.huanghuang.rsintegration.mods.common;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * Shared execution kernel for altar / pedestal / ritual / world-drop machines
 * (Goety, Malum, Eidolon, Forbidden & Arcanus, TLM, Ars Nouveau, Botania, Wizards Reborn, etc.).
 */
public abstract class WorldDropRitualDelegate extends AbstractBatchDelegate {
    protected ServerPlayer player;
    protected ServerLevel myLevel;
    protected ResourceKey<Level> myDim;
    protected BlockPos myPos;
    protected Recipe<?> recipe;
    protected boolean craftDone;
    protected int plannedOperations = 1;
    protected int activeOperations = 1;
    protected final Set<Integer> baselineDropEntityIds = new HashSet<>();

    protected final boolean initRitualContext(ServerPlayer player, ResourceLocation recipeId,
                                              @Nullable ResourceLocation dim, BlockPos pos,
                                              @Nullable Predicate<Recipe<?>> recipePredicate) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        this.machineDim = level.dimension().location();
        this.machineServer = player.server;

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || (recipePredicate != null && !recipePredicate.test(found))) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        this.recipe = found;
        this.craftDone = false;
        this.plannedOperations = 1;
        this.activeOperations = 1;
        this.baselineDropEntityIds.clear();
        return true;
    }

    @Nullable
    @Override
    public BlockPos getMachinePos() {
        return myPos;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipeSlots());
    }

    @Nullable
    protected List<IngredientSpec> recipeSlots() {
        if (recipe == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        return handler == null ? null : handler.getIngredients(recipe);
    }

    protected ItemStack resultItem() {
        return recipe == null || myLevel == null
                ? ItemStack.EMPTY
                : ModRecipeHandlers.tryGetResultItem(recipe, myLevel.registryAccess());
    }

    protected final boolean runSingleWithPrivateLedger(ServerPlayer player, List<IngredientSpec> specs,
                                                       BiPredicate<ServerPlayer, List<ItemStack>> starter) {
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>(specs.size());
        try (ExtractionLedger privateLedger = materialAccess().newLedger()) {
            CraftStorageEndpoint endpoint = storageEndpoint();
            if (endpoint == null) return false;
            privateLedger.setStorageEndpoint(endpoint);
            for (IngredientSpec spec : specs) {
                if (spec == null || spec.isEmpty()) continue;
                ItemStack reserved = privateLedger.usesTaskAccount()
                        ? privateLedger.reserveAssigned(spec.ingredient(), spec.count(), player, endpoint)
                        : privateLedger.reserve(spec.ingredient(), spec.count(), endpoint, player, myDim, myPos);
                if (reserved.isEmpty()) return false;
                materials.add(reserved.copy());
            }
            if (!privateLedger.commitToEndpoint(endpoint, player)) return false;
            this.usingSharedLedger = false;
            if (!starter.test(player, materials)) {
                for (ItemStack mat : materials) {
                    if (!mat.isEmpty()) refundMaterial(player, mat);
                }
                return false;
            }
            return true;
        }
    }

    protected void snapshotBaselineDrops(ServerLevel level, AABB box) {
        baselineDropEntityIds.clear();
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
            baselineDropEntityIds.add(entity.getId());
        }
    }

    protected List<ItemStack> captureSpawnedDrops(ServerLevel level, AABB box, Predicate<ItemStack> matcher) {
        List<ItemStack> captured = new ArrayList<>();
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class, box)) {
            if (!entity.isAlive() || baselineDropEntityIds.contains(entity.getId())) continue;
            ItemStack stack = entity.getItem();
            if (stack.isEmpty() || !matcher.test(stack)) continue;
            captured.add(stack.copy());
            entity.discard();
        }
        return captured;
    }

    protected static List<BlockEntity> scanPedestals(ServerLevel level, BlockPos center,
                                                     int radiusH, int radiusV, Predicate<BlockEntity> predicate) {
        List<BlockEntity> found = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = -radiusV; dy <= radiusV; dy++) {
            for (int dx = -radiusH; dx <= radiusH; dx++) {
                for (int dz = -radiusH; dz <= radiusH; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    cursor.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (!level.hasChunkAt(cursor)) continue;
                    BlockEntity be = level.getBlockEntity(cursor);
                    if (be != null && !be.isRemoved() && predicate.test(be)) {
                        found.add(be);
                    }
                }
            }
        }
        return found;
    }

    protected void refundToStorageOrPlayer(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemStack leftover = insertIntoStorage(player, stack, false);
        if (!leftover.isEmpty() && player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    protected static boolean callBooleanMethod(@Nullable Object target, String methodName) {
        if (target == null) return false;
        MethodHandle mh = Reflect.methodHandle(target.getClass(), methodName);
        return Boolean.TRUE.equals(Reflect.call(mh, target));
    }
}
