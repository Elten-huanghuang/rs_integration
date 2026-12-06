package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.CraftPacketUtils;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.DrivenMachineDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.reflection.probes.AetherworksReflection;
import com.huanghuang.rsintegration.mods.aetherworks.AetherworksRecipeHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import net.sirplop.aetherworks.blockentity.AetheriumAnvilBlockEntity;
import net.sirplop.aetherworks.blockentity.IForge;
import org.jetbrains.annotations.NotNull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Batch delegate for Aetherworks Aetherium Anvil (Forge Anvil). */
public final class AetherworksBatchDelegate extends DrivenMachineDelegate {
    private static final AetherworksRecipeHandler RECIPE_HANDLER = new AetherworksRecipeHandler();

    // Instance state
    private ServerLevel level;
    private BlockPos machinePos;
    private BlockPos forgePos;
    private Object anvilBE;
    private Object forgeBE;
    private Recipe<?> recipe;
    private Item recordedInputItem;
    private ItemStack placedInput = ItemStack.EMPTY;
    private boolean materialsPlaced;
    private boolean failureRefundSafe = true;
    private int tempMin;
    private int tempMax;
    private final List<BlockPos> coolerPositions = new ArrayList<>();
    private boolean tempControlAvailable;
    private int abortTimer;
    private boolean craftTimedOut;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        if (!AetherworksReflection.isAvailable()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Aetherworks"));
            return false;
        }
        ServerLevel lvl = CraftPacketUtils.resolveLevel(player.server, dim, player);
        if (lvl == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.level = lvl;
        this.machinePos = pos;

        if (!lvl.hasChunkAt(pos)) return false;

        BlockEntity be = lvl.getBlockEntity(pos);
        if (be == null || !AetherworksReflection.anvilBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.aetherworks.error.not_anvil"));
            return false;
        }
        this.anvilBE = be;

        BlockEntity attachedForge = AetherworksMachineSafety.findAttachedForge(lvl, pos, be);
        if (attachedForge == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.aetherworks.error.no_attached_forge"));
            return false;
        }
        this.forgeBE = attachedForge;
        this.forgePos = attachedForge.getBlockPos().immutable();
        findNearbyCoolers(lvl, forgePos, this.coolerPositions);
        this.tempControlAvailable = !this.coolerPositions.isEmpty();

        Recipe<?> r = lvl.getRecipeManager().byKey(recipeId).orElse(null);
        if (r == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        if (AetherworksReflection.anvilRecipeClass != null && !AetherworksReflection.anvilRecipeClass.isInstance(r)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.wrong_recipe_type"));
            return false;
        }
        this.recipe = r;

        try {
            this.tempMin = (int) r.getClass().getMethod("getTemperatureMin").invoke(r);
            this.tempMax = (int) r.getClass().getMethod("getTemperatureMax").invoke(r);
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

    private static void findNearbyCoolers(Level level, BlockPos center, List<BlockPos> out) {
        out.clear();
        if (AetherworksReflection.coolerBEClass == null) return;
        BlockPos.MutableBlockPos mpos = center.mutable();
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    mpos.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    BlockEntity be = level.getBlockEntity(mpos);
                    if (be != null && AetherworksReflection.coolerBEClass.isInstance(be)) {
                        out.add(mpos.immutable());
                    }
                }
            }
        }
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(recipe == null ? null : RECIPE_HANDLER.getIngredients(recipe));
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        return false; // use shared-ledger path exclusively
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                         ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;

        if (anvilBE == null || recipe == null || materials.isEmpty()) return false;

        BlockEntity current = level.getBlockEntity(machinePos);
        if (current == null || current.isRemoved() || !AetherworksReflection.anvilBEClass.isInstance(current)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
            return false;
        }
        this.anvilBE = current;

        BlockEntity attachedForge = AetherworksMachineSafety.findAttachedForge(level, machinePos, current);
        if (attachedForge == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.aetherworks.error.no_attached_forge"));
            return false;
        }
        this.forgeBE = attachedForge;
        this.forgePos = attachedForge.getBlockPos().immutable();

        Object inv = Reflect.getField(anvilBE, "inventory").orElse(null);
        if (inv == null) {
            RSIntegrationMod.LOGGER.error("[RSI-Aetherworks] Cannot access anvil inventory field");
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
        ((BlockEntity) anvilBE).setChanged();

        this.recordedInputItem = input.getItem();
        this.placedInput = input.copy();
        this.materialsPlaced = true;
        this.failureRefundSafe = true;
        this.abortTimer = 0;
        this.craftTimedOut = false;

        RSIntegrationMod.LOGGER.debug("[RSI-Aetherworks] Placed {} in anvil slot 0",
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
        this.anvilBE = be;

        // Refresh forge reference
        if (forgePos != null) {
            BlockEntity fbe = level.getBlockEntity(forgePos);
            if (fbe != null && AetherworksReflection.forgeBEClass != null && AetherworksReflection.forgeBEClass.isInstance(fbe)) {
                this.forgeBE = fbe;
            }
        }
        if (!AetherworksMachineSafety.isAttachedToForge(forgeBE, be)) {
            craftTimedOut = true;
            warnOnce("anvil_detached", "[RSI-Aetherworks] Anvil detached from forge during craft");
            return true;
        }

        // 1. Temperature control — prefer cooler blocks, fall back to direct setHeat if none found
        if (forgeBE != null) {
            try {
                Object heatCap = Reflect.getField(forgeBE, "heatCapability").orElse(null);
                if (heatCap != null) {
                    double currentHeat = Reflect.<Double>invoke(heatCap, "getHeat").orElse(0.0);
                    double target = (tempMin + tempMax) / 2.0;

                    if (tempControlAvailable) {
                        // Balanced mode: regulate via cooler/heater blocks
                        if (currentHeat > target + 50) {
                            for (BlockPos cp : coolerPositions) {
                                BlockEntity cbe = level.getBlockEntity(cp);
                                if (cbe != null && AetherworksReflection.coolerBEClass.isInstance(cbe)) {
                                    double excess = currentHeat - target;
                                    double cd = Math.max(1.0, 100.0 - excess / 5.0);
                                    Reflect.setField(cbe, "cooldown", cd);
                                }
                            }
                        } else if (currentHeat < target - 50) {
                            // Gently add to forge's storedHeat buffer for gradual heating
                            Reflect.invoke(forgeBE, "transferHeat", 5.0f, false);
                        }
                    } else {
                        // Fallback: no cooler blocks found, use direct temperature control
                        if (Math.abs(currentHeat - target) > 30) {
                            Reflect.invokeExact(heatCap, "setHeat", new Class<?>[]{double.class}, target);
                            double sh = Reflect.<Double>getField(forgeBE, "storedHeat").orElse(0.0);
                            if (sh > 0) Reflect.setField(forgeBE, "storedHeat", 0.0);
                        }
                    }
                }
            } catch (Exception e) {
                abortTimer++;
                if (abortTimer > 300) {
                    craftTimedOut = true;
                    warnOnce("anvil_temp_regulation_failed", "[RSI-Aetherworks] Temperature regulation failed >300 ticks, aborting craft", e);
                }
            }
        }

        // 2. 自动锤击前同步原生锻造状态。Aetherworks 会在 onForgeTick 中
        // 刷新 cachedRecipe/hasEmber；缺少这一步时，自动锤击可能读取过期
        // 的能量状态，导致原生 Ember 扣除逻辑无法按锤击进度触发。
        if (forgeBE != null) {
            try {
                syncNativeForgeState(be, forgeBE);
            } catch (Exception e) {
                abortTimer++;
                if (abortTimer > 300) {
                    craftTimedOut = true;
                    warnOnce("anvil_on_forge_tick_failed",
                            "[RSI-Aetherworks] Anvil onForgeTick failed >300 ticks, aborting craft", e);
                }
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
            abortTimer++;
            if (abortTimer > 300) {
                craftTimedOut = true;
                warnOnce("anvil_auto_hammer_failed", "[RSI-Aetherworks] Auto-hammer reflection failed >300 ticks, aborting craft", e);
            }
        }

        if (craftTimedOut) return true;

        // 4. 合成完成：检查槽位 0 的物品类型是否发生变化
        Object inv = Reflect.getField(be, "inventory").orElse(null);
        if (inv == null) return false;
        ItemStack slotItem = Reflect.invoke(inv, "getStackInSlot", 0)
                .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);

        if (!slotItem.isEmpty() && recordedInputItem != null
                && slotItem.getItem() != recordedInputItem) {
            RSIntegrationMod.debug("[RSI-Aetherworks] isCraftComplete=TRUE: item transformed {} -> {}",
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

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (craftTimedOut || anvilBE == null) return ItemStack.EMPTY;

        Object inv = Reflect.getField(anvilBE, "inventory").orElse(null);
        if (inv == null) return ItemStack.EMPTY;

        ItemStack result = Reflect.invoke(inv, "extractItem", 0, 64, false)
                .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);

        if (result.isEmpty()) {
            result = Reflect.invoke(inv, "getStackInSlot", 0)
                    .map(o -> (ItemStack) o).orElse(ItemStack.EMPTY);
            if (!result.isEmpty()) {
                Reflect.invoke(inv, "setStackInSlot", 0, ItemStack.EMPTY);
                ((BlockEntity) anvilBE).setChanged();
            }
        } else {
            ((BlockEntity) anvilBE).setChanged();
        }

        RSIntegrationMod.LOGGER.debug("[RSI-Aetherworks] Collected result: {}",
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
                refundToRSNetwork(leftover, player);
            }
        }
        recordFailureRecoveredInputs(recovered);
        materialsPlaced = false;
        placedInput = ItemStack.EMPTY;
    }

    @Override
    protected boolean isFailureRefundSafe() {
        return failureRefundSafe;
    }

    private void refundToRSNetwork(ItemStack stack, ServerPlayer player) {
        ItemStack remainder = insertIntoStorage(player, stack, false);
        if (!remainder.isEmpty() && player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, remainder);
        }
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
    public BlockPos getMachinePos() {
        return machinePos != null ? machinePos : BlockPos.ZERO;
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
            RSIntegrationMod.LOGGER.warn("[RSI-Aetherworks] getTemperatureMin/Max reflection failed in plan warnings", e);
        }

        try {
            int hits = (int) recipe.getClass().getMethod("getNumberOfHits").invoke(recipe);
            warnings.add(Component.translatable("rsi.aetherworks.info.hits_required", hits));
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Aetherworks] getNumberOfHits reflection failed in plan warnings", e);
        }

        try {
            int ember = (int) recipe.getClass().getMethod("getEmberPerHit").invoke(recipe);
            warnings.add(Component.translatable("rsi.aetherworks.info.ember_per_hit", ember));
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI-Aetherworks] getEmberPerHit reflection failed in plan warnings", e);
        }

        if (dim != null && pos != null) {
            try {
                ServerLevel lvl = CraftPacketUtils.resolveLevel(player.server, dim, player);
                if (lvl != null && lvl.isLoaded(pos)) {
                    BlockEntity be = lvl.getBlockEntity(pos);
                    if (be != null && AetherworksReflection.anvilBEClass != null && AetherworksReflection.anvilBEClass.isInstance(be)) {
                        if (AetherworksMachineSafety.findAttachedForge(lvl, pos, be) == null) {
                            warnings.add(Component.translatable("rsi.aetherworks.warn.no_forge"));
                        }
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.warn("[RSI-Aetherworks] Forge proximity check failed in plan warnings", e);
            }
        }

        return warnings;
    }
}
