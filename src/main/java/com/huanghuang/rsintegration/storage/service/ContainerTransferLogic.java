package com.huanghuang.rsintegration.storage.service;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendRuntime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.CommitResult;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Consumption;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Context;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Processor;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.feature.containertransfer.ContainerTransferProcessing;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageBackend;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.storage.transfer.InsertedStackDelta;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.storage.transfer.TrackedNetworkInsertion;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.registries.ForgeRegistries;
import net.p3pp3rf1y.sophisticatedbackpacks.api.CapabilityBackpackWrapper;
import net.p3pp3rf1y.sophisticatedbackpacks.api.IItemHandlerInteractionUpgrade;
import net.p3pp3rf1y.sophisticatedbackpacks.upgrades.deposit.DepositUpgradeWrapper;
import net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class ContainerTransferLogic {

    private static final ContainerTransferProcessing PROCESSING =
            new ContainerTransferProcessing(ItemStackUtils::sameSerializedIdentity);
    private static final String TETRA_WORKBENCH_MENU =
            "se.mickelus.tetra.blocks.workbench.WorkbenchContainer";
    private static final String TETRA_FORGED_CONTAINER_MENU =
            "se.mickelus.tetra.blocks.forged.container.ForgedContainerMenu";
    private static final String DISK_DRIVE_MENU =
            "com.refinedmods.refinedstorage.container.DiskDriveContainerMenu";
    private static final String RESONANCE_BACKPACK_MENU =
            "com.huanghuang.rsintegration.feature.resonance.backpack.ResonanceBackpackContainer";
    private static final String BD_STORAGE_MENU_PREFIX =
            "com.wintercogs.beyonddimensions.common.menu.Dimensions";
    private static final String DELIGHT_O_FLIGHT_COOK_BOOK_MENU =
            "com.cloudmeow.delightoflight.gui.CookBookMenu";
    /** Better Beyond Dimensions 可向普通菜单添加虚拟网络槽，槽内只有展示数据。 */
    private static final String BBD_NETWORK_SLOT =
            "net.xuwu.betterbeyonddimensions.common.NetworkStorageSlot";
    private static final String STORAGE_UPGRADE_SLOT =
            "net.p3pp3rf1y.sophisticatedcore.common.gui.StorageContainerMenuBase$StorageUpgradeSlot";
    private static final String BACKPACK_UPGRADE_SLOT =
            "net.p3pp3rf1y.sophisticatedbackpacks.common.gui.BackpackContainer$BackpackUpgradeSlot";
    private static final String RS_BLOCK_POS_TAG = "RSBlockPos";
    private static final String RS_BLOCK_DIMENSION_TAG = "RSBlockDimension";
    private static final int PLAYER_MAIN_INVENTORY_SLOTS = 36;

    private ContainerTransferLogic() {}

    public static void transferAll(
            ServerPlayer player, AbstractContainerMenu menu, Target target, Set<Modifier> modifiers) {
        if (!menu.stillValid(player) || isEnderChestMenu(menu)) return;
        String menuClassName = menu.getClass().getName();
        // BD 手持物品的配置槽和菜品配方书的材料槽只保存模板，不能作为库存转移。
        if (isBeyondDimensionsVirtualMenu(menuClassName)
                || DELIGHT_O_FLIGHT_COOK_BOOK_MENU.equals(menuClassName)) {
            RsiChatNotifier.sendInfo(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.nothing");
            return;
        }
        switch (target) {
            case SOPHISTICATED_BACKPACK -> transferToBackpack(player, menu, modifiers);
            case REFINED_STORAGE -> transferToRS(player, menu, modifiers);
            case BEYOND_DIMENSIONS -> transferToBeyondDimensions(player, menu, modifiers);
        }
    }

    private static void transferToBeyondDimensions(ServerPlayer player, AbstractContainerMenu menu,
                                                   Set<Modifier> modifiers) {
        if (isBeyondDimensionsSelfStorageMenu(menu.getClass().getName())) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.self_network_blocked");
            return;
        }
        StorageSession session = StorageBackendRuntime.global().registry()
                .resolveDefaultSessionsForPlayer(player).stream()
                .filter(s -> StorageBackendDescriptors.BEYOND_DIMENSIONS.backendId().equals(s.reference().backendId()))
                .findFirst().orElse(null);
        if (session == null || !session.hasPermission(player, StoragePermission.INSERT)) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.no_network");
            return;
        }
        transferSlots(player, menu, Target.BEYOND_DIMENSIONS, modifiers,
                stack -> !isBoundToBeyondDimensionsNetwork(stack, session),
                () -> session.hasPermission(player, StoragePermission.INSERT),
                input -> session.insert(player, input, false).remainder());
    }

    private static void transferToRS(ServerPlayer player, AbstractContainerMenu menu, Set<Modifier> modifiers) {
        if (!ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.no_network");
            return;
        }
        if (isSelfNetworkStorageMenu(menu.getClass().getName())) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.self_network_blocked");
            return;
        }

        INetwork network = RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        if (network == null) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.no_network");
            return;
        }

        // 从背包存入网络时，保留被存放升级过滤器拒绝的物品。
        List<DepositUpgradeWrapper> depositUpgrades = new ArrayList<>();
        if (isBackpackMenu(menu)) {
            IStorageWrapper wrapper = findBackpackWrapper(player);
            if (wrapper != null) {
                List<IItemHandlerInteractionUpgrade> wrappers =
                        wrapper.getUpgradeHandler().getWrappersThatImplement(
                                IItemHandlerInteractionUpgrade.class);
                for (IItemHandlerInteractionUpgrade upg : wrappers) {
                    if (upg instanceof DepositUpgradeWrapper deposit) depositUpgrades.add(deposit);
                }
            }
        }

        transferSlots(player, menu, Target.REFINED_STORAGE, modifiers,
                stack -> canTransferToRS(stack, depositUpgrades),
                () -> canInsertIntoRS(network, player),
                input -> Optional.of(TrackedNetworkInsertion.insert(network, player, input)));
    }

    private static boolean canInsertIntoRS(INetwork network, ServerPlayer player) {
        try {
            StorageSession session = new RefinedStorageBackend().openSession(network);
            return session.hasPermission(player, StoragePermission.INSERT)
                    && RSIntegrationNetwork.hasCurrentNetworkAccess(player, session.reference());
        } catch (RuntimeException | LinkageError e) {
            RsiCore.LOGGER.warn("Could not open RS session for container transfer", e);
            return false;
        }
    }

    private static boolean canTransferToRS(ItemStack stack, List<DepositUpgradeWrapper> upgrades) {
        if (isBoundNetworkUpgrade(stack)) return false;
        for (DepositUpgradeWrapper upgrade : upgrades) {
            if (!upgrade.getFilterLogic().matchesFilter(stack)) return false;
        }
        return true;
    }

    private static void transferToBackpack(ServerPlayer player, AbstractContainerMenu menu, Set<Modifier> modifiers) {
        if (isBackpackMenu(menu)) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.backpack_self");
            return;
        }

        IItemHandler backpackHandler = findBackpack(player);
        if (backpackHandler == null) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.no_backpack");
            return;
        }

        transferSlots(player, menu, Target.SOPHISTICATED_BACKPACK, modifiers, stack -> true,
                () -> findBackpack(player) == backpackHandler, input -> {
                    ItemStack remaining = input;
                    for (int i = 0; i < backpackHandler.getSlots() && !remaining.isEmpty(); i++) {
                        remaining = backpackHandler.insertItem(i, remaining, false);
                    }
                    return Optional.of(remaining);
                });
    }

    private static void transferSlots(ServerPlayer player, AbstractContainerMenu menu, Target target,
                                      Set<Modifier> modifiers, Predicate<ItemStack> acceptsSource, BooleanSupplier canInsert,
                                      Function<ItemStack, Optional<ItemStack>> insert) {
        var processors = RSIContainerTransferProcessors.snapshot();
        var inventory = player.getInventory();
        boolean backpack = target == Target.SOPHISTICATED_BACKPACK;
        Context context = new Context(player, target, modifiers);
        boolean hasCrafting = hasCraftingContainer(menu);
        long totalInserted = 0;
        long totalConsumed = 0;
        int insertedStacks = 0;
        String failure = null;
        for (int slotIndex = 0; slotIndex < menu.slots.size() && player.containerMenu == menu; slotIndex++) {
            Slot slot = menu.slots.get(slotIndex);
            if (!isTransferableSourceSlot(player, menu, slotIndex, slot, hasCrafting)) continue;
            ItemStack stack = slot.getItem();
            if (stack.isEmpty() || !acceptsSource.test(stack)) continue;
            ItemStack input = stack.copy();
            if (!processors.isEmpty()) {
                var plan = prepare(processors, context, input, slotIndex);
                if (player.containerMenu != menu || !menu.stillValid(player)) break;
                if (!stillTransferable(player, menu, slotIndex, slot, hasCrafting, input, input.getCount())) continue;
                if (plan != null && !canInsert.getAsBoolean()) {
                    if (target != Target.REFINED_STORAGE) {
                        failure = backpack ? "rsi.transfer.no_backpack" : "rsi.transfer.no_network";
                        break;
                    }
                    // 回退到原网络，由普通存入流程校验权限。
                    plan = null;
                }
                if (plan != null) {
                    ItemStack detached = PROCESSING.detach(slot, input, plan.count(), inventory::placeItemBackInInventory);
                    if (detached.isEmpty()) continue;
                    CommitResult result = plan.commit(detached, slotIndex);
                    if (result == CommitResult.INDETERMINATE) {
                        failure = "rsi.transfer.indeterminate";
                        break;
                    }
                    int remainingCount = input.getCount();
                    if (result == CommitResult.DECLINED) {
                        if (player.containerMenu != menu || !menu.stillValid(player)) {
                            inventory.placeItemBackInInventory(detached);
                            break;
                        }
                        if (!PROCESSING.restore(
                                slot, input, detached, inventory::placeItemBackInInventory)) continue;
                    } else {
                        totalConsumed += plan.count();
                        remainingCount -= plan.count();
                    }
                    if (remainingCount == 0) continue;
                    if (player.containerMenu != menu || !menu.stillValid(player)) break;
                    if (!stillTransferable(player, menu, slotIndex, slot, hasCrafting, input, remainingCount)) continue;
                    input = slot.getItem().copy();
                }
            }

            int inserted = target == Target.BEYOND_DIMENSIONS
                    ? PROCESSING.transfer(slot, input, insert, inventory::placeItemBackInInventory, detached -> {
                        UUID attempt = MaterialTransferAuditLedger.get(player.server).recordUnknownStack(
                                UUID.randomUUID(), player.getUUID(), detached, "container_bd_insert_unknown");
                        RsiCore.LOGGER.error("[RSI-Transfer] 容器转存结果不明，已登记对账 {}", attempt);
                    })
                    : insertFromSlot(player, slot, input, insert, backpack);
            if (inserted < 0) {
                failure = "rsi.transfer.indeterminate";
                break;
            }
            if (inserted > 0) {
                if (target == Target.BEYOND_DIMENSIONS) {
                    InsertedStackDelta.report(player, input, input.copyWithCount(input.getCount() - inserted));
                }
                totalInserted += inserted;
                insertedStacks++;
            }
        }

        menu.broadcastChanges();
        if (totalConsumed > 0) {
            RsiChatNotifier.sendSuccess(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.transfer.processed", totalConsumed, totalInserted);
        } else if (insertedStacks > 0) {
            String key = backpack ? "rsi.transfer.backpack_success" : "rsi.transfer.success";
            RsiChatNotifier.sendSuccess(player, RsiChatNotifier.Channel.STORAGE, key, totalInserted, insertedStacks);
        } else if (failure == null) {
            RsiChatNotifier.sendInfo(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.nothing");
        }
        if (failure != null) RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, failure);
    }

    private static boolean stillTransferable(ServerPlayer player, AbstractContainerMenu menu, int slotIndex,
                                             Slot slot, boolean hasCrafting, ItemStack offered, int expectedCount) {
        return slotIndex < menu.slots.size() && menu.slots.get(slotIndex) == slot
                && isTransferableSourceSlot(player, menu, slotIndex, slot, hasCrafting)
                && PROCESSING.matches(slot.getItem(), offered, expectedCount);
    }

    private static int insertFromSlot(ServerPlayer player, Slot slot, ItemStack input,
                                      Function<ItemStack, Optional<ItemStack>> insert, boolean backpack) {
        // 背包可能和源槽共用同一库存，先腾出源槽再尝试存入。
        if (backpack) slot.set(ItemStack.EMPTY);
        ItemStack remaining = insert.apply(input).orElseThrow();
        InsertedStackDelta.report(player, input, remaining);
        int inserted = input.getCount() - remaining.getCount();
        if (backpack) {
            ItemStack rejected = inserted > 0 ? remaining : input;
            if (!rejected.isEmpty()) PROCESSING.restore(
                    slot, rejected, rejected, player.getInventory()::placeItemBackInInventory);
        } else if (inserted > 0) {
            slot.set(remaining);
        }
        return inserted;
    }

    private static Plan prepare(List<Map.Entry<ResourceLocation, Processor>> processors, Context context,
                                ItemStack offered, int slotIndex) {
        for (var entry : processors) {
            try {
                var candidate = entry.getValue().prepare(context, offered.copy());
                if (candidate.isEmpty()) continue;
                Consumption consumption = candidate.get();
                int count = consumption.count();
                if (count > 0 && count <= offered.getCount()) return new Plan(entry.getKey(), count, consumption);
                RsiCore.LOGGER.warn("转移处理器 {} 在槽位 {} 提交的数量 {} 超出可用量 {}",
                        entry.getKey(), slotIndex, count, offered.getCount());
            } catch (Exception | LinkageError | AssertionError e) {
                RsiCore.LOGGER.warn("转移处理器 {} 在槽位 {} 准备失败", entry.getKey(), slotIndex, e);
            }
        }
        return null;
    }

    private record Plan(ResourceLocation id, int count, Consumption consumption) {
        CommitResult commit(ItemStack detached, int slotIndex) {
            try {
                CommitResult result = consumption.commit(detached.copy());
                if (result == CommitResult.CONSUMED || result == CommitResult.DECLINED) return result;
                RsiCore.LOGGER.error("转移处理器 {} 的槽位 {} 结算结果不明，已取出 {} 个",
                        id, slotIndex, count);
            } catch (Exception | LinkageError | AssertionError e) {
                RsiCore.LOGGER.error("转移处理器 {} 的槽位 {} 结算失败，已取出 {} 个",
                        id, slotIndex, count, e);
            }
            return CommitResult.INDETERMINATE;
        }
    }

    private static IItemHandler findBackpack(ServerPlayer player) {
        return backpackWrappers(player).map(IStorageWrapper::getInventoryForUpgradeProcessing)
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    private static IStorageWrapper findBackpackWrapper(ServerPlayer player) {
        return backpackWrappers(player).findFirst().orElse(null);
    }

    private static Stream<IStorageWrapper> backpackWrappers(ServerPlayer player) {
        if (!ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return Stream.empty();
        var inventory = player.getInventory();
        // 背包目标按饰品、护甲、副手、主背包顺序选择。
        return Stream.of(CuriosAccess.stacks(player), inventory.armor, inventory.offhand, inventory.items)
                .flatMap(List::stream).map(ContainerTransferLogic::getBackpackWrapper).filter(Objects::nonNull);
    }

    private static IStorageWrapper getBackpackWrapper(ItemStack stack) {
        if (stack.isEmpty()) return null;
        return stack.getCapability(CapabilityBackpackWrapper.getCapabilityInstance())
                .resolve().orElse(null);
    }

    private static boolean isBackpackMenu(AbstractContainerMenu menu) {
        String name = menu.getClass().getName();
        return name.contains(ModIds.SOPHISTICATED_BACKPACKS) || name.contains("sophisticated");
    }

    private static boolean isPlayerInventorySlot(ServerPlayer player, AbstractContainerMenu menu,
                                                 int slotIndex, Slot slot) {
        if (slot.container == player.getInventory()) return true;

        // Tetra 包装了玩家物品栏，按菜单末尾的 36 个槽识别。
        return isTetraWrappedPlayerSlot(menu.getClass().getName(), slotIndex, menu.slots.size());
    }

    public static boolean isTetraWorkbenchPlayerSlot(String menuClassName, int slotIndex, int slotCount) {
        return isTetraWrappedPlayerSlot(menuClassName, slotIndex, slotCount);
    }

    public static boolean isTetraWrappedPlayerSlot(String menuClassName, int slotIndex, int slotCount) {
        return (TETRA_WORKBENCH_MENU.equals(menuClassName)
                || TETRA_FORGED_CONTAINER_MENU.equals(menuClassName))
                && slotCount >= PLAYER_MAIN_INVENTORY_SLOTS
                && slotIndex >= slotCount - PLAYER_MAIN_INVENTORY_SLOTS;
    }

    private static boolean isTransferableSourceSlot(ServerPlayer player, AbstractContainerMenu menu,
                                                     int slotIndex, Slot slot, boolean hasCrafting) {
        if (slot == null || !slot.isActive() || !slot.mayPickup(player)) return false;
        if (isVirtualSlot(slot) || isUpgradeSlot(slot)) return false;
        if (isPlayerInventorySlot(player, menu, slotIndex, slot)) return false;
        if (hasCrafting && isResultSlot(slot)) return false;
        if (isFurnaceLikeMenu(menu.getClass().getName()) && !isResultSlot(slot)) return false;
        return !(slot.container instanceof CraftingContainer);
    }

    public static boolean isEnderChestMenu(AbstractContainerMenu menu) {
        if (menu == null) return false;
        for (Slot slot : menu.slots) {
            if (slot != null && slot.container instanceof PlayerEnderChestContainer) return true;
        }
        return false;
    }

    public static boolean isFurnaceLikeMenu(String menuClassName) {
        String name = simpleClassName(menuClassName);
        return name.contains("furnace") || name.contains("smoker")
                || name.contains("smelter") || name.contains("kiln");
    }

    public static boolean isSelfNetworkStorageMenu(String menuClassName) {
        return DISK_DRIVE_MENU.equals(menuClassName)
                || RESONANCE_BACKPACK_MENU.equals(menuClassName);
    }

    public static boolean isBeyondDimensionsSelfStorageMenu(String menuClassName) {
        return menuClassName != null && menuClassName.startsWith(BD_STORAGE_MENU_PREFIX)
                && (menuClassName.endsWith("DimensionsNetMenu")
                || menuClassName.endsWith("DimensionsNetTerminalMenu")
                || menuClassName.endsWith("DimensionsCraftMenu")
                || menuClassName.endsWith("DimensionsCraftMenuTerminal"));
    }

    public static boolean isBeyondDimensionsVirtualMenu(String menuClassName) {
        if (menuClassName == null
                || !menuClassName.startsWith("com.wintercogs.beyonddimensions.common.menu.")) {
            return false;
        }
        // 网络库存菜单由目标对应的自存检查处理。
        return !menuClassName.endsWith("DimensionsNetMenu")
                && !menuClassName.endsWith("DimensionsNetTerminalMenu")
                && !menuClassName.endsWith("DimensionsCraftMenu")
                && !menuClassName.endsWith("DimensionsCraftMenuTerminal");
    }

    /** 识别 BBD 虚拟网络槽，避免链接可选模组。 */
    public static boolean isBetterBeyondDimensionsNetworkSlot(Slot slot) {
        if (slot == null) return false;
        Class<?> type = slot.getClass();
        while (type != null && type != Object.class) {
            if (isBetterBeyondDimensionsNetworkSlotClass(type.getName())) return true;
            type = type.getSuperclass();
        }
        return false;
    }

    public static boolean isBetterBeyondDimensionsNetworkSlotClass(String className) {
        return BBD_NETWORK_SLOT.equals(className);
    }

    /** 过滤器和展示槽不持有实物；按类型名识别可选模组的已知标记。 */
    private static boolean isVirtualSlot(Slot slot) {
        if (isBetterBeyondDimensionsNetworkSlot(slot)) return true;
        if (hasVirtualSlotType(slot.getClass())) return true;
        return slot.container != null && hasVirtualBackingType(slot.container.getClass());
    }

    private static boolean hasVirtualSlotType(Class<?> type) {
        while (type != null && type != Object.class) {
            if (isVirtualSlotClass(type.getName())) return true;
            for (Class<?> marker : type.getInterfaces()) {
                if (isVirtualSlotClass(marker.getName())) return true;
            }
            type = type.getSuperclass();
        }
        return false;
    }

    private static boolean hasVirtualBackingType(Class<?> type) {
        while (type != null && type != Object.class) {
            if (isVirtualBackingClass(type.getName())) return true;
            type = type.getSuperclass();
        }
        return false;
    }

    public static boolean isVirtualSlotClass(String className) {
        String name = simpleClassName(className);
        return name.contains("fakeslot") || name.contains("slotfake")
                || name.contains("ghostslot") || name.contains("slotghost")
                || name.contains("phantomslot") || name.contains("slotphantom")
                || name.contains("dummyslot") || name.contains("slotdummy")
                || name.contains("filterslot") || name.contains("slotfilter")
                || name.contains("templateslot") || name.contains("slottemplate")
                || name.contains("previewslot") || name.contains("slotpreview");
    }

    public static boolean isVirtualBackingClass(String className) {
        String name = simpleClassName(className);
        boolean backingType = name.contains("inventory") || name.contains("container")
                || name.contains("handler");
        return backingType && (name.contains("fake") || name.contains("ghost")
                || name.contains("phantom") || name.contains("dummy"));
    }

    private static String simpleClassName(String className) {
        if (className == null) return "";
        int separator = Math.max(className.lastIndexOf('.'), className.lastIndexOf('$'));
        return className.substring(separator + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isBoundToBeyondDimensionsNetwork(ItemStack stack,
                                                             StorageSession session) {
        if (stack.isEmpty() || session == null
                || !StorageBackendDescriptors.BEYOND_DIMENSIONS.backendId().equals(session.reference().backendId())) {
            return false;
        }
        var networkId = StorageRestockSupport.beyondDimensionsBoundNetworkId(stack);
        return networkId.isPresent()
                && Integer.toString(networkId.getAsInt()).equals(session.reference().networkId());
    }

    private static boolean isUpgradeSlot(Slot slot) {
        Class<?> type = slot.getClass();
        while (type != null && type != Object.class) {
            if (isUpgradeSlotClass(type.getName())) return true;
            type = type.getSuperclass();
        }
        return false;
    }

    public static boolean isUpgradeSlotClass(String slotClassName) {
        return STORAGE_UPGRADE_SLOT.equals(slotClassName)
                || BACKPACK_UPGRADE_SLOT.equals(slotClassName)
                || slotClassName.endsWith("$StorageUpgradeSlot")
                || slotClassName.endsWith("$BackpackUpgradeSlot");
    }

    private static boolean isBoundNetworkUpgrade(ItemStack stack) {
        var itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
        var tag = stack.getTag();
        return itemId != null && tag != null
                && isProtectedBoundNetworkUpgrade(
                        itemId.toString(),
                        tag.contains(RS_BLOCK_POS_TAG),
                        tag.contains(RS_BLOCK_DIMENSION_TAG));
    }

    public static boolean isProtectedBoundNetworkUpgrade(String itemId,
                                                   boolean hasBlockPos,
                                                   boolean hasDimension) {
        if (!hasBlockPos || !hasDimension) return false;
        return itemId.equals("rs_integration:rs_magnet_upgrade")
                || itemId.equals("rs_integration:rs_pickup_upgrade")
                || itemId.equals("rs_integration:rs_refill_upgrade")
                || itemId.equals("rs_integration:rs_feeding_upgrade");
    }

    // 合成菜单的预览产物无法直接取走，否则会绕过材料扣除。
    private static boolean isResultSlot(Slot slot) {
        if (slot instanceof ResultSlot) return true;
        Class<?> clazz = slot.getClass();
        do {
            String name = clazz.getSimpleName().toLowerCase();
            if (name.contains("result") || name.contains("output") || name.contains("craftresult"))
                return true;
            clazz = clazz.getSuperclass();
        } while (clazz != null && clazz != Object.class);
        return false;
    }

    private static boolean hasCraftingContainer(AbstractContainerMenu menu) {
        for (Slot slot : menu.slots) {
            if (slot.container instanceof CraftingContainer) return true;
        }
        return false;
    }

}
