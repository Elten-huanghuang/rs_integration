package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.runtime.CraftTickWindow;
import com.huanghuang.rsintegration.crafting.runtime.VanillaCraftingTickBudget;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.Level;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AsyncCraftManagerImmediatePumpTest extends BootstrapTest {

    @BeforeAll
    static void configureEnvironment() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        FMLJavaModLoadingContext context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            assertNotNull(RSIntegrationMod.LOGGER);
        }
    }

    @Test
    void submitAndAdvanceTicksNewChainBeforeReturning() {
        AsyncCraftManager manager = AsyncCraftManager.getInstance();
        AsyncCraftChain chain = mock(AsyncCraftChain.class);
        MinecraftServer server = mock(MinecraftServer.class);
        UUID craftId = UUID.randomUUID();
        AtomicBoolean done = new AtomicBoolean();

        when(server.getTickCount()).thenReturn(123456);
        when(chain.getCraftId()).thenReturn(craftId);
        when(chain.getPlayerId()).thenReturn(UUID.randomUUID());
        when(chain.stepsCount()).thenReturn(2);
        when(chain.isDone()).thenAnswer(ignored -> done.get());
        doAnswer(ignored -> {
            done.set(true);
            return true;
        }).when(chain).tick(any(VanillaCraftingTickBudget.ChainAllowance.class),
                any(BooleanSupplier.class));

        assertTrue(manager.submitAndAdvance(chain, server));
        verify(chain).tick(any(VanillaCraftingTickBudget.ChainAllowance.class),
                any(BooleanSupplier.class));
        assertNull(manager.getCraft(craftId));
    }

    @ParameterizedTest
    @CsvSource({"8, true", "1, false"})
    void manualPrefixSettlesImmediatelyAndNeverDeliversTheSameOutputTwice(int stackBudget, boolean completed)
            throws ReflectiveOperationException {
        var manager = AsyncCraftManager.getInstance();
        var server = mock(MinecraftServer.class);
        var level = mock(ServerLevel.class);
        var player = mock(ServerPlayer.class);
        var players = mock(PlayerList.class);
        var recipes = mock(RecipeManager.class);
        var playerId = UUID.randomUUID();
        var inventory = new Inventory(player);
        var material = Items.OAK_LOG;
        ItemStack planks = new ItemStack(Items.OAK_PLANKS, 4);
        ItemStack sticks = new ItemStack(Items.STICK, 4);
        var first = new ShapelessRecipe(new ResourceLocation("test", "immediate_planks"), "",
                CraftingBookCategory.MISC, planks, NonNullList.of(Ingredient.EMPTY, Ingredient.of(material)));
        var second = new ShapelessRecipe(new ResourceLocation("test", "immediate_sticks"), "",
                CraftingBookCategory.MISC, sticks, NonNullList.of(Ingredient.EMPTY, Ingredient.of(material)));

        when(server.getTickCount()).thenReturn(42_000 + stackBudget);
        when(server.isSameThread()).thenReturn(true);
        when(server.getPlayerList()).thenReturn(players);
        when(server.overworld()).thenReturn(level);
        when(players.getPlayer(playerId)).thenReturn(player);
        when(player.getServer()).thenReturn(server);
        when(player.serverLevel()).thenReturn(level);
        when(player.level()).thenReturn(level);
        when(player.blockPosition()).thenReturn(BlockPos.ZERO);
        when(level.hasChunkAt(BlockPos.ZERO)).thenReturn(true);
        when(player.getUUID()).thenReturn(playerId);
        when(player.getName()).thenReturn(Component.literal("备料测试"));
        when(player.getInventory()).thenReturn(inventory);
        var menu = new InventoryMenu(inventory, true, player);
        var menuField = Player.class.getField("inventoryMenu");
        menuField.setAccessible(true);
        menuField.set(player, menu);
        player.containerMenu = menu;
        when(level.getRecipeManager()).thenReturn(recipes);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        doReturn(Optional.of(first)).when(recipes).byKey(first.getId());
        doReturn(Optional.of(second)).when(recipes).byKey(second.getId());
        inventory.setItem(0, new ItemStack(material, 2));

        var firstProjection = ImmutableRecipeGraphProjector.projectCraftingRecipe(first, planks);
        var secondProjection = ImmutableRecipeGraphProjector.projectCraftingRecipe(second, sticks);
        var published = new ImmutableRecipeGraph(Map.of(firstProjection.output(), List.of(firstProjection),
                secondProjection.output(), List.of(secondProjection)));
        var settle = RSIntegrationConfig.CRAFTING_SETTLEMENT_STACKS_PER_TICK;
        int previousStackBudget = settle.get();
        try (var projector = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            settle.set(stackBudget);
            projector.when(() -> ImmutableRecipeGraphProjector.capture(level)).thenReturn(published);
            var missing = new ArrayList<String>();
            var prefix = CraftPlanningApplicationService.planImmediateMaterials(List.of(planks, sticks),
                    Map.of(new StackKey(material, null), 2L), level, missing);
            assertTrue(missing.isEmpty());
            assertEquals(2, prefix.nodes().size());

            var window = new CraftTickWindow(server.getTickCount(), System.nanoTime(), Long.MAX_VALUE, 10);
            assertEquals(completed, manager.completeWorkbenchPrefix(player, prefix, null, ignored -> window));
            assertNull(manager.getChain(player));
            assertEquals(0, inventory.items.stream().filter(stack -> stack.is(material)).mapToInt(ItemStack::getCount).sum());
            assertEquals(4, inventory.items.stream().filter(stack -> stack.is(Items.OAK_PLANKS)).mapToInt(ItemStack::getCount).sum());
            assertEquals(4, inventory.items.stream().filter(stack -> stack.is(Items.STICK)).mapToInt(ItemStack::getCount).sum());
        } finally {
            settle.set(previousStackBudget);
        }
    }
}
