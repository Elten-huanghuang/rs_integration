package com.huanghuang.rsintegration.client.recipe.screen;

import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class RecipeTargetChoicesTest extends BootstrapTest {
    @Test
    void originalVariantSurvivesNbtFiltersAndMultiTermSearch() {
        var base = new ItemStack(Items.DIAMOND_CHESTPLATE);
        base.setHoverName(Component.literal("钻石胸甲"));
        var worn = base.copy();
        worn.setDamageValue(19);
        worn.enchant(Enchantments.ALL_DAMAGE_PROTECTION, 4);
        var selected = trimmed(worn, "gold");
        var choices = new RecipeTargetChoices(mock(Minecraft.class), List.of(
                trimmed(base, "gold"), trimmed(base, "amethyst"), selected));
        assertEquals(3, choices.bases().size());
        assertEquals(3, choices.materials().size());
        assertTrue(choices.template().is(Items.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE));
        assertTrue(choices.materials().get(1).icon().is(Items.GOLD_INGOT));
        var matches = choices.entries().stream()
                .filter(e -> e.matches("zsxj diamond_chestplate gold_ingot sentry", 2, 1)).toList();
        assertEquals(1, matches.size());
        assertSame(selected, matches.get(0).variant());
        assertTrue(matches.get(0).matches(Enchantments.ALL_DAMAGE_PROTECTION.getFullname(4).getString(), 0, 0));
        assertFalse(matches.get(0).matches("", 1, 0));
        assertFalse(matches.get(0).matches("", 0, 2));
    }

    @Test
    void filterScrollbarKeepsTheMenuOpenAndDoesNotChooseWhileDragging() {
        var list = IntStream.range(0, 40)
                .mapToObj(i -> new RecipeTargetChoices.Choice("base " + i, ItemStack.EMPTY)).toList();
        List<Integer> values = new ArrayList<>();
        var picker = new RecipeTargetFilter(mock(Font.class), 300, 63, 340, list, 0,
                PlanControlIcon.BOX, ignored -> {}, values::add);
        assertTrue(picker.grabScrollbar(374, 90));
        assertFalse(picker.dragScrollbar(1000, 1));
        assertTrue(picker.dragScrollbar(1000, 0));
        assertTrue(values.isEmpty());
        picker.releaseScrollbar();
        assertFalse(picker.dragScrollbar(90, 0));
        picker.click(300, 89);
        assertEquals(List.of(30), values);
    }

    @Test
    void filterCanBeScrolledOrDrivenFromTheKeyboardWithoutSubmittingACard() {
        var list = IntStream.range(0, 40)
                .mapToObj(i -> new RecipeTargetChoices.Choice("base " + i, ItemStack.EMPTY)).toList();
        List<Integer> values = new ArrayList<>();
        var picker = new RecipeTargetFilter(mock(Font.class), 300, 63, 340, list, 0,
                PlanControlIcon.BOX, ignored -> {}, values::add);
        picker.wheel(-1);
        picker.click(300, 89);
        assertEquals(List.of(1), values);
        assertFalse(picker.menuKey(GLFW.GLFW_KEY_END));
        assertTrue(picker.menuKey(GLFW.GLFW_KEY_ESCAPE));
        assertEquals(List.of(1), values);
        picker.focusSelected();
        assertFalse(picker.menuKey(GLFW.GLFW_KEY_END));
        assertTrue(picker.menuKey(GLFW.GLFW_KEY_ENTER));
        assertEquals(List.of(1, 39), values);
    }

    @Test
    void workspaceMarginsAndNavigationStayVisibleForOneAndTwoColumns() {
        for (int width : new int[]{340, 413, 414, 540, 817, 1240}) {
            for (int height : new int[]{240, 340, 394, 551, 698}) {
                for (int count : new int[]{0, 1, 3, 80, 301}) {
                    var layout = RecipeTargetScreen.Layout.moon(width, height, count);
                    assertTrue(layout.x() >= 0 && layout.y() >= 0);
                    assertTrue(layout.x() + layout.width() <= width && layout.y() + layout.height() <= height);
                    int last = layout.capacity() - 1;
                    assertTrue(layout.optionX(last) + layout.optionWidth() < layout.x() + layout.width());
                    assertTrue(layout.optionY(last) + layout.rowHeight() < layout.footerY());
                    assertEquals(count > 1 && width >= 414 ? 2 : 1, layout.columns());
                    assertTrue(layout.rows() <= 5);
                }
            }
        }
    }

    private static Variant trimmed(ItemStack base, String material) {
        var result = base.copy();
        var trim = result.getOrCreateTagElement("Trim");
        trim.putString("pattern", "minecraft:sentry");
        trim.putString("material", "minecraft:" + material);
        return new Variant(base, result);
    }
}
