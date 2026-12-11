package com.huanghuang.rsintegration.util;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;

import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RsiChatNotifierTest extends BootstrapTest {

    @Test
    void channelPrefixAndLevelFormattingAreConsistentAndRespectOnlineState() {
        ServerPlayer online = mock(ServerPlayer.class);
        ServerPlayer offline = mock(ServerPlayer.class);
        when(offline.hasDisconnected()).thenReturn(true);

        RsiChatNotifier.sendError(offline, RsiChatNotifier.Channel.MACHINE, "rsi.error.chunk_unloaded");
        verify(offline, never()).sendSystemMessage(any(Component.class));

        RsiChatNotifier.sendSuccess(online, RsiChatNotifier.Channel.QUEST, "rsi.ftb_quest.complete", "Test");
        ArgumentCaptor<Component> captor = ArgumentCaptor.forClass(Component.class);
        verify(online).sendSystemMessage(captor.capture());

        Component sent = captor.getValue();
        assertEquals(3, sent.getSiblings().size());
        assertEquals("rsi.chat.prefix.quest", key(sent.getSiblings().get(0)));
        assertEquals(ChatFormatting.AQUA.getColor(), sent.getSiblings().get(0).getStyle().getColor().getValue());
        assertEquals("rsi.ftb_quest.complete", key(sent.getSiblings().get(2)));
        assertEquals(ChatFormatting.GREEN.getColor(), sent.getSiblings().get(2).getStyle().getColor().getValue());
    }

    @Test
    void allCarriedStacksCombinesMainOffhandAndArmorSafely() {
        assertTrue(PlayerUtils.allCarriedStacks(null).isEmpty());

        ServerPlayer player = mock(ServerPlayer.class);
        Inventory inv = new Inventory(player);
        inv.items.set(0, new ItemStack(Items.IRON_INGOT));
        inv.offhand.set(0, new ItemStack(Items.GOLD_INGOT));
        inv.armor.set(0, new ItemStack(Items.DIAMOND_HELMET));
        when(player.getInventory()).thenReturn(inv);

        List<ItemStack> carried = PlayerUtils.allCarriedStacks(player);
        assertTrue(carried.stream().anyMatch(stack -> stack.is(Items.IRON_INGOT)));
        assertTrue(carried.stream().anyMatch(stack -> stack.is(Items.GOLD_INGOT)));
        assertTrue(carried.stream().anyMatch(stack -> stack.is(Items.DIAMOND_HELMET)));
    }

    @Test
    void allChannelPrefixesExistInEnglishAndChinese() throws Exception {
        for (String language : List.of("en_us", "zh_cn")) {
            var json = JsonParser.parseString(Files.readString(
                    Path.of("src/main/resources/assets/rs_integration/lang/" + language + ".json"))).getAsJsonObject();
            for (RsiChatNotifier.Channel channel : RsiChatNotifier.Channel.values()) {
                assertTrue(json.has(channel.prefixKey()), language + ": " + channel.prefixKey());
                assertFalse(json.get(channel.prefixKey()).getAsString().isBlank());
            }
        }
    }

    @Test
    void delegatePrecheckHelpersReportAndCaptureErrorsForOwnerOnly() {
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        RecipeManager manager = mock(RecipeManager.class);
        when(player.getUUID()).thenReturn(UUID.randomUUID());
        when(player.level()).thenReturn(level);
        when(player.serverLevel()).thenReturn(level);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getRecipeManager()).thenReturn(manager);

        BlockPos unloaded = new BlockPos(10, 64, 10);
        BlockPos loaded = new BlockPos(0, 64, 0);
        when(level.hasChunkAt(unloaded)).thenReturn(false);
        when(level.hasChunkAt(loaded)).thenReturn(true);

        TestDelegate delegate = new TestDelegate();
        try (var scope = CraftChatNotifier.captureErrors(player)) {
            assertNull(delegate.checkLevel(player, null, unloaded));
            assertEquals("rsi.error.chunk_unloaded", key(scope.firstError()));
        }
        assertSame(level, delegate.checkLevel(player, null, loaded));

        ResourceLocation missingId = ResourceLocation.fromNamespaceAndPath("test", "missing");
        when(manager.byKey(missingId)).thenReturn(Optional.empty());
        try (var scope = CraftChatNotifier.captureErrors(player)) {
            assertNull(delegate.checkRecipe(player, level, missingId, SmeltingRecipe.class));
            assertEquals("rsi.generic.error.recipe_not_found", key(scope.firstError()));
        }

        ResourceLocation wrongId = ResourceLocation.fromNamespaceAndPath("test", "wrong");
        Recipe<?> nonSmelting = mock(Recipe.class);
        doReturn(Optional.of(nonSmelting)).when(manager).byKey(wrongId);
        try (var scope = CraftChatNotifier.captureErrors(player)) {
            assertNull(delegate.checkRecipe(player, level, wrongId, SmeltingRecipe.class));
            assertEquals("rsi.generic.error.wrong_recipe_type", key(scope.firstError()));
        }

        ResourceLocation okId = ResourceLocation.fromNamespaceAndPath("test", "ok");
        SmeltingRecipe smelting = mock(SmeltingRecipe.class);
        doReturn(Optional.of(smelting)).when(manager).byKey(okId);
        assertSame(smelting, delegate.checkRecipe(player, level, okId, SmeltingRecipe.class));
        verify(player, never()).sendSystemMessage(any(Component.class));
    }

    private static String key(Component component) {
        assertNotNull(component);
        return component.getContents() instanceof TranslatableContents translated ? translated.getKey() : "";
    }

    private static final class TestDelegate extends AbstractBatchDelegate {
        ServerLevel checkLevel(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
            return resolveLoadedMachineLevel(player, dim, pos);
        }

        <R extends Recipe<?>> R checkRecipe(ServerPlayer player, ServerLevel level, ResourceLocation id, Class<R> type) {
            return resolveRecipe(player, level, id, type);
        }

        @Override public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId, ResourceLocation dim, BlockPos pos) { return false; }
        @Override public boolean startSingleOperation(ServerPlayer player) { return false; }
        @Override protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) { return false; }
        @Override public OperationOutputSource outputSource() {
            return OperationOutputSource.single(player -> ItemStack.EMPTY, outputContract());
        }
        @Override protected void clearMachineState(BlockEntity be, ServerPlayer player) {}
        @Override public void cleanup(ServerPlayer player) {}
        @Override public BlockPos getMachinePos() { return BlockPos.ZERO; }
    }
}
