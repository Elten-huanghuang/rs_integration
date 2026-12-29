package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.reflection.probes.AetherworksReflection;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.sirplop.aetherworks.blockentity.AetheriumAnvilBlockEntity;
import net.sirplop.aetherworks.blockentity.IForge;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Aetherworks Aetherium Anvil (Forge Anvil). */
public final class AetherworksBatchDelegate extends AetherworksForgeBatchDelegate {
    private static final AetherworksRecipeHandler RECIPE_HANDLER = new AetherworksRecipeHandler();

    // Instance state
    private Item recordedInputItem;
    private ItemStack placedInput = ItemStack.EMPTY;
    private int tempMin;
    private int tempMax;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!initForgeContext(player, recipeId, dim, pos, AetherworksReflection.anvilBEClass,
                AetherworksReflection.anvilRecipeClass, "rsi.aetherworks.error.not_anvil")) return false;
        try {
            this.tempMin = (int) recipe.getClass().getMethod("getTemperatureMin").invoke(recipe);
            this.tempMax = (int) recipe.getClass().getMethod("getTemperatureMax").invoke(recipe);
        } catch (Exception e) {
            this.tempMin = 0;
            this.tempMax = 3000;
        }

        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftStorageEndpoints.resolveDefault(player).orElse(null));
        }
        this.materialsPlaced = false;
        this.recordedInputItem = null;
        this.placedInput = ItemStack.EMPTY;
        this.failureRefundSafe = true;
        return true;
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipe == null ? null : RECIPE_HANDLER.getIngredients(recipe));
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;

        if (machineBE == null || recipe == null || materials.isEmpty()) return false;

        if (!refreshPreparedForge(player, AetherworksReflection.anvilBEClass)) return false;

        Object inv = Reflect.getField(machineBE, "inventory").orElse(null);
        if (inv == null) {
            RsiCore.LOGGER.error("[RSI-Aetherworks] Cannot access anvil inventory field");
            return false;
        }
        ItemStack existing = Reflect.invoke(inv, "getStackInSlot", 0)
                .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);
        if (!existing.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.aetherworks.error.slot_occupied"));
            return false;
        }

        ItemStack input = materials.get(0).copy();
        input.setCount(1);
        Reflect.invoke(inv, "setStackInSlot", 0, input);
        machineBE.setChanged();

        this.recordedInputItem = input.getItem();
        this.placedInput = input.copy();
        markForgeCyclePlaced();

        RsiCore.LOGGER.debug("[RSI-Aetherworks] Placed {} in anvil slot 0",
                input.getHoverName().getString());
        return true;
    }

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (!materialsPlaced || AetherworksReflection.anvilBEClass == null) return false;

        if (!AetherworksReflection.anvilBEClass.isInstance(be)) {
            warnOnce("anvil_be_removed", "[RSI-Aetherworks] Anvil BE removed during craft");
            return true; // trigger cleanup
        }
        if (!refreshRunningForge(level, be)) {
            craftTimedOut = true;
            warnOnce("anvil_detached", "[RSI-Aetherworks] Anvil detached from forge during craft");
            return true;
        }

        try {
            double target = (tempMin + tempMax) / 2.0;
            regulateHeat(level, target, target, false);
        } catch (Exception e) {
            recordForgeFailure("anvil_temp_regulation_failed",
                    "[RSI-Aetherworks] Temperature regulation failed >300 ticks, aborting craft", e);
        }

        // 2. 自动锤击前同步原生锻造状态。Aetherworks 会在 onForgeTick 中
        // 刷新 cachedRecipe/hasEmber；缺少这一步时，自动锤击可能读取过期
        // 的能量状态，导致原生 Ember 扣除逻辑无法按锤击进度触发。
        if (forgeBE != null) {
            try {
                syncNativeForgeState(be, forgeBE);
            } catch (Exception e) {
                recordForgeFailure("anvil_on_forge_tick_failed",
                        "[RSI-Aetherworks] Anvil onForgeTick failed >300 ticks, aborting craft", e);
            }
        }

        // 3. 自动锤击：在命中窗口内且有足够 Ember 时调用 onHit()
        try {
            int ht = Reflect.getIntField(be, "hitTimeout").orElse(0);
            boolean ember = Reflect.<Boolean>getField(be, "hasEmber").orElse(false);
            if (ht > 0 && ember) {
                Reflect.invoke(be, "onHit");
            }
        } catch (Exception e) {
            recordForgeFailure("anvil_auto_hammer_failed", "[RSI-Aetherworks] Auto-hammer reflection failed >300 ticks, aborting craft", e);
        }

        if (craftTimedOut) return true;

        // 4. 合成完成：检查槽位 0 的物品类型是否发生变化
        Object inv = Reflect.getField(be, "inventory").orElse(null);
        if (inv == null) return false;
        ItemStack slotItem = Reflect.invoke(inv, "getStackInSlot", 0)
                .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);

        if (!slotItem.isEmpty() && recordedInputItem != null
                && slotItem.getItem() != recordedInputItem) {
            RsiCore.debug("[RSI-Aetherworks] isCraftComplete=TRUE: item transformed {} -> {}",
                    recordedInputItem, slotItem.getItem());
            return true;
        }

        return false;
    }

    static void syncNativeForgeState(Object anvil, Object forge) {
        if (anvil instanceof AetheriumAnvilBlockEntity anvilEntity
                && forge instanceof IForge forgeEntity) {
            anvilEntity.onForgeTick(forgeEntity);
        }
    }

    @Override
    protected ItemStack takeResult(ServerPlayer player) {
        if (craftTimedOut || machineBE == null) return ItemStack.EMPTY;

        Object inv = Reflect.getField(machineBE, "inventory").orElse(null);
        if (inv == null) return ItemStack.EMPTY;

        ItemStack result = Reflect.invoke(inv, "extractItem", 0, 64, false)
                .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);

        if (result.isEmpty()) {
            result = Reflect.invoke(inv, "getStackInSlot", 0)
                    .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) {
                Reflect.invoke(inv, "setStackInSlot", 0, ItemStack.EMPTY);
                machineBE.setChanged();
            }
        } else {
            machineBE.setChanged();
        }

        RsiCore.LOGGER.debug("[RSI-Aetherworks] Collected result: {}",
                result.isEmpty() ? "EMPTY" : result.getHoverName().getString());
        if (!result.isEmpty()) materialsPlaced = false;
        recordedInputItem = null;
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        // Remove only the original input. A transformed stack is an output and
        // remains in the anvil; it must never be counted as an input refund.
        failureRefundSafe = !materialsPlaced;
        if (!materialsPlaced) {
            recordFailureRecoveredInputs(List.of());
            return;
        }
        Object inv = Reflect.getField(be, "inventory").orElse(null);
        List<ItemStack> recovered = new ArrayList<>();
        if (inv != null) {
            ItemStack visible = Reflect.invoke(inv, "getStackInSlot", 0)
                    .filter(ItemStack.class::isInstance).map(ItemStack.class::cast)
                    .orElse(ItemStack.EMPTY);
            ItemStack leftover = ItemStack.EMPTY;
            if (!visible.isEmpty() && ItemStack.isSameItemSameTags(visible, placedInput)) {
                leftover = Reflect.invoke(inv, "extractItem", 0,
                                Math.min(visible.getCount(), placedInput.getCount()), false)
                        .filter(ItemStack.class::isInstance).map(ItemStack.class::cast)
                        .orElse(ItemStack.EMPTY);
            }
            failureRefundSafe = AetherworksMachineSafety.recoveredExpected(leftover, placedInput);
            if (!leftover.isEmpty()) recovered.add(leftover.copy());
            if (!leftover.isEmpty() && !usingSharedLedger) {
                returnPhysicalItem(player, leftover);
            }
        }
        recordFailureRecoveredInputs(recovered);
        materialsPlaced = false;
        placedInput = ItemStack.EMPTY;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        materialsPlaced = false;
        recordedInputItem = null;
        placedInput = ItemStack.EMPTY;
        failureRefundSafe = true;
        resetState();
    }

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    // ── Plan warnings ──────────────────────────────────────────

    @SuppressWarnings("unused")
    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                               @Nullable ResourceLocation dim,
                                               @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (AetherworksReflection.anvilRecipeClass == null || !AetherworksReflection.anvilRecipeClass.isInstance(recipe)) return warnings;

        try {
            int min = (int) recipe.getClass().getMethod("getTemperatureMin").invoke(recipe);
            int max = (int) recipe.getClass().getMethod("getTemperatureMax").invoke(recipe);
            warnings.add(Component.translatable("rsi.aetherworks.warn.temp_range", min, max));
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-Aetherworks] getTemperatureMin/Max reflection failed in plan warnings", e);
        }

        try {
            int hits = (int) recipe.getClass().getMethod("getNumberOfHits").invoke(recipe);
            warnings.add(Component.translatable("rsi.aetherworks.info.hits_required", hits));
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-Aetherworks] getNumberOfHits reflection failed in plan warnings", e);
        }

        try {
            int ember = (int) recipe.getClass().getMethod("getEmberPerHit").invoke(recipe);
            warnings.add(Component.translatable("rsi.aetherworks.info.ember_per_hit", ember));
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-Aetherworks] getEmberPerHit reflection failed in plan warnings", e);
        }

        if (dim != null && pos != null) {
            try {
                ServerLevel lvl = ServerLevelLookup.resolveLevel(player.server, dim, player);
                if (lvl != null && lvl.isLoaded(pos)) {
                    BlockEntity be = lvl.getBlockEntity(pos);
                    if (be != null && AetherworksReflection.anvilBEClass != null && AetherworksReflection.anvilBEClass.isInstance(be)) {
                        if (AetherworksMachineSafety.findAttachedForge(lvl, pos, be) == null) {
                            warnings.add(Component.translatable("rsi.aetherworks.warn.no_forge"));
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI-Aetherworks] Forge proximity check failed in plan warnings", e);
            }
        }

        return warnings;
    }
}
