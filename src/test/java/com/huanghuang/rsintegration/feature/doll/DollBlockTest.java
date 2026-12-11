package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.advancement.RecursiveCraftAdvancement;
import com.huanghuang.rsintegration.feature.doll.client.DollClientSetup;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.common.crafting.VanillaIngredientSerializer;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementEarnEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.ForgeRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;
import top.theillusivec4.curios.api.type.inventory.ICurioStacksHandler;
import top.theillusivec4.curios.api.type.inventory.IDynamicStackHandler;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DollBlockTest extends BootstrapTest {
    private static DollBlock dollBlock;
    private static DollBlockItem dollItem;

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
        } finally {
            BuiltInRegistries.ITEM.freeze(); BuiltInRegistries.BLOCK.freeze();
            if (iLock) items.freeze(); if (bLock) blocks.freeze();
        }
        RsiTestKit.call(ModItems.HUANG_LOVE_DOLL, "updateReference", items);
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

    @Test void dollBlockItemUsesCuriosInsteadOfOccupyingVanillaHelmetSlot() { assertFalse(dollItem instanceof Equipable); }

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
        for (Class<?> c : List.of(DollBlock.class, DollBlockItem.class, DollBlockEntity.class, DollRegistry.class, DollLaughAnimation.class,
                DollDisplayStyle.class, DollFlight.class, DollFlightSync.class, DollWardenVision.class, DollVisionUnlock.class, DollVisionSync.class)) {
            String bc = readBytecodeConstants(c);
            assertFalse(bc.contains("net/minecraft/client/"), c.getSimpleName()); assertFalse(bc.contains("top/theillusivec4/curios/"), c.getSimpleName());
        }
        assertFalse(readBytecodeConstants(DollClientSetup.class).contains("top/theillusivec4/curios/"));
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
