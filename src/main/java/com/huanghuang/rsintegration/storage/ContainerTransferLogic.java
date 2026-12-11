package com.huanghuang.rsintegration.storage;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.CommitResult;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Context;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.util.InsertedStackDelta;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.TrackedNetworkInsertion;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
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
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

public final class ContainerTransferLogic {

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
    /**
     * Better Beyond Dimensions injects these network-backed display slots into
     * otherwise ordinary menus (chests, backpacks, machines). They render a
     * copy of network contents, so treating them as source inventory slots
     * would insert the display stack into the destination without removing a
     * real container item.
     */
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

    // 0 = RS Network, 1 = Backpack, 2 = Beyond Dimensions
    public static void transferAll(
            ServerPlayer player, AbstractContainerMenu menu, byte mode) {
        transferAll(player, menu, mode, Set.of());
    }

    public static void transferAll(
            ServerPlayer player, AbstractContainerMenu menu, byte mode, Set<Modifier> modifiers) {
        if (isEnderChestMenu(menu)) return;
        String menuClassName = menu.getClass().getName();
        // BD 手持物品的配置槽和菜品配方书的材料槽只保存模板，不能作为库存转移。
        if (isBeyondDimensionsVirtualMenu(menuClassName)
                || DELIGHT_O_FLIGHT_COOK_BOOK_MENU.equals(menuClassName)) {
            RsiChatNotifier.sendInfo(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.nothing");
            return;
        }
        if (mode == 1) {
            transferToBackpack(player, menu, modifiers);
        } else if (mode == 0) {
            transferToRS(player, menu, modifiers);
        } else if (mode == 2) {
            transferToBeyondDimensions(player, menu, modifiers);
        }
    }

    private static void transferToBeyondDimensions(ServerPlayer player, AbstractContainerMenu menu,
                                                   Set<Modifier> modifiers) {
        if (isBeyondDimensionsSelfStorageMenu(menu.getClass().getName())) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.self_network_blocked");
            return;
        }
        StorageSession session = RSIntegrationMod.STORAGE_BACKENDS.registry()
                .resolveDefaultSessionsForPlayer(player).stream()
                .filter(s -> "beyonddimensions".equals(s.reference().backendId().value()))
                .findFirst().orElse(null);
        if (session == null || !session.hasPermission(player, StoragePermission.INSERT)) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE, "rsi.transfer.no_network");
            return;
        }
        transferSlots(player, menu, Target.BEYOND_DIMENSIONS, modifiers,
                stack -> !isBoundToBeyondDimensionsNetwork(stack, session),
                () -> session.hasPermission(player, StoragePermission.INSERT),
                input -> session.insert(player, input, false).remainder().orElse(input));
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

        // When the open menu is a backpack, respect the deposit upgrade's
        // filter so blacklisted items stay in the backpack.
        List<DepositUpgradeWrapper> depositUpgrades = new ArrayList<>();
        if (isBackpackMenu(menu)) {
            IStorageWrapper wrapper = findBackpackWrapper(player);
            if (wrapper != null) {
                List<IItemHandlerInteractionUpgrade> wrappers =
                        wrapper.getUpgradeHandler().getWrappersThatImplement(
                                IItemHandlerInteractionUpgrade.class);
                for (IItemHandlerInteractionUpgrade upg : wrappers) {
                    if (upg instanceof DepositUpgradeWrapper)
                        depositUpgrades.add((DepositUpgradeWrapper) upg);
                }
            }
        }

        transferSlots(player, menu, Target.REFINED_STORAGE, modifiers,
                stack -> canTransferToRS(stack, depositUpgrades),
                () -> canInsertIntoRS(network, player),
                input -> TrackedNetworkInsertion.insert(network, player, input));
    }

    private static boolean canInsertIntoRS(INetwork network, ServerPlayer player) {
        try {
            StorageSession session = CraftStorageEndpoints.fromResolvedNetwork(network).session();
            return session.hasPermission(player, StoragePermission.INSERT)
                    && RSIntegrationNetwork.hasCurrentNetworkAccess(player, session.reference());
        } catch (RuntimeException | LinkageError e) {
            RSIntegrationMod.LOGGER.warn("Could not open RS session for container transfer", e);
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
                    return remaining;
                });
    }

    private static void transferSlots(ServerPlayer player, AbstractContainerMenu menu, Target target,
                                      Set<Modifier> modifiers, Predicate<ItemStack> acceptsSource, BooleanSupplier canInsert,
                                      UnaryOperator<ItemStack> insert) {
        var processors = ContainerTransferProcessing.processors();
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
                var plan = ContainerTransferProcessing.prepare(processors, context, input, slotIndex);
                if (player.containerMenu != menu || !menu.stillValid(player)) break;
                if (!stillTransferable(player, menu, slotIndex, slot, hasCrafting, input, input.getCount())) continue;
                if (plan != null && !canInsert.getAsBoolean()) {
                    if (target != Target.REFINED_STORAGE) {
                        failure = backpack ? "rsi.transfer.no_backpack" : "rsi.transfer.no_network";
                        break;
                    }
                    // Ordinary RS insertion checks storage permission on the originally selected network.
                    plan = null;
                }
                if (plan != null) {
                    ItemStack detached = plan.detach(player, slot, slotIndex, input);
                    if (detached.isEmpty()) continue;
                    CommitResult result = plan.commit(detached, slotIndex);
                    if (result == CommitResult.INDETERMINATE) {
                        failure = "rsi.transfer.indeterminate";
                        break;
                    }
                    int remainingCount = input.getCount();
                    if (result == CommitResult.DECLINED) {
                        ContainerTransferProcessing.restore(player, slot, detached);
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

            int inserted = insertFromSlot(player, slot, input, insert, backpack);
            if (inserted > 0) {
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
                && ContainerTransferProcessing.matches(slot.getItem(), offered, expectedCount);
    }

    private static int insertFromSlot(ServerPlayer player, Slot slot, ItemStack input,
                                      UnaryOperator<ItemStack> insert, boolean backpack) {
        // Backpacks may alias the source. Free the source slot before inserting, as in native transfer.
        if (backpack) slot.set(ItemStack.EMPTY);
        ItemStack remaining = insert.apply(input);
        InsertedStackDelta.report(player, input, remaining);
        int inserted = input.getCount() - remaining.getCount();
        if (backpack) {
            ItemStack rejected = inserted > 0 ? remaining : input;
            if (!rejected.isEmpty()) ContainerTransferProcessing.restore(player, slot, rejected);
        } else if (inserted > 0) {
            slot.set(remaining);
        }
        return inserted;
    }

    private static IItemHandler findBackpack(ServerPlayer player) {
        if (!ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return null;

        // Priority 1: Curios slots (reflective — Curios is optional)
        if (ModList.get().isLoaded(ModIds.CURIOS)) {
            IItemHandler bh = findBackpackInCurios(player);
            if (bh != null) return bh;
        }

        IItemHandler bh;
        // Priority 2: Armor slots
        for (ItemStack armor : player.getInventory().armor) {
            bh = getBackpackHandler(armor);
            if (bh != null) return bh;
        }

        // Priority 3: Offhand
        bh = getBackpackHandler(player.getOffhandItem());
        if (bh != null) return bh;

        // Priority 4: Main inventory (hotbar first, then rest)
        var inv = player.getInventory();
        for (int i = 0; i < 9; i++) {
            bh = getBackpackHandler(inv.getItem(i));
            if (bh != null) return bh;
        }
        for (int i = 9; i < inv.getContainerSize(); i++) {
            bh = getBackpackHandler(inv.getItem(i));
            if (bh != null) return bh;
        }

        return null;
    }

    /**
     * Use reflection to scan ALL Curios slots for a backpack.
     * Curios is an optional dependency — this must not link directly.
     */
    private static IItemHandler findBackpackInCurios(ServerPlayer player) {
        if (!ModList.get().isLoaded(ModIds.CURIOS)) return null;
        try {
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            // getCuriosInventory takes LivingEntity (not Player — exact match required by reflection)
            Object result = curiosApiClass.getMethod("getCuriosInventory", LivingEntity.class)
                    .invoke(null, player);
            if (result == null) return null;

            // Curios API returns LazyOptional; resolve() -> Optional<ICuriosItemHandler>
            Object handler;
            try {
                Object opt = result.getClass().getMethod("resolve").invoke(result);
                if (opt instanceof Optional<?> o) {
                    handler = o.orElse(null);
                } else {
                    return null;
                }
            } catch (NoSuchMethodException e) {
                return null;
            }
            if (handler == null) return null;
            // handler.getCurios() -> Map<String, ICurioStacksHandler>
            Object curios = handler.getClass().getMethod("getCurios").invoke(handler);
            @SuppressWarnings("unchecked")
            Map<String, ?> curiosMap = (Map<String, ?>) curios;
            // Scan every curio slot type (back, belt, charm, necklace, ring, head, etc.)
            for (var entry : curiosMap.values()) {
                Object stacks = entry.getClass().getMethod("getStacks").invoke(entry);
                if (stacks instanceof IItemHandler itemHandler) {
                    for (int s = 0; s < itemHandler.getSlots(); s++) {
                        IItemHandler bh = getBackpackHandler(itemHandler.getStackInSlot(s));
                        if (bh != null) return bh;
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI] Curios backpack scan failed", e);
        }
        return null;
    }

    // ── backpack wrapper (for accessing upgrade handlers) ────────────

    private static IStorageWrapper findBackpackWrapper(ServerPlayer player) {
        if (!ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return null;
        IStorageWrapper w = findBackpackWrapperInCurios(player);
        if (w != null) return w;
        for (ItemStack armor : player.getInventory().armor) {
            w = getBackpackWrapper(armor);
            if (w != null) return w;
        }
        w = getBackpackWrapper(player.getOffhandItem());
        if (w != null) return w;
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            w = getBackpackWrapper(inv.getItem(i));
            if (w != null) return w;
        }
        return null;
    }

    private static IStorageWrapper getBackpackWrapper(ItemStack stack) {
        if (stack.isEmpty()) return null;
        return stack.getCapability(CapabilityBackpackWrapper.getCapabilityInstance())
                .resolve().orElse(null);
    }

    private static IStorageWrapper findBackpackWrapperInCurios(ServerPlayer player) {
        if (!ModList.get().isLoaded(ModIds.CURIOS)) return null;
        try {
            Class<?> curiosApiClass = Class.forName("top.theillusivec4.curios.api.CuriosApi");
            Object result = curiosApiClass.getMethod("getCuriosInventory",
                    LivingEntity.class).invoke(null, player);
            if (result == null) return null;
            Object handler;
            try {
                Object opt = result.getClass().getMethod("resolve").invoke(result);
                if (opt instanceof Optional<?> o) {
                    handler = o.orElse(null);
                } else {
                    return null;
                }
            } catch (NoSuchMethodException e) {
                return null;
            }
            if (handler == null) return null;
            Object curios = handler.getClass().getMethod("getCurios").invoke(handler);
            @SuppressWarnings("unchecked")
            Map<String, ?> curiosMap = (Map<String, ?>) curios;
            for (var entry : curiosMap.values()) {
                Object stacks = entry.getClass().getMethod("getStacks").invoke(entry);
                if (stacks instanceof IItemHandler itemHandler) {
                    for (int s = 0; s < itemHandler.getSlots(); s++) {
                        IStorageWrapper w = getBackpackWrapper(itemHandler.getStackInSlot(s));
                        if (w != null) return w;
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RSI] Curios backpack wrapper scan failed", e);
        }
        return null;
    }

    // Returns true when the open menu is a sophisticated-backpacks container,
    // meaning the player is looking at the inside of a backpack.
    private static boolean isBackpackMenu(AbstractContainerMenu menu) {
        String name = menu.getClass().getName();
        return name.contains(ModIds.SOPHISTICATED_BACKPACKS) || name.contains("sophisticated");
    }

    private static boolean isPlayerInventorySlot(ServerPlayer player, AbstractContainerMenu menu,
                                                 int slotIndex, Slot slot) {
        if (slot.container == player.getInventory()) return true;

        // Tetra wraps the player's inventory in InvWrapper, so container identity cannot
        // distinguish it from workbench storage. WorkbenchContainer always appends the
        // 27 main-inventory and 9 hotbar slots after its own slots.
        return isTetraWrappedPlayerSlot(menu.getClass().getName(), slotIndex, menu.slots.size());
    }

    static boolean isTetraWorkbenchPlayerSlot(String menuClassName, int slotIndex, int slotCount) {
        return isTetraWrappedPlayerSlot(menuClassName, slotIndex, slotCount);
    }

    static boolean isTetraWrappedPlayerSlot(String menuClassName, int slotIndex, int slotCount) {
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
            if (slot != null && slot.container != null
                    && "net.minecraft.world.inventory.PlayerEnderChestContainer".equals(
                    slot.container.getClass().getName())) return true;
        }
        return false;
    }

    static boolean isFurnaceLikeMenu(String menuClassName) {
        String name = simpleClassName(menuClassName);
        return name.contains("furnace") || name.contains("smoker")
                || name.contains("smelter") || name.contains("kiln");
    }

    static boolean isSelfNetworkStorageMenu(String menuClassName) {
        return DISK_DRIVE_MENU.equals(menuClassName)
                || RESONANCE_BACKPACK_MENU.equals(menuClassName);
    }

    static boolean isBeyondDimensionsSelfStorageMenu(String menuClassName) {
        return menuClassName != null && menuClassName.startsWith(BD_STORAGE_MENU_PREFIX)
                && (menuClassName.endsWith("DimensionsNetMenu")
                || menuClassName.endsWith("DimensionsCraftMenu")
                || menuClassName.endsWith("DimensionsCraftMenuTerminal"));
    }

    static boolean isBeyondDimensionsVirtualMenu(String menuClassName) {
        if (menuClassName == null
                || !menuClassName.startsWith("com.wintercogs.beyonddimensions.common.menu.")) {
            return false;
        }
        // Actual network storage screens are handled by the existing
        // destination-specific self-storage guard.
        return !menuClassName.endsWith("DimensionsNetMenu")
                && !menuClassName.endsWith("DimensionsCraftMenu")
                && !menuClassName.endsWith("DimensionsCraftMenuTerminal");
    }

    /** Identifies BBD's virtual network slot without linking the optional jar. */
    static boolean isBetterBeyondDimensionsNetworkSlot(Slot slot) {
        if (slot == null) return false;
        Class<?> type = slot.getClass();
        while (type != null && type != Object.class) {
            if (isBetterBeyondDimensionsNetworkSlotClass(type.getName())) return true;
            type = type.getSuperclass();
        }
        return false;
    }

    static boolean isBetterBeyondDimensionsNetworkSlotClass(String className) {
        return BBD_NETWORK_SLOT.equals(className);
    }

    /**
     * Fake filter/display slots contain representative stacks rather than owned items.
     * Treat unfamiliar slot implementations conservatively so pressing F cannot copy a
     * displayed stack into a storage backend. Known marker interfaces are detected by
     * name to avoid hard links to every optional menu mod.
     */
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

    static boolean isVirtualSlotClass(String className) {
        String name = simpleClassName(className);
        return name.contains("fakeslot") || name.contains("slotfake")
                || name.contains("ghostslot") || name.contains("slotghost")
                || name.contains("phantomslot") || name.contains("slotphantom")
                || name.contains("dummyslot") || name.contains("slotdummy")
                || name.contains("filterslot") || name.contains("slotfilter")
                || name.contains("templateslot") || name.contains("slottemplate")
                || name.contains("previewslot") || name.contains("slotpreview");
    }

    static boolean isVirtualBackingClass(String className) {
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
                || !"beyonddimensions".equals(session.reference().backendId().value())) {
            return false;
        }
        var itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (itemId == null || !"beyonddimensions".equals(itemId.getNamespace())) return false;
        try {
            Class<?> netedItem = Class.forName(
                    "com.wintercogs.beyonddimensions.common.item.NetedItem", false,
                    ContainerTransferLogic.class.getClassLoader());
            if (!netedItem.isInstance(stack.getItem())) return false;
            int networkId = ((Number) netedItem.getMethod("getNetId", ItemStack.class)
                    .invoke(null, stack)).intValue();
            return networkId >= 0
                    && Integer.toString(networkId).equals(session.reference().networkId());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Unknown BD item revisions retain the existing insertion path;
            // source slots still change only after a known remainder returns.
            return false;
        }
    }

    private static boolean isUpgradeSlot(Slot slot) {
        Class<?> type = slot.getClass();
        while (type != null && type != Object.class) {
            if (isUpgradeSlotClass(type.getName())) return true;
            type = type.getSuperclass();
        }
        return false;
    }

    static boolean isUpgradeSlotClass(String slotClassName) {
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

    static boolean isProtectedBoundNetworkUpgrade(String itemId,
                                                   boolean hasBlockPos,
                                                   boolean hasDimension) {
        if (!hasBlockPos || !hasDimension) return false;
        return itemId.equals("rs_integration:rs_magnet_upgrade")
                || itemId.equals("rs_integration:rs_pickup_upgrade")
                || itemId.equals("rs_integration:rs_refill_upgrade")
                || itemId.equals("rs_integration:rs_feeding_upgrade");
    }

    // Skip result/output slots so containers where input and output
    // coexist (e.g. TerraCurio workshop) don't get their output duped.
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

    // Returns true when the menu contains a CraftingContainer,
    // which means this is a crafting-type GUI (workshop, crafting table)
    // where result slots must be skipped to prevent duping.
    private static boolean hasCraftingContainer(AbstractContainerMenu menu) {
        for (Slot slot : menu.slots) {
            if (slot.container instanceof CraftingContainer) return true;
        }
        return false;
    }

    private static IItemHandler getBackpackHandler(ItemStack stack) {
        if (stack.isEmpty()) return null;
        var opt = stack.getCapability(CapabilityBackpackWrapper.getCapabilityInstance()).resolve();
        if (opt.isPresent()) {
            IStorageWrapper wrapper = opt.get();
            return wrapper.getInventoryForUpgradeProcessing();
        }
        return null;
    }
}
