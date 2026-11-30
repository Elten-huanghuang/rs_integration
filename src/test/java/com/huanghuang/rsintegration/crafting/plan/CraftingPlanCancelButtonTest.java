package com.huanghuang.rsintegration.crafting.plan;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.client.recipe.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.recipe.JeiNetworkItemCache;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressTracker;
import com.huanghuang.rsintegration.crafting.tree.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingPlanCancelButtonTest extends BootstrapTest {
    @TempDir Path directory;

    @Test
    void bottomRightCancelDiscardsThePreviewWhileClosingKeepsIt() throws ReflectiveOperationException {
        var material = new ItemStack(Items.IRON_INGOT);
        var plan = new PlanResponse(false, "", new ItemStack(Items.PISTON), List.of(),
                Map.of(IngredientKey.of(material), new PlanResponse.Availability(10, 0)),
                List.of("minecraft:iron_ingot"), "minecraft:piston");
        var parent = mock(Runnable.class);
        var game = mock(Minecraft.class);
        var font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        var fontField = Minecraft.class.getDeclaredField("font");
        fontField.setAccessible(true);
        fontField.set(game, font);
        when(game.getNarrator()).thenReturn(mock(GameNarrator.class));
        when(game.getSoundManager()).thenReturn(mock(SoundManager.class));
        RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
        RSIntegrationConfig.CLIENT_SPEC.setConfig(CommentedConfig.inMemory());
        RSIntegrationConfig.COMMON_SPEC.setConfig(CommentedConfig.inMemory());
        try (var games = mockStatic(Minecraft.class);
             var mods = mockStatic(ModList.class);
             var paths = mockStatic(ClientPlanningPreferences.class);
             var enrichment = mockStatic(JeiSubtreeBuilder.class)) {
            games.when(Minecraft::getInstance).thenReturn(game);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(directory.resolve("preferences.json"));
            PlanBackgroundClient.remember(41, plan);
            var closed = new CraftingPlanScreen(plan, 41, null, parent);
            closed.onClose();
            assertTrue(PlanBackgroundClient.contains(41));
            verify(parent).run();

            PlanBackgroundClient.remember(42, plan);
            var cancelled = new CraftingPlanScreen(plan, 42, null, parent);
            cancelled.init(game, 960, 540);
            var button = cancelled.children().stream().filter(PlanUiButton.class::isInstance)
                    .map(PlanUiButton.class::cast)
                    .filter(widget -> widget.getMessage().getContents() instanceof TranslatableContents text
                            && text.getKey().equals("rsi.plan.cancel"))
                    .findFirst().orElseThrow();
            assertNotNull(JeiCraftingPlanContext.INSTANCE.demand(material, JeiNetworkItemCache.INSTANCE));
            assertTrue(cancelled.mouseClicked(button.getX() + 1, button.getY() + 1, 0));
            cancelled.removed();
            verify(parent, times(2)).run();
            assertFalse(PlanBackgroundClient.contains(42));
            assertFalse(PlanningProgressTracker.acceptsResponse(42));
            assertNull(JeiCraftingPlanContext.INSTANCE.demand(material, JeiNetworkItemCache.INSTANCE));
            assertTrue(PlanBackgroundClient.contains(41));
        } finally {
            PlanBackgroundClient.clear();
            PlanningProgressTracker.clear();
            JeiCraftingPlanContext.INSTANCE.clear();
        }
    }
}
