package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.LazyOptional;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/**
 * Lightman's Currency 钱包与硬币链的反射适配层。
 *
 * <p>目标模组不是编译期依赖，所有类型和方法都在运行时解析；任何一步解析失败都会让
 * 本集成整体保持不可用，不影响模组其它功能。反射入口在该模组内部为公开 API
 * （WalletCapability / WalletItem / CoinAPI），不依赖混淆名。</p>
 */
public final class LightmansCurrencyBridge {

    private static final String BASE = "io.github.lightman314.lightmanscurrency.";

    private static boolean initialized;
    private static boolean available;

    private static Method getWalletHandler;
    private static Method getWallet;
    private static Method getWalletInventory;
    private static Method putWalletInventory;
    private static Method onWalletUpdated;
    private static Method coinApiGetApi;
    private static Method coinExchangeAllUp;
    private static Method sortCoinsByValue;
    private static Method isCoin;
    private static Method allChainData;
    private static Method chainDataOfCoin;
    private static Method getCoreChain;
    private static Method coinEntryGetCoin;
    private static Field chainNameField;

    private LightmansCurrencyBridge() {}

    public static synchronized boolean isAvailable() {
        if (initialized) return available;
        initialized = true;
        try {
            Class<?> walletCapability = Class.forName(BASE + "common.capability.wallet.WalletCapability");
            Class<?> walletItem = Class.forName(BASE + "common.items.WalletItem");
            Class<?> walletHandler = Class.forName(BASE + "common.capability.wallet.IWalletHandler");
            Class<?> walletMenuBase = Class.forName(BASE + "common.menus.wallet.WalletMenuBase");
            Class<?> coinApi = Class.forName(BASE + "api.money.coins.CoinAPI");
            Class<?> chainData = Class.forName(BASE + "api.money.coins.data.ChainData");
            Class<?> coinEntry = Class.forName(BASE + "api.money.coins.data.coin.CoinEntry");

            getWalletHandler = walletCapability.getMethod("getWalletHandler", Entity.class);
            getWallet = walletHandler.getMethod("getWallet");
            getWalletInventory = walletItem.getMethod("getWalletInventory", ItemStack.class);
            putWalletInventory = walletItem.getMethod("putWalletInventory", ItemStack.class, Container.class);
            onWalletUpdated = walletMenuBase.getMethod("OnWalletUpdated", Entity.class);

            coinApiGetApi = coinApi.getMethod("getApi");
            coinExchangeAllUp = coinApi.getMethod("CoinExchangeAllUp", Container.class);
            sortCoinsByValue = coinApi.getMethod("SortCoinsByValue", Container.class);
            isCoin = coinApi.getMethod("IsCoin", ItemStack.class, boolean.class);
            allChainData = coinApi.getMethod("AllChainData");
            chainDataOfCoin = coinApi.getMethod("ChainDataOfCoin", ItemStack.class);
            getCoreChain = chainData.getMethod("getCoreChain");
            chainNameField = chainData.getField("chain");
            coinEntryGetCoin = coinEntry.getMethod("getCoin");

            available = true;
        } catch (Throwable failure) {
            available = false;
            RsiCore.LOGGER.debug("[RSI-Wallet] Lightman's Currency API unavailable: {}", failure.toString());
        }
        return available;
    }

    /** 玩家当前装备的钱包物品；没有钱包返回空栈。 */
    public static ItemStack getWallet(ServerPlayer player) {
        if (!isAvailable()) return ItemStack.EMPTY;
        try {
            LazyOptional<?> optional = (LazyOptional<?>) getWalletHandler.invoke(null, player);
            if (optional == null || !optional.isPresent()) return ItemStack.EMPTY;
            Object handler = optional.resolve().orElse(null);
            if (handler == null) return ItemStack.EMPTY;
            ItemStack wallet = (ItemStack) getWallet.invoke(handler);
            return wallet == null ? ItemStack.EMPTY : wallet;
        } catch (Throwable failure) {
            return ItemStack.EMPTY;
        }
    }

