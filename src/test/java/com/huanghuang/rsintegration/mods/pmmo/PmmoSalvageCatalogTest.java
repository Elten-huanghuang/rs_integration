package com.huanghuang.rsintegration.mods.pmmo;

import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageAccess;
import com.huanghuang.rsintegration.mods.pmmo.client.PmmoSalvageRecipe;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PmmoSalvageCatalogTest extends BootstrapTest {
    @Test
    void salvageLevelBlocksPreviewWithRequiredAndActualLevels() {
        var target = new PmmoSalvageDefinition.Output(ResourceLocation.parse("minecraft:iron_ingot"),
                1, 1, 1, Map.of(), Map.of("smithing", 20), Map.of());
        var low = PmmoRSModule.salvagePreview(PmmoSalvageRuntime.evaluate(target, Map.of("smithing", 19)));
        assertTrue(low.blocked());
        var warning = assertInstanceOf(TranslatableContents.class, low.warnings().get(0).getContents());
        assertEquals("rsi.pmmo.warn.level_required", warning.getKey());
        var ready = PmmoRSModule.salvagePreview(PmmoSalvageRuntime.evaluate(target, Map.of("smithing", 20)));
        assertFalse(ready.blocked());
        assertTrue(ready.warnings().isEmpty());
    }

    public static final class EntryWithNullOutput {
        private final Map<ResourceLocation, Object> salvage;

        EntryWithNullOutput(ResourceLocation outputId) {
            this.salvage = new LinkedHashMap<>();
            this.salvage.put(outputId, null);
        }

        public Map<ResourceLocation, Object> salvage() {
            return salvage;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void nullOutputDataRetainsDefaultSalvageValuesInBothServerAndClientDecoders() throws Exception {
        ResourceLocation inputId = ResourceLocation.parse("minecraft:iron_sword");
        ResourceLocation outputId = ResourceLocation.parse("minecraft:iron_ingot");
        Map<ResourceLocation, Object> itemData = Map.of(inputId, new EntryWithNullOutput(outputId));

        List<PmmoSalvageDefinition> serverDefs = PmmoSalvageCatalog.decode(itemData);
        assertEquals(1, serverDefs.size());
        assertEquals(1, serverDefs.get(0).outputs().size());
        PmmoSalvageDefinition.Output serverOut = serverDefs.get(0).outputs().get(0);
        assertEquals(outputId, serverOut.outputId());
        assertEquals(1, serverOut.salvageMax());
        assertEquals(0.0D, serverOut.baseChance());
        assertEquals(1.0D, serverOut.maxChance());
        assertTrue(serverOut.chancePerLevel().isEmpty());
        assertTrue(serverOut.levelRequirements().isEmpty());
        assertTrue(serverOut.xpAwards().isEmpty());

        Method decodeClient = PmmoSalvageAccess.class.getDeclaredMethod("decodeItemData", Map.class);
        decodeClient.setAccessible(true);
        List<PmmoSalvageRecipe> clientRecipes = (List<PmmoSalvageRecipe>) decodeClient.invoke(null, itemData);
        assertEquals(1, clientRecipes.size());
        PmmoSalvageRecipe clientOut = clientRecipes.get(0);
        assertEquals(inputId, clientOut.inputId());
        assertEquals(outputId, clientOut.outputId());
        assertEquals(1, clientOut.salvageMax());
        assertEquals(0.0D, clientOut.baseChance());
        assertEquals(1.0D, clientOut.maxChance());
        assertTrue(clientOut.chancePerLevel().isEmpty());
        assertTrue(clientOut.levelRequirements().isEmpty());
        assertTrue(clientOut.xpAwards().isEmpty());
    }
}
