package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.advancement.RecursiveCraftAdvancement;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.feature.doll.client.DollCurioRenderer;
import com.huanghuang.rsintegration.feature.doll.client.DollFlightClient;
import com.huanghuang.rsintegration.feature.doll.client.DollTitleClient;
import com.huanghuang.rsintegration.feature.doll.client.DollTooltipClient;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.huanghuang.rsintegration.util.CuriosAccess;
import io.netty.buffer.Unpooled;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.critereon.DeserializationContext;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootDataManager;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.VanillaIngredientSerializer;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementEarnEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementProgressEvent;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

import javax.imageio.ImageIO;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DollBlockTest extends BootstrapTest {
    private static DollBlock dollBlock;
    private static DollBlockItem dollItem;
    private static DecorativeDollBlock kkBlock;
    private static BlockItem kkItem;
    private static BlockItem lovinItem;

    @BeforeAll static void createDollInstances() {
        var blocks = (ForgeRegistry<Block>) ForgeRegistries.BLOCKS;
        var items = (ForgeRegistry<Item>) ForgeRegistries.ITEMS;
        boolean bLock = blocks.isLocked(), iLock = items.isLocked();
        blocks.unfreeze(); items.unfreeze();
        try {
            RsiTestKit.call(BuiltInRegistries.BLOCK, "unfreeze"); RsiTestKit.call(BuiltInRegistries.ITEM, "unfreeze");
            ResourceLocation id = ModItems.HUANG_LOVE_DOLL.getId();
            dollBlock = blocks.containsKey(id) ? (DollBlock) blocks.getValue(id) : new DollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion());
            if (!blocks.containsKey(id)) blocks.register(id, dollBlock);
            dollItem = items.containsKey(id) ? (DollBlockItem) items.getValue(id) : new DollBlockItem(dollBlock, new Item.Properties());
            if (!items.containsKey(id)) items.register(id, dollItem);
            ResourceLocation kkId = ModItems.KK_DOLL.getId();
            kkBlock = blocks.containsKey(kkId) ? (DecorativeDollBlock) blocks.getValue(kkId)
                    : new DecorativeDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion());
            if (!blocks.containsKey(kkId)) blocks.register(kkId, kkBlock);
            kkItem = items.containsKey(kkId) ? (BlockItem) items.getValue(kkId) : new BlockItem(kkBlock, new Item.Properties());
            if (!items.containsKey(kkId)) items.register(kkId, kkItem);
            ResourceLocation lovinId = ModItems.LOVIN_DOLL.getId();
            if (!blocks.containsKey(lovinId)) blocks.register(lovinId,
                    new LovinDollBlock(BlockBehaviour.Properties.copy(Blocks.WHITE_WOOL).noOcclusion()));
            if (!items.containsKey(lovinId)) items.register(lovinId,
                    new BlockItem(blocks.getValue(lovinId), new Item.Properties()));
            lovinItem = (BlockItem) items.getValue(lovinId);
        } finally {
            BuiltInRegistries.ITEM.freeze(); BuiltInRegistries.BLOCK.freeze();
            if (iLock) items.freeze(); if (bLock) blocks.freeze();
        }
        RsiTestKit.call(ModItems.HUANG_LOVE_DOLL, "updateReference", items);
        RsiTestKit.call(ModItems.KK_DOLL, "updateReference", items);
        RsiTestKit.call(ModItems.LOVIN_DOLL, "updateReference", items);
    }

    @Test void dollBlockSupportsHorizontalRotationMirrorShapesAndRenderMode() {
        BlockState n = dollBlock.defaultBlockState();
        assertEquals(Direction.NORTH, n.getValue(DollBlock.FACING)); assertFalse(n.getValue(DollBlock.LAUGHING));
        assertEquals(DollDisplayStyle.NORMAL, n.getValue(DollBlock.STYLE));
        assertEquals(RenderShape.MODEL, dollBlock.getRenderShape(n));
        assertEquals(RenderShape.ENTITYBLOCK_ANIMATED, dollBlock.getRenderShape(n.setValue(DollBlock.LAUGHING, true)));
        for (var s : List.of(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.MINI, DollDisplayStyle.BIG)) {
            assertEquals(RenderShape.ENTITYBLOCK_ANIMATED, dollBlock.getRenderShape(n.setValue(DollBlock.STYLE, s)));
        }
        assertEquals(Direction.EAST, dollBlock.rotate(n, Rotation.CLOCKWISE_90).getValue(DollBlock.FACING));
        assertEquals(Direction.SOUTH, dollBlock.rotate(n, Rotation.CLOCKWISE_180).getValue(DollBlock.FACING));
        assertEquals(Direction.WEST, dollBlock.rotate(n, Rotation.COUNTERCLOCKWISE_90).getValue(DollBlock.FACING));
        assertEquals(Direction.SOUTH, dollBlock.mirror(n, Mirror.LEFT_RIGHT).getValue(DollBlock.FACING));
        for (Direction d : Direction.Plane.HORIZONTAL) assertFalse(dollBlock.getShape(n.setValue(DollBlock.FACING, d), EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty()).isEmpty());
    }

    @Test void anvilCustomNamesMapToExpectedDisplayStylesAndPersistOnBlockEntity() {
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("Dinnerbone"));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("  grumm "));
        assertEquals(DollDisplayStyle.UPSIDE_DOWN, DollDisplayStyle.fromRawName("Grumm 晃晃玩偶"));
        for (String m : List.of("迷你", "Mini", "晃晃玩偶+MiNi", "晃晃玩偶 Big + mini")) assertEquals(DollDisplayStyle.MINI, DollDisplayStyle.fromRawName(m));
        for (String b : List.of("Big", "giant", "巨无霸", "大", "晃晃玩偶【巨无霸】")) assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromRawName(b));
        for (String n : List.of("晃晃", "minimap bigger mini2 大冒险")) assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName(n));
        assertEquals(DollDisplayStyle.NORMAL, DollDisplayStyle.fromRawName(null));
        assertEquals(2.0F, DollDisplayStyle.BIG.scale()); assertEquals(0.55F, DollDisplayStyle.MINI.scale()); assertTrue(DollDisplayStyle.UPSIDE_DOWN.isUpsideDown());

        ItemStack named = new ItemStack(dollItem); named.setHoverName(Component.literal("晃晃玩偶 + Big"));
        assertEquals(DollDisplayStyle.BIG, DollDisplayStyle.fromStack(named));
        BlockEntityType<?> type = mock(BlockEntityType.class); BlockState big = dollBlock.defaultBlockState().setValue(DollBlock.STYLE, DollDisplayStyle.BIG);
        DollBlockEntity doll = new DollBlockEntity(type, BlockPos.ZERO, big); doll.setCustomName(Component.literal("Big"));
        CompoundTag saved = new CompoundTag(); doll.saveAdditional(saved);
        DollBlockEntity rest = new DollBlockEntity(type, BlockPos.ZERO, big); rest.load(saved);
        assertEquals("Big", rest.getCustomName().getString());
        AABB b = doll.getRenderBoundingBox(); assertTrue(b.getXsize() >= 2.0 && b.getYsize() >= 2.0 && b.getZsize() >= 2.0);
    }

    @Test void sharedDollNameStoragePreservesLegacyMobIdentityAndClearsMissingFields() {
        BlockEntityType<?> type = mock(BlockEntityType.class);
        var state = dollBlock.defaultBlockState();
        var original = new MobModelDollBlockEntity(type, BlockPos.ZERO, state);
        var id = ResourceLocation.parse("minecraft:cow");
        var name = Component.literal("Mini");
        original.setEntityId(id);
        original.setCustomName(name);
        var saved = new CompoundTag();
        original.saveAdditional(saved);
        assertEquals(id.toString(), saved.getString(MobModelDollData.ENTITY_ID_TAG));
        assertEquals(name, Component.Serializer.fromJson(saved.getString("CustomName")));
        var restored = new MobModelDollBlockEntity(type, BlockPos.ZERO, state);
        restored.load(saved);
        assertEquals(id, restored.entityId());
        assertEquals(name, restored.getCustomName());
        assertEquals(name, restored.getName());
        assertEquals(saved.getString("CustomName"), restored.getUpdateTag().getString("CustomName"));
        restored.load(new CompoundTag());
        assertNull(restored.entityId());
        assertNull(restored.getCustomName());
        assertEquals(state.getBlock().getName(), restored.getName());
        var decorative = new DollBlockEntity(type, BlockPos.ZERO, state);
        decorative.load(saved);
        assertEquals(name, decorative.getCustomName());
        decorative.load(new CompoundTag());
        assertNull(decorative.getCustomName());
    }

    @Test void dollBlockItemUsesCuriosInsteadOfOccupyingVanillaHelmetSlot() { assertFalse(dollItem instanceof Equipable); }

    @Test void eachDollAddsOneSlotOnlyWhenWornInAFunctionalHeadSlot() {
        var player = mock(ServerPlayer.class);
        var curio = new DollCurioItem();
        try (var api = mockStatic(CuriosApi.class)) {
            for (var item : List.of(dollItem, kkItem)) {
                var stack = new ItemStack(item).setHoverName(Component.literal("Mini"));
                var uuid = UUID.randomUUID();
                var modifiers = curio.getAttributeModifiers(new SlotContext("head", player, 0, false, true), uuid, stack);
                api.verify(() -> CuriosApi.addSlotModifier(same(modifiers), eq("head"), eq(uuid), eq(1.0D),
                        eq(AttributeModifier.Operation.ADDITION)));
                curio.getAttributeModifiers(new SlotContext("head", player, 0, true, true), uuid, stack);
                curio.getAttributeModifiers(new SlotContext("curio", player, 0, false, true), uuid, stack);
                api.verifyNoMoreInteractions();
            }
        }
    }

    @Test void onlyTheLowestVisibleDollSlotRenders() {
        var player = mock(ServerPlayer.class);
        var inventory = mock(ICuriosItemHandler.class);
        var first = new SlotContext("head", player, 0, false, true);
        var second = new SlotContext("head", player, 1, false, true);
        var huang = new ItemStack(dollItem);
        var kk = new ItemStack(kkItem);
        var head = curiosSlots(List.of(huang, kk), List.of(ItemStack.EMPTY, ItemStack.EMPTY));
        var renders = NonNullList.withSize(2, true);
        when(head.getRenders()).thenReturn(renders);
        when(inventory.getCurios()).thenReturn(Map.of("head", head));
        try (var api = mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
            assertTrue(DollCurioRenderer.shouldRender(first));
            assertFalse(DollCurioRenderer.shouldRender(second));

            when(head.getStacks().getStackInSlot(0)).thenReturn(kk);
            when(head.getStacks().getStackInSlot(1)).thenReturn(huang);
            assertFalse(DollCurioRenderer.shouldRender(second));
            renders.set(0, false);
            assertTrue(DollCurioRenderer.shouldRender(second));
            renders.set(0, true);
            when(head.getCosmeticStacks().getStackInSlot(0)).thenReturn(new ItemStack(Items.DIAMOND_HELMET));
            assertTrue(DollCurioRenderer.shouldRender(second));

            when(head.getStacks().getStackInSlot(0)).thenReturn(ItemStack.EMPTY);
            when(head.getCosmeticStacks().getStackInSlot(0)).thenReturn(kk);
            assertFalse(DollCurioRenderer.shouldRender(second));
            when(head.getCosmeticStacks().getStackInSlot(0)).thenReturn(ItemStack.EMPTY);
            assertTrue(DollCurioRenderer.shouldRender(second));
        }
    }

    @Test void dollCanOnlyBeEquippedOnceAcrossFunctionalAndCosmeticSlots() {
        ServerPlayer player = mock(ServerPlayer.class); ICuriosItemHandler inv = mock(ICuriosItemHandler.class);
        ItemStack doll = new ItemStack(dollItem), ren = doll.copy(); ren.setHoverName(Component.literal("Mini"));
        DollCurioItem curio = new DollCurioItem();
        var func = Map.of("head", curiosSlots(List.of(doll, ItemStack.EMPTY), List.of(ItemStack.EMPTY, ItemStack.EMPTY)),
                "curio", curiosSlots(List.of(ItemStack.EMPTY), List.of(ItemStack.EMPTY)));
        var cosm = Map.of("head", curiosSlots(List.of(ItemStack.EMPTY, ItemStack.EMPTY), List.of(ren, ItemStack.EMPTY)));
        try (var api = mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inv));
            when(inv.getCurios()).thenReturn(func);
            assertTrue(curio.canEquip(new SlotContext("head", player, 0, false, true), ren));
            assertFalse(curio.canEquip(new SlotContext("head", player, 1, false, true), ren));
            assertFalse(curio.canEquip(new SlotContext("curio", player, 0, false, true), ren));
            assertFalse(curio.canEquip(new SlotContext("head", player, 0, true, true), ren));
            when(inv.getCurios()).thenReturn(cosm);
            assertTrue(curio.canEquip(new SlotContext("head", player, 0, true, true), doll));
            assertFalse(curio.canEquip(new SlotContext("head", player, 1, true, true), doll));
            assertFalse(curio.canEquip(new SlotContext("head", player, 0, false, true), doll));
            assertFalse(curio.canEquip(new SlotContext("curio", player, 0, true, true), doll));
        }
    }

    @Test void unequippedDollsDoNotBlockEquippingOneDoll() {
        ServerPlayer p = mock(ServerPlayer.class); Inventory car = new Inventory(p); car.add(new ItemStack(dollItem, 8)); when(p.getInventory()).thenReturn(car);
        ICuriosItemHandler inv = mock(ICuriosItemHandler.class);
        var slots = curiosSlots(List.of(new ItemStack(Items.DIAMOND_HELMET), ItemStack.EMPTY), List.of(ItemStack.EMPTY, ItemStack.EMPTY));
        when(inv.getCurios()).thenReturn(Map.of("head", slots));
        DollCurioItem curio = new DollCurioItem();
        try (var api = mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(p)).thenReturn(LazyOptional.of(() -> inv));
            assertTrue(curio.canEquip(new SlotContext("head", p, 1, false, true), new ItemStack(dollItem)));
            assertTrue(curio.canEquip(new SlotContext("head", p, 0, true, true), new ItemStack(dollItem)));
            api.when(() -> CuriosApi.getCuriosInventory(p)).thenReturn(LazyOptional.empty());
            assertTrue(curio.canEquip(new SlotContext("head", p, 0, false, true), new ItemStack(dollItem)));
        }
    }

    @Test void flightRequiresTheVanillaAdvancementAndAFunctionalHeadSlot() {
        PlayerAdvancements prog = mock(PlayerAdvancements.class); Advancement el = mock(Advancement.class); AdvancementProgress ep = mock(AdvancementProgress.class);
        when(prog.getOrStartProgress(el)).thenReturn(ep);
        assertFalse(DollFlight.completed(prog, null)); assertFalse(DollFlight.completed(prog, el));
        when(ep.isDone()).thenReturn(true); assertTrue(DollFlight.completed(prog, el));
        ServerPlayer p = mock(ServerPlayer.class); ICuriosItemHandler inv = mock(ICuriosItemHandler.class);
        var cosm = curiosSlots(List.of(ItemStack.EMPTY), List.of(new ItemStack(dollItem)));
        var eq = curiosSlots(List.of(new ItemStack(dollItem)), List.of(ItemStack.EMPTY));
        try (var api = mockStatic(CuriosApi.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(p)).thenReturn(LazyOptional.of(() -> inv));
            when(inv.getCurios()).thenReturn(Map.of("head", cosm, "curio", eq)); assertFalse(DollCurioItem.isWearingDoll(p));
            when(inv.getCurios()).thenReturn(Map.of("head", eq)); assertTrue(DollCurioItem.isWearingDoll(p));
        }
    }

    @Test void removingTheDollRevokesOnlyItsOwnFlightGrant() {
        ServerPlayer p = mock(ServerPlayer.class); Abilities a = new Abilities(); when(p.getAbilities()).thenReturn(a);
        assertTrue(DollFlight.updateGrant(p, true)); assertTrue(a.mayfly); assertFalse(DollFlight.updateGrant(p, true));
        a.flying = true; assertTrue(DollFlight.updateGrant(p, false)); assertFalse(a.mayfly); assertFalse(a.flying);
        a.mayfly = true; a.flying = true; assertFalse(DollFlight.updateGrant(p, true)); assertFalse(DollFlight.updateGrant(p, false));
        assertTrue(a.mayfly); assertTrue(a.flying);
        a.mayfly = false; assertTrue(DollFlight.updateGrant(p, true)); when(p.isCreative()).thenReturn(true);
        assertFalse(DollFlight.updateGrant(p, false)); assertTrue(a.mayfly);
    }

    @Test void respawnDoesNotTransferOwnershipOfAFlightGrant() {
        ServerPlayer oldP = mock(ServerPlayer.class), newP = mock(ServerPlayer.class);
        when(oldP.getAbilities()).thenReturn(new Abilities()); assertTrue(DollFlight.updateGrant(oldP, true));
        DollFlight.onClone(new PlayerEvent.Clone(newP, oldP, true)); assertFalse(DollFlight.updateGrant(oldP, false));
        Abilities na = new Abilities(); na.mayfly = true; when(newP.getAbilities()).thenReturn(na);
        assertFalse(DollFlight.updateGrant(newP, false)); assertTrue(na.mayfly);
    }

    @Test void dollFlightStateRoundTripsForTheTrackedEntity() {
        var u = new DollFlightSync.Update(731, DollFlightSync.State.FLYING);
        RsiTestKit.roundTripAndSha256(u, buf -> DollFlightSync.encode(u, buf), DollFlightSync::decode);
    }

    @Test void skipLifeAwardsOneDollOnlyOnce() {
        ServerPlayer p = mock(ServerPlayer.class); p.connection = mock(ServerGamePacketListenerImpl.class);
        Inventory inv = new Inventory(p); when(p.getInventory()).thenReturn(inv); when(p.getPersistentData()).thenReturn(new CompoundTag());
        Advancement other = Advancement.Builder.advancement().build(ResourceLocation.fromNamespaceAndPath("rs_integration", "other"));
        Advancement skip = Advancement.Builder.advancement().build(ResourceLocation.fromNamespaceAndPath("rs_integration", "skip_life"));
        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(p, other)); assertTrue(inv.isEmpty());
        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(p, skip));
        RecursiveCraftAdvancement.onAdvancementEarned(new AdvancementEarnEvent(p, skip));
        assertEquals(1, inv.countItem(dollItem));
    }

    @Test void laughAnimationProducesInhaleBendHoldBellyAndSmoothReturn() {
        int dur = DollBlockEntity.LAUGH_DURATION_TICKS;
        assertEquals(DollLaughAnimation.Pose.IDLE, DollLaughAnimation.sample(-1.0F, dur));
        assertEquals(DollLaughAnimation.Pose.IDLE, DollLaughAnimation.sample(dur, dur));
        assertTrue(DollLaughAnimation.sample(3.5F, dur).torsoBendForwardDeg() < 0.0F);
        var peak = DollLaughAnimation.sample(18.0F, dur); assertTrue(peak.torsoBendForwardDeg() > 15.0F && peak.armInwardDeg() > 20.0F);
        var end = DollLaughAnimation.sample(79.5F, dur); assertTrue(Math.abs(end.torsoBendForwardDeg()) < 2.0F && Math.abs(end.armInwardDeg()) < 2.0F);
    }

    @Test void contagiousLaughSchedulingHonorsDepthLimitDeduplicationAndAudioBounds() {
        BlockState idle = dollBlock.defaultBlockState(); DollBlockEntity doll = new DollBlockEntity(mock(BlockEntityType.class), BlockPos.ZERO, idle);
        assertFalse(doll.scheduleContagiousLaugh(idle, 6, 0));
        assertFalse(doll.scheduleContagiousLaugh(idle, 6, DollBlockEntity.MAX_CONTAGION_DEPTH + 1));
        assertFalse(doll.scheduleContagiousLaugh(idle.setValue(DollBlock.LAUGHING, true), 6, 1));
        assertTrue(doll.scheduleContagiousLaugh(idle, 8, 1)); assertEquals(8, doll.getPendingLaughDelayTicks());
        assertFalse(doll.scheduleContagiousLaugh(idle, 4, 1));
        RandomSource rnd = RandomSource.create(42L);
        for (int i = 0; i < 32; i++) {
            float pitch = DollBlockEntity.computeContagionPitch(rnd); assertTrue(pitch >= 0.90F && pitch <= 1.12F);
            int near = DollBlockEntity.computeContagionDelayTicks(1.0, rnd), far = DollBlockEntity.computeContagionDelayTicks(4.5, rnd);
            assertTrue(near >= 6 && near <= 10 && far >= 13 && far <= 17);
        }
        assertEquals(1.0F, DollBlockEntity.computeLaughVolume(0)); assertTrue(DollBlockEntity.computeLaughVolume(1) < 1.0F);
        assertTrue(DollBlockEntity.computeLaughVolume(DollBlockEntity.MAX_CONTAGION_DEPTH) >= 0.65F);
    }

    @Test void huangLoveDollAssetsSoundsCuriosLocalizationAndCopyingRecipeExist() throws IOException {
        assertEquals(4, readJson("assets/rs_integration/blockstates/huang_love_doll.json").getAsJsonArray("multipart").size());
        JsonObject bm = readJson("assets/rs_integration/models/block/huang_love_doll.json");
        assertEquals("minecraft:cutout", bm.get("render_type").getAsString());
        assertEquals("rs_integration:block/huang_love_doll", bm.getAsJsonObject("textures").get("skin").getAsString());
        assertEquals("rs_integration:block/huang_love_doll", readJson("assets/rs_integration/models/item/huang_love_doll.json").get("parent").getAsString());
        JsonObject loot = readJson("data/rs_integration/loot_tables/blocks/huang_love_doll.json");
        assertEquals("minecraft:block", loot.get("type").getAsString());
        assertEquals("minecraft:copy_name", loot.getAsJsonArray("pools").get(0).getAsJsonObject().getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonArray("functions").get(0).getAsJsonObject().get("function").getAsString());
        JsonObject ct = readJson("data/curios/tags/items/head.json"); assertFalse(ct.get("replace").getAsBoolean());
        assertEquals("rs_integration:huang_love_doll", ct.getAsJsonArray("values").get(0).getAsString());
        JsonObject cs = readJson("data/rs_integration/curios/entities/doll.json");
        assertEquals("player", cs.getAsJsonArray("entities").get(0).getAsString()); assertEquals("head", cs.getAsJsonArray("slots").get(0).getAsString());
        assertEquals("subtitle.rs_integration.huang_love_doll.laugh", readJson("assets/rs_integration/sounds.json").getAsJsonObject("doll.huang_love_laugh").get("subtitle").getAsString());
        try (InputStream tex = resource("assets/rs_integration/textures/block/huang_love_doll.png");
             InputStream wing = resource("assets/rs_integration/textures/block/huang_love_doll_wing.png");
             InputStream aud = resource("assets/rs_integration/sounds/doll/huang_love_laugh.ogg")) {
            assertNotNull(tex); assertNotNull(wing); assertNotNull(aud); assertTrue(aud.readAllBytes().length > 1000);
        }
        JsonObject zh = readJson("assets/rs_integration/lang/zh_cn.json"), en = readJson("assets/rs_integration/lang/en_us.json");
        assertEquals("晃晃玩偶", zh.get("block.rs_integration.huang_love_doll").getAsString());
        assertEquals("晃晃玩偶", zh.get("item.rs_integration.huang_love_doll").getAsString());
        assertEquals("进奶家门，做奶家人。", zh.get(DollBlockItem.TOOLTIP_KEY).getAsString());
        assertEquals("按住 Shift 阅读故事", zh.get(DollBlockItem.LORE_PREFIX + "expand").getAsString());
        assertEquals("全网呼叫奶家人", zh.get(DollBlockItem.LORE_PREFIX + "title").getAsString());
        assertEquals("晃晃玩偶：捧腹大笑", zh.get("subtitle.rs_integration.huang_love_doll.laugh").getAsString());
        assertEquals("Huang_Love Doll", en.get("block.rs_integration.huang_love_doll").getAsString());
        assertEquals("Huang_Love Doll", en.get("item.rs_integration.huang_love_doll").getAsString());
        assertNotNull(en.get(DollBlockItem.TOOLTIP_KEY)); assertNotNull(en.get(DollBlockItem.LORE_PREFIX + "expand")); assertNotNull(en.get(DollBlockItem.LORE_PREFIX + "title"));
        assertEquals("Huang_Love Doll laughs heartily", en.get("subtitle.rs_integration.huang_love_doll.laugh").getAsString());
        for (int l = 1; l <= DollBlockItem.LORE_LINE_COUNT; l++) { String k = DollBlockItem.LORE_PREFIX + l; assertNotNull(zh.get(k)); assertNotNull(en.get(k)); }
        String pfx = "item.rs_integration.huang_love_doll.ability.";
        var keys = zh.keySet().stream().filter(k -> k.startsWith(pfx)).sorted().toList();
        assertFalse(keys.isEmpty()); assertEquals(keys, en.keySet().stream().filter(k -> k.startsWith(pfx)).sorted().toList());

        JsonObject rj = readJson("data/rs_integration/recipes/huang_love_doll.json");
        assertEquals("minecraft:crafting_shapeless", rj.get("type").getAsString());
        if (CraftingHelper.getID(VanillaIngredientSerializer.INSTANCE) == null) CraftingHelper.register(ResourceLocation.fromNamespaceAndPath("minecraft", "item"), VanillaIngredientSerializer.INSTANCE);
        ShapelessRecipe rec = RecipeSerializer.SHAPELESS_RECIPE.fromJson(ResourceLocation.fromNamespaceAndPath("rs_integration", "huang_love_doll"), rj);
        assertEquals(3, rec.getIngredients().size()); assertTrue(rec.getIngredients().get(0).test(new ItemStack(dollItem)));
        assertEquals("minecraft:wool", rec.getIngredients().get(1).toJson().getAsJsonObject().get("tag").getAsString());
        assertTrue(rec.getIngredients().get(2).test(new ItemStack(Items.STRING))); assertTrue(rec.canCraftInDimensions(2, 2));
        ItemStack res = rec.getResultItem(RegistryAccess.EMPTY); assertTrue(res.is(dollItem)); assertEquals(2, res.getCount());
    }

    @Test void commonDollClassesRemainDedicatedServerAndNoCuriosSafe() throws IOException {
        for (Class<?> c : List.of(DecorativeDollBlock.class, DollBlock.class, DollBlockItem.class, DollBlockEntity.class, NamedDollBlockEntity.class, MobModelDollBlockEntity.class,
                DollCopyRecipe.class, GooseCopyRecipe.class, LovinCopyRecipe.class, DollRegistry.class, DollLaughAnimation.class,
                DollDisplayStyle.class, DollFlight.class, DollFlightSync.class, DollPlayerSync.class, DollWardenVision.class, DollVisionUnlock.class, DollVisionSync.class,
                DollTitle.class, DollTitles.class, DollTitles.Update.class, DollAdvancements.class)) {
            String bc = readBytecodeConstants(c);
            assertFalse(bc.contains("net/minecraft/client/"), c.getSimpleName()); assertFalse(bc.contains("top/theillusivec4/curios/"), c.getSimpleName());
        }
        assertFalse(readBytecodeConstants(DollClientSetup.class).contains("top/theillusivec4/curios/"));
    }

    @Test void lovinSeparatesVisibilityFromFunctionalHeadSlotAndReload() {
        var player = mock(ServerPlayer.class);
        var inventory = mock(ICuriosItemHandler.class);
        var lovin = new ItemStack(lovinItem).setHoverName(Component.literal("Mini"));
        var head = curiosSlots(List.of(lovin, ItemStack.EMPTY), List.of(ItemStack.EMPTY, ItemStack.EMPTY));
        var renders = NonNullList.withSize(2, true);
        when(head.getRenders()).thenReturn(renders);
        when(inventory.getCurios()).thenReturn(Map.of("head", head));
        var first = new SlotContext("head", player, 0, false, true);
        var second = new SlotContext("head", player, 1, false, true);
        var curio = new DollCurioItem();
        UUID id = UUID.randomUUID();
        try (var api = mockStatic(CuriosApi.class); var gate = mockStatic(LovinGate.class)) {
            api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
            api.when(() -> CuriosApi.getSlotUuid(first)).thenReturn(id);
            assertTrue(DollCurioItem.wearingLovin(player));
            assertFalse(DollCurioItem.isWearingDoll(player));
            assertFalse(curio.canEquip(first, lovin));
            DollCurioItem.refreshLovinSlot(player);
            verify(head).removeModifier(id);
            gate.when(LovinGate::active).thenReturn(true);
            gate.when(() -> LovinGate.active(player)).thenReturn(true);
            DollCurioItem.refreshLovinSlot(player);
            verify(head).addTransientModifier(argThat(m -> id.equals(m.getId()) && m.getAmount() == 1.0));
            assertTrue(curio.canEquip(first, lovin));
            assertFalse(curio.canEquip(second, new ItemStack(lovinItem)));
            curio.curioTick(first, lovin);
            verify(player, never()).getEffect(MobEffects.SATURATION);
            when(head.getStacks().getStackInSlot(1)).thenReturn(new ItemStack(dollItem));
            assertTrue(DollCurioItem.lovinFirst(player));
            assertFalse(DollCurioRenderer.shouldRender(second));
            renders.set(0, false);
            assertFalse(DollCurioItem.lovinFirst(player));
            assertTrue(DollCurioItem.wearingLovin(player));
            assertTrue(DollCurioRenderer.shouldRender(second));
            when(head.getStacks().getStackInSlot(0)).thenReturn(ItemStack.EMPTY);
            when(head.getCosmeticStacks().getStackInSlot(0)).thenReturn(lovin);
            assertFalse(DollCurioItem.wearingLovin(player));
            assertTrue(DollCurioItem.lovinFirst(player));
            assertFalse(DollCurioRenderer.shouldRender(second));
        }
    }

    @Test void lovinModelsAndLootUseTheSameNamedDoll() throws IOException {
        String assets = "assets/rs_integration/";
        String model = "rs_integration:block/lovin_doll";
        assertEquals(model, readJson(assets + "models/item/lovin_doll.json").get("parent").getAsString());
        var block = readJson(assets + "models/block/lovin_doll.json");
        assertEquals("rs_integration:block/huang_love_doll", block.get("parent").getAsString());
        assertEquals(model, block.getAsJsonObject("textures").get("skin").getAsString());
        var facing = readJson(assets + "blockstates/lovin_doll.json").getAsJsonArray("multipart");
        assertEquals(4, facing.size());
        for (var part : facing) assertEquals(model,
                part.getAsJsonObject().getAsJsonObject("apply").get("model").getAsString());
        var loot = readJson("data/rs_integration/loot_tables/blocks/lovin_doll.json")
                .getAsJsonArray("pools").get(0).getAsJsonObject().getAsJsonArray("entries").get(0).getAsJsonObject();
        assertEquals("rs_integration:lovin_doll", loot.get("name").getAsString());
        assertEquals("minecraft:copy_name", loot.getAsJsonArray("functions").get(0).getAsJsonObject()
                .get("function").getAsString());
        try (var skin = resource(assets + "textures/block/lovin_doll.png");
             var wing = resource(assets + "textures/block/lovin_doll_wing.png")) {
            assertEquals(64, ImageIO.read(skin).getWidth());
            assertEquals(16, ImageIO.read(wing).getWidth());
        }
    }

    @Nested class Phoebe {
        private final List<Integer> goals = List.of(5, 10, 20, 5, 10, 20, 15, 25);

        private CompoundTag diary(String aspect, String... ids) {
            CompoundTag diary = new CompoundTag(), themes = new CompoundTag(), entry = new CompoundTag();
            diary.putBoolean("Initialized", true);
            diary.putUUID("JourneyId", UUID.randomUUID());
            diary.put("Requirements", themes);
            themes.put(aspect, entry);
            var completed = new ListTag();
            for (String id : ids) completed.add(StringTag.valueOf(id));
            var remaining = new ListTag();
            remaining.add(StringTag.valueOf("example:unfinished"));
            entry.put("Biomes", remaining);
            entry.put("Structures", new ListTag());
            entry.put("CompletedBiomes", completed);
            entry.put("CompletedStructures", completed.copy());
            return diary;
        }

        @Test void rerollsPreserveDistinctIdsWithoutLeakingEncryptedNames() {
            var saved = new CompoundTag();
            var progress = new PhoebeProgress(saved);
            assertFalse(PhoebeJourney.merge(new CompoundTag(), progress));
            assertFalse(progress.pending());
            var first = diary("flourishing", "a:river", "a:river", "b:river", "bad ID");
            first.putInt("Version", 999);
            assertTrue(PhoebeJourney.merge(first, progress));
            assertTrue(progress.pending());
            assertTrue(PhoebeProgress.visible(progress.biomes(), 0).isEmpty());
            var replay = new PhoebeProgress(saved.copy());
            assertTrue(replay.pending());
            replay.gifted();
            assertTrue(PhoebeJourney.merge(diary("abyss", "b:river", "c:sea"), replay));
            assertFalse(replay.pending());
            assertEquals(3, replay.biomes().size());
            assertEquals(3, replay.structures().size());
            assertEquals(List.of("a:river", "b:river"), PhoebeProgress.visible(replay.biomes(), 1)
                    .stream().map(ResourceLocation::toString).toList());
            assertEquals(2, PhoebeProgress.visible(replay.structures(), 2).size());
            assertFalse(PhoebeJourney.merge(diary("unknown", "d:lost"), replay));
            assertEquals(3, replay.biomes().size());
            assertEquals(0, new PhoebeProgress(new CompoundTag()).biomes().size());
        }

        @Test void effectiveWitnessesAndCustomMilestonesUnlockTheFinalTitle() {
            var progress = new PhoebeProgress(new CompoundTag());
            var journal = diary("underworld", "minecraft:plains");
            journal.putInt("Witnesses", 31);
            journal.putInt("ForcedWitnesses", 32);
            journal.putInt("ForcedMalices", 1);
            PhoebeJourney.merge(journal, progress);
            assertEquals(3, progress.unlock(true, true, goals, PhoebeJourney.ALL));
            var tiny = List.of(1, 1, 1, 1, 1, 1, 1, 1);
            assertEquals(1023, progress.unlock(false, false, tiny, PhoebeJourney.ALL));
            journal.putInt("Witnesses", 1);
            journal.putInt("ForcedMalices", 0);
            PhoebeJourney.merge(journal, progress);
            assertEquals(4095, progress.unlock(false, false, tiny, PhoebeJourney.ALL));
            assertEquals(4095, progress.unlock(false, false, goals, PhoebeJourney.ALL));
        }

        private PhoebeState state(int b, int s, PhoebeState.Rules rules) {
            return new PhoebeState(true, 3, PhoebeState.AUTO, b, s, rules,
                    List.of(ResourceLocation.fromNamespaceAndPath("a", "river")), List.of());
        }

        @Test void strictThresholdsCapsAndOwnerPacketRoundTrip() {
            var rules = new PhoebeState.Rules(1, 20, .25, 5, 10, 2, 10, 1, goals);
            assertEquals(0, state(10, 11, rules).looting());
            assertEquals(0, state(11, 10, rules).slots());
            assertEquals(2, state(11, 0, rules).looting());
            assertEquals(1, state(0, 11, rules).slots());
            assertEquals(20, state(25, 11, rules).speed());
            assertEquals(5, state(11, 25, rules).luck());
            var custom = state(30, 12, new PhoebeState.Rules(2, 0, 0, 5, 8, 0, 8, 3, goals));
            assertEquals(60, custom.speed());
            assertEquals(0, custom.luck());
            assertEquals(0, custom.looting());
            assertEquals(3, custom.slots());
            assertEquals(1, custom.shown());
            assertFalse(custom.available(32));
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                custom.encode(buf);
                assertEquals(custom, PhoebeState.decode(buf));
                assertFalse(buf.isReadable());
            } finally {
                buf.release();
            }
        }

        @Test void unequipRemovesOnlyPhoebeBonusesAndReturnsTruncatedCosmeticsOnce() {
            var player = mock(ServerPlayer.class);
            var speed = new AttributeInstance(Attributes.MOVEMENT_SPEED, ignored -> {});
            var luck = new AttributeInstance(Attributes.LUCK, ignored -> {});
            var other = new AttributeModifier(UUID.randomUUID(), "other", 1, AttributeModifier.Operation.ADDITION);
            luck.addTransientModifier(other);
            when(player.getAttribute(Attributes.MOVEMENT_SPEED)).thenReturn(speed);
            when(player.getAttribute(Attributes.LUCK)).thenReturn(luck);
            var inventory = mock(ICuriosItemHandler.class);
            var hat = new ItemStack(Items.LEATHER_HELMET);
            var group = curiosSlots(List.of(ItemStack.EMPTY, ItemStack.EMPTY), List.of(ItemStack.EMPTY, hat));
            var modifiers = new HashMap<UUID, AttributeModifier>();
            modifiers.put(other.getId(), other);
            when(group.getModifiers()).thenReturn(modifiers);
            when(inventory.getCurios()).thenReturn(Map.of("curio", group));
            doAnswer(call -> {
                AttributeModifier modifier = call.getArgument(0);
                return modifiers.put(modifier.getId(), modifier);
            }).when(group).addTransientModifier(any());
            doAnswer(call -> modifiers.remove((UUID) call.getArgument(0))).when(group).removeModifier(any());
            when(group.getCosmeticStacks().getSlots()).thenAnswer(call -> modifiers.size());
            var equipped = state(20, 12, new PhoebeState.Rules(1, 20, .25, 5, 10, 2, 10, 1, goals));
            try (var api = mockStatic(CuriosApi.class); var delivery = mockStatic(ItemHandlerHelper.class)) {
                api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
                PhoebeEffects.apply(player, equipped);
                PhoebeEffects.apply(player, equipped);
                assertEquals(2, modifiers.size());
                assertEquals(speed.getBaseValue() * 1.2, speed.getValue(), 1e-6);
                assertEquals(4, luck.getValue());
                PhoebeEffects.apply(player, null);
                PhoebeEffects.apply(player, null);
                assertEquals(Map.of(other.getId(), other), modifiers);
                assertEquals(speed.getBaseValue(), speed.getValue());
                assertEquals(1, luck.getValue());
                delivery.verify(() -> ItemHandlerHelper.giveItemToPlayer(player, hat), times(1));
                delivery.verifyNoMoreInteractions();
            }
        }

        @Test void bitmapFramesAndCopyRecipeMatchTheVisibleDoll() throws IOException {
            for (int i = 0; i < PhoebeState.COUNT; i++) {
                Component label = PhoebeTitle.label(i);
                assertEquals(i, PhoebeTitle.displayedIn(PhoebeTitle.preview(i, "Alex")));
                var font = label.getStyle().getFont();
                var chars = readJson("assets/rs_integration/font/" + font.getPath() + ".json")
                        .getAsJsonArray("providers").get(0).getAsJsonObject().getAsJsonArray("chars");
                assertEquals(label.getString(), chars.get(0).getAsString());
                assertEquals(i < 9 ? 1 : 27, chars.size());
                int glyph = PhoebeTitle.glyph(font, '[', 500);
                assertEquals(i >= 9, glyph != '[');
                if (i >= 9) assertEquals(glyph, chars.get(3).getAsString().codePointAt(0));
            }
            var recipe = readJson("data/rs_integration/recipes/phoebe_doll.json");
            assertEquals("the_long_travail", recipe.getAsJsonArray("conditions").get(0).getAsJsonObject().get("modid").getAsString());
            assertEquals("minecraft:map", recipe.getAsJsonObject("key").getAsJsonObject("M").get("item").getAsString());
            assertEquals(2, recipe.getAsJsonObject("result").get("count").getAsInt());
        }
    }

    @Nested class KkDoll {
        @Test void shiftAndAltIndependentlyRevealThePoemAndSaturation() {
            var event = mock(ItemTooltipEvent.class);
            var stack = new ItemStack(kkItem);
            var tooltip = new ArrayList<Component>();
            when(event.getItemStack()).thenReturn(stack);
            when(event.getToolTip()).thenReturn(tooltip);
            try (var keys = mockStatic(Screen.class); var curios = mockStatic(CuriosAccess.class)) {
                curios.when(CuriosAccess::isPresent).thenReturn(true);
                for (int mode = 0; mode < 4; mode++) {
                    boolean shift = (mode & 1) != 0, alt = (mode & 2) != 0;
                    keys.when(Screen::hasShiftDown).thenReturn(shift);
                    keys.when(Screen::hasAltDown).thenReturn(alt);
                    tooltip.clear();
                    DollTooltipClient.onItemTooltip(event);
                    var lines = tooltip.stream().map(Component::getContents)
                            .filter(TranslatableContents.class::isInstance).map(TranslatableContents.class::cast)
                            .map(TranslatableContents::getKey).toList();
                    assertEquals(!shift, lines.contains(DollBlockItem.LORE_PREFIX + "expand"));
                    assertEquals(!alt, lines.contains("item.rs_integration.kk_doll.ability.expand"));
                    assertEquals(alt, lines.contains("item.rs_integration.huang_love_doll.ability.slots"));
                    assertEquals(alt, lines.contains("item.rs_integration.huang_love_doll.ability.unique"));
                    assertEquals(alt, lines.contains("item.rs_integration.kk_doll.ability.saturation"));
                    assertEquals(shift ? 5 : 0, lines.stream().filter(k -> k.contains("kk_doll.lore.")).count());
                    assertFalse(lines.contains(DollTitle.KEY + "hint"));
                }
            }
        }

        @Test void onlyFunctionalKkHeadwearRenewsSaturationWithoutReplacingStrongerEffects() {
            var player = mock(ServerPlayer.class);
            when(player.isAlive()).thenReturn(true);
            var head = new SlotContext("head", player, 0, false, true);
            var kk = new ItemStack(kkItem).setHoverName(Component.literal("Dinnerbone"));
            var curio = new DollCurioItem();
            curio.curioTick(new SlotContext("head", player, 0, true, true), kk);
            curio.curioTick(new SlotContext("curio", player, 0, false, true), kk);
            curio.curioTick(head, new ItemStack(dollItem));
            verify(player, never()).addEffect(any(MobEffectInstance.class));

            curio.curioTick(head, kk);
            verify(player).addEffect(argThat(effect -> effect.getEffect() == MobEffects.SATURATION
                    && effect.getAmplifier() == 0 && effect.getDuration() == 24 && effect.showIcon()));
            when(player.getEffect(MobEffects.SATURATION)).thenReturn(
                    new MobEffectInstance(MobEffects.SATURATION, 1, 1),
                    new MobEffectInstance(MobEffects.SATURATION, 1200, 0),
                    new MobEffectInstance(MobEffects.SATURATION, 4, 0));
            curio.curioTick(head, kk);
            curio.curioTick(head, kk);
            verify(player, times(1)).addEffect(any(MobEffectInstance.class));
            curio.curioTick(head, kk);
            verify(player, times(2)).addEffect(any(MobEffectInstance.class));
            curio.onUnequip(head, kk, ItemStack.EMPTY);
            verify(player, never()).removeEffect(MobEffects.SATURATION);
        }

        @Test void placementKeepsTheNameAndStyleButCannotLaughOrJoinAChorus() {
            Level level = mock(Level.class);
            BlockPlaceContext ctx = mock(BlockPlaceContext.class);
            when(ctx.getHorizontalDirection()).thenReturn(Direction.SOUTH);
            var type = mock(BlockEntityType.class);
            for (var entry : Map.of("kk", DollDisplayStyle.NORMAL, "kk Mini", DollDisplayStyle.MINI,
                    "kk 巨无霸", DollDisplayStyle.BIG, "Dinnerbone", DollDisplayStyle.UPSIDE_DOWN).entrySet()) {
                var stack = new ItemStack(kkItem).setHoverName(Component.literal(entry.getKey()));
                when(ctx.getItemInHand()).thenReturn(stack);
                var state = kkBlock.getStateForPlacement(ctx);
                assertEquals(Direction.NORTH, state.getValue(DollBlock.FACING));
                assertEquals(entry.getValue(), state.getValue(DollBlock.STYLE));
                assertEquals(entry.getValue() == DollDisplayStyle.NORMAL ? RenderShape.MODEL
                        : RenderShape.ENTITYBLOCK_ANIMATED, kkBlock.getRenderShape(state));
                var entity = new DollBlockEntity(type, BlockPos.ZERO, state);
                assertEquals(Component.translatable("block.rs_integration.kk_doll"), entity.getName());
                when(level.getBlockEntity(BlockPos.ZERO)).thenReturn(entity);
                kkBlock.setPlacedBy(level, BlockPos.ZERO, state, null, stack);
                var restored = new DollBlockEntity(type, BlockPos.ZERO, state);
                restored.load(entity.getUpdateTag());
                assertEquals(stack.getHoverName(), restored.getCustomName());
                assertFalse(state.hasProperty(DollBlock.LAUGHING));
                assertNull(kkBlock.getTicker(level, state, type));
                assertEquals(InteractionResult.PASS, kkBlock.use(state, level, BlockPos.ZERO, null, InteractionHand.MAIN_HAND, null));
                assertFalse(entity.startLaughing(level, BlockPos.ZERO, state));
                assertFalse(entity.scheduleContagiousLaugh(state, 4, 1));
                assertFalse(entity.triggerEvent(DollBlockEntity.EVENT_START_LAUGH, 80));
            }
        }

        @Test void carryingAndWearingKkDoesNotEnableHuangAbilitiesOrCollectStyles() {
            var stack = new ItemStack(kkItem).setHoverName(Component.literal("Mini"));
            ServerPlayer player = mock(ServerPlayer.class);
            var inventory = mock(ICuriosItemHandler.class);
            var curio = new DollCurioItem();
            var slot = new SlotContext("head", player, 0, false, true);
            var head = curiosSlots(List.of(stack), List.of(ItemStack.EMPTY));
            when(inventory.getCurios()).thenReturn(Map.of("head", head));
            try (var api = mockStatic(CuriosApi.class); var access = mockStatic(CuriosAccess.class)) {
                api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> inventory));
                access.when(CuriosAccess::isPresent).thenReturn(true);
                kkItem.inventoryTick(stack, mock(Level.class), player, 0, false);
                verify(player, never()).getPersistentData();
                assertTrue(curio.canEquip(slot, stack));
                assertFalse(curio.canEquip(new SlotContext("head", player, 1, false, true), new ItemStack(kkItem)));
                assertTrue(DollCurioItem.wornDoll(player).isEmpty());
                assertFalse(DollCurioItem.isWearingDoll(player));
            }
        }
    }

    @Nested class DollProgress {
        private final ServerPlayer player = mock(ServerPlayer.class);
        private final PlayerAdvancements awards = mock(PlayerAdvancements.class);
        private final Map<DollTitle, AdvancementProgress> progress = new HashMap<>();

        @BeforeEach void loadTree() throws IOException {
            MinecraftServer server = mock(MinecraftServer.class, RETURNS_DEEP_STUBS);
            RsiTestKit.setField(player, "server", server);
            when(player.getPersistentData()).thenReturn(new CompoundTag());
            when(player.getAdvancements()).thenReturn(awards);
            when(player.isAlive()).thenReturn(true);
            var root = ResourceLocation.fromNamespaceAndPath("rs_integration", "skip_life");
            Map<ResourceLocation, Advancement> tree = new HashMap<>();
            tree.put(root, Advancement.Builder.advancement().build(root));
            var loot = new LootDataManager();
            for (DollTitle title : DollTitle.TIERS) {
                var id = title.advancementId();
                var json = readJson("data/rs_integration/advancements/" + id.getPath() + ".json");
                // 单测环境不加载模组列表，单独检查 Curios 条件，再用原版解析进度。
                if (title == DollTitle.COLLECTOR) assertFalse(json.has("conditions"));
                else assertEquals("curios", json.remove("conditions").getAsJsonArray().get(0)
                        .getAsJsonObject().get("modid").getAsString());
                var builder = Advancement.Builder.fromJson(json, new DeserializationContext(id, loot));
                assertTrue(builder.canBuild(tree::get), id.toString());
                Advancement node = builder.build(id);
                tree.put(id, node);
                when(server.getAdvancements().getAdvancement(id)).thenReturn(node);
                var state = new AdvancementProgress();
                state.update(node.getCriteria(), node.getRequirements());
                progress.put(title, state);
                when(awards.award(eq(node), anyString())).thenAnswer(call -> state.grantProgress(call.getArgument(1)));
            }
        }

        @Test void inventoryCountsEachStyleOnceWithoutCurios() {
            try (var curios = mockStatic(CuriosAccess.class)) {
                var stack = new ItemStack(dollItem);
                for (String name : List.of("普通", "Dinnerbone", "Mini", "迷你")) {
                    stack.setHoverName(Component.literal(name));
                    dollItem.inventoryTick(stack, null, player, 0, false);
                }
                var collection = progress.get(DollTitle.COLLECTOR);
                assertEquals("3/4", collection.getProgressText());
                verify(awards, times(1)).award(any(), eq("mini"));
                stack.setHoverName(Component.literal("Big"));
                dollItem.inventoryTick(stack, null, player, 0, false);
                assertTrue(collection.isDone());
                assertFalse(progress.get(DollTitle.FAMILY).isDone());
            }
        }

        @Test void loginRestoresPartialCollectionAndVisionBeforeTitlesExisted() {
            DollVisionUnlock.markUnlocked(player.getPersistentData());
            DollTitles.collect(DollTitle.saved(player), new ItemStack(dollItem).setHoverName(Component.literal("Big")));
            try (var curios = mockStatic(CuriosAccess.class)) {
                DollTitles.onLogin(new PlayerEvent.PlayerLoggedInEvent(player));
            }
            assertTrue(progress.get(DollTitle.FAMILY).isDone());
            assertTrue(progress.get(DollTitle.WATCH).isDone());
            assertEquals("1/4", progress.get(DollTitle.COLLECTOR).getProgressText());
            assertFalse(progress.get(DollTitle.TRAVELER).isDone());
            assertFalse(progress.get(DollTitle.LEADER).isDone());
        }

        @Test void lastWornStyleFinishesCollectionAndChallengeWithoutDuplicateTitleToast() {
            var saved = DollTitle.saved(player);
            saved.putInt(DollTitle.NOTIFIED, DollTitle.FAMILY.bit | DollTitle.TRAVELER.bit);
            for (String name : List.of("普通", "Mini", "Big")) {
                DollTitles.collect(saved, new ItemStack(dollItem).setHoverName(Component.literal(name)));
            }
            DollAdvancements.restore(player);
            assertTrue(progress.get(DollTitle.TRAVELER).isDone());
            assertFalse(progress.get(DollTitle.LEADER).isDone());
            DollVisionUnlock.markUnlocked(player.getPersistentData());
            var worn = new ItemStack(dollItem).setHoverName(Component.literal("Dinnerbone"));
            try (var network = mockStatic(PacketRegistrar.class)) {
                DollTitles.refresh(player, true, worn, true, false);
                assertTrue(progress.values().stream().allMatch(AdvancementProgress::isDone));
                var state = new DollTitles.State(DollTitle.unlocks(true, true, 15), 15, DollTitle.AUTO);
                network.verify(() -> PacketRegistrar.sendToPlayer(player, new DollTitles.Update(state, 0)));
            } finally {
                DollTitles.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
            }
        }
    }

    @Nested class Titles {
        @Test void manualChoiceSurvivesHigherUnlocksAndRejectsLockedTiers() {
            CompoundTag saved = new CompoundTag();
            int both = DollTitle.unlocks(true, true, 0);
            assertEquals(DollTitle.WATCH, DollTitle.choice(saved).resolve(both));
            assertTrue(DollTitle.TRAVELER.select(saved, both));
            assertFalse(DollTitle.LEADER.select(saved, both));
            int all = DollTitle.unlocks(true, true, 15);
            assertEquals(DollTitle.TRAVELER, DollTitle.choice(saved.copy()).resolve(all));
            assertTrue(DollTitle.WATCH.select(saved, both));
            assertEquals(DollTitle.WATCH, DollTitle.choice(saved).resolve(both));
            assertTrue(DollTitle.HIDDEN.select(saved, all));
            assertEquals(DollTitle.HIDDEN, DollTitle.choice(saved.copy()).resolve(all));
            assertTrue(DollTitle.AUTO.select(saved, all));
            assertEquals(DollTitle.LEADER, DollTitle.choice(saved).resolve(all));
        }

        @Test void collectionCountsDistinctStylesRatherThanNamesAndDoesNotGrantUnrelatedTiers() {
            CompoundTag saved = new CompoundTag();
            for (String name : List.of("普通", "Mini", "迷你", "Dinnerbone", "Grumm")) {
                DollTitles.collect(saved, new ItemStack(dollItem).setHoverName(Component.literal(name)));
            }
            int partial = saved.getInt(DollTitle.STYLES);
            assertEquals(DollTitle.FAMILY, DollTitle.AUTO.resolve(DollTitle.unlocks(false, false, partial)));
            DollTitles.collect(saved, new ItemStack(dollItem).setHoverName(Component.literal("Big")));
            int mask = DollTitle.unlocks(false, true, saved.getInt(DollTitle.STYLES));
            assertEquals(DollTitle.COLLECTOR, DollTitle.AUTO.resolve(mask));
            assertFalse(DollTitle.TRAVELER.available(mask));
            assertFalse(DollTitle.LEADER.available(mask));
        }

        @Test void chatColorsOnlyTheTitledSenderAndBracketsAcrossAllTiers() {
            var nick = Component.literal("Mika").withStyle(s -> s.withInsertion("Mika")
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/tell Mika "))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("info"))));
            var team = Component.literal("[Team]").withStyle(s -> s.withColor(0x4466ff));
            var name = Component.empty().append(team).append(nick);
            var body = Component.literal("## <Mika> ").append(Component.literal("hi").withStyle(s -> s.withBold(true)));
            var tail = Component.literal("!");
            for (DollTitle tier : DollTitle.TIERS) {
                Component titled = tier.prefix(name, "Mika");
                var sender = Component.empty().append(titled);
                assertSame(sender, tier.prefix(sender, "Mika"));
                var message = Component.translatable("chat.type.text", sender, body).append(tail);
                var event = new ClientChatReceivedEvent.Player(null, message, null, UUID.randomUUID());
                DollTitleClient.onChat(event);
                var parts = event.getMessage().getSiblings();
                assertEquals("<" + sender.getString() + "> ## <Mika> hi!", event.getMessage().getString());
                assertEquals(tier.accent, parts.get(0).getStyle().getColor().getValue());
                assertSame(sender, parts.get(1));
                assertEquals(tier.accent, parts.get(2).getStyle().getColor().getValue());
                assertSame(body, parts.get(4));
                assertSame(tail, parts.get(5));
                var styled = titled.getSiblings().get(2).getSiblings();
                assertSame(team, styled.get(0));
                var player = styled.get(1);
                assertEquals(nick.getStyle(), player.getStyle());
                assertEquals("Mika", player.getString());
                assertEquals(tier.accent, player.getSiblings().get(0).getStyle().getColor().getValue());
                assertNotEquals(tier.accent, player.getSiblings().get(3).getStyle().getColor().getValue());
            }
            assertNull(nick.getStyle().getColor());
        }

        @Test void privateChatAndTitleLookalikesAreLeftAlone() {
            var name = Component.literal("Mika");
            var titled = DollTitle.WATCH.prefix(name, "Mika");
            assertSame(name, DollTitle.HIDDEN.prefix(name, "Mika"));
            for (Component original : List.of(Component.translatable("commands.message.display.incoming", titled, name),
                    Component.translatable("chat.type.text", name, titled),
                    Component.translatable("chat.type.text", Component.translatable(DollTitle.WATCH.key()), name),
                    Component.translatable("chat.type.team.text", name, titled, name))) {
                var event = new ClientChatReceivedEvent.Player(null, original, null, UUID.randomUUID());
                DollTitleClient.onChat(event);
                assertSame(original, event.getMessage());
            }
        }

        @Test void wearingRefreshesBothCachesAndOnlyFunctionalSlotsQualify() {
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getAbilities()).thenReturn(new Abilities());
            when(player.getScoreboardName()).thenReturn("Mika");
            when(player.isAlive()).thenReturn(true);
            CompoundTag data = new CompoundTag();
            when(player.getPersistentData()).thenReturn(data);
            ICuriosItemHandler handler = mock(ICuriosItemHandler.class);
            ItemStack doll = new ItemStack(dollItem);
            var equipped = curiosSlots(List.of(doll), List.of(ItemStack.EMPTY));
            var cosmetic = curiosSlots(List.of(ItemStack.EMPTY), List.of(doll));
            var tick = new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player);
            var nick = Component.literal("Mika");
            MinecraftServer server = mock(MinecraftServer.class, RETURNS_DEEP_STUBS);
            RsiTestKit.setField(player, "server", server);
            Advancement elytra = mock(Advancement.class);
            // 模拟数据包移除玩偶进度，仍应收到一次原有头衔提示。
            when(server.getAdvancements().getAdvancement(any())).thenReturn(null);
            when(server.getAdvancements().getAdvancement(ResourceLocation.fromNamespaceAndPath("minecraft", "end/elytra")))
                    .thenReturn(elytra);
            PlayerAdvancements progress = mock(PlayerAdvancements.class, RETURNS_DEEP_STUBS);
            when(player.getAdvancements()).thenReturn(progress);
            when(progress.getOrStartProgress(elytra).isDone()).thenReturn(true);
            try (var curios = mockStatic(CuriosAccess.class); var api = mockStatic(CuriosApi.class);
                 var network = mockStatic(PacketRegistrar.class); var flightSync = mockStatic(DollFlightSync.class)) {
                api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> handler));
                when(handler.getCurios()).thenReturn(Map.of("head", equipped));
                DollPlayerSync.onPlayerTick(tick);
                verify(player, never()).refreshDisplayName();
                curios.when(CuriosAccess::isPresent).thenReturn(true);
                DollPlayerSync.onPlayerTick(tick);
                DollPlayerSync.onPlayerTick(tick);
                verify(player).refreshDisplayName();
                verify(player).refreshTabListName();
                var name = new PlayerEvent.NameFormat(player, nick);
                var tab = new PlayerEvent.TabListNameFormat(player);
                tab.setDisplayName(nick);
                DollTitles.onName(name);
                DollTitles.onTab(tab);
                assertEquals(DollTitle.TRAVELER.prefix(nick, "Mika"), name.getDisplayname());
                assertEquals(name.getDisplayname(), tab.getDisplayName());
                when(handler.getCurios()).thenReturn(Map.of("head", cosmetic));
                player.tickCount = 1;
                var slot = new SlotContext("head", player, 0, false, true);
                var curio = new DollCurioItem();
                player.getAbilities().flying = true;
                curio.onUnequip(slot, ItemStack.EMPTY, doll);
                DollPlayerSync.onPlayerTick(tick);
                assertFalse(player.getAbilities().mayfly);
                assertFalse(player.getAbilities().flying);
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.UNLOCKED));
                verify(player, times(2)).refreshDisplayName();
                verify(player, times(2)).refreshTabListName();
                var removed = new PlayerEvent.NameFormat(player, nick);
                DollTitles.onName(removed);
                assertSame(nick, removed.getDisplayname());
                when(handler.getCurios()).thenReturn(Map.of("head", equipped));
                player.tickCount = 2;
                curio.onEquip(slot, ItemStack.EMPTY, doll);
                DollPlayerSync.onPlayerTick(tick);
                assertTrue(player.getAbilities().mayfly);
                int mask = DollTitle.unlocks(true, false, 1);
                var state = new DollTitles.State(mask, 1, DollTitle.AUTO);
                network.verify(() -> PacketRegistrar.sendToPlayer(player, new DollTitles.Update(state, mask)));
                network.verify(() -> PacketRegistrar.sendToPlayer(player, new DollTitles.Update(state, 0)));
                var viewer = mock(ServerPlayer.class);
                var tracking = new PlayerEvent.StartTracking(viewer, player);
                DollPlayerSync.onStartTracking(tracking);
                when(handler.getCurios()).thenReturn(Map.of("head", cosmetic));
                curio.onUnequip(slot, ItemStack.EMPTY, doll);
                DollPlayerSync.onStartTracking(tracking);
                flightSync.verify(() -> DollFlightSync.send(viewer, player, DollFlightSync.State.EQUIPPED), times(1));
                assertFalse(player.getAbilities().mayfly);
            } finally {
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
                DollTitles.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
            }
        }

        @Test void combinedTickSharesSingleCurioScanAndThrottlesNonScanTicks() {
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.getScoreboardName()).thenReturn("Mika");
            when(player.isAlive()).thenReturn(true);
            Abilities abilities = new Abilities();
            when(player.getAbilities()).thenReturn(abilities);
            when(player.getPersistentData()).thenReturn(new CompoundTag());
            ICuriosItemHandler handler = mock(ICuriosItemHandler.class);
            var equipped = curiosSlots(List.of(new ItemStack(dollItem)), List.of(ItemStack.EMPTY));
            MinecraftServer server = mock(MinecraftServer.class, RETURNS_DEEP_STUBS);
            RsiTestKit.setField(player, "server", server);
            Advancement elytra = mock(Advancement.class);
            when(server.getAdvancements().getAdvancement(ResourceLocation.fromNamespaceAndPath("minecraft", "end/elytra")))
                    .thenReturn(elytra);
            PlayerAdvancements progress = mock(PlayerAdvancements.class, RETURNS_DEEP_STUBS);
            when(player.getAdvancements()).thenReturn(progress);
            AdvancementProgress completion = mock(AdvancementProgress.class);
            when(progress.getOrStartProgress(elytra)).thenReturn(completion);
            when(completion.isDone()).thenReturn(true);
            var tick = new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player);
            try (var curios = mockStatic(CuriosAccess.class); var api = mockStatic(CuriosApi.class);
                 var network = mockStatic(PacketRegistrar.class); var flightSync = mockStatic(DollFlightSync.class)) {
                curios.when(CuriosAccess::isPresent).thenReturn(true);
                api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> handler));
                when(handler.getCurios()).thenReturn(Map.of("head", equipped));

                player.tickCount = 0;
                DollPlayerSync.onPlayerTick(tick);
                // 同一扫描刻内飞行与头衔共享一次 Curios 查询。
                api.verify(() -> CuriosApi.getCuriosInventory(player), times(1));
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.EQUIPPED), times(1));

                // 非扫描刻不重复扫描饰品，但起飞状态变化仍即时广播。
                player.tickCount = 3;
                abilities.flying = true;
                DollPlayerSync.onPlayerTick(tick);
                api.verify(() -> CuriosApi.getCuriosInventory(player), times(1));
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.FLYING), times(1));
                player.tickCount = 4;
                abilities.flying = false;
                DollPlayerSync.onPlayerTick(tick);
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.EQUIPPED), times(2));
                verify(progress, times(1)).getOrStartProgress(elytra);

                // 到达下个扫描周期才再次扫描饰品。
                player.tickCount = DollPlayerSync.SCAN_INTERVAL_TICKS;
                DollPlayerSync.onPlayerTick(tick);
                api.verify(() -> CuriosApi.getCuriosInventory(player), times(2));
                verify(progress, times(2)).getOrStartProgress(elytra);

                player.tickCount++;
                when(elytra.getId()).thenReturn(DollFlight.ELYTRA);
                when(completion.isDone()).thenReturn(false);
                DollPlayerSync.onAdvancementProgress(new AdvancementProgressEvent(player, elytra, completion,
                        "elytra", AdvancementProgressEvent.ProgressType.REVOKE));
                assertFalse(abilities.mayfly);
                when(completion.isDone()).thenReturn(true);
                DollPlayerSync.onAdvancementEarned(new AdvancementEarnEvent(player, elytra));
                assertTrue(abilities.mayfly);

                try (var config = mockStatic(RSIntegrationConfig.class)) {
                    config.when(() -> RSIntegrationConfig.enabled(RSIntegrationConfig.SERVER_SPEC,
                            RSIntegrationConfig.DOLL_CREATIVE_FLIGHT)).thenReturn(false);
                    DollPlayerSync.onPlayerTick(tick);
                    assertFalse(abilities.mayfly);
                }
                player.tickCount++;
                DollPlayerSync.onPlayerTick(tick);
                assertTrue(abilities.mayfly);
                when(player.isCreative()).thenReturn(true);
                DollPlayerSync.onPlayerTick(tick);
                assertTrue(abilities.mayfly);
                when(player.isCreative()).thenReturn(false);
                when(player.isSpectator()).thenReturn(true);
                DollPlayerSync.onPlayerTick(tick);
                assertTrue(abilities.mayfly);
                when(player.isSpectator()).thenReturn(false);
                abilities.mayfly = false;
                DollPlayerSync.onPlayerTick(tick);
                assertTrue(abilities.mayfly);
                when(player.isAlive()).thenReturn(false);
                DollPlayerSync.onPlayerTick(tick);
                assertFalse(abilities.mayfly);
            } finally {
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
                DollTitles.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
            }
        }

        @Test void synchronizedStateRoundTripsWithIndependentUnlockNotifications() {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                var update = new DollTitles.Update(new DollTitles.State(31, 15, DollTitle.WATCH), 16);
                update.encode(buf);
                assertEquals(update, DollTitles.Update.decode(buf));
                assertEquals(0, buf.readableBytes());
            } finally { buf.release(); }
        }

        @Test void localizedTitlesHaveRealGlyphsInTheirOwnFonts() throws IOException {
            String root = "assets/rs_integration/";
            JsonObject zh = readJson(root + "lang/zh_cn.json"), en = readJson(root + "lang/en_us.json");
            for (DollTitle tier : DollTitle.TIERS) {
                String path = tier.label().getStyle().getFont().getPath();
                var provider = readJson(root + "font/" + path + ".json").getAsJsonArray("providers").get(1).getAsJsonObject();
                var rows = provider.getAsJsonArray("chars");
                assertEquals(tier == DollTitle.FAMILY ? 1 : 65, rows.size());
                String chars = rows.get(0).getAsString();
                for (JsonObject language : List.of(zh, en)) {
                    String name = language.get(tier.key()).getAsString();
                    assertTrue(name.startsWith("[") && name.endsWith("]"));
                    assertTrue(name.chars().allMatch(ch -> ch == ' ' || chars.indexOf(ch) >= 0), name);
                    assertTrue(language.has(tier.key() + ".tip"));
                }
                String texture = ResourceLocation.parse(provider.get("file").getAsString()).getPath();
                try (InputStream in = resource(root + "textures/" + texture)) {
                    assertNotNull(in);
                    var image = ImageIO.read(in);
                    assertEquals(27 * chars.length(), image.getWidth());
                    assertEquals(27 * rows.size(), image.getHeight());
                }
            }
        }
    }

    @Nested class WardenVision {
        @Test void viewConeAcceptsOnlyTargetsInFront() {
            Vec3 eye = new Vec3(0, 64, 0), look = new Vec3(0, 0, 1);
            assertTrue(DollWardenVision.isInViewCone(eye, look, new Vec3(0, 64, 10), DollWardenVision.VIEW_DOT));
            assertFalse(DollWardenVision.isInViewCone(eye, look, new Vec3(0, 64, -10), DollWardenVision.VIEW_DOT));
            assertTrue(DollWardenVision.isInViewCone(eye, look, eye, DollWardenVision.VIEW_DOT));
        }

        @Test void awakeningRequiresWardenInRangeAndUnobstructed() {
            Player p = mock(Player.class); Level l = mock(Level.class); Warden w = mock(Warden.class);
            when(p.level()).thenReturn(l); when(p.getBoundingBox()).thenReturn(new AABB(0, 64, 0, 1, 66, 1));
            when(p.getEyePosition()).thenReturn(new Vec3(0, 65, 0)); when(p.getLookAngle()).thenReturn(new Vec3(0, 0, 1));
            when(l.getEntitiesOfClass(eq(Warden.class), any(), any())).thenReturn(List.of(w));
            when(w.position()).thenReturn(new Vec3(22, 65, 32)); when(p.hasLineOfSight(w)).thenReturn(true);
            assertFalse(DollWardenVision.seesWarden(p));
            when(w.position()).thenReturn(new Vec3(0, 65, 32)); assertTrue(DollWardenVision.seesWarden(p));
            when(p.hasLineOfSight(w)).thenReturn(false); assertFalse(DollWardenVision.seesWarden(p));
        }

        @Test void awakeningFlagPersistsInPlayerData() {
            CompoundTag d = new CompoundTag(); assertFalse(DollVisionUnlock.isUnlocked(d));
            DollVisionUnlock.markUnlocked(d); assertTrue(DollVisionUnlock.isUnlocked(d));
            assertTrue(d.getCompound(ServerPlayer.PERSISTED_NBT_TAG).getBoolean(DollVisionUnlock.UNLOCKED_KEY));
        }

        @Test void visionSyncCarriesBothAwakeningStates() {
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                DollVisionSync.Update a = new DollVisionSync.Update(false), b = new DollVisionSync.Update(true);
                DollVisionSync.encode(a, buf); DollVisionSync.encode(b, buf);
                assertEquals(a, DollVisionSync.decode(buf)); assertEquals(b, DollVisionSync.decode(buf)); assertEquals(0, buf.readableBytes());
            } finally { buf.release(); }
        }

        @Test void brightnessRampsAndClamps() {
            float v = 0.0F; for (int t = 0; t < 20; t++) v = DollWardenVision.approach(v, true);
            assertEquals(1.0F, v, 1.0E-6F); assertEquals(1.0F, DollWardenVision.approach(1.0F, true));
            for (int t = 0; t < 30; t++) v = DollWardenVision.approach(v, false);
            assertEquals(0.0F, v, 1.0E-6F); assertEquals(0.0F, DollWardenVision.approach(0.0F, false));
        }
    }

    @Nested class ExternalFlightConflictGuard {
        @Test void deathAndConfigRevocationAreScopedToTheGrantedPlayer() {
            var first = mock(ServerPlayer.class);
            var second = mock(ServerPlayer.class);
            var a = new Abilities();
            var b = new Abilities();
            when(first.getAbilities()).thenReturn(a);
            when(second.getAbilities()).thenReturn(b);
            when(first.isAlive()).thenReturn(true);
            when(second.isAlive()).thenReturn(true);
            try (var sync = mockStatic(DollFlightSync.class)) {
                var doll = new ItemStack(dollItem);
                DollFlight.refresh(first, true, true, doll, true, false);
                DollFlight.refresh(second, true, true, doll, true, false);
                a.flying = b.flying = true;
                when(first.isAlive()).thenReturn(false);
                DollFlight.refresh(first, true, true, doll, true, false);
                assertFalse(a.mayfly);
                assertFalse(a.flying);
                assertTrue(b.mayfly);
                assertTrue(b.flying);
                DollFlight.refresh(second, true, false, doll, true, false);
                assertFalse(b.mayfly);
                assertFalse(b.flying);
                sync.verify(() -> DollFlightSync.broadcast(second, DollFlightSync.State.DISABLED));
            } finally {
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(first));
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(second));
            }
        }

        @Test void serverPreservesFlightWhenExternalModClearsMayflyAndRevokesCleanlyOnUnequip() {
            ServerPlayer player = mock(ServerPlayer.class);
            Abilities abilities = new Abilities();
            when(player.getAbilities()).thenReturn(abilities);
            when(player.isAlive()).thenReturn(true);
            try (var flightSync = mockStatic(DollFlightSync.class);
                 var config = mockStatic(RSIntegrationConfig.class)) {
                config.when(() -> RSIntegrationConfig.enabled(
                        RSIntegrationConfig.SERVER_SPEC, RSIntegrationConfig.DOLL_CREATIVE_FLIGHT)).thenReturn(true);

                // 先由其他饰品（如复苏之叶）赋予飞行，再戴上晃晃玩偶。
                abilities.mayfly = true;
                abilities.flying = true;
                DollFlight.refresh(player, true, true, new ItemStack(dollItem), true, false);
                DollFlight.recordFlying(player);
                assertTrue(DollFlight.hasActiveFlight(player));

                // 外部饰品离开条件或摘下时粗暴清零 mayfly + flying 并同步能力。
                abilities.mayfly = false;
                abilities.flying = false;
                DollFlight.preserveBeforeAbilitySync(player);
                assertTrue(abilities.mayfly);
                assertTrue(abilities.flying);

                // 玩家自己落地或双击空格（只关 flying，不关 mayfly）不得被强行拉回飞行。
                abilities.flying = false;
                DollFlight.preserveBeforeAbilitySync(player);
                assertTrue(abilities.mayfly);
                assertFalse(abilities.flying);

                // 同一刻内，动画仍是 FLYING，但最近一次主动停飞应当优先。
                abilities.mayfly = false;
                DollFlight.preserveBeforeAbilitySync(player);
                assertTrue(abilities.mayfly);
                assertFalse(abilities.flying);
                abilities.mayfly = false;
                DollFlight.refresh(player, true, true, new ItemStack(dollItem), true, false);
                assertTrue(abilities.mayfly);
                assertFalse(abilities.flying);

                // 随后摘下晃晃玩偶，先前接管的飞行权限必须正常收回，避免永久白嫖。
                DollFlight.markEquipmentChanged(player);
                assertFalse(DollFlight.hasActiveFlight(player));
                DollFlight.refresh(player, true, true, ItemStack.EMPTY, true, false);
                assertFalse(abilities.mayfly);
                assertFalse(abilities.flying);
                assertFalse(DollFlight.hasActiveFlight(player));
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
            }
        }

        @Test void dimensionChangeAndRespawnResyncAbilitiesEvenWhenServerMayflyRemainsTrue() {
            ServerPlayer player = mock(ServerPlayer.class);
            Abilities abilities = new Abilities();
            when(player.getAbilities()).thenReturn(abilities);
            when(player.isAlive()).thenReturn(true);
            when(player.getScoreboardName()).thenReturn("Mika");
            when(player.getPersistentData()).thenReturn(new CompoundTag());
            MinecraftServer server = mock(MinecraftServer.class, RETURNS_DEEP_STUBS);
            RsiTestKit.setField(player, "server", server);
            Advancement elytra = mock(Advancement.class);
            when(server.getAdvancements().getAdvancement(DollFlight.ELYTRA)).thenReturn(elytra);
            PlayerAdvancements progress = mock(PlayerAdvancements.class, RETURNS_DEEP_STUBS);
            when(player.getAdvancements()).thenReturn(progress);
            when(progress.getOrStartProgress(elytra).isDone()).thenReturn(true);

            ICuriosItemHandler handler = mock(ICuriosItemHandler.class);
            var equipped = curiosSlots(List.of(new ItemStack(dollItem)), List.of(ItemStack.EMPTY));
            var empty = curiosSlots(List.of(ItemStack.EMPTY), List.of(ItemStack.EMPTY));

            ServerPlayer respawned = mock(ServerPlayer.class);
            Abilities respawnedAbilities = new Abilities();
            respawnedAbilities.mayfly = true;
            when(respawned.getAbilities()).thenReturn(respawnedAbilities);
            when(respawned.isAlive()).thenReturn(true);
            RsiTestKit.setField(respawned, "server", server);
            when(respawned.getAdvancements()).thenReturn(progress);

            try (var curios = mockStatic(CuriosAccess.class);
                 var api = mockStatic(CuriosApi.class);
                 var network = mockStatic(PacketRegistrar.class);
                 var flightSync = mockStatic(DollFlightSync.class)) {
                curios.when(CuriosAccess::isPresent).thenReturn(true);
                api.when(() -> CuriosApi.getCuriosInventory(player)).thenReturn(LazyOptional.of(() -> handler));
                api.when(() -> CuriosApi.getCuriosInventory(respawned)).thenReturn(LazyOptional.of(() -> handler));
                when(handler.getCurios()).thenReturn(Map.of("head", equipped));

                // 初始佩戴授予飞行，调用一次 onUpdateAbilities。
                DollPlayerSync.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
                assertTrue(abilities.mayfly);
                verify(player, times(1)).onUpdateAbilities();

                // 跨维度 teleportTo 复用服务端 ServerPlayer，mayfly 仍为 true，仍须重发能力包同步新客户端实体。
                DollPlayerSync.onDimensionChange(new PlayerEvent.PlayerChangedDimensionEvent(
                        player, Level.OVERWORLD, Level.NETHER));
                verify(player, times(2)).onUpdateAbilities();
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.EQUIPPED), times(2));

                // 飞行中切维度同样重发能力包并保持 FLYING 状态广播。
                abilities.flying = true;
                DollPlayerSync.onDimensionChange(new PlayerEvent.PlayerChangedDimensionEvent(
                        player, Level.NETHER, Level.END));
                verify(player, times(3)).onUpdateAbilities();
                flightSync.verify(() -> DollFlightSync.broadcast(player, DollFlightSync.State.FLYING), times(1));

                // 摘下后切维度不会额外触发能力同步。
                when(handler.getCurios()).thenReturn(Map.of("head", empty));
                DollFlight.markEquipmentChanged(player);
                DollPlayerSync.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, player));
                verify(player, times(4)).onUpdateAbilities();
                DollPlayerSync.onDimensionChange(new PlayerEvent.PlayerChangedDimensionEvent(
                        player, Level.END, Level.OVERWORLD));
                verify(player, times(4)).onUpdateAbilities();

                // 末地返回或重生时，即便服务端 mayfly 已提前为 true，仍须补发能力包。
                when(handler.getCurios()).thenReturn(Map.of("head", equipped));
                DollPlayerSync.onRespawn(new PlayerEvent.PlayerRespawnEvent(respawned, true));
                verify(respawned, times(1)).onUpdateAbilities();
                flightSync.verify(() -> DollFlightSync.broadcast(respawned, DollFlightSync.State.EQUIPPED), times(1));
            } finally {
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
                DollTitles.onLogout(new PlayerEvent.PlayerLoggedOutEvent(player));
                DollFlight.onLogout(new PlayerEvent.PlayerLoggedOutEvent(respawned));
            }
        }

        @Test void clientPreservesLocalFlightWhenExternalCurioClearsMayfly() {
            LocalPlayer local = mock(LocalPlayer.class);
            Level clientLevel = mock(Level.class);
            when(clientLevel.isClientSide()).thenReturn(true);
            when(local.level()).thenReturn(clientLevel);
            Abilities abilities = new Abilities();
            abilities.mayfly = true;
            abilities.flying = true;
            when(local.getId()).thenReturn(4242);
            when(local.getAbilities()).thenReturn(abilities);
            when(local.isAlive()).thenReturn(true);

            DollFlight.bindClientActiveFlightCheck(DollFlightClient::hasActiveFlight);
            DollFlightClient.accept(new DollFlightSync.Update(4242, DollFlightSync.State.FLYING));
            assertTrue(DollFlight.hasActiveFlight(local));

            // 模拟客户端 curioTick（如复苏之叶）直接清空本地飞行并准备同步到服务端。
            abilities.mayfly = false;
            abilities.flying = false;
            DollFlightClient.preserveLocalFlight(local);
            assertTrue(abilities.mayfly);
            assertTrue(abilities.flying);

            // 玩家自己取消飞行时 mayfly 仍为 true，保持不干扰。
            abilities.flying = false;
            DollFlightClient.preserveLocalFlight(local);
            assertTrue(abilities.mayfly);
            assertFalse(abilities.flying);

            DollFlightClient.accept(new DollFlightSync.Update(4242, DollFlightSync.State.FLYING));
            abilities.mayfly = false;
            DollFlightClient.preserveLocalFlight(local);
            assertTrue(abilities.mayfly);
            assertFalse(abilities.flying);

            // 合法撤权包先到、玩偶状态还未到时，END 不得重新授予权限。
            abilities.mayfly = false;
            DollFlightClient.onPlayerTick(new TickEvent.PlayerTickEvent(TickEvent.Phase.END, local));
            assertFalse(abilities.mayfly);
            DollFlightClient.accept(new DollFlightSync.Update(4242, DollFlightSync.State.UNLOCKED));
            assertFalse(DollFlight.hasActiveFlight(local));
            abilities.mayfly = false;
            abilities.flying = false;
            DollFlightClient.preserveLocalFlight(local);
            assertFalse(abilities.mayfly);
            assertFalse(abilities.flying);
        }
    }

    private static ICurioStacksHandler curiosSlots(List<ItemStack> func, List<ItemStack> cosm) {
        IDynamicStackHandler f = mock(IDynamicStackHandler.class), c = mock(IDynamicStackHandler.class);
        when(f.getSlots()).thenReturn(func.size()); when(c.getSlots()).thenReturn(cosm.size());
        for (int i = 0; i < func.size(); i++) when(f.getStackInSlot(i)).thenReturn(func.get(i));
        for (int i = 0; i < cosm.size(); i++) when(c.getStackInSlot(i)).thenReturn(cosm.get(i));
        ICurioStacksHandler h = mock(ICurioStacksHandler.class); when(h.getStacks()).thenReturn(f); when(h.getCosmeticStacks()).thenReturn(c); return h;
    }
    private static String readBytecodeConstants(Class<?> type) throws IOException {
        try (InputStream in = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) { assertNotNull(in); return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1); }
    }
    private static InputStream resource(String path) { return DollBlockTest.class.getClassLoader().getResourceAsStream(path); }
    private static JsonObject readJson(String path) throws IOException {
        try (InputStream s = resource(path)) { assertNotNull(s, path); return JsonParser.parseReader(new InputStreamReader(s, StandardCharsets.UTF_8)).getAsJsonObject(); }
    }
}
