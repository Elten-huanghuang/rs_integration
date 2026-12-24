package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.IGrid;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.security.ISecurityManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.tracker.IStorageTracker;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.util.ItemStackKey;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.vanilla.IJeiAnvilRecipe;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PatternGridIsolationTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(strings = {"rsi$clickSmithingButton", "rsi$handleAnvilNameKey",
            "rsi$handleAnvilNameCharacter", "rsi$scrollStonecutterRecipes", "rsi$tickSmithingSlots"})
    void screenHooksReturnBeforeTouchingNonCraftingGridState(String method) throws Exception {
        assertCraftingOnlyGuard(GridScreenSmithingMixin.class, method);
    }

    @ParameterizedTest
    @ValueSource(strings = {"rsi$prepareSmithingState", "rsi$refreshCraftingStationSlots",
            "rsi$setCraftingStationMode"})
    void menuHooksCannotReplacePatternSlotsOrSwitchTheirMode(String method) throws Exception {
        assertCraftingOnlyGuard(GridContainerSmithingMixin.class, method);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nativeJeiTransferIsNotCancelledForPatternGrid(boolean doTransfer) throws Exception {
        GridContainerMenu menu = mock(GridContainerMenu.class);
        IGrid grid = mock(IGrid.class);
        when(menu.getGrid()).thenReturn(grid);
        when(grid.getGridType()).thenReturn(GridType.PATTERN);
        IRecipeSlotsView slots = mock(IRecipeSlotsView.class);
        Player player = mock(Player.class);
        GridRecipeTransferSmithingMixin mixin = new GridRecipeTransferSmithingMixin() {};
        Method handler = GridRecipeTransferSmithingMixin.class.getDeclaredMethod(
                "rsi$handleSmithingRecipe", GridContainerMenu.class, Object.class,
                IRecipeSlotsView.class, Player.class, boolean.class, boolean.class,
                CallbackInfoReturnable.class);
        handler.setAccessible(true);

        for (Object recipe : new Object[]{mock(SmithingRecipe.class),
                mock(StonecutterRecipe.class), mock(IJeiAnvilRecipe.class)}) {
            CallbackInfoReturnable<IRecipeTransferError> callback =
                    new CallbackInfoReturnable<>("transferRecipe", true);

            handler.invoke(mixin, menu, recipe, slots, player, false, doTransfer, callback);

            assertFalse(callback.isCancelled());
            verifyNoInteractions(slots, player);
        }
    }

    /** 普通单测不运行 Mixin 转换，只验证实际注入方法的前置分支契约。 */
    private static void assertCraftingOnlyGuard(Class<?> type, String methodName) throws Exception {
        ClassNode node = new ClassNode();
        try (InputStream input = type.getResourceAsStream(type.getSimpleName() + ".class")) {
            assertNotNull(input);
            new ClassReader(input).accept(node, 0);
        }
        MethodNode method = node.methods.stream().filter(candidate -> candidate.name.equals(methodName))
                .findFirst().orElseThrow();
        for (AbstractInsnNode instruction : method.instructions) {
            // 在读取、修改工作站状态前，必须排除所有非合成终端。
            assertFalse(instruction instanceof FieldInsnNode field && field.name.startsWith("rsi$"));
            if (!(instruction instanceof MethodInsnNode call)) continue;
            assertFalse(call.owner.endsWith("/CraftingStationAccess"));
            if (!call.name.equals("getGridType")) continue;
            AbstractInsnNode constant = nextInstruction(instruction);
            assertTrue(constant instanceof FieldInsnNode field
                    && field.owner.equals("com/refinedmods/refinedstorage/api/network/grid/GridType")
                    && field.name.equals("CRAFTING"));
            AbstractInsnNode branch = nextInstruction(constant);
            assertTrue(branch instanceof JumpInsnNode);
            assertEquals(Opcodes.IF_ACMPEQ, branch.getOpcode());
            assertEquals(Opcodes.RETURN, nextInstruction(branch).getOpcode());
            return;
        }
        throw new AssertionError(methodName + " 缺少合成终端类型检查");
    }

    private static AbstractInsnNode nextInstruction(AbstractInsnNode instruction) {
        AbstractInsnNode next = instruction.getNext();
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        assertNotNull(next);
        return next;
    }

    @Nested
    class ConditionalNbtMatchingTests {
        @Test
        void addStackNormalizesEmptyTagAndSaturatesOverflow() throws Exception {
            IngredientTrackerMixin tracker = newTracker();
            ItemStack plain = new ItemStack(Items.IRON_INGOT, 1_500_000_000);
            ItemStack emptyTag = new ItemStack(Items.IRON_INGOT, 1_500_000_000);
            emptyTag.setTag(new CompoundTag());
            ItemStack tagged = new ItemStack(Items.IRON_INGOT, 7);
            tagged.getOrCreateTag().putString("mark", "special");

            invokeAddStack(tracker, plain);
            invokeAddStack(tracker, emptyTag);
            invokeAddStack(tracker, tagged);

            Map<ItemStackKey, Integer> stored = storedItemsOf(tracker);
            assertEquals(2, stored.size());
            assertEquals(Integer.MAX_VALUE, stored.get(new ItemStackKey(new ItemStack(Items.IRON_INGOT, 1))));
            assertEquals(7, stored.get(new ItemStackKey(tagged)));
        }

        @Test
        void findBestMatchPrefersExactPlainItemOverLargerTaggedVariant() throws Exception {
            IngredientTrackerMixin tracker = newTracker();
            ItemStack taggedOak = new ItemStack(Items.OAK_PLANKS, 100);
            taggedOak.getOrCreateTag().putInt("custom", 1);
            invokeAddStack(tracker, taggedOak);
            invokeAddStack(tracker, new ItemStack(Items.BIRCH_PLANKS, 10));

            GridContainerMenu menu = gridMenu(GridType.NORMAL, null);
            Player player = playerWithEmptyInventory();
            List<ItemStack> candidates = List.of(new ItemStack(Items.OAK_PLANKS, 1), new ItemStack(Items.BIRCH_PLANKS, 1));

            // Pass 1 必须选中纯净的 BIRCH_PLANKS，而不是被 OAK_PLANKS 的带 NBT 变体误导。
            ItemStack matched = invokeFindBestMatch(tracker, menu, player, candidates);
            assertEquals(Items.BIRCH_PLANKS, matched.getItem());

            // 当完全没有纯净候选时，Pass 2 允许无 NBT 候选降级命中带 NBT 库存。
            ItemStack looseMatched = invokeFindBestMatch(tracker, menu, player, List.of(new ItemStack(Items.OAK_PLANKS, 1)));
            assertEquals(Items.OAK_PLANKS, looseMatched.getItem());

            // 带非空 NBT 的配方候选必须严格匹配，不能降级。
            ItemStack otherTagged = new ItemStack(Items.OAK_PLANKS, 1);
            otherTagged.getOrCreateTag().putInt("custom", 2);
            assertTrue(invokeFindBestMatch(tracker, menu, player, List.of(otherTagged)).isEmpty());
        }

        @Test
        void updateAvailabilityDoesNotDoubleCountTaggedItemAcrossExactAndLooseSlots() throws Exception {
            IngredientTrackerMixin tracker = newTracker();
            ItemStack taggedSword = new ItemStack(Items.DIAMOND_SWORD, 1);
            taggedSword.getOrCreateTag().putInt("level", 5);
            invokeAddStack(tracker, taggedSword);

            Object list = newIngredientList();
            Object exactSlot = newIngredient(slotViewOf(taggedSword.copy()), 1);
            Object looseSlot = newIngredient(slotViewOf(new ItemStack(Items.DIAMOND_SWORD, 1)), 1);
            addIngredient(list, exactSlot);
            addIngredient(list, looseSlot);

            invokeUpdateAvailability(tracker, list, gridMenu(GridType.NORMAL, null), playerWithEmptyInventory());

            assertTrue(isIngredientAvailable(exactSlot));
            assertFalse(isIngredientAvailable(looseSlot));
        }

        @Test
        void updateAvailabilityLetsExactSlotWinOverEarlierLooseSlotInInventory() throws Exception {
            IngredientTrackerMixin tracker = newTracker();
            Player player = playerWithEmptyInventory();
            ItemStack taggedSword = new ItemStack(Items.DIAMOND_SWORD, 1);
            taggedSword.getOrCreateTag().putInt("level", 5);
            ItemStack emptyTagSword = new ItemStack(Items.DIAMOND_SWORD, 1);
            emptyTagSword.setTag(new CompoundTag());
            player.getInventory().setItem(0, taggedSword.copy());
            player.getInventory().setItem(1, emptyTagSword.copy());

            Object list = newIngredientList();
            Object looseFirst = newIngredient(slotViewOf(new ItemStack(Items.DIAMOND_SWORD, 1)), 1);
            Object exactSecond = newIngredient(slotViewOf(taggedSword.copy()), 1);
            addIngredient(list, looseFirst);
            addIngredient(list, exactSecond);

            invokeUpdateAvailability(tracker, list, gridMenu(GridType.NORMAL, null), player);

            // 两阶段共享账本：Pass 1 同时精确锁定两个槽位（含空 tag 归一化），不会互抢。
            assertTrue(isIngredientAvailable(looseFirst));
            assertTrue(isIngredientAvailable(exactSecond));
        }

        @Test
        void craftingGridFallbackSkipsTaggedCandidatesAndPrefersNonTaggedInventorySlot() throws Exception {
            CraftingGridBehaviorMixin mixin = new CraftingGridBehaviorMixin();
            CraftingContainer matrix = new TransientCraftingContainer(mock(AbstractContainerMenu.class), 3, 3);
            INetworkAwareGrid grid = mock(INetworkAwareGrid.class);
            INetwork network = mock(INetwork.class);
            ISecurityManager security = mock(ISecurityManager.class);
            @SuppressWarnings("unchecked")
            IStorageTracker<ItemStack> storageTracker = mock(IStorageTracker.class);
            Player player = playerWithEmptyInventory();

            when(grid.getGridType()).thenReturn(GridType.CRAFTING);
            when(grid.getCraftingMatrix()).thenReturn(matrix);
            when(grid.getNetwork()).thenReturn(network);
            when(grid.isGridActive()).thenReturn(true);
            when(network.getSecurityManager()).thenReturn(security);
            when(network.getItemStorageTracker()).thenReturn(storageTracker);
            when(security.hasPermission(Permission.EXTRACT, player)).thenReturn(true);
            when(network.extractItem(any(ItemStack.class), anyInt(), anyInt(), any(Action.class)))
                    .thenReturn(ItemStack.EMPTY);

            ItemStack enchanted = new ItemStack(Items.IRON_SWORD, 1);
            enchanted.getOrCreateTag().putInt("ench", 1);
            ItemStack emptyTagPlain = new ItemStack(Items.IRON_SWORD, 1);
            emptyTagPlain.setTag(new CompoundTag());
            player.getInventory().setItem(0, enchanted);
            player.getInventory().setItem(5, emptyTagPlain);

            ItemStack requiredTag = new ItemStack(Items.IRON_SWORD, 1);
            requiredTag.getOrCreateTag().putInt("ench", 99);
            ItemStack[][] recipe = new ItemStack[][]{
                    {new ItemStack(Items.IRON_SWORD, 1)},
                    {requiredTag}
            };

            Method fallback = CraftingGridBehaviorMixin.class.getDeclaredMethod(
                    "rsi$fallbackLooseTransfer", INetworkAwareGrid.class, Player.class,
                    ItemStack[][].class, CallbackInfo.class);
            fallback.setAccessible(true);
            fallback.invoke(mixin, grid, player, recipe, new CallbackInfo("onRecipeTransfer", false));

            // 槽位 0 优先取走第 5 格的空 tag 普通剑，保留第 0 格带附魔剑。
            assertEquals(Items.IRON_SWORD, matrix.getItem(0).getItem());
            assertTrue(player.getInventory().getItem(5).isEmpty());
            assertFalse(player.getInventory().getItem(0).isEmpty());
            assertEquals(1, player.getInventory().getItem(0).getTag().getInt("ench"));
            // 槽位 1 要求特定 NBT，降级阶段不得放行，也不会尝试向网络做 flags=0 提取。
            assertTrue(matrix.getItem(1).isEmpty());
            verify(network, never()).extractItem(requiredTag, 1, 0, Action.PERFORM);
        }

        private IngredientTrackerMixin newTracker() throws Exception {
            IngredientTrackerMixin tracker = new IngredientTrackerMixin() {};
            setField(tracker, "storedItems", new HashMap<ItemStackKey, Integer>());
            setField(tracker, "patternItems", new HashMap<ItemStackKey, Integer>());
            setField(tracker, "craftableItems", new HashMap<ItemStackKey, UUID>());
            return tracker;
        }

        @SuppressWarnings("unchecked")
        private Map<ItemStackKey, Integer> storedItemsOf(IngredientTrackerMixin tracker) throws Exception {
            Field f = IngredientTrackerMixin.class.getDeclaredField("storedItems");
            f.setAccessible(true);
            return (Map<ItemStackKey, Integer>) f.get(tracker);
        }

        private void setField(Object target, String name, Object value) throws Exception {
            Field f = IngredientTrackerMixin.class.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, value);
        }

        private void invokeAddStack(IngredientTrackerMixin tracker, ItemStack stack) throws Exception {
            Method m = IngredientTrackerMixin.class.getDeclaredMethod("rsi$addStack", ItemStack.class, CallbackInfo.class);
            m.setAccessible(true);
            m.invoke(tracker, stack, new CallbackInfo("addStack", true));
        }

        private ItemStack invokeFindBestMatch(IngredientTrackerMixin tracker, GridContainerMenu menu,
                                              Player player, List<ItemStack> candidates) throws Exception {
            Method m = IngredientTrackerMixin.class.getDeclaredMethod(
                    "rsi$findBestMatch", GridContainerMenu.class, Player.class, List.class,
                    CallbackInfoReturnable.class);
            m.setAccessible(true);
            CallbackInfoReturnable<ItemStack> cir = new CallbackInfoReturnable<>("findBestMatch", true);
            m.invoke(tracker, menu, player, candidates, cir);
            return cir.getReturnValue();
        }

        private void invokeUpdateAvailability(IngredientTrackerMixin tracker, Object list,
                                              GridContainerMenu menu, Player player) throws Exception {
            Method m = IngredientTrackerMixin.class.getDeclaredMethod(
                    "rsi$updateAvailability", Object.class, GridContainerMenu.class, Player.class, CallbackInfo.class);
            m.setAccessible(true);
            CallbackInfo ci = new CallbackInfo("updateAvailability", true);
            m.invoke(tracker, list, menu, player, ci);
            assertTrue(ci.isCancelled());
        }

        private GridContainerMenu gridMenu(GridType type, CraftingContainer matrix) {
            GridContainerMenu menu = mock(GridContainerMenu.class);
            IGrid grid = mock(IGrid.class);
            when(menu.getGrid()).thenReturn(grid);
            when(grid.getGridType()).thenReturn(type);
            when(grid.getCraftingMatrix()).thenReturn(matrix);
            return menu;
        }

        private Player playerWithEmptyInventory() {
            Player player = mock(Player.class);
            when(player.getInventory()).thenReturn(new Inventory(player));
            return player;
        }

        private IRecipeSlotView slotViewOf(ItemStack... stacks) {
            IRecipeSlotView view = mock(IRecipeSlotView.class);
            when(view.getItemStacks()).thenAnswer(inv -> Stream.of(stacks));
            return view;
        }

        private Object newIngredientList() throws Exception {
            Class<?> listClass = Class.forName("com.refinedmods.refinedstorage.integration.jei.Ingredient$IngredientList");
            Constructor<?> ctor = listClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        }

        private Object newIngredient(IRecipeSlotView slotView, int required) throws Exception {
            Class<?> ingClass = Class.forName("com.refinedmods.refinedstorage.integration.jei.Ingredient");
            Constructor<?> ctor = ingClass.getDeclaredConstructor(IRecipeSlotView.class, int.class);
            ctor.setAccessible(true);
            return ctor.newInstance(slotView, required);
        }

        private void addIngredient(Object list, Object ingredient) throws Exception {
            Method add = list.getClass().getDeclaredMethod("add", ingredient.getClass());
            add.setAccessible(true);
            add.invoke(list, ingredient);
        }

        private boolean isIngredientAvailable(Object ingredient) throws Exception {
            Method m = ingredient.getClass().getDeclaredMethod("isAvailable");
            m.setAccessible(true);
            return (boolean) m.invoke(ingredient);
        }
    }
}
