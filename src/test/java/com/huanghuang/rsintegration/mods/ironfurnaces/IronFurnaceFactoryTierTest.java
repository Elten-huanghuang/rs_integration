package com.huanghuang.rsintegration.mods.ironfurnaces;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation.CraftPhase;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import ironfurnaces.tileentity.furnaces.BlockIronFurnaceTileBase;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class IronFurnaceFactoryTierTest extends BootstrapTest {
    private static Method splitHook;

    @BeforeAll
    static void loadSplitHook() throws Exception {
        RsiTestKit.initModConfigs();
        // 将实际编译的注入回调转换为静态入口，单测直接执行它而不启动 Mixin/Forge。
        String resource = "com/huanghuang/rsintegration/mixin/ironfurnaces/BlockIronFurnaceTileBaseMixin.class";
        ClassNode mixin = new ClassNode();
        try (InputStream input = IronFurnaceFactoryTierTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(input);
            new ClassReader(input).accept(mixin, 0);
        }
        var hook = mixin.methods.stream().filter(m -> m.name.equals("rsi$keepReservedFactoryLanes")).findFirst().orElseThrow();
        AnnotationNode inject = hook.visibleAnnotations.stream()
                .filter(a -> a.desc.endsWith("/Inject;")).findFirst().orElseThrow();
        assertEquals(List.of("split(ZII)V"), inject.values.get(inject.values.indexOf("method") + 1));
        assertEquals(Boolean.TRUE, inject.values.get(inject.values.indexOf("cancellable") + 1));
        assertEquals(1, inject.values.get(inject.values.indexOf("require") + 1));
        AnnotationNode at = (AnnotationNode) ((List<?>) inject.values.get(inject.values.indexOf("at") + 1)).get(0);
        assertEquals("HEAD", at.values.get(at.values.indexOf("value") + 1));

        String name = "com/huanghuang/rsintegration/mods/ironfurnaces/FactorySplitHookFixture";
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        hook.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;
        hook.name = "invoke";
        hook.desc = "(Lnet/minecraft/world/level/block/entity/BlockEntity;"
                + "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V";
        hook.localVariables = null;
        hook.accept(writer);
        writer.visitEnd();
        Class<?> fixture = new ClassLoader(IronFurnaceFactoryTierTest.class.getClassLoader()) {
            Class<?> define(byte[] bytes) { return defineClass(name.replace('/', '.'), bytes, 0, bytes.length); }
        }.define(writer.toByteArray());
        splitHook = fixture.getMethod("invoke", BlockEntity.class, CallbackInfo.class);
    }

    @BeforeEach
    void loadConfig() {
        RsiTestKit.initModConfigs();
    }

    @AfterEach
    void releaseLeases() {
        IronFurnacesBatchDelegate.clearFactoryLeases();
        RSIntegrationConfig.SERVER_SPEC.setConfig(null);
    }

    @ParameterizedTest
    @CsvSource({"0, 2, 9, 10", "1, 4, 8, 11", "2, 6, 7, 12"})
    void dispatchUsesOnlyEnabledSlotsAndQueuesOverflow(int tier, int lanes, int firstInput, int lastInput) {
        Fixture f = fixture(tier);
        IronFurnaceBatchProfile profile = f.profile();
        int capacity = profile.physicalCapacity();
        assertEquals(lanes * profile.laneCapacity(), capacity);
        f.queue(capacity + 1, false);

        assertTrue(f.startNext());

        assertEquals(1, f.getInt("queuedOperations"));
        assertEquals(capacity, f.getInt("activePhysicalOperations"));
        assertEquals(lanes, f.written.size());
        assertEquals(capacity, f.written.stream().mapToInt(slot -> f.items[slot].getCount()).sum());
        assertTrue(f.written.stream().allMatch(slot -> slot >= firstInput && slot <= lastInput));
        assertEquals(lanes, f.getInt("plannedFactoryLanes"));
        for (int slot = 7; slot <= 12; slot++) {
            if (slot < firstInput || slot > lastInput) assertTrue(f.items[slot].isEmpty());
        }
    }

    @Test
    void nativeAutoSplitMovesRainbowInputsOutsideReservedLanes() {
        Fixture f = fixture(2);
        f.queue(12, true);
        assertTrue(f.startNext());
        assertEquals(List.of(7), f.written);

        // 调用模组原生分配逻辑，验证输入确实会越过集成预留的通道。
        enableRealSplit(f.furnace, false, 0, 6);
        f.furnace.split(false, 0, 6);
        for (int lane = 0; lane < 6; lane++) {
            assertEquals(2, f.items[7 + lane].getCount());
            f.items[13 + lane] = new ItemStack(Items.IRON_INGOT, 2);
            f.items[7 + lane] = ItemStack.EMPTY;
        }
        f.furnace.factoryCookTime = new int[6];

        assertEquals(CraftPhase.WORKING, f.delegate.observeMachineCraft(f.level, f.furnace).phase());
        assertEquals(12, Arrays.stream(f.items, 13, 19).mapToInt(ItemStack::getCount).sum());
        assertEquals(CraftPhase.WORKING, f.poll());
        assertEquals(10, Arrays.stream(f.items, 13, 19).mapToInt(ItemStack::getCount).sum());
    }

    @ParameterizedTest
    @CsvSource({"0, 12", "2, 385"})
    void splitGuardKeepsEveryProductCollectibleAndRestoresNativeSplitAfterCompletion(int tier, int operations) {
        Fixture f = fixture(tier);
        f.queue(operations, true);
        assertTrue(f.startNext());
        f.furnace.factoryCookTime = new int[6];

        CraftPhase phase;
        int windows = 0;
        do {
            assertTrue(++windows <= 4, "物理批次未能完成");
            assertTrue(runGuardedSplit(f.furnace, false, tier));
            assertTrue(runGuardedSplit(f.furnace, true, tier));
            for (int slot = 7; slot <= 12; slot++) {
                ItemStack input = f.items[slot];
                if (input.isEmpty()) continue;
                f.items[slot + 6] = new ItemStack(Items.IRON_INGOT, input.getCount());
                f.items[slot] = ItemStack.EMPTY;
            }
            phase = f.poll();
        } while (phase == CraftPhase.WORKING);

        assertEquals(CraftPhase.DONE, phase);
        List<ItemStack> results = f.delegate.outputSource().collectFinal(mock(ServerPlayer.class)).stacks();
        assertEquals(operations, results.stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(Arrays.stream(f.items, 7, 19).allMatch(ItemStack::isEmpty));
        assertTrue(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));
        f.delegate.machineOperation().cleanup(mock(ServerPlayer.class));
        assertFalse(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));

        int firstLane = tier == 0 ? 2 : tier == 1 ? 1 : 0;
        f.items[7 + firstLane] = new ItemStack(Items.IRON_ORE, 12);
        assertFalse(runGuardedSplit(f.furnace, false, tier));
        assertEquals(12, Arrays.stream(f.items, 7, 13).mapToInt(ItemStack::getCount).sum());
        assertTrue(Arrays.stream(f.items, 7, 13).filter(stack -> !stack.isEmpty()).count() > 1);
    }

    @Test
    void discardedPreparationAndServerCleanupReleaseTheSplitGuard() {
        Fixture f = fixture(2);
        assertFalse(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));
        assertTrue(RsiTestKit.<Boolean>call(f.delegate, "ensureFactoryLeases", 1));
        assertTrue(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));
        f.delegate.releasePreparationResources();
        assertFalse(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));

        setField(f.delegate, "factoryLeaseKey", IronFurnaceFactoryLeases.key(f.level, BlockPos.ZERO));
        assertTrue(RsiTestKit.<Boolean>call(f.delegate, "ensureFactoryLeases", 1));
        IronFurnacesBatchDelegate.clearFactoryLeases();
        assertFalse(IronFurnaceFactoryLeases.hasActiveLease(f.furnace));
    }

    @Test
    void collectedOutputCannotFinishRunningFactoryAndNextPhysicalBatchGetsANewIdentity() {
        Fixture f = fixture(2);
        // 限制每通道容量为一，明确让七次加工跨越六通道的两个物理批次。
        when(f.furnace.getMaxStackSize()).thenReturn(1);
        try (var session = TaskOutputReception.open()) {
            f.delegate.bindProduction(session.writer());
            f.queue(7, false);
            assertTrue(f.startNext());
            var first = session.current();
            for (int slot = 13; slot < 19; slot++) f.items[slot] = new ItemStack(Items.IRON_INGOT);
            assertEquals(CraftPhase.WORKING, f.poll());
            assertEquals(6, session.current().received("result"));
            assertEquals(first, session.current());
            assertEquals(1, f.getInt("queuedOperations"));
            Arrays.fill(f.items, 7, 13, ItemStack.EMPTY);
            assertEquals(CraftPhase.WORKING, f.poll());
            assertEquals(CraftPhase.WORKING, f.poll());
            assertFalse(first == session.current());
            assertEquals(0, session.current().received("result"));
            assertEquals(0, f.getInt("queuedOperations"));
            // 第二批由机器直接给货；第一批已经发布的资源不再进入最终收取。
            assertEquals(6, session.drainStacks().get(0).getCount());
            f.items[7] = ItemStack.EMPTY;
            f.items[13] = new ItemStack(Items.IRON_INGOT);
            assertEquals(CraftPhase.WORKING, f.poll());
            assertEquals(CraftPhase.DONE, f.poll());
            assertTrue(f.delegate.outputSource().collectFinal(mock(ServerPlayer.class)).stacks().isEmpty());
            assertEquals(1, session.drainStacks().get(0).getCount());
            assertTrue(session.drainStacks().isEmpty());
        }
    }

    @Test
    void partialFactoryOutputUsesOnePhysicalBatchQuota() {
        Fixture f = fixture(2);
        try (var session = TaskOutputReception.open()) {
            f.delegate.bindProduction(session.writer());
            f.queue(8, true);
            assertTrue(f.startNext());
            f.items[13] = new ItemStack(Items.IRON_INGOT, 5);
            assertEquals(CraftPhase.WORKING, f.poll());
            assertEquals(5, session.drainStacks().get(0).getCount());
            f.items[7] = ItemStack.EMPTY;
            f.items[13] = new ItemStack(Items.IRON_INGOT, 3);
            assertEquals(CraftPhase.WORKING, f.poll());
            assertEquals(CraftPhase.DONE, f.poll());
            assertTrue(f.delegate.outputSource().collectFinal(mock(ServerPlayer.class)).stacks().isEmpty());
            assertEquals(3, session.drainStacks().stream().mapToInt(ItemStack::getCount).sum());
        }
    }

    private static void enableRealSplit(BlockIronFurnaceTileBase furnace, boolean finishing, int first, int count) {
        doCallRealMethod().when(furnace).split(finishing, first, count);
        doCallRealMethod().when(furnace).fillEmptySlots(first, count);
        doCallRealMethod().when(furnace).getSplitCounts(any(), any());
    }

    private static boolean runGuardedSplit(BlockIronFurnaceTileBase furnace, boolean finishing, int tier) {
        CallbackInfo callback = new CallbackInfo("split", true);
        try { splitHook.invoke(null, furnace, callback); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        if (!callback.isCancelled()) {
            int first = tier == 0 ? 2 : tier == 1 ? 1 : 0;
            enableRealSplit(furnace, finishing, first, 6 - first);
            furnace.split(finishing, first, 6 - first);
        }
        return callback.isCancelled();
    }

    private static Fixture fixture(int tier) {
        BlockIronFurnaceTileBase furnace = mock(BlockIronFurnaceTileBase.class);
        furnace.factoryCookTime = new int[6];
        furnace.recipeType = RecipeType.SMELTING;
        when(furnace.getTier()).thenReturn(tier);
        when(furnace.isFactory()).thenReturn(true);
        when(furnace.getEnergy()).thenReturn(10000);
        when(furnace.getMaxStackSize()).thenReturn(64);
        ItemStack[] items = new ItemStack[19];
        Arrays.fill(items, ItemStack.EMPTY);
        List<Integer> written = new ArrayList<>();
        when(furnace.getItem(anyInt())).thenAnswer(i -> items[i.getArgument(0, Integer.class)]);
        doAnswer(i -> { int s = i.getArgument(0); items[s] = i.getArgument(1); written.add(s); return null; })
                .when(furnace).setItem(anyInt(), any());

        ServerLevel level = RsiTestKit.mockEnv().withBlockEntity(BlockPos.ZERO, furnace).level();
        when(furnace.getLevel()).thenReturn(level);
        when(furnace.getBlockPos()).thenReturn(BlockPos.ZERO);
        SmeltingRecipe smelting = mock(SmeltingRecipe.class);
        when(smelting.getResultItem(RegistryAccess.EMPTY)).thenReturn(new ItemStack(Items.IRON_INGOT));
        when(smelting.getIngredients()).thenReturn(NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_ORE)));

        IronFurnacesBatchDelegate delegate = new IronFurnacesBatchDelegate();
        setField(delegate, "furnace", furnace);
        setField(delegate, "factoryMode", true);
        setField(delegate, "level", level);
        setField(delegate, "pos", BlockPos.ZERO);
        setField(delegate, "recipe", smelting);
        setField(delegate, "factoryLeaseKey", IronFurnaceFactoryLeases.key(level, BlockPos.ZERO));
        return new Fixture(delegate, furnace, level, items, written);
    }

    private record Fixture(IronFurnacesBatchDelegate delegate, BlockIronFurnaceTileBase furnace,
            ServerLevel level, ItemStack[] items, List<Integer> written) {
        void queue(int ops, boolean rainbow) {
            if (rainbow) setField(delegate, "rainbowMode", true);
            setField(delegate, "queuedMaterial", new ItemStack(Items.IRON_ORE));
            setField(delegate, "queuedOperations", ops);
        }
        IronFurnaceBatchProfile profile() { return RsiTestKit.call(delegate, "batchProfile"); }
        boolean startNext() { return RsiTestKit.<Boolean>call(delegate, "startNextPhysicalBatch"); }
        int getInt(String field) { return RsiTestKit.<Integer>getField(delegate, field); }
        CraftPhase poll() { return new OperationLifecycle(delegate).poll(level).phase(); }
    }
}
