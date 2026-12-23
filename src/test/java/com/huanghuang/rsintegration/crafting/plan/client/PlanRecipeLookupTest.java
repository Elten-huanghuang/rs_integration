package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mockStatic;

class PlanRecipeLookupTest extends BootstrapTest {
    @Test
    void browserReceivesTheLockedVariantWithoutOwningTheLiveStack() {
        var glass = new ItemStack(Items.GLASS);
        var node = new PlanTreeNode(IngredientKey.of(glass), glass, 2, 1, null);
        var locked = new ItemStack(Items.BLUE_STAINED_GLASS, 2);
        locked.getOrCreateTag().putInt("variant", 9);
        node.lockedMaterial = locked;
        try (var browser = mockStatic(RecipeBrowserBridge.class)) {
            browser.when(() -> RecipeBrowserBridge.showRecipesOrUses(any(), eq(true))).thenAnswer(invocation -> {
                ItemStack received = invocation.getArgument(0);
                assertNotSame(locked, received);
                assertTrue(ItemStack.isSameItemSameTags(locked, received));
                received.getOrCreateTag().putInt("variant", 0);
                return true;
            });
            assertTrue(PlanRecipeLookup.open(node, true));
            assertEquals(9, locked.getOrCreateTag().getInt("variant"));
            node.lockedMaterial = ItemStack.EMPTY;
            assertSame(glass, PlanRecipeLookup.displayedStack(node));
            assertFalse(PlanRecipeLookup.open(node, false));
            browser.verify(() -> RecipeBrowserBridge.showRecipesOrUses(any(), eq(false)));
        }
    }

    @Test
    void missingOrUnlinkedBrowserDoesNotBreakThePlan() {
        try (var browser = mockStatic(RecipeBrowserBridge.class)) {
            assertFalse(PlanRecipeLookup.open(ItemStack.EMPTY, false));
            assertFalse(PlanRecipeLookup.open((PlanTreeNode) null, true));
            browser.verifyNoInteractions();
            browser.when(() -> RecipeBrowserBridge.showRecipesOrUses(any(), anyBoolean()))
                    .thenThrow(new NoClassDefFoundError("optional recipe browser"));
            assertFalse(PlanRecipeLookup.open(new ItemStack(Items.IRON_INGOT), false));
        }
    }
}