    /** 钱包容器快照；写入后必须调用 {@link Wallet#save} 落回钱包物品 NBT。 */
    public static SimpleContainer walletInventory(ItemStack wallet) {
        if (!isAvailable() || wallet.isEmpty()) return null;
        try {
            Object container = getWalletInventory.invoke(null, wallet);
            return container instanceof SimpleContainer simple ? simple : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    static Wallet open(ServerPlayer player) {
        ItemStack wallet = getWallet(player);
        SimpleContainer contents = walletInventory(wallet);
        return contents == null ? null : new Wallet(player, wallet, contents);
    }

    static final class Wallet {
        private final ServerPlayer player;
        private final ItemStack wallet;
        private final SimpleContainer inventory;
        private CompoundTag expected;

        private Wallet(ServerPlayer player, ItemStack wallet, SimpleContainer inventory) {
            this.player = player;
            this.wallet = wallet;
            this.inventory = inventory;
            this.expected = wallet.getTag() == null ? null : wallet.getTag().copy();
        }

        SimpleContainer inventory() { return inventory; }

        /** 先在副本上序列化；换装、外部写入或反射失败都不能覆盖玩家当前的钱包。 */
        boolean save() {
            try {
                ItemStack staged = wallet.copy();
                putWalletInventory.invoke(null, staged, inventory);
                if (wallet != getWallet(player) || wallet.isEmpty() || staged.getTag() == null
                        || !Objects.equals(expected, wallet.getTag())) return false;
                expected = staged.getTag().copy();
                wallet.setTag(staged.getTag());
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.error("[RSI-Wallet] 钱包写入失败", failure);
                return false;
            }
            notifyUpdated(player);
            return true;
        }
    }

    public static void notifyUpdated(ServerPlayer player) {
        if (!isAvailable()) return;
        try {
            onWalletUpdated.invoke(null, player);
        } catch (Throwable ignored) {
            // 刷新失败只影响界面即时显示，钱包 NBT 已经保存。
        }
    }

    /** 是否为 Lightman's Currency 硬币（含硬币堆、硬币块等侧链物品）。 */
    public static boolean isCoin(ItemStack stack) {
        if (!isAvailable() || stack.isEmpty()) return false;
        try {
            Object api = coinApiGetApi.invoke(null);
            return api != null && Boolean.TRUE.equals(isCoin.invoke(api, stack, true));
        } catch (Throwable failure) {
            return false;
        }
    }

    /** 栈所属硬币链名称（例如 main / emeralds）；不是硬币返回 null。 */
    public static String chainOf(ItemStack stack) {
        if (!isAvailable() || stack.isEmpty()) return null;
        try {
            Object api = coinApiGetApi.invoke(null);
            if (api == null) return null;
            Object chainData = chainDataOfCoin.invoke(api, stack);
            if (chainData == null) return null;
            Object name = chainNameField.get(chainData);
            return name instanceof String string ? string : null;
        } catch (Throwable failure) {
            return null;
        }
    }

    /** 收集所有核心硬币物品（不含侧链硬币堆/硬币块），排除指定链名。 */
    public static List<Item> collectCoreCoinItems(Collection<? extends String> excludedChains) {
        List<Item> items = new ArrayList<>();
        if (!isAvailable()) return items;
        try {
            Object api = coinApiGetApi.invoke(null);
            if (api == null) return items;
            Object chains = allChainData.invoke(api);
            if (!(chains instanceof Iterable<?> iterable)) return items;
            for (Object chainData : iterable) {
                if (chainData == null) continue;
                Object name = chainNameField.get(chainData);
                if (name instanceof String chainName && excludedChains != null
                        && excludedChains.contains(chainName)) {
                    continue;
                }
                Object entries = getCoreChain.invoke(chainData);
                if (!(entries instanceof Iterable<?> entriesIterable)) continue;
                for (Object entry : entriesIterable) {
                    if (entry == null) continue;
                    Object coin = coinEntryGetCoin.invoke(entry);
                    if (coin instanceof Item item && !items.contains(item)) items.add(item);
                }
            }
        } catch (Throwable failure) {
            RsiCore.LOGGER.debug("[RSI-Wallet] Could not enumerate coin chains: {}", failure.toString());
        }
        return items;
    }

    /** 按硬币链把小额硬币向上兑换成大面额。 */
    public static void compressUp(SimpleContainer inventory) {
        if (!isAvailable() || inventory == null) return;
        try {
            Object api = coinApiGetApi.invoke(null);
            if (api != null) coinExchangeAllUp.invoke(api, inventory);
        } catch (Throwable failure) {
            RsiCore.LOGGER.debug("[RSI-Wallet] Coin compression failed: {}", failure.toString());
        }
    }

    /** 按面额排序钱包内硬币。 */
    public static void sortByValue(SimpleContainer inventory) {
        if (!isAvailable() || inventory == null) return;
        try {
            Object api = coinApiGetApi.invoke(null);
            if (api != null) sortCoinsByValue.invoke(api, inventory);
        } catch (Throwable failure) {
            RsiCore.LOGGER.debug("[RSI-Wallet] Coin sorting failed: {}", failure.toString());
        }
    }
}
