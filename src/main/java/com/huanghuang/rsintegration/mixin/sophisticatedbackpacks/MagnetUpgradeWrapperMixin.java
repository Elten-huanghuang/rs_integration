package com.huanghuang.rsintegration.mixin.sophisticatedbackpacks;


import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.BackpackOperationOwner;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.RSMagnetDragonEggCollector;
import com.huanghuang.rsintegration.mods.sophisticatedbackpacks.StorageBackpackUtils;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.mojang.authlib.GameProfile;
import com.huanghuang.rsintegration.util.ExternalItemProgressSuppression;
import com.huanghuang.rsintegration.storage.transfer.InsertedStackDelta;
import com.huanghuang.rsintegration.util.RsOperationPlayerContext;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.rs.StorageCacheChangeBatch;
import com.huanghuang.rsintegration.core.RsiCore;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.ContentsFilterLogic;
import net.p3pp3rf1y.sophisticatedcore.upgrades.IUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.UpgradeWrapperBase;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeItem;
import net.p3pp3rf1y.sophisticatedcore.upgrades.magnet.MagnetUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.upgrades.voiding.VoidUpgradeWrapper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Mixin(value = MagnetUpgradeWrapper.class)
public abstract class MagnetUpgradeWrapperMixin
        extends UpgradeWrapperBase<MagnetUpgradeWrapper, MagnetUpgradeItem> {

    @Unique
    private StorageReference rsi$storageReference;
    @Unique
    private boolean rsi$voidUpgrade = false;

    @Unique
    private static volatile Class<?> rsi$debrisClass;
    @Unique
    private static volatile boolean rsi$debrisProbed;
    @Unique
    private ItemStack rsi$magnetInput = ItemStack.EMPTY;
    @Unique
    private CompoundTag rsi$upgradeTag;
    @Unique
    private GameProfile rsi$operationOwner;
    @Unique
    private boolean rsi$operationOwnerResolved;
    @Unique
    private ServerPlayer rsi$placedBackpackPlayer;
    @Unique
    private RSMagnetDragonEggCollector rsi$dragonEggCollector;

    @Unique
    private static Class<?> rsi$resolveDebrisClass() {
        if (!rsi$debrisProbed) {
            rsi$debrisProbed = true;
            try {
                rsi$debrisClass = Class.forName(
                        "fuzs.mutantmonsters.world.entity.MutantSkeletonBodyPart");
            } catch (ClassNotFoundException ex) {
                RsiCore.LOGGER.debug("[RSI] reflection probe failed", ex);
            }
        }
        return rsi$debrisClass;
    }

    @Unique
    private static boolean rsi$isDebrisEntity(Entity e) {
        Class<?> debris = rsi$resolveDebrisClass();
        return debris != null && debris.isInstance(e);
    }

    protected MagnetUpgradeWrapperMixin(IStorageWrapper storageWrapper, ItemStack upgrade,
                                         Consumer<ItemStack> upgradeSaveHandler) {
        super(storageWrapper, upgrade, upgradeSaveHandler);
    }

    @Shadow(remap = false)
    public abstract ContentsFilterLogic getFilterLogic();

    @Shadow(remap = false)
    public abstract boolean shouldPickupItems();

    @Inject(method = "<init>", at = @At(value = "RETURN"), remap = false)
    private void onInit(IStorageWrapper storageWrapper, ItemStack upgrade,
                        Consumer<ItemStack> upgradeSaveHandler, CallbackInfo ci) {
        CompoundTag tag = upgrade.getTag();
        this.rsi$upgradeTag = tag;
        this.rsi$operationOwner = BackpackOperationOwner.read(tag).orElse(null);
        this.rsi$operationOwnerResolved = this.rsi$operationOwner != null;
        this.rsi$storageReference = StorageBackpackUtils.readReference(tag);
        if (this.rsi$storageReference != null) {
            if (!tag.contains("disabled")) {
                this.rsi$voidUpgrade = true;
            }
        }
    }

    // 新版增加了 Player 参数；两种签名必须且只能命中一个，避免版本变化导致启动崩溃。
    @Group(name = "rsi$magnetInsertHead", min = 1, max = 1)
    @Inject(method = "tryToInsertItem(Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("HEAD"), remap = false, cancellable = true, require = 0, expect = 0)
    private void rsi$insertItemLegacy(ItemEntity itemEntity, CallbackInfoReturnable<Boolean> cir) {
        rsi$insertItem(itemEntity, cir);
    }

    @Group(name = "rsi$magnetInsertHead", min = 1, max = 1)
    @Inject(method = "tryToInsertItem(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("HEAD"), remap = false, cancellable = true, require = 0, expect = 0)
    private void rsi$insertItemWithPlayer(Player player, ItemEntity itemEntity,
                                         CallbackInfoReturnable<Boolean> cir) {
        rsi$insertItem(itemEntity, cir);
    }

    @Unique
    private void rsi$insertItem(ItemEntity itemEntity, CallbackInfoReturnable<Boolean> cir) {
        if (CraftOutputInterceptor.isInActiveZone(itemEntity.level(), itemEntity.position())) {
            cir.setReturnValue(false);
            cir.cancel();
            return;
        }
        rsi$magnetInput = itemEntity.getItem().copy();
        ExternalItemProgressSuppression.beginOperation();
        if (this.rsi$storageReference == null) return;
        boolean inserted = StorageBackpackUtils.insertItem(this.getFilterLogic(), itemEntity,
                this.rsi$storageReference,
                rsi$getUpgradesOfType(VoidUpgradeWrapper.class), this.rsi$voidUpgrade);
        ItemStack input = rsi$magnetInput;
        rsi$magnetInput = ItemStack.EMPTY;
        rsi$reportInsertion(input, itemEntity.getItem());
        cir.setReturnValue(inserted);
        cir.cancel();
    }

    @Group(name = "rsi$magnetInsertReturn", min = 1)
    @Inject(method = "tryToInsertItem(Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("RETURN"), remap = false, require = 0, expect = 0)
    private void rsi$reportMagnetInsertionLegacy(ItemEntity itemEntity,
                                               CallbackInfoReturnable<Boolean> cir) {
        rsi$reportMagnetInsertion(itemEntity);
    }

    @Group(name = "rsi$magnetInsertReturn", min = 1)
    @Inject(method = "tryToInsertItem(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/item/ItemEntity;)Z",
            at = @At("RETURN"), remap = false, require = 0, expect = 0)
    private void rsi$reportMagnetInsertionWithPlayer(Player player, ItemEntity itemEntity,
                                                   CallbackInfoReturnable<Boolean> cir) {
        rsi$reportMagnetInsertion(itemEntity);
    }

    @Unique
    private void rsi$reportMagnetInsertion(ItemEntity itemEntity) {
        ItemStack input = rsi$magnetInput;
        rsi$magnetInput = ItemStack.EMPTY;
        rsi$reportInsertion(input, itemEntity.getItem());
    }

    @Unique
    private static void rsi$reportInsertion(ItemStack input, ItemStack remainder) {
        ServerPlayer player = RsOperationPlayerContext.current();
        if (player == null || player instanceof FakePlayer) {
            ExternalItemProgressSuppression.consume();
            return;
        }
        InsertedStackDelta.report(player, input, remainder);
    }

    @WrapOperation(
            method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/p3pp3rf1y/sophisticatedcore/upgrades/magnet/MagnetUpgradeWrapper;pickupItems(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)I"),
            remap = false)
    private int rsi$withPlayerContext(MagnetUpgradeWrapper instance, Entity entity,
                                      Level level, BlockPos pos, Operation<Integer> original) {
        int radius = this.upgradeItem.getRadius();
        if (CraftOutputInterceptor.hasActiveZones(level)
                && CraftOutputInterceptor.intersectsActiveZone(level, new AABB(pos).inflate(radius))) return 0;
        ServerLevel serverLevel = level instanceof ServerLevel server ? server : null;
        boolean collectDragonEgg = serverLevel != null && isEnabled()
                && RSIntegrationConfig.enabled(RSIntegrationConfig.SERVER_SPEC,
                        RSIntegrationConfig.ENABLE_MAGNET_DRAGON_EGG)
                && rsi$isBackpackMagnet();
        boolean needsPlacedPlayer = this.rsi$storageReference != null || (collectDragonEgg && entity == null);
        ServerPlayer player = entity instanceof ServerPlayer serverPlayer ? serverPlayer
                : needsPlacedPlayer ? rsi$getPlacedBackpackPlayer(level, pos) : null;
        if (collectDragonEgg && player != null) {
            if (this.rsi$dragonEggCollector == null) {
                this.rsi$dragonEggCollector = new RSMagnetDragonEggCollector();
            }
            this.rsi$dragonEggCollector.collect(serverLevel, pos, radius, player, this.getFilterLogic());
        }
        return StorageCacheChangeBatch.call(() -> {
            if (player == null) return original.call(instance, entity, level, pos);
            try (RsOperationPlayerContext.Scope ignored = RsOperationPlayerContext.push(player)) {
                return original.call(instance, entity, level, pos);
            }
        });
    }

    @Unique
    private boolean rsi$isBackpackMagnet() {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(this.upgradeItem);
        if (id == null) return false;
        if ("sophisticatedbackpacks".equals(id.getNamespace())) {
            return "magnet_upgrade".equals(id.getPath()) || "advanced_magnet_upgrade".equals(id.getPath());
        }
        return RsiCore.MOD_ID.equals(id.getNamespace()) && "rs_magnet_upgrade".equals(id.getPath());
    }

    @Unique
    private ServerPlayer rsi$getPlacedBackpackPlayer(Level level, BlockPos pos) {
        if (level.getServer() == null) return null;
        if (this.rsi$placedBackpackPlayer != null
                && this.rsi$placedBackpackPlayer.serverLevel() == level) {
            this.rsi$placedBackpackPlayer.setPos(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
            return this.rsi$placedBackpackPlayer;
        }
        if (!this.rsi$operationOwnerResolved) {
            Optional<GameProfile> recovered = BackpackOperationOwner.resolve(
                    this.rsi$upgradeTag, this.storageWrapper, level.getServer());
            this.rsi$operationOwner = recovered.orElse(null);
            this.rsi$operationOwnerResolved = true;
        }
        this.rsi$placedBackpackPlayer = BackpackOperationOwner.createOfflinePlayer(
                level, pos, this.rsi$operationOwner);
        return this.rsi$placedBackpackPlayer;
    }

    @Inject(method = "pickup", at = @At(value = "HEAD"), remap = false, cancellable = true)
    private void pickup(Level world, ItemStack stack, boolean simulate,
                        CallbackInfoReturnable<ItemStack> cir) {
        if (this.rsi$storageReference == null) return;
        cir.setReturnValue(StorageBackpackUtils.pickupItem(this.getFilterLogic(), world, stack, simulate,
                this.rsi$storageReference,
                rsi$getUpgradesOfType(VoidUpgradeWrapper.class), this.rsi$voidUpgrade));
        cir.cancel();
    }

    @Inject(method = "tick", at = @At(value = "RETURN"), remap = false)
    private void rsi$onTick(Entity entity, Level level, BlockPos pos, CallbackInfo ci) {
        Class<?> debris = rsi$resolveDebrisClass();
        if (debris == null) return;
        if (!(entity instanceof Player player)) return;
        if (!this.shouldPickupItems()) return;
        int radius = this.upgradeItem.getRadius();
        AABB area = new AABB(pos).inflate(radius);
        for (Entity e : level.getEntitiesOfClass(Entity.class, area, e -> e.isAlive()
                && debris.isInstance(e))) {
            e.interact(player, InteractionHand.MAIN_HAND);
        }
    }

    @Unique
    protected <U extends IUpgradeWrapper> List<U> rsi$getUpgradesOfType(Class<U> upgradeClass) {
        return this.storageWrapper.getUpgradeHandler().getWrappersThatImplement(upgradeClass)
                .stream().filter(IUpgradeWrapper::isEnabled).collect(Collectors.toList());
    }
}
