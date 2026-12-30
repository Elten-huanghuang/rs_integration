package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate.PreparationResult;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.behaviour.DirectBeltInputBehaviour;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 动力合成器终端输出收集与归属安全协作者（同包 package-private）。
 *
 * <p>集中落实 PR #43 P1-3 与 P1-4 安全硬约束：</p>
 * <ul>
 *     <li><b>P1-3（防共享容器误取他人/管道物品）</b>：
 *         <ul>
 *             <li>优先支持空 {@link DepotBlockEntity}；指向传送带（{@link BeltBlockEntity} 或非置物台
 *             {@link DirectBeltInputBehaviour}）直接 fail-closed 拒绝。</li>
 *             <li>指向普通容器（箱子/木桶等）时，要求投料前容器为空（专用独占输出容器，绝不在共享杂物箱上按差值盲抽），
 *             且在抽取阶段严格按 {@code (预期主产物 ∪ 预期 craftingRemainingItem)} 白名单与精确数量预算提取，
 *             同步维护槽位基线；任何预算外或无关物品绝不被触碰。</li>
 *         </ul>
 *     </li>
 *     <li><b>P1-4（世界掉落物捕获收紧与绝不丢弃缓冲区）</b>：
 *         <ul>
 *             <li>严禁使用通配 {@code ItemStack.EMPTY} 或大包围盒调用 {@link CraftOutputInterceptor#arm}。</li>
 *             <li>含容器剩余物的配方若终端指向开放空气，直接拒绝并提示在出口放置置物台或专用空容器。</li>
 *             <li>无剩余物的单产物开放空气出口，延迟到 {@code CRAFTING} 尾声（{@code countDown <= 60} 或临近产出）
 *             才以精确 {@code expectedOutput} 与出口点窄盒（{@code 0.35} 半径）启动捕获。</li>
 *             <li>关闭捕获句柄时，{@code drainAndClose()} 返回的任何真实物品严禁静默丢弃，必须通过
 *             {@link CreatePhysicalRecovery} 安全归还。</li>
 *         </ul>
 *     </li>
 * </ul>
 */
final class MechanicalCrafterOutputCollector {
    /** 开放空气出口在 CRAFTING 倒计时剩余不超过该值时才启动精确窄盒世界捕获（约 3 秒内）。 */
    static final int OPEN_AIR_CAPTURE_COUNTDOWN_THRESHOLD = 60;
    /** 开放空气出口窄盒半径（对应 Create {@code dropItem}: terminalCenter + 0.75 * targetDir 落在 outputPos 近端）。 */
    static final double OPEN_AIR_CAPTURE_INFLATE = 0.35D;

    /** 单类预期产出预算（精确物品类型 + NBT + 剩余可收取上限）。 */
    static final class ExpectedOutputEntry {
        final ItemStack template;
        int remainingBudget;

        ExpectedOutputEntry(ItemStack template, int count) {
            this.template = template.copyWithCount(1);
            this.remainingBudget = count;
        }
    }

    /** 同包轻量句柄抽象：隔离 {@link CraftOutputInterceptor.CaptureHandle}（其外围类带 EventBusSubscriber 注解）。 */
    @FunctionalInterface
    interface WorldCaptureHandle {
        List<ItemStack> drainAndClose();
    }

    /** 同包可注入世界捕获工厂（生产默认桥接 {@link CraftOutputInterceptor#arm}）。 */
    @FunctionalInterface
    interface WorldCaptureArmer {
        @Nullable
        WorldCaptureHandle arm(
                ResourceKey<Level> dim,
                AABB region,
                ItemStack expectedOutput,
                boolean allowOverlappingOrigins);
    }

    private static final WorldCaptureArmer DEFAULT_ARMER = (dim, region, expectedOutput, allowOverlappingOrigins) -> {
        CraftOutputInterceptor.CaptureHandle handle = CraftOutputInterceptor.arm(
                dim, region, expectedOutput, allowOverlappingOrigins);
        return handle == null ? null : handle::drainAndClose;
    };

    private final WorldCaptureArmer captureArmer;

    MechanicalCrafterOutputCollector() {
        this(DEFAULT_ARMER);
    }

    MechanicalCrafterOutputCollector(WorldCaptureArmer captureArmer) {
        this.captureArmer = captureArmer != null ? captureArmer : DEFAULT_ARMER;
    }

    @Nullable
    private BlockPos outputPos;
    @Nullable
    private Direction outputDir;
    private boolean hasOutputDepot;
    private boolean hasOutputContainer;
    private boolean hasOutputBelt;

    private final List<ExpectedOutputEntry> expectedBudget = new ArrayList<>();
    private ItemStack expectedPrimary = ItemStack.EMPTY;
    private boolean recipeHasRemainders;

    private final Map<Integer, ItemStack> containerBaseline = new HashMap<>();
    private final List<ItemStack> collectedOutputs = new ArrayList<>();
    @Nullable
    private WorldCaptureHandle worldCaptureHandle;

    void reset() {
        outputPos = null;
        outputDir = null;
        hasOutputDepot = false;
        hasOutputContainer = false;
        hasOutputBelt = false;
        expectedBudget.clear();
        expectedPrimary = ItemStack.EMPTY;
        recipeHasRemainders = false;
        containerBaseline.clear();
        collectedOutputs.clear();
        // 注意：正常重置路径若仍有未关闭句柄，调用方应先调 drainAndReturnWorldCapture；此处仅做防御清理。
        worldCaptureHandle = null;
    }

    /** 探测终端出口方块类型（先判 Depot 与 BeltBlockEntity，再查普通容器 IItemHandler）。 */
    void detectOutputTarget(ServerLevel level, MechanicalCrafterBlockEntity terminal) {
        hasOutputDepot = false;
        hasOutputContainer = false;
        hasOutputBelt = false;
        outputDir = terminal.getTargetDirection();
        outputPos = terminal.getBlockPos().relative(outputDir).immutable();
        if (!CreateKineticSupport.isPosLoaded(level, outputPos)) return;

        BlockEntity outBe = level.getBlockEntity(outputPos);
        if (outBe instanceof DepotBlockEntity depotBe
                && depotBe.getBehaviour(DepotBehaviour.TYPE) != null) {
            hasOutputDepot = true;
            hasOutputContainer = true;
            return;
        }
        // 在查询 ForgeCapabilities.ITEM_HANDLER 之前必须先排除 BeltBlockEntity：
        // Create 传送带暴露非空 ItemHandlerBeltSegment，若不先排除会被误判为容器导致产物被传送带带走。
        if (outBe instanceof BeltBlockEntity) {
            hasOutputBelt = true;
            return;
        }
        if (outBe != null && !outBe.isRemoved()) {
            Direction insertSide = outputDir.getOpposite();
            IItemHandler handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, insertSide).orElse(null);
            if (handler == null) {
                handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
            }
            if (handler != null) {
                hasOutputContainer = true;
            }
        }
    }

    @Nullable
    BlockPos outputPos() {
        return outputPos;
    }

    boolean hasOutputDepot() {
        return hasOutputDepot;
    }

    boolean hasOutputContainer() {
        return hasOutputContainer;
    }

    boolean hasOutputBelt() {
        return hasOutputBelt;
    }

    /** 仅当终端指向置物台或专用容器时无需依赖世界掉落捕获。 */
    boolean canCollectWithoutWorldCapture() {
        return hasOutputDepot || hasOutputContainer;
    }

    boolean isWorldCaptureArmed() {
        return worldCaptureHandle != null;
    }

    /** 检查出口目标是否处于空闲可独占状态（置物台与普通容器投料前均必须为空）。 */
    boolean isOutputTargetIdle(ServerLevel level) {
        if (outputPos == null || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return false;
        }
        if (hasOutputDepot) {
            DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                    level, outputPos, DepotBlockEntity.class);
            if (depotBe == null || depotBe.isRemoved()) return false;
            DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
            return depot != null && depot.isEmpty();
        }
        if (hasOutputContainer) {
            IItemHandler handler = resolveOutputItemHandler(level);
            return handler != null && isContainerEmpty(handler);
        }
        return true;
    }

    /** 校验出口目标的结构、专属空容器与开放空气剩余物限制。 */
    PreparationResult validateOutputPreconditions(
            ServerLevel level,
            MechanicalCrafterBlockEntity terminal,
            Recipe<?> recipe,
            List<IngredientSpec> required) {
        detectOutputTarget(level, terminal);
        if (outputPos == null || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return PreparationResult.retry(
                    "mechanical crafter output chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        if (hasOutputBelt) {
            return PreparationResult.fatal(
                    "mechanical crafter points to uncontrolled belt",
                    Component.translatable("rsi.create.error.crafter_output_belt"));
        }
        if (!hasOutputDepot && !hasOutputContainer) {
            BlockEntity outBe = level.getBlockEntity(outputPos);
            if (outBe instanceof SmartBlockEntity smart
                    && !(outBe instanceof DepotBlockEntity)
                    && smart.getBehaviour(DirectBeltInputBehaviour.TYPE) != null) {
                return PreparationResult.fatal(
                        "mechanical crafter points to uncontrolled belt",
                        Component.translatable("rsi.create.error.crafter_output_belt"));
            }
        }

        if (hasOutputContainer && !hasOutputDepot) {
            IItemHandler handler = resolveOutputItemHandler(level);
            if (handler == null) {
                return PreparationResult.fatal(
                        "mechanical crafter output container missing",
                        Component.translatable("rsi.create.error.crafter_structure"));
            }
            if (!isContainerEmpty(handler)) {
                return PreparationResult.retry(
                        "mechanical crafter output container is not empty",
                        Component.translatable("rsi.create.error.crafter_output_occupied"));
            }
        }

        if (!hasOutputDepot && !hasOutputContainer) {
            ItemStack previewPrimary = recipe.getResultItem(level.registryAccess());
            if (previewPrimary == null || previewPrimary.isEmpty()) {
                return PreparationResult.fatal(
                        "mechanical crafter open-air output requires deterministic primary result",
                        Component.translatable("rsi.create.error.crafter_output_open_air_remainder"));
            }
            if (recipeMayProduceRemainders(required)) {
                return PreparationResult.fatal(
                        "mechanical crafter recipe with remainders requires depot or empty output container",
                        Component.translatable("rsi.create.error.crafter_output_open_air_remainder"));
            }
        }

        return PreparationResult.ready();
    }

    /**
     * 在投料前初始化本次合成的预期产物与容器剩余物预算表，并拍摄空容器基线。
     * 开放空气出口绝不在此处提前 arm 捕获区（延迟至 CRAFTING 尾声）。
     */
    boolean prepareForCraftStart(
            ServerLevel level,
            Recipe<?> recipe,
            List<ItemStack> placedMaterials) {
        containerBaseline.clear();
        collectedOutputs.clear();
        expectedBudget.clear();
        expectedPrimary = ItemStack.EMPTY;
        recipeHasRemainders = false;

        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result != null && !result.isEmpty()) {
            expectedPrimary = result.copy();
            addBudget(result);
        }

        for (ItemStack material : placedMaterials) {
            if (material == null || material.isEmpty()) continue;
            ItemStack single = material.copyWithCount(1);
            if (single.hasCraftingRemainingItem()) {
                ItemStack remainder = single.getCraftingRemainingItem();
                if (!remainder.isEmpty()) {
                    recipeHasRemainders = true;
                    addBudget(remainder);
                }
            }
        }

        // 二次核验：开放空气模式绝不允许携带剩余物或未知主产物。
        if (!hasOutputDepot && !hasOutputContainer) {
            if (expectedPrimary.isEmpty() || recipeHasRemainders) {
                return false;
            }
            return true;
        }

        if (hasOutputContainer && !hasOutputDepot) {
            IItemHandler handler = resolveOutputItemHandler(level);
            if (handler == null || !isContainerEmpty(handler)) {
                return false;
            }
            snapshotOutputContainerBaseline(handler);
        }
        return true;
    }

    /**
     * 开放空气出口延迟启动精确世界掉落捕获：
     * 仅在进入 {@code CRAFTING} 尾声（{@code countDown <= OPEN_AIR_CAPTURE_COUNTDOWN_THRESHOLD}）或
     * {@code INSERTING} 时 arm，严禁通配 {@code ItemStack.EMPTY}，仅捕获精确 {@code expectedPrimary}
     * 且包围盒收窄至 {@code outputPos}（半径 {@code 0.35}）。
     */
    boolean ensureOpenAirCaptureArmedIfNeeded(
            ServerLevel level, String terminalPhase, int terminalCountdown) {
        if (hasOutputDepot || hasOutputContainer || worldCaptureHandle != null) {
            return true;
        }
        if (outputPos == null || expectedPrimary.isEmpty() || recipeHasRemainders) {
            return false;
        }
        boolean readyToArm = MechanicalCrafterTopology.PHASE_INSERTING.equals(terminalPhase)
                || (MechanicalCrafterTopology.PHASE_CRAFTING.equals(terminalPhase)
                && terminalCountdown <= OPEN_AIR_CAPTURE_COUNTDOWN_THRESHOLD);
        if (!readyToArm) {
            return true;
        }
        AABB narrowBox = new AABB(outputPos).inflate(OPEN_AIR_CAPTURE_INFLATE);
        worldCaptureHandle = captureArmer.arm(
                level.dimension(), narrowBox, expectedPrimary.copy(), false);
        return worldCaptureHandle != null;
    }

    /**
     * 从终端置物台或专用输出容器按严格白名单预算抽取本任务产物与剩余物。
     * 任何不在 {@code (主产物 ∪ 预期剩余物)} 预算内的外部物品绝不被触碰。
     */
    boolean drainOutputTargetIntoCollected(ServerLevel level) {
        if (outputPos == null || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return false;
        }
        if (hasOutputDepot) {
            return drainDepotOutputs(level);
        }
        if (hasOutputContainer) {
            return drainContainerBudgetedOutputs(level);
        }
        return false;
    }

    /** 收取开放空气世界捕获缓冲区中符合预算的产物，超出预算的意外物品通过安全回收归还而不静默吞掉。 */
    void drainWorldCaptureIntoCollected(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ServerLevel level) {
        if (worldCaptureHandle == null) return;
        List<ItemStack> captured = worldCaptureHandle.drainAndClose();
        worldCaptureHandle = null;
        for (ItemStack stack : captured) {
            if (stack == null || stack.isEmpty()) continue;
            int allowed = consumeBudget(stack, stack.getCount());
            if (allowed > 0) {
                collectedOutputs.add(stack.copyWithCount(allowed));
            }
            int excess = stack.getCount() - allowed;
            if (excess > 0) {
                // 超出预算的捕获物绝不静默丢弃，安全归还。
                CreatePhysicalRecovery.returnPhysicalItemSafely(
                        player, server, ownerPlayerId, endpoint, level, outputPos, stack.copyWithCount(excess));
            }
        }
    }

    /**
     * 安全关闭世界捕获句柄并将缓冲区内所有已拦截实物通过 {@link CreatePhysicalRecovery} 归还，
     * 彻底杜绝 {@code drainAndClose()} 返回值被静默销毁。
     */
    void closeAndReturnWorldCapture(
            @Nullable ServerPlayer player,
            @Nullable MinecraftServer server,
            @Nullable UUID ownerPlayerId,
            @Nullable CraftStorageEndpoint endpoint,
            @Nullable ServerLevel level) {
        if (worldCaptureHandle == null) return;
        List<ItemStack> captured = worldCaptureHandle.drainAndClose();
        worldCaptureHandle = null;
        if (captured != null && !captured.isEmpty()) {
            CreatePhysicalRecovery.returnPhysicalItemsSafely(
                    player, server, ownerPlayerId, endpoint, level, outputPos, captured);
        }
    }

    /** 取出全部已收集产物并清空内部缓冲（供正常完成交接或取消安全回收）。 */
    List<ItemStack> takeCollectedOutputs() {
        List<ItemStack> out = new ArrayList<>(collectedOutputs.size());
        for (ItemStack stack : collectedOutputs) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        collectedOutputs.clear();
        return out;
    }

    /** 仅供单元测试查询当前容器槽位基线与剩余预算。 */
    int remainingBudgetFor(ItemStack sample) {
        int total = 0;
        for (ExpectedOutputEntry entry : expectedBudget) {
            if (ItemStack.isSameItemSameTags(entry.template, sample)) {
                total += entry.remainingBudget;
            }
        }
        return total;
    }

    // -------------------------------------------------------------------------
    // 内部容器/置物台按预算抽取实现
    // -------------------------------------------------------------------------

    private boolean drainDepotOutputs(ServerLevel level) {
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                level, outputPos, DepotBlockEntity.class);
        if (depotBe == null || depotBe.isRemoved()) return false;
        boolean drainedAny = false;

        IItemHandler handler = depotBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                int allowed = peekBudget(stack, stack.getCount());
                if (allowed <= 0) continue;
                ItemStack extracted = handler.extractItem(slot, allowed, false);
                if (!extracted.isEmpty()) {
                    consumeBudget(extracted, extracted.getCount());
                    collectedOutputs.add(extracted.copy());
                    drainedAny = true;
                }
            }
        }

        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot != null && !depot.getHeldItemStack().isEmpty()) {
            ItemStack held = depot.getHeldItemStack();
            int allowed = peekBudget(held, held.getCount());
            if (allowed >= held.getCount()) {
                consumeBudget(held, held.getCount());
                collectedOutputs.add(held.copy());
                depot.removeHeldItem();
                drainedAny = true;
            }
        }

        if (drainedAny) {
            depotBe.notifyUpdate();
        }
        return drainedAny;
    }

    /**
     * 严格白名单 + 数量预算 + 基线同步的容器增量抽取：
     * 只抽取增量中匹配 {@code (主产物 ∪ 预期剩余物)} 且不超过剩余预算的部分，
     * 外部玩家/管道在合成中途放入的任何无关物品（如 64 颗钻石）或超预算数量原封不动留在箱子中。
     */
    private boolean drainContainerBudgetedOutputs(ServerLevel level) {
        IItemHandler handler = resolveOutputItemHandler(level);
        if (handler == null) return false;
        boolean drainedAny = false;

        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack current = handler.getStackInSlot(slot);
            ItemStack base = containerBaseline.getOrDefault(slot, ItemStack.EMPTY);
            if (current.isEmpty()) {
                containerBaseline.put(slot, ItemStack.EMPTY);
                continue;
            }

            int delta;
            if (base.isEmpty()) {
                delta = current.getCount();
            } else if (ItemStack.isSameItemSameTags(current, base)) {
                delta = current.getCount() - base.getCount();
                if (delta < 0) {
                    // 外部取走了原有物品：下调基线到当前值，避免后续误算增量为产物。
                    containerBaseline.put(slot, current.copy());
                    continue;
                }
            } else {
                // 槽位被外部替换为别的物品：只检查是否匹配预期预算，绝不把外部杂物当作产物抽走！
                delta = current.getCount();
            }

            if (delta <= 0) continue;

            int allowed = peekBudget(current, delta);
            if (allowed <= 0) {
                // 无关外部物品或超出预算：原样留在容器中并同步基线，防止后续重复计算。
                containerBaseline.put(slot, current.copy());
                continue;
            }

            ItemStack extracted = handler.extractItem(slot, allowed, false);
            if (!extracted.isEmpty()) {
                consumeBudget(extracted, extracted.getCount());
                collectedOutputs.add(extracted.copy());
                drainedAny = true;
                // 抽取后以当前容器真实残留重新同步基线。
                ItemStack after = handler.getStackInSlot(slot);
                containerBaseline.put(slot, after.isEmpty() ? ItemStack.EMPTY : after.copy());
            }
        }
        return drainedAny;
    }

    @Nullable
    private IItemHandler resolveOutputItemHandler(ServerLevel level) {
        if (outputPos == null || outputDir == null || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return null;
        }
        BlockEntity outBe = level.getBlockEntity(outputPos);
        if (outBe == null || outBe.isRemoved() || outBe instanceof BeltBlockEntity) return null;
        Direction side = outputDir.getOpposite();
        IItemHandler handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
        if (handler == null) {
            handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        }
        return handler;
    }

    private static boolean isContainerEmpty(IItemHandler handler) {
        for (int i = 0; i < handler.getSlots(); i++) {
            if (!handler.getStackInSlot(i).isEmpty()) return false;
        }
        return true;
    }

    private void snapshotOutputContainerBaseline(IItemHandler handler) {
        containerBaseline.clear();
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack stack = handler.getStackInSlot(i);
            containerBaseline.put(i, stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
    }

    private static boolean recipeMayProduceRemainders(
            List<IngredientSpec> required) {
        if (required == null) return false;
        for (var spec : required) {
            if (spec == null || spec.ingredient() == null) continue;
            for (ItemStack candidate : spec.ingredient().getItems()) {
                if (candidate != null && !candidate.isEmpty() && candidate.hasCraftingRemainingItem()) {
                    return true;
                }
            }
        }
        return false;
    }

    private void addBudget(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        for (ExpectedOutputEntry entry : expectedBudget) {
            if (ItemStack.isSameItemSameTags(entry.template, stack)) {
                entry.remainingBudget += stack.getCount();
                return;
            }
        }
        expectedBudget.add(new ExpectedOutputEntry(stack, stack.getCount()));
    }

    private int peekBudget(ItemStack stack, int maxCount) {
        if (stack == null || stack.isEmpty() || maxCount <= 0) return 0;
        int available = 0;
        for (ExpectedOutputEntry entry : expectedBudget) {
            if (entry.remainingBudget > 0 && ItemStack.isSameItemSameTags(entry.template, stack)) {
                available += entry.remainingBudget;
            }
        }
        return Math.min(maxCount, available);
    }

    private int consumeBudget(ItemStack stack, int count) {
        if (stack == null || stack.isEmpty() || count <= 0) return 0;
        int remainingToTake = count;
        for (ExpectedOutputEntry entry : expectedBudget) {
            if (remainingToTake <= 0) break;
            if (entry.remainingBudget > 0 && ItemStack.isSameItemSameTags(entry.template, stack)) {
                int take = Math.min(remainingToTake, entry.remainingBudget);
                entry.remainingBudget -= take;
                remainingToTake -= take;
            }
        }
        return count - remainingToTake;
    }
}
