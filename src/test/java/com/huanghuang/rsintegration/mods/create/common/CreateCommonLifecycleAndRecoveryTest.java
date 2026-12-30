package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationState;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.Containers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemHandlerHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 覆盖 Wave 1 公共底座的 4 项核心契约：
 * <ol>
 *     <li>{@link CreateAbstractBatchDelegate#prepare} 初始化顺序（子类 {@code bindMachine}/{@code structureValid}
 *     访问 {@code pos}/{@code level}/{@code recipe}/{@code ownerPlayerId} 均已就绪）及失败早退/重复 prepare 零残留；</li>
 *     <li>{@link CreatePhysicalRecovery} 在 {@code player == null} 与离线场景下不吞普通物品、不泄漏裸 {@link FluidTokenItem}；</li>
 *     <li>{@link CreateMultiMachineLifecycle} 多机器区块保活互不覆盖、绝不强加载未加载区块、一次全量释放；</li>
 *     <li>{@link CreateMultiMachineLifecycle} 封装的领地权限校验在准备和执行前 fail-closed。</li>
 * </ol>
 */
class CreateCommonLifecycleAndRecoveryTest extends BootstrapTest {
    private static final ResourceLocation OVERWORLD_ID = new ResourceLocation("minecraft", "overworld");
    private static final ResourceLocation NETHER_ID = new ResourceLocation("minecraft", "the_nether");

    @AfterEach
    void tearDown() {
        CreateMultiMachineLifecycle.clearAllOnServerStop();
        CreateWorkstationLocks.clearAll();
    }

    // -------------------------------------------------------------------------
    // 1. CreateAbstractBatchDelegate.prepare() 初始化顺序与重复准备零残留
    // -------------------------------------------------------------------------

    @Test
    void prepareInitializesContextBeforeBindMachineAndStructureValid() {
        RecordingTicketBackend tickets = new RecordingTicketBackend();
        CreateMultiMachineLifecycle lifecycle = new CreateMultiMachineLifecycle(
                new Object(), tickets, (p, l, pos) -> true);

        TestCreateDelegate delegate = new TestCreateDelegate(lifecycle);
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        BlockPos machinePos = new BlockPos(10, 64, 20);
        BlockPos auxPos = machinePos.below(2);
        BlockEntity rootBe = mock(BlockEntity.class);
        when(level.isLoaded(machinePos)).thenReturn(true);
        when(level.isLoaded(auxPos)).thenReturn(true);
        when(level.getBlockEntity(machinePos)).thenReturn(rootBe);

        Recipe<?> mockRecipe = mock(Recipe.class);
        ResourceLocation recipeId = new ResourceLocation("create", "deploying/test_gear");
        when(mockRecipe.getId()).thenReturn(recipeId);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(mockRecipe)).when(manager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mockPlayer(level, UUID.randomUUID());
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        delegate.setStorageEndpoint(endpoint);
        delegate.auxPositions = List.of(auxPos);

        PreparationResult result = delegate.prepare(player, recipeId, OVERWORLD_ID, machinePos);

        assertEquals(PreparationState.READY, result.state(), result.detail());
        assertTrue(delegate.bindSawNonNullContext, "bindMachine 必须看到已初始化的 pos/level/recipe/ownerPlayerId");
        assertTrue(delegate.structureSawNonNullContext, "structureValid 必须看到已初始化的 pos/level/recipe");
        assertEquals(machinePos, delegate.getMachinePos());
        assertEquals(OVERWORLD_ID, delegate.getMachineDim());
        assertTrue(delegate.hasActiveLockAt(machinePos), "prepare 必须同时锁定主机器 pos");
        assertTrue(delegate.hasActiveLockAt(auxPos), "prepare 必须同时锁定辅助方块 auxPos");
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, machinePos));
        assertSame(endpoint, delegate.currentEndpoint());
    }

    @Test
    void prepareFailureCleansLocksAndStaleStateAcrossRepeatedPrepares() {
        RecordingTicketBackend tickets = new RecordingTicketBackend();
        CreateMultiMachineLifecycle lifecycle = new CreateMultiMachineLifecycle(
                new Object(), tickets, (p, l, pos) -> true);

        TestCreateDelegate delegate = new TestCreateDelegate(lifecycle);
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        BlockPos firstPos = new BlockPos(1, 64, 1);
        BlockPos firstAux = firstPos.below(2);
        BlockPos secondPos = new BlockPos(20, 64, 20);
        BlockPos secondAux = secondPos.below(2);
        BlockEntity firstBe = mock(BlockEntity.class);
        BlockEntity secondBe = mock(BlockEntity.class);

        when(level.isLoaded(firstPos)).thenReturn(true);
        when(level.isLoaded(firstAux)).thenReturn(true);
        when(level.isLoaded(secondPos)).thenReturn(true);
        when(level.isLoaded(secondAux)).thenReturn(true);
        when(level.getBlockEntity(firstPos)).thenReturn(firstBe);
        when(level.getBlockEntity(secondPos)).thenReturn(secondBe);

        Recipe<?> mockRecipe = mock(Recipe.class);
        ResourceLocation recipeId = new ResourceLocation("create", "pressing/plate");
        when(mockRecipe.getId()).thenReturn(recipeId);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(mockRecipe)).when(manager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mockPlayer(level, UUID.randomUUID());
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        delegate.setStorageEndpoint(endpoint);
        delegate.auxPositions = List.of(firstAux);

        // 第一次准备成功并持有 firstPos + firstAux 双锁
        assertEquals(PreparationState.READY, delegate.prepare(player, recipeId, OVERWORLD_ID, firstPos).state());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstPos));
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstAux));

        // 第二次准备在 validateMachinePreconditions 返回 FATAL：
        // 必须释放第一次的锁、不得留下第二次的锁，且清空残余状态但保留外层注入的 storageEndpoint
        delegate.auxPositions = List.of(secondAux);
        delegate.preconditionResult = PreparationResult.fatal("forced failure");
        PreparationResult failed = delegate.prepare(player, recipeId, OVERWORLD_ID, secondPos);

        assertEquals(PreparationState.FATAL, failed.state());
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstPos), "前一次准备的主机锁必须释放");
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstAux), "前一次准备的辅助锁必须释放");
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, secondPos), "失败准备的主机锁必须释放");
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, secondAux), "失败准备的辅助锁必须释放");
        assertNull(delegate.getMachinePos(), "失败早退后 pos 不得残留旧值");
        assertTrue(delegate.subclassResetCount.get() >= 2, "失败早退必须触发子类状态重置");
        assertSame(endpoint, delegate.currentEndpoint(), "外层注入的存储端点应被保留供下次重试");

        // 恢复条件后第三次准备必须干净通过
        delegate.preconditionResult = PreparationResult.ready();
        assertEquals(PreparationState.READY, delegate.prepare(player, recipeId, OVERWORLD_ID, secondPos).state());
        assertEquals(secondPos, delegate.getMachinePos());
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, secondPos));
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, secondAux));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstPos));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, firstAux));
    }

    @Test
    void prepareAndStartLockPrimaryMachineEvenWithoutAuxiliaryBlocks() {
        RecordingTicketBackend ticketsA = new RecordingTicketBackend();
        RecordingTicketBackend ticketsB = new RecordingTicketBackend();
        CreateMultiMachineLifecycle lifecycleA = new CreateMultiMachineLifecycle(
                new Object(), ticketsA, (p, l, pos) -> true);
        CreateMultiMachineLifecycle lifecycleB = new CreateMultiMachineLifecycle(
                new Object(), ticketsB, (p, l, pos) -> true);

        TestCreateDelegate sawTask = new TestCreateDelegate(lifecycleA);
        TestCreateDelegate assemblyTask = new TestCreateDelegate(lifecycleB);
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        BlockPos sawPos = new BlockPos(12, 64, 18);
        when(level.isLoaded(sawPos)).thenReturn(true);
        when(level.getBlockEntity(sawPos)).thenReturn(mock(BlockEntity.class));

        Recipe<?> mockRecipe = mock(Recipe.class);
        ResourceLocation recipeId = new ResourceLocation("create", "cutting/planks");
        when(mockRecipe.getId()).thenReturn(recipeId);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(mockRecipe)).when(manager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mockPlayer(level, UUID.randomUUID());
        CraftStorageEndpoint endpoint = mock(CraftStorageEndpoint.class);
        sawTask.setStorageEndpoint(endpoint);
        assemblyTask.setStorageEndpoint(endpoint);
        // 无任何辅助方块（模拟 create_saw）
        sawTask.auxPositions = List.of();
        assemblyTask.auxPositions = List.of();

        // 任务 A 准备就绪：即使没有 auxPositions，主机器 sawPos 也必须被锁定
        assertEquals(PreparationState.READY, sawTask.prepare(player, recipeId, OVERWORLD_ID, sawPos).state());
        assertTrue(sawTask.hasActiveLockAt(sawPos));
        assertTrue(CreateWorkstationLocks.isLocked(OVERWORLD_ID, sawPos));

        // 另一任务 B（例如跨 ModType 的序列装配）试图准备同一 sawPos -> 必须被工作站锁拦下返回 RETRY
        PreparationResult contended = assemblyTask.prepare(player, recipeId, OVERWORLD_ID, sawPos);
        assertEquals(PreparationState.RETRY, contended.state());
        assertTrue(sawTask.hasActiveLockAt(sawPos), "竞争失败不得破坏原持有者锁");

        // 任务 A 启动（重入确认主机器锁）并随后清理释放锁
        ExtractionLedger sharedLedger = ExtractionLedger.external();
        sharedLedger.setStorageEndpoint(endpoint);
        assertTrue(sawTask.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        assertEquals(1, ticketsA.active.size());
        assertTrue(sawTask.hasActiveLockAt(sawPos));

        sawTask.cleanup(player);
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, sawPos), "清理后主机器锁必须释放");
        assertEquals(0, ticketsA.active.size());

        // 释放后任务 B 可以正常准备；若在 start 前锁被外部强占，start 必须拒绝且不得调用 placeInputs
        assertEquals(PreparationState.READY, assemblyTask.prepare(player, recipeId, OVERWORLD_ID, sawPos).state());
        assemblyTask.releaseWorkstationLocks();
        Object externalOwner = new Object();
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD_ID, sawPos, externalOwner));
        assertFalse(assemblyTask.startPreparedOperation(
                player, List.of(new ItemStack(Items.IRON_INGOT, 1)), sharedLedger));
        assertEquals(0, assemblyTask.placeInputsCalls.get(), "start 获取主机器锁失败时严禁执行 placeInputs");
        CreateWorkstationLocks.releaseAllByOwner(externalOwner);
    }

    @Test
    void prepareRejectsWhenProtectionPolicyDeniesMachineOrAuxiliaryBlock() {
        RecordingTicketBackend tickets = new RecordingTicketBackend();
        AtomicBoolean allowMachine = new AtomicBoolean(true);
        AtomicBoolean allowAux = new AtomicBoolean(false);

        BlockPos machinePos = new BlockPos(5, 70, 5);
        BlockPos auxPos = machinePos.below(2);

        CreateMultiMachineLifecycle lifecycle = new CreateMultiMachineLifecycle(
                new Object(),
                tickets,
                (player, level, pos) -> pos.equals(machinePos) ? allowMachine.get() : allowAux.get());

        TestCreateDelegate delegate = new TestCreateDelegate(lifecycle);
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        when(level.isLoaded(machinePos)).thenReturn(true);
        when(level.isLoaded(auxPos)).thenReturn(true);
        when(level.getBlockEntity(machinePos)).thenReturn(mock(BlockEntity.class));

        Recipe<?> mockRecipe = mock(Recipe.class);
        ResourceLocation recipeId = new ResourceLocation("create", "pressing/protected");
        when(mockRecipe.getId()).thenReturn(recipeId);
        RecipeManager manager = mock(RecipeManager.class);
        doReturn(Optional.of(mockRecipe)).when(manager).byKey(recipeId);
        when(level.getRecipeManager()).thenReturn(manager);

        ServerPlayer player = mockPlayer(level, UUID.randomUUID());
        delegate.setStorageEndpoint(mock(CraftStorageEndpoint.class));
        delegate.auxPositions = List.of(auxPos);

        // 辅助方块无权限 -> FATAL 且不占锁
        assertEquals(PreparationState.FATAL, delegate.prepare(player, recipeId, OVERWORLD_ID, machinePos).state());
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD_ID, auxPos));

        // 放行辅助方块但拒绝主机器 -> FATAL
        allowAux.set(true);
        allowMachine.set(false);
        assertEquals(PreparationState.FATAL, delegate.prepare(player, recipeId, OVERWORLD_ID, machinePos).state());

        // 均允许 -> READY；随后权限变更，validateExecutionContext 重校验返回 false
        allowMachine.set(true);
        assertEquals(PreparationState.READY, delegate.prepare(player, recipeId, OVERWORLD_ID, machinePos).state());
        assertTrue(delegate.validateExecutionContext(player));

        allowMachine.set(false);
        assertFalse(delegate.validateExecutionContext(player), "权限变更后 validateExecutionContext 必须拒绝继续投料");
    }

    // -------------------------------------------------------------------------
    // 2. CreatePhysicalRecovery 无玩家上下文与离线回收（物品不吞、流体不裸掉）
    // -------------------------------------------------------------------------

    @Test
    void physicalItemRecoveryWhenPlayerNullTriesOnlineLookupStorageAndOfflineWorldDrop() {
        UUID ownerUuid = UUID.randomUUID();
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        BlockPos dropPos = new BlockPos(3, 65, 4);
        when(level.isLoaded(dropPos)).thenReturn(true);

        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList playerList = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(playerList);
        when(playerList.getPlayer(ownerUuid)).thenReturn(null); // 玩家已离线

        // 模拟带完整 SequencedAssembly NBT 的半成品
        ItemStack halfBuilt = new ItemStack(Items.GOLD_INGOT, 1);
        CompoundTag seqTag = new CompoundTag();
        seqTag.putString("id", "create:sequenced_assembly/precision_mechanism");
        seqTag.putInt("Step", 7);
        halfBuilt.getOrCreateTag().put("SequencedAssembly", seqTag);

        // 场景 A：玩家离线，但原 storageEndpoint 可接收（无玩家合法内部写回）
        CraftStorageEndpoint acceptingEndpoint = mock(CraftStorageEndpoint.class);
        when(acceptingEndpoint.insert(any(ItemStack.class), eq(false)))
                .thenReturn(StorageOperationResult.inserted(
                        StorageOperationMode.PERFORM, halfBuilt, ItemStack.EMPTY));

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    null, server, ownerUuid, acceptingEndpoint, level, dropPos, halfBuilt);
            verify(acceptingEndpoint).insert(any(ItemStack.class), eq(false));
            containers.verify(() -> Containers.dropItemStack(any(), anyDouble(), anyDouble(), anyDouble(), any()), never());
        }

        // 场景 B：玩家离线且存储拒收/满 -> 安全在机器坐标掉落，绝不静默吞物
        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        StorageOperationResult rejectedHalfBuilt = StorageOperationResult.inserted(
                StorageOperationMode.PERFORM, halfBuilt, halfBuilt.copy());
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenReturn(rejectedHalfBuilt);

        try (MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    null, server, ownerUuid, fullEndpoint, level, dropPos, halfBuilt);
            containers.verify(() -> Containers.dropItemStack(
                    eq(level), eq(3.5D), eq(65.5D), eq(4.5D),
                    ArgumentMatchers.argThat(s ->
                            ItemStack.isSameItemSameTags(s, halfBuilt) && s.getCount() == 1)));
        }

        // 区块已卸载时不能丢到世界，保留原始 NBT 等玩家登录领取。
        when(level.isLoaded(dropPos)).thenReturn(false);
        CraftItemRecovery pending = mock(CraftItemRecovery.class);
        try (var storage = mockStatic(CraftItemRecovery.class)) {
            storage.when(() -> CraftItemRecovery.get(server)).thenReturn(pending);
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    null, server, ownerUuid, fullEndpoint, level, dropPos, halfBuilt);
            verify(pending).retain(eq(ownerUuid), ArgumentMatchers.argThat(
                    stack -> ItemStack.isSameItemSameTags(stack, halfBuilt) && stack.getCount() == 1));
        }
        when(level.isLoaded(dropPos)).thenReturn(true);

        // 场景 C：调用方传 player == null，但通过 ownerUuid 解析到在线玩家，且存储满 -> 交给在线玩家背包而不掉落
        ServerPlayer onlinePlayer = mockPlayer(level, ownerUuid);
        when(playerList.getPlayer(ownerUuid)).thenReturn(onlinePlayer);
        when(fullEndpoint.insert(eq(onlinePlayer), any(ItemStack.class), eq(false))).thenReturn(rejectedHalfBuilt);

        try (MockedStatic<ItemHandlerHelper> giver = mockStatic(ItemHandlerHelper.class);
             MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    null, server, ownerUuid, fullEndpoint, level, dropPos, halfBuilt);
            giver.verify(() -> ItemHandlerHelper.giveItemToPlayer(
                    eq(onlinePlayer),
                    ArgumentMatchers.argThat(s -> ItemStack.isSameItemSameTags(s, halfBuilt))));
            containers.verify(() -> Containers.dropItemStack(any(), anyDouble(), anyDouble(), anyDouble(), any()), never());
        }
    }

    @Test
    void physicalFluidTokenRecoveryNeverDropsBareTokenOrGivesToInventory() {
        UUID ownerUuid = UUID.randomUUID();
        ServerLevel level = mockLoadedLevel(OVERWORLD_ID);
        BlockPos dropPos = new BlockPos(8, 70, 9);
        when(level.isLoaded(dropPos)).thenReturn(true);

        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList playerList = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(playerList);
        when(playerList.getPlayer(ownerUuid)).thenReturn(null);

        Item tokenItem = InkFluidTestFixtures.tokenItem();
        ItemStack waterToken = FluidTokenItem.token(tokenItem, new FluidStack(Fluids.WATER, 500));

        CraftStorageEndpoint fullEndpoint = mock(CraftStorageEndpoint.class);
        StorageOperationResult unavailableWater = StorageOperationResult.failedInsert(
                StorageOperationMode.PERFORM, waterToken, StorageOperationStatus.UNAVAILABLE);
        when(fullEndpoint.insert(any(ItemStack.class), eq(false))).thenReturn(unavailableWater);

        // 即使调用方误走 returnPhysicalItemSafely 传入 FluidTokenItem 且玩家离线、存储满：
        // 必须路由至 CraftFluidRecovery.retainToEndpoint，严禁掉落世界或塞进玩家背包！
        try (MockedStatic<CraftFluidRecovery> recovery = mockStatic(CraftFluidRecovery.class);
             MockedStatic<ItemHandlerHelper> giver = mockStatic(ItemHandlerHelper.class);
             MockedStatic<Containers> containers = mockStatic(Containers.class)) {
            CreatePhysicalRecovery.returnPhysicalItemSafely(
                    null, server, ownerUuid, fullEndpoint, level, dropPos, waterToken);

            recovery.verify(() -> CraftFluidRecovery.retainToEndpoint(
                    eq(server), eq(ownerUuid), eq(null),
                    ArgumentMatchers.argThat(s ->
                            FluidTokenItem.isToken(s) && s.getCount() == 500),
                    eq(fullEndpoint)));
            giver.verify(() -> ItemHandlerHelper.giveItemToPlayer(any(), any()), never());
            containers.verify(() -> Containers.dropItemStack(any(), anyDouble(), anyDouble(), anyDouble(), any()), never());
        }

        // 在线玩家但存储满 -> 先尝试 TaskFluidAccess.refundNetwork，余量走在线 CraftFluidRecovery
        ServerPlayer onlinePlayer = mockPlayer(level, ownerUuid);
        when(playerList.getPlayer(ownerUuid)).thenReturn(onlinePlayer);

        try (MockedStatic<TaskFluidAccess> fluidAccess = mockStatic(TaskFluidAccess.class);
             MockedStatic<CraftFluidRecovery> recovery = mockStatic(CraftFluidRecovery.class);
             MockedStatic<ItemHandlerHelper> giver = mockStatic(ItemHandlerHelper.class)) {
            fluidAccess.when(() -> TaskFluidAccess.refundNetwork(eq(fullEndpoint), eq(onlinePlayer), any()))
                    .thenReturn(unavailableWater);

            CreatePhysicalRecovery.returnPhysicalFluidTokenSafely(
                    null, server, ownerUuid, fullEndpoint, waterToken);

            fluidAccess.verify(() -> TaskFluidAccess.refundNetwork(eq(fullEndpoint), eq(onlinePlayer), any()));
            recovery.verify(() -> CraftFluidRecovery.retainToEndpoint(
                    eq(onlinePlayer),
                    ArgumentMatchers.argThat(s ->
                            FluidTokenItem.isToken(s) && s.getCount() == 500),
                    eq(fullEndpoint)));
            giver.verify(() -> ItemHandlerHelper.giveItemToPlayer(any(), any()), never());
        }
    }

    // -------------------------------------------------------------------------
    // 3. CreateMultiMachineLifecycle 多机器区块保活与停服清理
    // -------------------------------------------------------------------------

    @Test
    void multiMachineLifecycleRetainsDistinctChunksWithoutOverwritingAndNeverForcesUnloaded() {
        RecordingTicketBackend tickets = new RecordingTicketBackend();
        CreateMultiMachineLifecycle lifecycle = new CreateMultiMachineLifecycle(
                new Object(), tickets, (p, l, pos) -> true);

        ServerLevel overworld = mockLoadedLevel(OVERWORLD_ID);
        ServerLevel nether = mockLoadedLevel(NETHER_ID);

        BlockPos deployerPos = new BlockPos(0, 64, 0);        // chunk (0, 0)
        BlockPos pressPos = new BlockPos(32, 64, 0);          // chunk (2, 0)
        BlockPos spoutPos = new BlockPos(0, 64, 48);          // chunk (0, 3)
        BlockPos unloadedSawPos = new BlockPos(160, 64, 160); // unloaded chunk (10, 10)
        BlockPos netherPos = new BlockPos(0, 64, 0);          // nether chunk (0, 0)

        when(overworld.isLoaded(deployerPos)).thenReturn(true);
        when(overworld.isLoaded(deployerPos.below(2))).thenReturn(true);
        when(overworld.isLoaded(pressPos)).thenReturn(true);
        when(overworld.isLoaded(spoutPos)).thenReturn(true);
        when(overworld.isLoaded(unloadedSawPos)).thenReturn(false);
        when(nether.isLoaded(netherPos)).thenReturn(true);

        // 连续保活 3 台不同区块的机器 + 跨维度机器，互不覆盖
        assertTrue(lifecycle.retainChunk(overworld, deployerPos));
        assertTrue(lifecycle.retainChunk(overworld, pressPos));
        assertTrue(lifecycle.retainChunk(overworld, spoutPos));
        assertTrue(lifecycle.retainChunk(nether, netherPos));
        assertEquals(4, lifecycle.retainedChunkCount());
        assertEquals(4, tickets.active.size());

        // 同区块重复保活幂等，不重复申请物理票据
        assertTrue(lifecycle.retainChunk(overworld, deployerPos.below(2)));
        assertEquals(4, lifecycle.retainedChunkCount());
        assertEquals(4, tickets.retainCalls.get());

        // 未加载区块必须拒绝保活（绝不强加载）
        assertFalse(lifecycle.retainChunk(overworld, unloadedSawPos));
        assertEquals(4, lifecycle.retainedChunkCount());
        assertFalse(lifecycle.isChunkRetained(overworld, unloadedSawPos));

        // 批量保活包含未加载坐标时原子回滚本次新增票据，不影响原有 4 张票据
        BlockPos freshLoadedPos = new BlockPos(64, 64, 0);
        when(overworld.isLoaded(freshLoadedPos)).thenReturn(true);
        assertFalse(lifecycle.retainChunks(overworld, List.of(freshLoadedPos, unloadedSawPos)));
        assertEquals(4, lifecycle.retainedChunkCount());
        assertFalse(lifecycle.isChunkRetained(overworld, freshLoadedPos));

        // 关联锁 + 票据在 releaseAll 后一次性幂等清空
        assertTrue(lifecycle.acquireLocks(OVERWORLD_ID, List.of(deployerPos, pressPos)));
        assertEquals(2, CreateWorkstationLocks.activeLockCount());

        lifecycle.releaseAll();
        assertEquals(0, lifecycle.retainedChunkCount());
        assertEquals(0, tickets.active.size());
        assertEquals(0, CreateWorkstationLocks.activeLockCount());

        // 重复调用 releaseAll 幂等无副作用
        lifecycle.releaseAll();
        assertEquals(0, tickets.active.size());

        // 验证停服全局清理兜底清空所有活跃生命周期残留
        assertTrue(lifecycle.retainChunk(overworld, deployerPos));
        assertTrue(lifecycle.acquireLock(OVERWORLD_ID, deployerPos));
        assertEquals(1, tickets.active.size());
        assertEquals(1, CreateWorkstationLocks.activeLockCount());

        CreateMultiMachineLifecycle.clearAllOnServerStop();
        assertEquals(0, tickets.active.size());
        assertEquals(0, CreateWorkstationLocks.activeLockCount());
    }

    // -------------------------------------------------------------------------
    // 测试夹具
    // -------------------------------------------------------------------------

    private static ServerLevel mockLoadedLevel(ResourceLocation dimId) {
        ServerLevel level = mock(ServerLevel.class);
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, dimId);
        when(level.dimension()).thenReturn(key);
        return level;
    }

    private static ServerPlayer mockPlayer(ServerLevel level, UUID uuid) {
        ServerPlayer player = mock(ServerPlayer.class);
        MinecraftServer server = mock(MinecraftServer.class);
        when(player.getUUID()).thenReturn(uuid);
        when(player.hasDisconnected()).thenReturn(false);
        when(player.serverLevel()).thenReturn(level);
        when(player.getServer()).thenReturn(server);
        when(server.getLevel(level.dimension())).thenReturn(level);
        return player;
    }

    private static final class RecordingTicketBackend implements CreateMultiMachineLifecycle.ChunkTicketBackend {
        final Set<String> active = new LinkedHashSet<>();
        final AtomicInteger retainCalls = new AtomicInteger();

        @Override
        public boolean retain(ServerLevel level, BlockPos owner) {
            retainCalls.incrementAndGet();
            active.add(level.dimension().location() + "@" + owner.toShortString());
            return true;
        }

        @Override
        public boolean release(ServerLevel level, BlockPos owner) {
            active.remove(level.dimension().location() + "@" + owner.toShortString());
            return true;
        }
    }

    private static final class TestCreateDelegate extends CreateAbstractBatchDelegate {
        boolean bindSawNonNullContext;
        boolean structureSawNonNullContext;
        List<BlockPos> auxPositions = List.of();
        PreparationResult preconditionResult = PreparationResult.ready();
        final AtomicInteger subclassResetCount = new AtomicInteger();
        final AtomicInteger placeInputsCalls = new AtomicInteger();

        TestCreateDelegate(CreateMultiMachineLifecycle lifecycle) {
            super(lifecycle);
        }

        @Nullable
        CraftStorageEndpoint currentEndpoint() {
            return storageEndpoint();
        }

        @Override
        protected boolean isRecipe(Recipe<?> candidate) {
            return candidate != null;
        }

        @Override
        protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
            return List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1));
        }

        @Override
        protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
            bindSawNonNullContext = (this.level != null
                    && this.pos != null
                    && this.recipe != null
                    && this.ownerPlayerId != null);
            return bindSawNonNullContext;
        }

        @Override
        protected boolean structureValid() {
            structureSawNonNullContext = (this.level != null && this.pos != null && this.recipe != null);
            return structureSawNonNullContext;
        }

        @Override
        protected List<BlockPos> auxiliaryLockPositions(ServerLevel currentLevel, BlockPos machinePos) {
            return auxPositions;
        }

        @Override
        protected boolean inputsIdle() {
            return true;
        }

        @Override
        protected boolean isPowered() {
            return true;
        }

        @Override
        protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
            return preconditionResult;
        }

        @Override
        protected boolean placeInputs(List<ItemStack> materials) {
            placeInputsCalls.incrementAndGet();
            placed(0);
            return true;
        }

        @Override
        protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
            return true;
        }

        @Override
        protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
            return List.of(new ItemStack(Items.IRON_NUGGET));
        }

        @Override
        protected List<ItemStack> recoverPhysicalInputs() {
            return List.of();
        }

        @Override
        protected void onResetSubclassState() {
            subclassResetCount.incrementAndGet();
        }
    }
}
