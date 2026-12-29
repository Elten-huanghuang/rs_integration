package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.service.DrivenMachineDelegate;
import com.huanghuang.rsintegration.reflection.probes.AetherworksReflection;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** 铁砧与工具台共享锻炉连接和温控；配方、原生锤击及实际取料/退款仍归各机器。 */
abstract class AetherworksForgeBatchDelegate extends DrivenMachineDelegate {
    protected ServerLevel level;
    protected BlockPos machinePos;
    protected BlockPos forgePos;
    protected BlockEntity machineBE;
    protected Object forgeBE;
    protected Recipe<?> recipe;
    protected boolean materialsPlaced;
    protected boolean failureRefundSafe = true;
    protected boolean craftTimedOut;
    private int abortTimer;
    private final List<BlockPos> coolerPositions = new ArrayList<>();

    protected final boolean initForgeContext(ServerPlayer player, ResourceLocation recipeId,
            @Nullable ResourceLocation dim, BlockPos pos, @Nullable Class<?> machineType,
            @Nullable Class<?> recipeType, String wrongMachineKey) {
        if (!AetherworksReflection.isAvailable()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Aetherworks"));
            return false;
        }
        ServerLevel lvl = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (lvl == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.level = lvl;
        this.machinePos = pos;
        if (!lvl.hasChunkAt(pos)) return false;
        BlockEntity be = lvl.getBlockEntity(pos);
        if (be == null || machineType == null || !machineType.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable(wrongMachineKey));
            return false;
        }
        this.machineBE = be;
        if (!attachForge(player, be)) return false;
        findNearbyCoolers(lvl, forgePos, coolerPositions);
        Recipe<?> found = lvl.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
            return false;
        }
        if (recipeType != null && !recipeType.isInstance(found)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.wrong_recipe_type"));
            return false;
        }
        recipe = found;
        return true;
    }

    private boolean attachForge(ServerPlayer player, BlockEntity machine) {
        BlockEntity attached = AetherworksMachineSafety.findAttachedForge(level, machinePos, machine);
        if (attached == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.aetherworks.error.no_attached_forge"));
            return false;
        }
        forgeBE = attached;
        forgePos = attached.getBlockPos().immutable();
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

    protected final boolean refreshPreparedForge(ServerPlayer player, Class<?> machineType) {
        BlockEntity current = level.getBlockEntity(machinePos);
        if (current == null || current.isRemoved() || !machineType.isInstance(current)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
            return false;
        }
        machineBE = current;
        return attachForge(player, current);
    }

    protected final boolean refreshRunningForge(ServerLevel level, BlockEntity machine) {
        machineBE = machine;
        if (forgePos != null) {
            BlockEntity current = level.getBlockEntity(forgePos);
            if (current != null && AetherworksReflection.forgeBEClass != null
                    && AetherworksReflection.forgeBEClass.isInstance(current)) forgeBE = current;
        }
        return AetherworksMachineSafety.isAttachedToForge(forgeBE, machine);
    }

    /** 冷却器的平衡调温完全相同；无冷却器时铁砧双向校准，工具台只升温至严格阈值。 */
    protected final void regulateHeat(ServerLevel level, double target, double directTarget, boolean heatingOnly) {
        if (forgeBE == null) return;
        Object heatCap = Reflect.getField(forgeBE, "heatCapability").orElse(null);
        if (heatCap == null) return;
        double currentHeat = Reflect.<Double>invoke(heatCap, "getHeat").orElse(0.0);
        if (!coolerPositions.isEmpty()) {
            if (currentHeat > target + 50) {
                for (BlockPos cp : coolerPositions) {
                    BlockEntity cbe = level.getBlockEntity(cp);
                    if (cbe != null && AetherworksReflection.coolerBEClass.isInstance(cbe)) {
                        Reflect.setField(cbe, "cooldown", Math.max(1.0, 100.0 - (currentHeat - target) / 5.0));
                    }
                }
            } else if (currentHeat < target - 50) {
                Reflect.invoke(forgeBE, "transferHeat", 5.0f, false);
            }
        } else if (heatingOnly ? currentHeat < directTarget : Math.abs(currentHeat - target) > 30) {
            Reflect.invokeExact(heatCap, "setHeat", new Class<?>[]{double.class}, directTarget);
            double storedHeat = Reflect.<Double>getField(forgeBE, "storedHeat").orElse(0.0);
            if (storedHeat > 0) Reflect.setField(forgeBE, "storedHeat", 0.0);
        }
    }

    protected final void markForgeCyclePlaced() {
        materialsPlaced = true;
        failureRefundSafe = true;
        abortTimer = 0;
        craftTimedOut = false;
    }

    protected final void recordForgeFailure(String state, String message, @Nullable Exception cause) {
        if (++abortTimer <= 300) return;
        craftTimedOut = true;
        if (cause == null) warnOnce(state, message);
        else warnOnce(state, message, cause);
    }

    @Override protected final boolean isFailureRefundSafe() { return failureRefundSafe; }
    @Override public final BlockPos getMachinePos() { return machinePos != null ? machinePos : BlockPos.ZERO; }

    @Override public final OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    protected abstract ItemStack takeResult(ServerPlayer player);
}
