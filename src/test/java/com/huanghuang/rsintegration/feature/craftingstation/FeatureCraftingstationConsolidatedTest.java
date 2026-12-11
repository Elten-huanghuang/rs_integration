package com.huanghuang.rsintegration.feature.craftingstation;
import com.huanghuang.rsintegration.network.binding.model.MachineTypeCompatibility;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.ModIds;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class FeatureCraftingstationConsolidatedTest {
    @Nested
    class AnvilTerminalStateNameTest extends BootstrapTest {
        @Test
        void displaysInputNameUntilTheUserEditsIt() {
            ItemStack input = new ItemStack(Items.DIAMOND_SWORD);
            input.setHoverName(Component.literal("Knight Blade"));

            assertEquals("Knight Blade", AnvilTerminalState.visibleItemName(input, "", false));
            assertEquals("Custom Name", AnvilTerminalState.visibleItemName(input, "Custom Name", true));
        }

        @Test
        void keepsAnExplicitlyClearedNameEmpty() {
            ItemStack input = new ItemStack(Items.DIAMOND_SWORD);

            assertEquals("", AnvilTerminalState.visibleItemName(input, "", true));
            assertEquals("", AnvilTerminalState.visibleItemName(ItemStack.EMPTY, "Old Name", false));
        }

        @Test
        void appliesChineseCustomNameToAnvilResult() {
            Player player = mock(Player.class);
            when(player.getInventory()).thenReturn(new Inventory(player));
            GridContainerMenu menu = mock(GridContainerMenu.class);
            when(menu.getPlayer()).thenReturn(player);
            AnvilTerminalState state = new AnvilTerminalState(menu);

            ItemStack input = new ItemStack(Items.DIAMOND_SWORD);
            input.setDamageValue(100);
            state.setInput(0, input);
            state.setInput(1, new ItemStack(Items.DIAMOND_SWORD));

            state.setItemName("龙纹铁剑");

            assertEquals("龙纹铁剑", state.itemName());
            assertEquals("龙纹铁剑", state.result().getHoverName().getString());
        }

        @Test
        void preservesExistingCustomNameInAnvilResult() {
            Player player = mock(Player.class);
            when(player.getInventory()).thenReturn(new Inventory(player));
            GridContainerMenu menu = mock(GridContainerMenu.class);
            when(menu.getPlayer()).thenReturn(player);
            AnvilTerminalState state = new AnvilTerminalState(menu);

            ItemStack namedSword = new ItemStack(Items.DIAMOND_SWORD);
            namedSword.setDamageValue(100);
            namedSword.setHoverName(Component.literal("Knight Blade"));
            ItemStack repairSword = new ItemStack(Items.DIAMOND_SWORD);
            repairSword.setDamageValue(100);
            state.setInput(0, namedSword);
            state.setInput(1, repairSword);

            assertEquals("Knight Blade", state.itemName());
            assertEquals("Knight Blade", state.result().getHoverName().getString());
        }
    }

    @Nested
    class CraftingStationMatrixClearTest extends BootstrapTest {
        @Test
        void clearingDisplayedMatrixRemovesItemsWithoutShrinkingGrid() {
            TransientCraftingContainer matrix = new TransientCraftingContainer(
                    mock(AbstractContainerMenu.class), 3, 3);
            matrix.setItem(0, new ItemStack(Items.DIAMOND_SWORD));
            matrix.setItem(4, new ItemStack(Items.DIAMOND));

            CraftingStationInventorySupport.clearDisplayedMatrix(matrix);

            assertEquals(9, matrix.getContainerSize());
            for (int i = 0; i < matrix.getContainerSize(); i++) {
                assertTrue(matrix.getItem(i).isEmpty(), "slot " + i);
            }
        }
    }

    @Nested
    class MachineTypeCompatibilityTest {
        @Test
        void exactMachineTypesRemainCompatible() {
            assertTrue(MachineTypeCompatibility.isCompatible(
                    "smithing", "smithing"));
            assertFalse(MachineTypeCompatibility.isCompatible(
                    "smithing", "vanilla_anvil"));
        }

        @Test
        void ironFurnacesContinueToSatisfyTheirVanillaEquivalent() {
            assertTrue(MachineTypeCompatibility.isCompatible(
                    "vanilla_furnace", "ironfurnaces_furnace"));
            assertTrue(MachineTypeCompatibility.isCompatible(
                    "vanilla_blast_furnace", "ironfurnaces_blast_furnace"));
            assertTrue(MachineTypeCompatibility.isCompatible(
                    "vanilla_smoker", "ironfurnaces_smoker"));
            assertFalse(MachineTypeCompatibility.isCompatible(
                    "vanilla_furnace", "ironfurnaces_smoker"));
        }

        @Test
        void sharedCookingPotRecipesUseOneCompatibilityRule() {
            assertTrue(MachineTypeCompatibility.isCompatible(
                    ModIds.ID_FC_COOKING_POT,
                    ModIds.ID_CANDLELIGHT_COOKING_POT));
            assertTrue(MachineTypeCompatibility.isCompatible(
                    ModIds.ID_BAKERY_COOKING_POT,
                    ModIds.ID_FC_COOKING_POT));
            assertFalse(MachineTypeCompatibility.isCompatible(
                    ModIds.ID_CANDLELIGHT_COOKING_POT,
                    ModIds.ID_BAKERY_COOKING_POT));
        }
    }

}
