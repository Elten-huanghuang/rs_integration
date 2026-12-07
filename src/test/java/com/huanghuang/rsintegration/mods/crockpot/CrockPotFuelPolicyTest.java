package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.crafting.batch.PlanMaterialSummary;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotFuelPolicy.Candidate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.ForgeHooks;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mockStatic;

class CrockPotFuelPolicyTest extends BootstrapTest {
    @Test
    void configuredFuelWinsOverLargerStock() {
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.CHARCOAL), 64L),
                        new Candidate(new ItemStack(Items.COAL), 1L)),
                List.of("minecraft:coal", "minecraft:charcoal"), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.COAL));
    }

    @Test
    void fallbackUsesSnapshotQuantityRatherThanDisplayStackCount() {
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.OAK_PLANKS), 1L),
                        new Candidate(new ItemStack(Items.STICK), 4L)),
                List.of(), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.STICK));
        assertEquals(1, fuel.getCount());
    }

    @Test
    void fallbackSkipsContainerFuelAndTaggedVariants() {
        ItemStack tagged = new ItemStack(Items.OAK_PLANKS);
        tagged.getOrCreateTag().putString("test", "marked");
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.LAVA_BUCKET), 64L),
                        new Candidate(tagged, 64L),
                        new Candidate(new ItemStack(Items.STICK), 1L)),
                List.of(), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.STICK));
    }

    @Test
    void legacyMaterialBillShowsCoalShortageWhenOnlyUnsafeFuelIsAvailable() {
        if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
            var config = CommentedConfig.inMemory();
            RSIntegrationConfig.SERVER_SPEC.correct(config);
            RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        }
        Map<Item, Long> needed = new HashMap<>();
        Map<Item, Ingredient> sources = new HashMap<>();
        Map<StackKey, Long> stock = Map.of(new StackKey(Items.LAVA_BUCKET, null), 64L);
        try (var hooks = mockStatic(ForgeHooks.class)) {
            hooks.when(() -> ForgeHooks.getBurnTime(any(ItemStack.class), isNull()))
                    .thenAnswer(call -> burnTime(call.getArgument(0)));
            CrockPotFuelPolicy.addPreviewMaterials(stock, sources, needed, 1601L);
        }
        var bill = PlanMaterialSummary.summarize(needed, sources, Map.of(Items.LAVA_BUCKET, 64L), stock,
                new ItemStack(Items.COOKED_COD), List.of(), 1, null, false);

        assertFalse(bill.feasible());
        var coal = bill.materials().get(IngredientKey.of(new ItemStack(Items.COAL)));
        assertNotNull(coal);
        assertEquals(2L, coal.missingCount());
    }

    private static int burnTime(ItemStack stack) {
        if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL)) return 1600;
        if (stack.is(Items.OAK_PLANKS)) return 300;
        if (stack.is(Items.STICK)) return 100;
        if (stack.is(Items.LAVA_BUCKET)) return 20000;
        return 0;
    }
}
