package com.huanghuang.rsintegration.feature.ftbquests;

import com.huanghuang.rsintegration.crafting.CraftingResolver.StackKey;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class QuestTaskIngredientTest extends BootstrapTest {
    @Test
    void serverUsesConfiguredItemWithoutTouchingFtbDisplayCache() {
        ItemStack configured = new ItemStack(Items.PAPER);
        assertSame(configured, QuestTaskIngredient.displayItems(configured, false,
                () -> fail("Dedicated server must not load FTB's creative tab cache")).get(0));
        ItemStack clientVariant = new ItemStack(Items.IRON_INGOT);
        assertSame(clientVariant, QuestTaskIngredient.displayItems(
                configured, true, () -> List.of(clientVariant)).get(0));
    }

    @Test
    void serverProbesKeepOnlyVariantsAcceptedByTaskIncludingTaggedOutputs() {
        ItemStack configured = new ItemStack(Items.PAPER);
        ItemStack accepted = namedVariant("wanted");
        ItemStack rejected = namedVariant("other");
        var candidates = QuestTaskIngredient.matchingCandidates(configured,
                stack -> ItemStack.isSameItemSameTags(accepted, stack),
                Stream.of(StackKey.of(rejected, true), StackKey.of(accepted, true)));

        assertEquals(1, candidates.size());
        assertTrue(ItemStack.isSameItemSameTags(accepted, candidates.get(0)));
        var ingredient = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(accepted, stack),
                candidates);
        assertTrue(IngredientMatcher.test(ingredient, StackKey.of(accepted, true)));
        assertFalse(IngredientMatcher.test(ingredient, StackKey.of(rejected, true)));
        assertThrows(UnsupportedOperationException.class, ingredient::toJson);
    }

    @Test
    void craftingCompatibilityDoesNotOverrideFtbExactNbtMatching() {
        ItemStack water = PotionUtils.setPotion(new ItemStack(Items.POTION), Potions.WATER);
        ItemStack changed = water.copy();
        changed.getOrCreateTag().putInt("Purity", 1);
        assertTrue(IngredientMatcher.matchesWaterBottleIgnoringPurity(water, changed));
        var ingredient = new QuestTaskIngredient(stack -> ItemStack.isSameItemSameTags(water, stack),
                List.of(water));
        assertTrue(IngredientMatcher.test(ingredient, water));
        assertFalse(IngredientMatcher.test(ingredient, changed));
    }

    private static ItemStack namedVariant(String name) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT);
        stack.getOrCreateTag().putString("variant", name);
        return stack;
    }
}
