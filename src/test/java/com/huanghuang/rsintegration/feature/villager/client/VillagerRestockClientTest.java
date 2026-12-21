package com.huanghuang.rsintegration.feature.villager.client;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.huanghuang.rsintegration.feature.villager.client.VillagerRestockClient.Decision.*;
import static org.junit.jupiter.api.Assertions.*;

class VillagerRestockClientTest extends BootstrapTest {
    private static MerchantOffer offer() {
        return new MerchantOffer(new ItemStack(Items.EMERALD), new ItemStack(Items.BREAD, 3), 8, 1, 0.05f);
    }

    @Test
    void onlyMovesTheSelectedLiveResultOnce() {
        MerchantOffer selected = offer();
        ItemStack result = selected.getResult().copy();
        assertEquals(MOVE, VillagerRestockClient.decide(selected, selected, result, false));
        assertEquals(STOP, VillagerRestockClient.decide(selected, selected, result, true));
        assertEquals(STOP, VillagerRestockClient.decide(selected, offer(), result, false));
        assertEquals(STOP, VillagerRestockClient.decide(selected, selected, result.copyWithCount(2), false));
        assertEquals(WAIT, VillagerRestockClient.decide(selected, null, ItemStack.EMPTY, false));
        selected.setToOutOfStock();
        assertEquals(STOP, VillagerRestockClient.decide(selected, selected, ItemStack.EMPTY, false));
    }

    @Test
    void requiresEnoughInventorySpaceForAnEntireTrade() {
        var result = offer().getResult();
        assertFalse(VillagerRestockClient.fits(List.of(new ItemStack(Items.BREAD, 62), new ItemStack(Items.BOOK)), result));
        assertTrue(VillagerRestockClient.fits(List.of(new ItemStack(Items.BREAD, 62), new ItemStack(Items.BREAD, 63)), result));
        assertTrue(VillagerRestockClient.fits(List.of(ItemStack.EMPTY), result));
    }
}
