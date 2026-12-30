package com.huanghuang.rsintegration.crafting.loadbalancer;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CancelReason;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities.OutputOwnership;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.BulkOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.GraphConcurrencyPolicy;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MachineOperation;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.ModVersionDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.OperationLifecycle;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext.ReservedMaterial;
import com.huanghuang.rsintegration.crafting.batch.PreparationMessageScope;
import com.huanghuang.rsintegration.crafting.batch.ProductionEvidence;
import com.huanghuang.rsintegration.crafting.batch.RepeatedOperationPlan;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.graph.OperationBudget;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.graph.OperationResourceCoordinator;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.matcher.StackCopies;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.magic.MagicResourceTaskReservation;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.registry.ModType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * A dynamic pool of physical machines executing one recipe operation at a time.
 * A worker that finishes immediately collects its output and claims the next
 * operation without waiting for slower siblings.
 *
 * <p><b>THREAD SAFETY:</b> This class is <b>NOT</b> thread-safe.
 * All methods must be called from the server tick thread only.
 * Internal state (workers, settledResults, etc.) is not synchronized;
 * calling from worker threads will cause data races.
 */
public final class ParallelCraftGroup implements IBatchDelegate, MachineOperation, ProductionEvidence {
    @Override public MachineOperation machineOperation() { return this; }

    private static final int MAX_START_PROBES_PER_TICK = 32;

    private final List<WorkerSlot> workers = new ArrayList<>();
    private final Map<Integer, CraftOutputInterceptor.CaptureHandle> legacyCaptureHandles = new HashMap<>();
    private final List<ItemStack> settledResults = new ArrayList<>();
    private final List<CollectedOutput> reportedResources = new ArrayList<>();
    private final List<CollectedOutput> observedProduction = new ArrayList<>();
    private final ModType modType;
    private final ResourceLocation recipeId;
    private final BatchConcurrencyCapabilities concurrencyCapabilities;
    private final boolean inferMode;
    @Nullable private final Function<BoundMachine, IBatchDelegate> delegateFactory;
    @Nullable private final CraftStorageEndpoint storageEndpoint;
    private final OperationQueue operations;
    private int logicalOperationsPerStart = 1;
    private boolean atomicMaterialBatch;
    private final OperationRangeSet safelyRecoverableVirtual;
    private final OperationRangeSet unsettledOperations;
    private BlockPos representativePos = BlockPos.ZERO;
    private MinecraftServer machineServer;
    @Nullable private MagicResourceTaskReservation magicResourceTaskReservation;
    private ServerPlayer player;
    private ExtractionLedger sharedLedger;
    private final ExtractionLedger delegateExtractedLedger;
    /** 复杂分配保留旧矩阵；普通同质消费输入使用 bulkOperationMaterials。 */
    @Nullable private RepeatedOperationPlan repeatedOperationPlan;
    @Nullable private BulkOperationMaterials bulkOperationMaterials;
    @Nullable private CountedOperationMaterials countedMaterials;
    private boolean bulkInitialRecovered;
    private boolean bulkProducerRecovered;
    private List<List<ItemStack>> virtualDebits = List.of();
    private List<List<ItemStack>> producerDebits = List.of();
    private List<ExtractionLedger.ReservationToken> reservationTokens = List.of();
    /** Reservations for reusable materials, grouped by physical worker. */
    private List<ExtractionLedger.ReservationToken> reusableReservationTokens = List.of();
    /** 每台机器的实际份额同时用于发料和耐久工具预留。 */
    private int[] plannedShares = new int[0];
    private int[] assignedShares = new int[0];
    private boolean[] reusableReservationsSettled = new boolean[0];
    private MaterialPlan operationPlan = MaterialPlan.privateExtraction();
    @Nullable private MaterialPlan plannedLayout;
    private ItemStack targetOutput;
    private boolean plannedOutput;
    private IntegrationResourceKey targetResource;
    @Nullable private TaskFluidAccess nodeFluidAccess;
    private OperationBudget craftOperationBudget;
    private OperationBudget globalOperationBudget;
    private OperationExecutionKernel operationKernel;
    @Nullable private MachineLeaseRegistry machineLeases;
    private UUID craftId;
    private NodeId nodeId;
    private int operationSequenceBase;
    private boolean sharedMaterialMode;
    private boolean started;
    private boolean draining;
    private boolean queuedMaterialsRecovered;
    private long waitingSinceTick = -1;
    private String lastStartFailure = "";
    private String failureDetail = "";
    private long lastProgressTick = -1;
    private long lastWaitReportTick = -1;
    private int lastObservedCompleted;
    private long lastObservedCaptured;
    private long nextWaitCheckTick;
    private long productionSequence;
    private long workProgressSequence;
    private long currentTick;
    private long probeTick = Long.MIN_VALUE;
    private int startProbes;
    private int dispatchCursor;
    private BooleanSupplier dispatchAllowed = () -> true;
    private BooleanSupplier observationAllowed = () -> true;
    private int transferCursor;
    private int observationCursor;
    private boolean transferStarted;
    private boolean transferComplete;
    /** Whether every worker requiring physical cleanup was successfully cleaned. */
    private boolean physicalFailureCleanupCompleted;
    private boolean failureCleanupFinished;
    @Nullable private List<ItemStack> failureRecoveredInputs;
    private List<ItemStack> failureRecoveredProducerInputs;
    private List<ItemStack> failureRecoveredVirtualInputs = List.of();
    /** Terminal state observed before failure cleanup clears worker operation ids. */
    @Nullable private OperationExecutionKernel.TerminalClass failureTerminalClass;

    private enum ChildPreparationState { READY, RETRY, FATAL }

    private record ChildPreparation(ChildPreparationState state, IBatchDelegate delegate, String detail) {
        static ChildPreparation ready(IBatchDelegate delegate) { return new ChildPreparation(ChildPreparationState.READY, delegate, ""); }
        static ChildPreparation retry(String detail) { return new ChildPreparation(ChildPreparationState.RETRY, null, detail); }
        static ChildPreparation fatal(String detail) { return new ChildPreparation(ChildPreparationState.FATAL, null, detail); }
    }

    private static final class WorkerSlot {
        int id;
        final BoundMachine machine;
        IBatchDelegate delegate;
        OperationLifecycle operation;
        OperationExecutionKernel.Session operationSession;
        List<Integer> operationIds = List.of();
        int dispatchedFirst;
        int dispatchedCount;
        boolean pristineDelegate = true;
        boolean preparationReleased;
        boolean hasStartedOperation;
        boolean startAttempted;
        boolean reusableDispatched;
        boolean needsFailureCleanup;
        long observedCapturedCount;
        long observedCompletedWork;
        final RetryBackoff retry = new RetryBackoff();
        CraftObservation lastObservation = new CraftObservation(CraftPhase.WAITING_FOR_START);

        WorkerSlot(int id, BoundMachine machine, IBatchDelegate delegate) {
            this.id = id;
            this.machine = machine;
            this.delegate = delegate;
            this.operation = new OperationLifecycle(delegate);
        }

        boolean running() { return !operationIds.isEmpty(); }
        void clearOperations() { operationIds = List.of(); }
    }

    static final class RetryBackoff {
        private int attempts;
        private long untilTick;

        boolean ready(long tick) { return tick >= untilTick; }

        void defer(long tick) {
            attempts = Math.min(6, attempts + 1);
            untilTick = tick + Math.min(20, 1 << attempts);
        }

        void reset() {
            attempts = 0;
            untilTick = 0;
        }
    }

    public void setDispatchAllowed(BooleanSupplier dispatchAllowed) {
        this.dispatchAllowed = Objects.requireNonNull(dispatchAllowed, "dispatchAllowed");
    }

    public void setObservationAllowed(BooleanSupplier observationAllowed) {
        this.observationAllowed = Objects.requireNonNull(observationAllowed, "observationAllowed");
    }

    public void setMachineLeases(MachineLeaseRegistry machineLeases) {
        this.machineLeases = Objects.requireNonNull(machineLeases, "machineLeases");
    }

    /** 仅在没有在途操作、且相关机器确实被其他操作占用时暂停排队计时。 */
    public boolean isWaitingForLeasedMachine() {
        if (draining || machineLeases == null || operations.queuedOperations() == 0
                || operations.runningOperations() > 0) return false;
        for (int i = 0, n = workers.size(); i < n; i++) {
            WorkerSlot worker = workers.get(i);
            if (machineLeases.isLeased(new MachineLeaseRegistry.MachineKey(
                    worker.machine.dim(), worker.delegate.getOperationMachinePos(worker.machine.pos()), modType.id()))) {
                return true;
            }
        }
        return false;
    }

    /** 已观察到新的物理产物；不必等整个缓冲子批次完成才刷新超时。 */
    public long getProductionSequence() { return productionSequence; }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player, int totalOperations) {
        this(machines, modType, recipeId, player, totalOperations, false, null);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities) {
        this(machines, modType, recipeId, player, totalOperations, inferMode, concurrencyCapabilities, null);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint) {
        this(machines, modType, recipeId, player, totalOperations, inferMode,
                concurrencyCapabilities, storageEndpoint, machines.size());
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers) {
        this(machines, modType, recipeId, player, totalOperations, inferMode,
                concurrencyCapabilities, storageEndpoint, maxWorkers, null);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers,
                              @Nullable Function<BoundMachine, IBatchDelegate> delegateFactory) {
        this(machines, modType, recipeId, player, totalOperations, inferMode,
                concurrencyCapabilities, storageEndpoint, maxWorkers, delegateFactory, null);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers,
                              @Nullable Function<BoundMachine, IBatchDelegate> delegateFactory,
                              @Nullable IBatchDelegate preparedDelegate) {
        this(machines, modType, recipeId, player, totalOperations, inferMode, concurrencyCapabilities,
                storageEndpoint, maxWorkers, delegateFactory, preparedDelegate, MaterialAccess.EXTERNAL);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers,
                              @Nullable Function<BoundMachine, IBatchDelegate> delegateFactory,
                              @Nullable IBatchDelegate preparedDelegate, MaterialAccess materialAccess) {
        this(machines, modType, recipeId, player, totalOperations, inferMode, concurrencyCapabilities,
                storageEndpoint, maxWorkers, delegateFactory, preparedDelegate, materialAccess, null);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers,
                              @Nullable Function<BoundMachine, IBatchDelegate> delegateFactory,
                              @Nullable IBatchDelegate preparedDelegate, MaterialAccess materialAccess,
                              @Nullable MaterialPlan plannedLayout) {
        this(machines, modType, recipeId, player, totalOperations, inferMode, concurrencyCapabilities,
                storageEndpoint, maxWorkers, delegateFactory,
                preparedDelegate == null ? null : List.of(preparedDelegate), materialAccess, plannedLayout);
    }

    public ParallelCraftGroup(List<BoundMachine> machines, ModType modType,
                              ResourceLocation recipeId, ServerPlayer player,
                              int totalOperations, boolean inferMode,
                              @Nullable BatchConcurrencyCapabilities concurrencyCapabilities,
                              @Nullable CraftStorageEndpoint storageEndpoint, int maxWorkers,
                              @Nullable Function<BoundMachine, IBatchDelegate> delegateFactory,
                              @Nullable List<IBatchDelegate> preparedDelegates, MaterialAccess materialAccess,
                              @Nullable MaterialPlan plannedLayout) {
        this.delegateExtractedLedger = materialAccess.newLedger();
        this.plannedLayout = plannedLayout;
        this.modType = modType;
        this.recipeId = recipeId;
        this.inferMode = inferMode;
        this.delegateFactory = delegateFactory;
        this.concurrencyCapabilities = concurrencyCapabilities;
        this.storageEndpoint = storageEndpoint;
        this.player = player;
        this.operations = new OperationQueue(totalOperations);
        this.safelyRecoverableVirtual = new OperationRangeSet(totalOperations);
        this.unsettledOperations = new OperationRangeSet(totalOperations);
        int preparedCount = preparedDelegates == null ? 0 : preparedDelegates.size();
        boolean[] consumedPrepared = preparedCount > 0 ? new boolean[preparedCount] : null;
        try {
            int workerId = 0;
            for (int i = 0, n = machines.size(); i < n; i++) {
                BoundMachine machine = machines.get(i);
                if (!needsMoreWorkers(workers.size(), maxWorkers, totalOperations)) break;
                IBatchDelegate prebuilt = i < preparedCount ? preparedDelegates.get(i) : null;
                ChildPreparation preparation;
                if (prebuilt != null) {
                    consumedPrepared[i] = true;
                    preparation = ChildPreparation.ready(prebuilt);
                } else {
                    preparation = prepareChildDelegate(machine, player);
                }
                if (preparation.state() != ChildPreparationState.READY || preparation.delegate() == null) {
                    if (preparation.detail() != null && !preparation.detail().isBlank()) this.failureDetail = preparation.detail();
                    if (preparation.state() == ChildPreparationState.FATAL) {
                        RsiCore.LOGGER.warn("[RSI-ParallelGroup] Rejecting worker {}: {}", machine.pos(), preparation.detail());
                    }
                    continue;
                }
                workers.add(new WorkerSlot(workerId++, machine, preparation.delegate()));
                if (representativePos.equals(BlockPos.ZERO)) representativePos = machine.pos();
            }
            assignWork(totalOperations);
            this.assignedShares = new int[workers.size()];
            refreshMaterialSpecs();
        } catch (RuntimeException exception) {
            releasePreparationResources();
            throw exception;
        } finally {
            if (consumedPrepared != null) {
                for (int i = 0; i < preparedCount; i++) {
                    if (!consumedPrepared[i]) {
                        IBatchDelegate unused = preparedDelegates.get(i);
                        if (unused != null) {
                            BoundMachine machine = i < machines.size() ? machines.get(i) : null;
                            if (machine != null) releasePreparationQuietly(unused, machine);
                            else {
                                try { unused.releasePreparationResources(); } catch (RuntimeException ignored) {}
                            }
                        }
                    }
                }
            }
        }
        RsiCore.LOGGER.debug("[RSI-ParallelGroup] Created {}/{} workers for {} operations of {}",
                workers.size(), machines.size(), totalOperations, recipeId);
    }

    static boolean needsMoreWorkers(int readyWorkers, int maxWorkers, int totalOperations) {
        return readyWorkers < Math.min(Math.max(0, maxWorkers), Math.max(0, totalOperations));
    }

    private void assignWork(int totalOperations) {
        plannedShares = balancedShares(totalOperations, workers.size());
        if (workers.size() < 2) return;
        var priorities = AltarBindingRegistry.machinePriorities(player);
        if (priorities.isEmpty()) return;
        MachineWorkShares.prioritize(plannedShares, priorities,
                i -> workers.get(i).machine, i -> workers.get(i).delegate);
        // 在预留材料前释放没有份额的候补机器，操作队列与工具数组共用连续编号。
        if (workers.removeIf(worker -> {
            if (plannedShares[worker.id] > 0) return false;
            releasePristineDelegate(worker);
            return true;
        })) {
            plannedShares = Arrays.stream(plannedShares).filter(count -> count > 0).toArray();
            for (int i = 0; i < workers.size(); i++) workers.get(i).id = i;
            representativePos = workers.get(0).machine.pos();
        }
    }

    /**
     * 把总操作数均衡拆成每个 worker 的固定份额：余数从前往后各加一。
     * 例如 3 个操作、2 台机器 -> [2, 1]，而不是让第一个 worker 抢走 2、
     * 第二个再拿 1 这种依赖执行顺序的结果。
     */
    static int[] balancedShares(int totalOperations, int workerCount) {
        if (workerCount <= 0 || totalOperations <= 0) return new int[0];
        int[] shares = new int[workerCount];
        int base = totalOperations / workerCount;
        int remainder = totalOperations % workerCount;
        for (int i = 0; i < workerCount; i++) shares[i] = base + (i < remainder ? 1 : 0);
        return shares;
    }

    @Override
    public IBatchDelegate.PreparationResult prepare(ServerPlayer player, ResourceLocation recipeId,
                                                    @Nullable ResourceLocation dim, BlockPos pos) {
        if (!workers.isEmpty()) return IBatchDelegate.PreparationResult.ready();
        return IBatchDelegate.PreparationResult.retry(
                failureDetail == null || failureDetail.isBlank() ? "no validated worker is available" : failureDetail);
    }

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        return !workers.isEmpty();
    }

    @Override
    public MaterialPlan materialPlan() { return operationPlan; }

    public void setPlannedMaterialLayout(MaterialPlan plan) {
        plannedLayout = plan;
        refreshMaterialSpecs();
    }

    public ResourceLocation recipeId() { return recipeId; }

    public void setAtomicBatchOperations(int logicalOperations) {
        if (operations.totalOperations() != 1 || workers.size() != 1 || logicalOperations <= 0) {
            throw new IllegalArgumentException("atomic batch needs one execution worker");
        }
        logicalOperationsPerStart = logicalOperations;
        atomicMaterialBatch = true;
        workers.get(0).delegate.prepareGraphBatch(logicalOperations);
        refreshMaterialSpecs();
    }

    public int getMaterialOperations() { return operations.totalOperations(); }

    public CountedOperationMaterials.Builder materialBuilder() {
        return new CountedOperationMaterials.Builder(plannedShares);
    }

    @Override
    public void configureMaterialReservation(ExtractionLedger ledger, ServerPlayer player) {
        for (WorkerSlot worker : workers) worker.delegate.configureMaterialReservation(ledger, player);
    }

    @Override
    public boolean validateExecutionContext(ServerPlayer player) {
        // 已结算的 worker 已释放机器和槽位，不能再用旧占用状态校验其产物。
        // 每份产物在 settleCompletedOperation 中、清理机器前单独完成校验。
        for (int i = 0, n = workers.size(); i < n; i++) {
            WorkerSlot worker = workers.get(i);
            if ((!worker.hasStartedOperation || worker.running())
                    && !worker.delegate.validateExecutionContext(player)) {
                return false;
            }
        }
        return true;
    }

    public void setCountedOperationMaterials(CountedOperationMaterials materials) {
        if (materials.operations() != operations.totalOperations() || !materials.matches(operationPlan)) {
            throw new IllegalArgumentException("counted materials do not match operation layout");
        }
        for (WorkerSlot worker : workers) {
            for (int slot : materials.mixedReusableStock(worker.id).keySet()) {
                if (!worker.delegate.supportsMixedReusableStock(slot)) {
                    throw new IllegalArgumentException("delegate cannot own mixed reusable stock at slot " + slot);
                }
            }
        }
        countedMaterials = materials;
    }

    public boolean usesCountedOperationMaterials() { return countedMaterials != null; }

    static List<IngredientSpec> graphReservationSpecs(List<IngredientSpec> perOperationSpecs,
                                                      int operationCount, int workerCount) {
        if (perOperationSpecs == null || perOperationSpecs.isEmpty() || operationCount <= 0 || workerCount <= 0) {
            return List.of();
        }
        return new GraphReservationSpecView(perOperationSpecs, operationCount, workerCount);
    }

    static List<IngredientSpec> repeatSpecs(List<IngredientSpec> specs, int operationCount) {
        return specs.isEmpty() || operationCount <= 0 ? List.of() : new RepeatedSpecView(List.copyOf(specs), operationCount);
    }

    private static final class RepeatedSpecView extends AbstractList<IngredientSpec> implements RandomAccess {
        private final List<IngredientSpec> base;
        private final int size;

        private RepeatedSpecView(List<IngredientSpec> base, int operationCount) {
            this.base = base;
            this.size = Math.multiplyExact(base.size(), operationCount);
        }

        @Override
        public IngredientSpec get(int index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException("index: " + index);
            return base.get(index % base.size());
        }

        @Override
        public int size() { return size; }
    }

    private static final class GraphReservationSpecView extends AbstractList<IngredientSpec> implements RandomAccess {
        private final List<IngredientSpec> base;
        private final int[] cumulativeSizes;
        private final int size;

        private GraphReservationSpecView(List<IngredientSpec> specs, int operationCount, int workerCount) {
            this.base = List.copyOf(specs);
            this.cumulativeSizes = new int[base.size()];
            int total = 0;
            for (int index = 0; index < base.size(); index++) {
                int copies = base.get(index).consumption().reusableWithinWorkerBatch() ? workerCount : operationCount;
                total = Math.addExact(total, copies);
                cumulativeSizes[index] = total;
            }
            this.size = total;
        }

        @Override
        public IngredientSpec get(int index) {
            if (index < 0 || index >= size) throw new IndexOutOfBoundsException("index: " + index);
            int low = 0, high = cumulativeSizes.length - 1;
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (index < cumulativeSizes[middle]) high = middle;
                else low = middle + 1;
            }
            return base.get(low);
        }

        @Override
        public int size() { return size; }
    }

    /**
     * Preserve the child's private-ledger graph contract when this group is
     * used as the graph node delegate. Some machines (for example Arcane
     * Iterator) deliberately expose no graph material specs because they run
     * several internal stages and own extraction themselves. Without this
     * delegation the group is rejected as having no graph materials before it
     * can dispatch its workers through their private ledgers.
     */
    @Override
    public boolean requiresPrivateLedgerGraphDispatch() {
        return !workers.isEmpty() && requiresPrivateLedgerGraphDispatch(workers.get(0).delegate);
    }

    @Override
    public boolean usesTaskFluidInputs() {
        return !workers.isEmpty() && workers.get(0).delegate.usesTaskFluidInputs();
    }

    public void setNodeFluidAccess(TaskFluidAccess access) {
        nodeFluidAccess = Objects.requireNonNull(access);
        reconfigureWorkers();
    }

    static boolean requiresPrivateLedgerGraphDispatch(@Nullable IBatchDelegate delegate) {
        return delegate != null && delegate.requiresPrivateLedgerGraphDispatch();
    }

    public void setReservationTokens(List<ExtractionLedger.ReservationToken> tokens) {
        this.reservationTokens = List.copyOf(tokens);
    }

    public void setBulkOperationMaterials(BulkOperationMaterials materials) {
        if (materials.operations() != operations.totalOperations() || !materials.matches(operationPlan)) {
            throw new IllegalArgumentException("bulk materials do not match operation layout");
        }
        this.bulkOperationMaterials = materials;
    }

    public boolean usesBulkOperationMaterials() { return bulkOperationMaterials != null; }

    /**
     * Records the reservations that equip each worker with its reusable
     * materials. They are intentionally separate from operation tokens because
     * operation completion must not consume a catalyst that remains installed
     * for later operations.
     */
    public void setReusableReservationTokens(List<ExtractionLedger.ReservationToken> tokens) {
        this.reusableReservationTokens = List.copyOf(tokens);
        this.reusableReservationsSettled = new boolean[this.reusableReservationTokens.size()];
    }

    private static List<List<ItemStack>> copyDebits(List<List<ItemStack>> debits) {
        List<List<ItemStack>> copies = new ArrayList<>(debits.size());
        for (int i = 0, n = debits.size(); i < n; i++) copies.add(List.copyOf(StackCopies.excludingEmpty(debits.get(i))));
        return List.copyOf(copies);
    }

    public void setVirtualDebits(List<List<ItemStack>> debits) { this.virtualDebits = copyDebits(debits); }

    public void setProducerDebits(List<List<ItemStack>> debits) { this.producerDebits = copyDebits(debits); }

    public void setOperationBudgets(OperationBudget craftBudget, OperationBudget globalBudget) {
        this.craftOperationBudget = craftBudget;
        this.globalOperationBudget = globalBudget;
    }

    public void setOperationKernel(OperationExecutionKernel kernel, UUID craftId, NodeId nodeId,
                                   OperationBudget craftBudget) {
        setOperationKernel(kernel, craftId, nodeId, craftBudget, 0);
    }

    public void setOperationKernel(OperationExecutionKernel kernel, UUID craftId, NodeId nodeId,
                                   OperationBudget craftBudget, int operationSequenceBase) {
        if (operationSequenceBase < 0) throw new IllegalArgumentException("operation sequence base must be non-negative");
        this.operationKernel = kernel;
        this.craftId = craftId;
        this.nodeId = nodeId;
        this.craftOperationBudget = craftBudget;
        this.operationSequenceBase = operationSequenceBase;
    }

    @Override
    public boolean start(@NotNull OperationStartContext context) {
        RepeatedOperationPlan repeated = context.repeatedOperationPlan();
        boolean shared;
        if (bulkOperationMaterials != null || countedMaterials != null) {
            if (repeated != null || context.buffered() || !context.materials().isEmpty()
                    || !context.materialPlan().entries().isEmpty()
                    || context.materialOwnership() != OperationStartContext.MaterialOwnership.CHAIN_RESERVED) {
                return false;
            }
            shared = true;
        } else if (repeated == null) {
            if (context.materialOwnership() != OperationStartContext.MaterialOwnership.DELEGATE_EXTRACTED
                    || !context.materials().isEmpty() || context.buffered()) return false;
            shared = false;
        } else {
            int total = operations.totalOperations();
            if (operationPlan.entries().isEmpty()
                    || context.materialOwnership() != OperationStartContext.MaterialOwnership.CHAIN_RESERVED
                    || repeated.operations() != total || !operationPlan.equals(repeated.materialPlan())
                    || reservationTokens.size() != total || virtualDebits.size() != total
                    || (!producerDebits.isEmpty() && producerDebits.size() != total)) {
                return false;
            }
            this.repeatedOperationPlan = repeated;
            shared = true;
        }
        this.sharedLedger = context.ledger();
        this.sharedMaterialMode = shared;
        this.player = context.player();
        return startInitialWorkers();
    }

    private boolean startInitialWorkers() {
        if (workers.isEmpty()) {
            beginDraining("no validated workers are available");
            return false;
        }
        if (player != null && player.serverLevel() != null) currentTick = player.serverLevel().getGameTime();
        dispatchQueuedOperations();
        // 资源争用可能只是暂时的；下一次推进时重试队列中的操作。
        started = true;
        return true;
    }

    private boolean startNext(WorkerSlot worker) {
        // 工具按 worker 的实际份额预留；已完成份额的快机器不能再透支慢机器的工具。
        if (countedMaterials != null && worker.id < plannedShares.length
                && assignedShares[worker.id] >= plannedShares[worker.id]) return false;
        int operationId = operations.nextQueuedOperation();
        if (operationId < 0) return false;
        if (probeTick != currentTick) {
            probeTick = currentTick;
            startProbes = 0;
        }
        if (!worker.retry.ready(currentTick) || startProbes >= MAX_START_PROBES_PER_TICK
                || !dispatchAllowed.getAsBoolean()) return false;
        // 物理机器已被其他并发步骤租用时直接退避并释放陈旧准备态，避免拿过期 delegate 误判上下文异常或占住工厂槽位。
        if (!modType.isVirtual() && machineLeases != null
                && machineLeases.isLeased(worker.machine.dim(), worker.machine.pos(), modType.id())) {
            releasePristineDelegate(worker);
            lastStartFailure = "machine " + worker.machine.pos() + " is leased by another operation";
            worker.retry.defer(currentTick);
            return false;
        }
        startProbes++;

        boolean reusingPreparedDelegate = worker.pristineDelegate;
        ChildPreparation preparation = reusingPreparedDelegate
                ? ChildPreparation.ready(worker.delegate) : prepareChildDelegate(worker.machine, player);
        if (preparation.state() == ChildPreparationState.RETRY) {
            lastStartFailure = "machine " + worker.machine.pos() + " retry: "
                    + (preparation.detail().isEmpty() ? "no detail" : preparation.detail());
            worker.retry.defer(currentTick);
            return false;
        }
        if (preparation.state() == ChildPreparationState.FATAL || preparation.delegate() == null) {
            worker.pristineDelegate = false;
            beginDraining(preparation.detail().isEmpty()
                    ? "worker contract failed at " + worker.machine.pos() : preparation.detail());
            return false;
        }
        IBatchDelegate delegate = preparation.delegate();
        int batchSize;
        OperationStartContext bufferedStart = null;
        try {
            int shareRemaining = worker.id < plannedShares.length && worker.id < assignedShares.length
                    ? Math.max(0, plannedShares[worker.id] - assignedShares[worker.id]) : 0;
            int requestedBatch;
            if (!sharedMaterialMode) {
                requestedBatch = 1;
            } else if (shareRemaining > 0) {
                // 超出均分上限的机器按自身份额询问容量，避免把 64 + 16 截成 40 + 16。
                int total = operations.totalOperations();
                int preferred = shareRemaining > (total - 1) / workers.size() + 1
                        ? delegate.preferredParallelBatchSize(shareRemaining, 1)
                        : delegate.preferredParallelBatchSize(total, workers.size());
                requestedBatch = Math.min(shareRemaining, Math.max(1, preferred));
            } else {
                // 所有固定份额都已派完后仍有剩余，说明某个 worker 提前失败；
                // 此时才允许其它 worker 以单操作粒度接管遗留工作。
                requestedBatch = 1;
            }
            int configuredLimit = RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_EXECUTION_WINDOW);
            batchSize = compatibleBatchSize(delegate, operationId,
                    Math.min(configuredLimit == 0 ? Integer.MAX_VALUE : configuredLimit,
                            Math.min(requestedBatch, operations.queuedOperations())));
            if (sharedMaterialMode && !atomicMaterialBatch && delegate.supportsInputBuffer()) {
                InputBufferPlan buffer = delegate.inputBufferPlan(batchSize);
                if (buffer != null && buffer.enabled() && buffer.operations() <= batchSize) {
                    batchSize = buffer.operations();
                    bufferedStart = sharedStartContext(worker, operations.peekBatch(batchSize), buffer);
                }
                // 无法缓冲时只领取一份，避免把整批材料交给单次启动入口。
                if (bufferedStart == null || !bufferedStart.buffered()) {
                    if (batchSize != 1) bufferedStart = null;
                    batchSize = 1;
                }
            }
            delegate.prepareGraphBatch(Math.multiplyExact(batchSize, logicalOperationsPerStart));
            delegate.prepareOperationCount(getTotalOperations());
            if (!delegate.validateExecutionContext(player)) {
                if (reusingPreparedDelegate) {
                    // 复用早期预准备的 delegate 发现机器状态已变化（如期间被并发步骤占用或刚收尾），
                    // 释放陈旧准备态并退避，下次走 prepareChildDelegate 由适配器权威区分 RETRY 与 FATAL。
                    releasePristineDelegate(worker);
                    lastStartFailure = "machine " + worker.machine.pos() + " prepared context expired";
                    worker.retry.defer(currentTick);
                    return false;
                }
                releasePreparationQuietly(delegate, worker.machine);
                beginDraining("execution context changed at " + worker.machine.pos());
                return false;
            }
        } catch (RuntimeException exception) {
            if (!reusingPreparedDelegate) releasePreparationQuietly(delegate, worker.machine);
            beginDraining("worker batch preparation threw at " + worker.machine.pos());
            RsiCore.LOGGER.warn("[RSI-ParallelGroup] Worker batch preparation threw at {}", worker.machine.pos(), exception);
            return false;
        }
        // Acquire the operation scope before consuming the queue id. A busy
        // machine/capture/budget leaves the operation queued for a later tick.
        boolean acquired;
        try {
            acquired = acquireOperationResources(worker, delegate, operationId);
        } catch (RuntimeException exception) {
            acquired = false;
            beginDraining("worker resource preparation threw at " + worker.machine.pos());
            RsiCore.LOGGER.warn("[RSI-ParallelGroup] Worker resource preparation threw at {}", worker.machine.pos(), exception);
        }
        if (!acquired) {
            if (reusingPreparedDelegate) releasePristineDelegate(worker);
            else releasePreparationQuietly(delegate, worker.machine);
            lastStartFailure = "machine " + worker.machine.pos() + " could not acquire operation resources";
            worker.retry.defer(currentTick);
            return false;
        }
        if (!reusingPreparedDelegate && worker.hasStartedOperation) {
            try {
                if (!worker.delegate.transferReusableMaterialsTo(delegate)) {
                    closeOperationResources(worker);
                    releasePreparationQuietly(delegate, worker.machine);
                    beginDraining("worker reusable material handoff failed at " + worker.machine.pos());
                    return false;
                }
            } catch (RuntimeException exception) {
                closeOperationResources(worker);
                releasePreparationQuietly(delegate, worker.machine);
                beginDraining("worker reusable material handoff threw at " + worker.machine.pos());
                RsiCore.LOGGER.warn("[RSI-ParallelGroup] Reusable material handoff failed at {}", worker.machine.pos(), exception);
                return false;
            }
        }
        List<Integer> claimedOperations = operations.claimBatch(worker.id, batchSize);
        if (claimedOperations.isEmpty() || claimedOperations.get(0) != operationId) {
            closeOperationResources(worker);
            if (!reusingPreparedDelegate) releasePreparationQuietly(delegate, worker.machine);
            throw new IllegalStateException("operation queue changed during resource acquisition");
        }
        worker.pristineDelegate = false;
        worker.preparationReleased = false;
        worker.retry.reset();
        worker.observedCapturedCount = 0;
        worker.observedCompletedWork = 0L;
        worker.delegate = delegate;
        worker.operation = new OperationLifecycle(delegate);
        worker.operationIds = claimedOperations;
        worker.dispatchedFirst = operationId;
        worker.dispatchedCount = claimedOperations.size();
        worker.startAttempted = false;
        lastStartFailure = "";
        if (worker.id < assignedShares.length) assignedShares[worker.id] += claimedOperations.size();
        if (claimedOperations.size() > 1) {
            RsiCore.LOGGER.debug("[RSI-ParallelBatch] recipe={} worker={} batch={} queuedAfterClaim={}",
                    recipeId, worker.machine.pos(), claimedOperations.size(), operations.queuedOperations());
        }
        // Once start is attempted, the delegate may already have moved this
        // operation's virtual inputs into the physical machine. Never synthesize
        // those inputs back unless the operation was never dispatched.
        safelyRecoverableVirtual.remove(operationId, operationId + claimedOperations.size());
        worker.needsFailureCleanup = false;
        try {
            if (worker.operationSession != null && !worker.operationSession.commit(() -> true)) {
                handleFailedStart(worker, "worker commit boundary failed at " + worker.machine.pos(), false);
                return false;
            }
            boolean accepted;
            Component capturedStartError;
            try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(player)) {
                OperationStartContext startContext;
                if (sharedMaterialMode) {
                    if (delegate instanceof AbstractBatchDelegate abstractDelegate) {
                        abstractDelegate.useSharedLedger(sharedLedger);
                    }
                    List<ReservedMaterial> batchMaterials = countedMaterials == null
                            ? aggregateOperationMaterials(claimedOperations)
                            : countedMaterials.batchMaterials(worker.id, operationId, claimedOperations.size());
                    InputBufferPlan inputBuffer = !atomicMaterialBatch && delegate.supportsInputBuffer()
                            ? delegate.inputBufferPlan(claimedOperations.size()) : InputBufferPlan.none();
                    startContext = OperationStartContext.chainReserved(
                            player, sharedLedger, operationPlan, batchMaterials, inputBuffer);
                } else {
                    startContext = OperationStartContext.delegateExtracted(
                            player, sharedLedger != null ? sharedLedger : delegateExtractedLedger);
                }
                OperationStartContext identifiedContext = attachOperationIdentity(startContext, worker.operationSession);
                OperationExecutionKernel.StartAction start = () -> {
                    worker.startAttempted = true;
                    if (sharedMaterialMode && countedMaterials != null && !worker.reusableDispatched) {
                        for (var entry : countedMaterials.mixedReusableStock(worker.id).entrySet()) {
                            if (!delegate.acceptReusableStock(entry.getKey(), entry.getValue(), sharedLedger)) return false;
                        }
                    }
                    worker.reusableDispatched = true;
                    return worker.operation.start(identifiedContext);
                };
                accepted = worker.operationSession != null ? worker.operationSession.tryStart(start) : start.start();
                capturedStartError = capture.firstError();
            }
            if (!accepted) {
                String failure = delegate.lastStartFailureDetail();
                boolean safeToReturn = sharedMaterialMode && worker.reusableDispatched
                        && operationPlan.reusableEntries().isEmpty()
                        && delegate.machineOperation().rejectedStartLeavesInputsUntouched();
                String rawFailure = "worker start failed at " + worker.machine.pos()
                        + (failure == null || failure.isBlank() ? "" : ": " + failure);
                handleFailedStart(worker, CraftFailureUserReason.encode(capturedStartError, rawFailure), safeToReturn);
                return false;
            }
            // Deferred-output machines only learn the concrete item while
            // starting. Their operation session was acquired before that, so
            // attach a companion interceptor now to claim delayed world drops.
            armLegacyCapture(worker, delegate, false);
            worker.hasStartedOperation = true;
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI-ParallelGroup] Worker start threw at {}", worker.machine.pos(), e);
            handleFailedStart(worker, "worker start threw at " + worker.machine.pos(), false);
            return false;
        }
    }

    static OperationStartContext attachOperationIdentity(OperationStartContext context,
                                                         @Nullable OperationExecutionKernel.Session session) {
        if (session == null || session.operationId() == null) return context;
        OperationId operationId = session.operationId();
        return context.withOperationIdentity(
                operationId.craftId(), publicOperationId(operationId), operationId.sequence() + 1);
    }

    static UUID publicOperationId(OperationId operationId) {
        String identity = operationId.craftId() + "|" + operationId.nodeId().value() + "|" + operationId.sequence();
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
    }

    private int compatibleBatchSize(IBatchDelegate delegate, int firstOperation, int requested) {
        if (!sharedMaterialMode || requested <= 1) return 1;
        if (!operationPlan.reusableEntries().isEmpty() && !delegate.supportsReusableBatchAggregation()) return 1;
        if (countedMaterials != null) return countedMaterials.compatibleBatchSize(firstOperation, requested);
        if (bulkOperationMaterials != null) return Math.min(requested, bulkOperationMaterials.maxBatchSize());
        return compatibleBatchSize(repeatedOperationPlan, firstOperation, requested);
    }

    /** 每个槽位只向后扫描一次，避免依次验证 2、3、4……整批导致平方级开销。 */
    static int compatibleBatchSize(RepeatedOperationPlan repeated, int firstOperation, int requested) {
        if (repeated == null || requested <= 1) return 1;
        int compatible = requested;
        var entries = repeated.materialPlan().entries();
        for (int materialIndex = 0, perOperation = entries.size(); materialIndex < perOperation; materialIndex++) {
            boolean reusable = entries.get(materialIndex).reusable();
            ItemStack first = ItemStack.EMPTY;
            long total = 0L;
            for (int offset = 0; offset < compatible; offset++) {
                ItemStack stack = repeated.materialAt(firstOperation + offset, materialIndex);
                if (stack == null || stack.isEmpty()) continue;
                if (first.isEmpty()) first = stack;
                total += stack.getCount();
                if (!MaterialMatcher.equivalentRuntimeFragment(first, stack)
                        || reusable && first.getCount() != stack.getCount()
                        || !reusable && total > Integer.MAX_VALUE) {
                    compatible = offset;
                    break;
                }
            }
        }
        return Math.max(1, compatible);
    }

    private List<ReservedMaterial> aggregateOperationMaterials(List<Integer> operationIds) {
        if (bulkOperationMaterials != null) {
            return bulkOperationMaterials.batchMaterials(operationIds.get(0), operationIds.size());
        }
        return aggregateBatchMaterials(repeatedOperationPlan, operationIds);
    }

    private OperationStartContext sharedStartContext(WorkerSlot worker, List<Integer> operationIds,
                                                     InputBufferPlan buffer) {
        int first = operationIds.get(0);
        int count = operationIds.size();
        List<ReservedMaterial> materials = countedMaterials != null
                ? countedMaterials.batchMaterials(worker.id, first, count)
                : bulkOperationMaterials != null ? bulkOperationMaterials.batchMaterials(first, count)
                : aggregateBatchMaterials(repeatedOperationPlan, operationIds);
        return OperationStartContext.chainReserved(player, sharedLedger, operationPlan, materials, buffer);
    }

    static List<ReservedMaterial> aggregateBatchMaterials(RepeatedOperationPlan repeated, List<Integer> operationIds) {
        if (repeated == null || operationIds == null || operationIds.isEmpty()) return List.of();
        var entries = repeated.materialPlan().entries();
        int perOperation = entries.size();
        List<ReservedMaterial> aggregated = new ArrayList<>(perOperation);
        for (int materialIndex = 0; materialIndex < perOperation; materialIndex++) {
            var entry = entries.get(materialIndex);
            ItemStack combined = ItemStack.EMPTY;
            for (int operationId : operationIds) {
                ItemStack stack = repeated.materialAt(operationId, materialIndex);
                if (stack == null || stack.isEmpty()) continue;
                if (combined.isEmpty()) combined = stack.copy();
                else if (!MaterialMatcher.equivalentRuntimeFragment(combined, stack)
                        || entry.reusable() && combined.getCount() != stack.getCount()) {
                    throw new IllegalArgumentException("incompatible repeated material at slot " + materialIndex);
                } else if (!entry.reusable()) {
                    combined.setCount(Math.addExact(combined.getCount(), stack.getCount()));
                }
            }
            aggregated.add(new ReservedMaterial(entry.id(), combined));
        }
        return List.copyOf(aggregated);
    }


    private void transferAvailable(ServerLevel level) {
        if (!started && !draining) return;
        if (transferComplete || observationCursor > 0) return;
        transferStarted = true;
        while (transferCursor < workers.size()) {
            if (!observationAllowed.getAsBoolean()) return;
            WorkerSlot worker = workers.get(transferCursor++);
            if (!worker.running()) continue;
            try {
                worker.operation.transferAvailable(level);
            } catch (Exception failure) {
                RsiCore.LOGGER.warn("[RSI-ParallelGroup] Worker output transfer threw at {}",
                        worker.machine.pos(), failure);
                abandonWorker(worker, "worker output transfer failed at " + worker.machine.pos());
            }
        }
        transferComplete = true;
    }

    @Override
    public void advance(ServerLevel level) {
        if (!started && !draining) return;
        currentTick = level.getGameTime();
        // 搬运和观察都保留游标，不能因为外层只看到一个节点就整组越过时间预算。
        if (!transferComplete) return;
        while (observationCursor < workers.size()) {
            if (!observationAllowed.getAsBoolean()) return;
            WorkerSlot worker = workers.get(observationCursor++);
            if (!worker.running()) continue;
            CraftObservation observation;
            Component capturedObserveError;
            try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(player)) {
                try {
                    observation = worker.operation.advanceAndObserve(level);
                } catch (Exception e) {
                    RsiCore.LOGGER.warn("[RSI-ParallelGroup] Worker observation threw at {}",
                            worker.machine.pos(), e);
                    // This worker can no longer be observed to natural completion. Its
                    // reservation stays unsettled and recover recovers its machine.
                    abandonWorker(worker, "worker observation failed at " + worker.machine.pos());
                    continue;
                }
                capturedObserveError = capture.firstError();
            }
            worker.lastObservation = observation;
            drainWorkerResources(worker);
            String resourceFailure = ProductionEvidence.from(worker.delegate).deliveryFailure();
            if (resourceFailure != null && !resourceFailure.isBlank()) beginDraining(resourceFailure);
            if (observation.phase() == CraftPhase.WORKING
                    && observation.completedWork() > worker.observedCompletedWork) {
                worker.observedCompletedWork = observation.completedWork();
                workProgressSequence++;
                lastProgressTick = currentTick;
            }
            if (observation.phase() == CraftPhase.FAILED) {
                String encodedDetail = CraftFailureUserReason.prependRawPrefix(
                        worker.machine.pos() + ": ",
                        CraftFailureUserReason.encodePreserving(capturedObserveError, observation.detail()));
                if (worker.delegate.failureConsumesInputs(observation)) {
                    beginDraining(encodedDetail);
                    settleCompletedOperation(worker);
                } else {
                    abandonWorker(worker, encodedDetail);
                }
                continue;
            }
            if (observation.phase() == CraftPhase.DONE || hasCapturedExpectedOutput(worker)) {
                settleCompletedOperation(worker);
            }
        }
        observationCursor = 0;
        transferCursor = 0;
        transferStarted = false;
        transferComplete = false;

        if (!draining && operations.queuedOperations() > 0) dispatchQueuedOperations();
        long tick = level.getGameTime();
        if (!draining && operations.queuedOperations() > 0 && operations.runningOperations() == 0
                && !isWaitingForLeasedMachine()) {
            if (waitingSinceTick < 0) waitingSinceTick = tick;
            if (shouldAbortStalledStart(tick, waitingSinceTick,
                    operations.queuedOperations(), operations.runningOperations())) {
                beginDraining(CraftFailureUserReason.prependRawPrefix(
                        "parallel group waited " + START_TIMEOUT_TICKS / 20
                                + "s without a startable worker: ",
                        lastStartFailure.isEmpty() ? "no detail" : lastStartFailure));
            }
        } else {
            waitingSinceTick = -1;
        }
        if (!operations.isComplete() && !(draining && operations.isDrained())
                && observationAllowed.getAsBoolean()) reportWaitingWorkers(tick);
    }

    @Override
    public CraftObservation observe(ServerLevel level) {
        if (!started && !draining) return new CraftObservation(CraftPhase.WAITING_FOR_START);
        // 预算中断时保留整轮边界，即使最后一个运行中的单元已经结算。
        if (transferStarted) return new CraftObservation(CraftPhase.WORKING).withCompletedWork(workProgressSequence);
        if (draining && operations.isDrained()) return new CraftObservation(CraftPhase.FAILED, failureDetail);
        if (operations.isComplete()) return new CraftObservation(CraftPhase.DONE);
        return new CraftObservation(CraftPhase.WORKING).withCompletedWork(workProgressSequence);
    }

    private void reportWaitingWorkers(long tick) {
        if (tick < nextWaitCheckTick) return;
        nextWaitCheckTick = tick + 20;
        long captured = 0L;
        for (int i = 0, n = workers.size(); i < n; i++) {
            WorkerSlot worker = workers.get(i);
            if (!worker.running()) continue;
            List<ItemStack> snap = capturedSnapshot(worker);
            for (int j = 0, m = snap.size(); j < m; j++) captured += snap.get(j).getCount();
        }
        int completed = operations.completedOperations();
        if (lastProgressTick < 0 || completed != lastObservedCompleted || captured != lastObservedCaptured) {
            lastProgressTick = tick;
            lastObservedCompleted = completed;
            lastObservedCaptured = captured;
        }
        if (!shouldReportWait(tick, lastProgressTick, lastWaitReportTick)) return;
        lastWaitReportTick = tick;
        RsiCore.LOGGER.warn(
                "[RSI-ParallelWait] craft={} node={} recipe={} completed={}/{} running={} queued={} draining={} lastStartFailure={}",
                craftId, nodeId, recipeId, completed, operations.totalOperations(),
                operations.runningOperations(), operations.queuedOperations(), draining, lastStartFailure);
        for (WorkerSlot worker : workers) {
            if (!worker.running()) continue;
            ItemStack expected = expectedBatchOutput(worker.delegate);
            String machineState;
            try {
                machineState = worker.delegate.describeExecutionState();
            } catch (RuntimeException exception) {
                machineState = "machine_state=unavailable error=" + exception.getClass().getSimpleName();
            }
            RsiCore.LOGGER.warn(
                    "[RSI-ParallelWait] craft={} worker={} dimension={} machine={} operations={} phase={} "
                            + "expected={} captured={} detail={} {}",
                    craftId, worker.id, worker.machine.dim(),
                    worker.delegate.getOperationMachinePos(worker.machine.pos()), worker.operationIds.toString(),
                    worker.lastObservation.phase(), expected, capturedSnapshot(worker),
                    worker.lastObservation.detail(), machineState);
        }
    }

    static boolean shouldReportWait(long tick, long lastProgressTick, long lastReportTick) {
        return lastProgressTick >= 0 && tick - lastProgressTick >= 100
                && (lastReportTick < 0 || tick - lastReportTick >= 600);
    }

    /** 排队操作在超时内始终没有 worker 能启动时，避免整条链无限等待。 */
    static final int START_TIMEOUT_TICKS = 1200;

    static boolean shouldAbortStalledStart(long tick, long waitingSinceTick,
                                           int queuedOperations, int runningOperations) {
        return waitingSinceTick >= 0 && queuedOperations > 0 && runningOperations == 0
                && tick - waitingSinceTick >= START_TIMEOUT_TICKS;
    }

    private void dispatchQueuedOperations() {
        for (int checked = 0, n = workers.size(); checked < n; checked++) {
            if (operations.queuedOperations() == 0) break;
            if (!dispatchAllowed.getAsBoolean()
                    || (probeTick == currentTick && startProbes >= MAX_START_PROBES_PER_TICK)) break;
            WorkerSlot worker = workers.get(dispatchCursor);
            dispatchCursor = (dispatchCursor + 1) % n;
            if (!worker.running()) startNext(worker);
        }
    }

    private boolean settleCompletedOperation(WorkerSlot worker) {
        // 此时仍持有本次操作的机器与捕获范围，先验证再收取和释放。
        if (!worker.delegate.validateExecutionContext(player)) {
            // 已捕获的实物仍需保留消费证明，避免关闭捕获时丢失产物或重复退款。
            preserveCapturedProgress(worker, drainCapture(worker));
            abandonWorker(worker, "execution context changed before worker output collection at " + worker.machine.pos());
            return false;
        }
        List<Integer> operationIds = worker.operationIds;
        try {
            boolean complete = worker.operation.finish(player, operationIds.size(), () -> drainCapture(worker),
                    outputs -> {
                        settledResults.addAll(outputs);
                        drainWorkerResources(worker);
                    }, worker.operationSession, () -> settleReservations(operationIds));
            drainWorkerResources(worker);
            if (!complete) {
                String mismatch = worker.operation.returnedOutputMismatch();
                abandonWorker(worker, (mismatch == null
                        ? "worker output did not satisfy its declaration at "
                        : "worker output mismatch: " + mismatch + " at ") + worker.machine.pos());
                return false;
            }
        } catch (RuntimeException failure) {
            preserveCapturedProgress(worker, drainCapture(worker));
            abandonWorker(worker, "worker result collection or cleanup failed at " + worker.machine.pos());
            return false;
        }
        operations.completeBatch(worker.id);
        worker.clearOperations();
        closeOperationResources(worker);
        if (!draining && operations.queuedOperations() > 0) startNext(worker);
        return !draining;
    }

    private void abandonWorker(WorkerSlot worker, String detail) {
        operations.abandonBatch(worker.id);
        worker.clearOperations();
        closeOperationResources(worker);
        worker.needsFailureCleanup = true;
        beginDraining(detail);
    }

    private void drainWorkerResources(WorkerSlot worker) {
        if (worker.delegate != null) {
            List<ItemStack> received = worker.operation.drainHeld();
            if (!received.isEmpty()) {
                settledResults.addAll(received);
                productionSequence++;
                workProgressSequence++;
                lastProgressTick = currentTick;
            }
        }
        ProductionEvidence evidence = ProductionEvidence.from(worker.delegate);
        reportedResources.addAll(evidence.takeDelivered());
        observedProduction.addAll(evidence.takeObserved());
    }

    @Override
    public List<CollectedOutput> takeDelivered() {
        if (reportedResources.isEmpty()) return List.of();
        List<CollectedOutput> result = List.copyOf(reportedResources);
        reportedResources.clear();
        return result;
    }

    @Override
    public List<CollectedOutput> takeObserved() {
        if (observedProduction.isEmpty()) return List.of();
        List<CollectedOutput> result = List.copyOf(observedProduction);
        observedProduction.clear();
        return result;
    }

    @Override
    public boolean publishesDeclaredGraphOutputs() {
        return workers.isEmpty() || workers.get(0).delegate.publishesDeclaredGraphOutputs();
    }

    @Override
    public void prepareCancellation(ServerPlayer player, CancelReason reason) {
        for (WorkerSlot worker : workers) worker.delegate.prepareCancellation(player, reason);
    }

    /** Drain newly settled outputs without waiting for the entire group. */
    public List<ItemStack> drainSettledResults() {
        if (settledResults.isEmpty()) return List.of();
        List<ItemStack> drained = StackCopies.excludingEmpty(settledResults);
        settledResults.clear();
        return List.copyOf(drained);
    }

    /** Virtual inputs for operations that were never dispatched to a machine. */
    public List<ItemStack> drainQueuedMaterialsForRecovery() {
        if (!draining || !sharedMaterialMode || queuedMaterialsRecovered) return List.of();
        queuedMaterialsRecovered = true;
        return countedMaterials != null ? countedRecovery(Origin.VIRTUAL) : collectRecoverableDebits(virtualDebits);
    }

    public List<ItemStack> drainQueuedProducerMaterialsForRecovery() {
        if (countedMaterials != null) {
            if (!draining || bulkProducerRecovered) return List.of();
            bulkProducerRecovered = true;
            return countedRecovery(Origin.PRODUCER);
        }
        if (bulkOperationMaterials != null) {
            if (!draining || bulkProducerRecovered) return List.of();
            bulkProducerRecovered = true;
            List<ItemStack> recovery = new ArrayList<>();
            for (var range : safelyRecoverableVirtual.ranges()) {
                recovery.addAll(bulkOperationMaterials.producerMaterials(range.first(), range.count()));
            }
            return recovery;
        }
        if (!draining || !sharedMaterialMode || producerDebits.isEmpty()) return List.of();
        List<ItemStack> recovery = collectRecoverableDebits(producerDebits);
        producerDebits = List.of();
        return recovery;
    }

    private List<ItemStack> collectRecoverableDebits(List<List<ItemStack>> debits) {
        List<ItemStack> recovery = new ArrayList<>();
        for (int operation = 0, n = debits.size(); operation < n; operation++) {
            if (safelyRecoverableVirtual.contains(operation)) {
                recovery.addAll(StackCopies.excludingEmpty(debits.get(operation)));
            }
        }
        return List.copyOf(recovery);
    }

    public List<ExtractionLedger.ReservationToken> queuedReservationTokensForRecovery() {
        if (!draining || !sharedMaterialMode) return List.of();
        List<ExtractionLedger.ReservationToken> recovery = new ArrayList<>();
        for (int operation = 0, n = reservationTokens.size(); operation < n; operation++) {
            if (safelyRecoverableVirtual.contains(operation)) recovery.add(reservationTokens.get(operation));
        }
        return List.copyOf(recovery);
    }

    private List<ItemStack> initialMaterials(int first, int count) {
        return countedMaterials != null
                ? countedMaterials.materials(Origin.INITIAL, first, count)
                : bulkOperationMaterials.initialMaterials(first, count);
    }

    /** 紧凑计划按数量返还尚未发出的初始材料，不触碰正在机器中使用的数量。 */
    public void refundQueuedBulkMaterials(@Nullable ServerPlayer online) {
        if (!draining || bulkOperationMaterials == null && countedMaterials == null
                || bulkInitialRecovered || sharedLedger == null) return;
        bulkInitialRecovered = true;
        for (var range : safelyRecoverableVirtual.ranges()) {
            sharedLedger.refundCommittedMaterials(initialMaterials(range.first(), range.count()), storageEndpoint, online);
        }
        if (countedMaterials != null) {
            for (WorkerSlot worker : workers) {
                if (!worker.reusableDispatched && worker.id < reusableReservationTokens.size()) {
                    sharedLedger.refundCommittedToEndpoint(reusableReservationTokens.get(worker.id), storageEndpoint, online);
                }
            }
        }
    }

    private List<ItemStack> countedRecovery(Origin origin) {
        List<ItemStack> recovery = new ArrayList<>();
        for (var range : safelyRecoverableVirtual.ranges()) {
            recovery.addAll(countedMaterials.materials(origin, range.first(), range.count()));
        }
        for (WorkerSlot worker : workers) {
            if (!worker.reusableDispatched) recovery.addAll(countedMaterials.reusableMaterials(origin, worker.id));
        }
        return List.copyOf(recovery);
    }

    private boolean hasUnsettledReusable(WorkerSlot worker) {
        return worker.reusableDispatched
                && (worker.id >= reusableReservationsSettled.length || !reusableReservationsSettled[worker.id]);
    }

    /** 监控读取实际已经扣出的材料，不运行适配器，不改变预留、退款或范围集合。 */
    public boolean appendMonitorMaterials(CraftMaterialView.Builder view) {
        if (countedMaterials == null) return false;
        if (sharedLedger == null || !sharedLedger.isCommitted()) return true;
        var recoverable = safelyRecoverableVirtual.ranges();
        var processing = physicalFailureCleanupCompleted ? List.<OperationRangeSet.Range>of()
                : unsettledOperations.rangesExcluding(safelyRecoverableVirtual);
        for (Origin origin : Origin.values()) {
            boolean recovered = switch (origin) {
                case INITIAL -> bulkInitialRecovered;
                case VIRTUAL -> queuedMaterialsRecovered;
                case PRODUCER -> bulkProducerRecovered;
            };
            if (!recovered) {
                for (var range : recoverable) appendMonitorRange(view, origin, range.first(), range.count(), false, false);
                for (WorkerSlot worker : workers) {
                    if (!worker.reusableDispatched) appendMonitorRange(view, origin, worker.id, 1, true, false);
                }
            }
            if (!physicalFailureCleanupCompleted) {
                for (var range : processing) appendMonitorRange(view, origin, range.first(), range.count(), false, true);
                for (WorkerSlot worker : workers) {
                    if (hasUnsettledReusable(worker)) appendMonitorRange(view, origin, worker.id, 1, true, true);
                }
            }
        }
        return true;
    }

    private void appendMonitorRange(CraftMaterialView.Builder view, Origin origin, int first, int count,
                                    boolean reusable, boolean processing) {
        countedMaterials.visitQuantities(origin, first, count, reusable,
                (material, quantity) -> view.add(material, processing ? 0 : quantity, processing ? quantity : 0,
                        0, 0, 0, 0, false));
    }

    public boolean isDraining() { return draining; }

    /** Stop queued operations while allowing already-running workers to drain. */
    public void stopDispatch() { beginDraining("dispatch stopped by graph scheduler"); }

    public int getCompletedOperations() { return Math.multiplyExact(operations.completedOperations(), logicalOperationsPerStart); }

    public int getTotalOperations() { return Math.multiplyExact(operations.totalOperations(), logicalOperationsPerStart); }

    public int getRunningOperations() { return Math.multiplyExact(operations.runningOperations(), logicalOperationsPerStart); }

    @Override
    public OperationOutputSource outputSource() {
        return OperationOutputSource.incremental(this::transferAvailable,
                player -> OperationOutputSource.Handoff.physical(drainSettledResults(), outputContract()));
    }

    @Nullable @Override public ExpectedProduction getExpectedProduction() { return null; }

    @Nullable @Override public ItemStack getExpectedOutput() { return null; }

    @Override
    public void recover(ServerPlayer player, String reason) {
        if (failureCleanupFinished) return;
        failureCleanupFinished = true;
        int runningBeforeCleanup = getRunningOperations();
        int queuedBeforeCleanup = operations.queuedOperations();
        boolean anyAttemptedFailure = false;
        for (int i = 0, n = workers.size(); i < n; i++) {
            WorkerSlot w = workers.get(i);
            if (w.needsFailureCleanup && w.startAttempted) {
                anyAttemptedFailure = true;
                break;
            }
        }
        failureTerminalClass = runningBeforeCleanup > 0 || anyAttemptedFailure
                ? OperationExecutionKernel.TerminalClass.IN_FLIGHT
                : queuedBeforeCleanup > 0 ? OperationExecutionKernel.TerminalClass.PRE_START : null;
        physicalFailureCleanupCompleted = true;
        List<ItemStack> recoveredInputs = new ArrayList<>();
        boolean recoveryAudited = true;
        beginDraining(reason);
        for (WorkerSlot worker : workers) {
            // A physical batch may have converted only part of its input before
            // cancellation. Settle exactly the operations proven by captured
            // outputs; the child cleanup removes the still-unconverted entities
            // and the ledger refunds only the remaining reservation tokens.
            preserveCapturedProgress(worker, drainCapture(worker));
            closeOperationResources(worker);
            if (worker.delegate != null) {
                boolean physicalCleanupRequired = worker.running() || worker.needsFailureCleanup;
                try {
                    worker.operation.discardOrRecover(physicalCleanupRequired, player, reason);
                    if (physicalCleanupRequired) {
                        if (!physicalCleanupCompleted(worker.delegate)) physicalFailureCleanupCompleted = false;
                        List<ItemStack> recovered = worker.delegate.failureRecoveredInputs();
                        if (recovered != null) recoveredInputs.addAll(recovered);
                        else if (countedMaterials != null
                                && worker.delegate instanceof AbstractBatchDelegate abstractDelegate
                                && abstractDelegate.physicalFailureCleanupCompleted()) {
                            // 旧适配器可明确保证本批全部投入已移除；不能据此替其他 worker 退款。
                            for (Origin origin : Origin.values()) {
                                recoveredInputs.addAll(workerUnsettledMaterials(worker, origin));
                            }
                        } else recoveryAudited = false;
                    }
                } catch (Exception e) {
                    if (physicalCleanupRequired) {
                        physicalFailureCleanupCompleted = false;
                        recoveryAudited = false;
                    }
                    RsiCore.LOGGER.debug("[RSI-ParallelGroup] Worker cleanup failed at {}", worker.machine.pos(), e);
                }
            }
            worker.clearOperations();
            worker.needsFailureCleanup = false;
        }
        failureRecoveredInputs = recoveryAudited ? List.copyOf(recoveredInputs) : null;
        failureRecoveredProducerInputs = failureRecoveredInputs;
        if (countedMaterials != null) {
            // 一台机器无法提供证明，不应抹掉其他机器的准确恢复记录；未证明部分不退款。
            List<ItemStack> remaining = StackCopies.excludingEmpty(recoveredInputs);
            failureRecoveredInputs = takeRecovered(remaining, inFlightMaterials(Origin.INITIAL));
            failureRecoveredVirtualInputs = takeRecovered(remaining, inFlightMaterials(Origin.VIRTUAL));
            failureRecoveredProducerInputs = takeRecovered(remaining, inFlightMaterials(Origin.PRODUCER));
        }
        started = false;
        RsiCore.LOGGER.debug(
                "[RSI-ParallelGroup] failure cleanup recipe={} terminal={} physicalCleanupCompleted={} running={} queued={}",
                recipeId, failureTerminalClass, physicalFailureCleanupCompleted, runningBeforeCleanup, queuedBeforeCleanup);
    }

    /** True when all physical worker delegates completed their failure cleanup. */
    public boolean physicalFailureCleanupCompleted() { return physicalFailureCleanupCompleted; }

    @Nullable @Override public List<ItemStack> failureRecoveredInputs() { return failureRecoveredInputs; }

    public List<ItemStack> failureRecoveredProducerInputs() { return failureRecoveredProducerInputs; }

    public List<ItemStack> drainRecoveredVirtualInputs() {
        List<ItemStack> recovered = failureRecoveredVirtualInputs;
        failureRecoveredVirtualInputs = List.of();
        return recovered;
    }

    private List<ItemStack> inFlightMaterials(Origin origin) {
        List<ItemStack> result = new ArrayList<>();
        for (var range : unsettledOperations.rangesExcluding(safelyRecoverableVirtual)) {
            result.addAll(countedMaterials.materials(origin, range.first(), range.count()));
        }
        for (WorkerSlot worker : workers) {
            if (hasUnsettledReusable(worker)) result.addAll(countedMaterials.reusableMaterials(origin, worker.id));
        }
        return result;
    }

    private List<ItemStack> workerUnsettledMaterials(WorkerSlot worker, Origin origin) {
        List<ItemStack> result = new ArrayList<>();
        for (var unresolved : unsettledOperations.ranges()) {
            int first = Math.max(unresolved.first(), worker.dispatchedFirst);
            int end = Math.min(unresolved.end(), worker.dispatchedFirst + worker.dispatchedCount);
            if (first < end) result.addAll(countedMaterials.materials(origin, first, end - first));
        }
        if (hasUnsettledReusable(worker)) result.addAll(countedMaterials.reusableMaterials(origin, worker.id));
        return result;
    }

    /** 每份恢复证明只能分配一次，不能同时用于初始账本和生产者资产退款。 */
    static List<ItemStack> takeRecovered(List<ItemStack> available, List<ItemStack> expected) {
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack wanted : expected) {
            int remaining = wanted.getCount();
            for (ItemStack actual : available) {
                if (remaining == 0) break;
                if (!MaterialMatcher.sameRuntimeFragment(wanted, actual)) continue;
                int take = Math.min(remaining, actual.getCount());
                if (take > 0) {
                    result.add(actual.copyWithCount(take));
                    actual.shrink(take);
                    remaining -= take;
                }
            }
        }
        return List.copyOf(result);
    }

    /** Terminal state captured before {@link #recover} clears worker state. */
    @Nullable
    public OperationExecutionKernel.TerminalClass failureTerminalClass() { return failureTerminalClass; }

    private static boolean physicalCleanupCompleted(IBatchDelegate delegate) {
        if (delegate instanceof AbstractBatchDelegate abstractDelegate) {
            return abstractDelegate.physicalFailureCleanupCompleted();
        }
        if (delegate instanceof ParallelCraftGroup group) return group.physicalFailureCleanupCompleted();
        // Non-Abstract delegates own no shared physical cleanup status. Their
        // callback completed normally, so treat it as successful here.
        return true;
    }

    private void preserveCapturedProgress(WorkerSlot worker, List<ItemStack> captured) {
        if (captured.isEmpty() || worker.operationIds.isEmpty()) return;
        int completed = completedExecutionsFromCapture(worker.delegate, worker.operationIds.size(), captured);
        if (completed > 0) settleReservations(worker.operationIds.subList(0, completed));
        settledResults.addAll(StackCopies.excludingEmpty(captured));
    }

    private static ItemStack expectedBatchOutput(IBatchDelegate delegate) {
        ExpectedProduction production = delegate.getExpectedProduction();
        return production != null ? production.item().copyWithCount(production.count()) : delegate.getExpectedOutput();
    }

    static int completedExecutionsFromCapture(IBatchDelegate delegate, int batchSize, List<ItemStack> captured) {
        return completedExecutionsFromCapture(expectedBatchOutput(delegate), batchSize, captured);
    }

    static int completedExecutionsFromCapture(ItemStack expectedBatch, int batchSize, List<ItemStack> captured) {
        if (batchSize <= 0 || expectedBatch == null || expectedBatch.isEmpty()
                || captured == null || captured.isEmpty()) return 0;
        long matching = countExpectedWorldOutput(captured, expectedBatch);
        if (matching <= 0) return 0;
        int perExecution = Math.max(1, expectedBatch.getCount() / batchSize);
        return (int) Math.min(batchSize, Math.max(1L, matching / perExecution));
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        started = false;
        for (WorkerSlot worker : workers) {
            drainCapture(worker);
            closeOperationResources(worker);
            if (worker.delegate != null) releasePreparationQuietly(worker.delegate, worker.machine);
        }
    }

    @Override
    public void releasePreparationResources() {
        for (WorkerSlot worker : workers) {
            closeOperationResources(worker);
            if (worker.delegate != null && !worker.preparationReleased) {
                releasePreparationQuietly(worker.delegate, worker.machine);
                worker.preparationReleased = true;
            }
        }
    }

    private static void releasePristineDelegate(WorkerSlot worker) {
        if (!worker.pristineDelegate) return;
        if (worker.delegate != null && !worker.preparationReleased) {
            releasePreparationQuietly(worker.delegate, worker.machine);
        }
        worker.pristineDelegate = false;
        worker.preparationReleased = true;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@NotNull ServerPlayer player) {
        List<ItemStack> recovered = new ArrayList<>();
        for (WorkerSlot worker : workers) {
            if (worker.delegate != null && worker.hasStartedOperation) {
                recovered.addAll(worker.delegate.collectReusableMaterials(player));
            }
        }
        return List.copyOf(recovered);
    }

    @Override
    public void releaseReusableMaterials(@NotNull ServerPlayer player) {
        for (int workerIndex = 0, n = workers.size(); workerIndex < n; workerIndex++) {
            WorkerSlot worker = workers.get(workerIndex);
            if (worker.delegate == null) continue;
            worker.delegate.releaseReusableMaterials(player);
            // A started worker has physically received its reusable material.
            // Its delegate has just returned that material to RS, so remove only
            // the corresponding reservation from the shared ledger. Queued
            // workers never owned their physical material and remain refundable.
            if (sharedMaterialMode && sharedLedger != null && worker.hasStartedOperation
                    && workerIndex < reusableReservationTokens.size()
                    && !reusableReservationsSettled[workerIndex]) {
                sharedLedger.settleCommitted(reusableReservationTokens.get(workerIndex));
                reusableReservationsSettled[workerIndex] = true;
            }
        }
    }

    @Override public BlockPos getMachinePos() { return representativePos; }

    public int getChildCount() { return workers.size(); }

    /** Compact stable summary for progress snapshots; avoids sending every worker position. */
    public String machineLabel() {
        if (workers.isEmpty()) return "";
        BoundMachine first = workers.get(0).machine;
        String label = first.dim() + "@" + first.pos().toShortString();
        return workers.size() > 1 ? label + " (+" + (workers.size() - 1) + ")" : label;
    }

    @Override
    public MachineCycleProgress monitorCycleProgress() {
        long completed = 0, total = 0;
        int reporting = 0, active = 0;
        for (WorkerSlot worker : workers) {
            if (!worker.running()) continue;
            active++;
            var cycle = worker.delegate.monitorCycleProgress();
            if (cycle == null || !cycle.known()) continue;
            completed = SaturatingLongMath.add(completed, cycle.completedTicks());
            total = SaturatingLongMath.add(total, cycle.totalTicks());
            reporting++;
        }
        return new MachineCycleProgress(completed, total, reporting, active);
    }

    private void reconfigureWorkers() {
        for (WorkerSlot worker : workers) configureDelegate(worker.delegate, worker.machine);
    }

    public void setMachineServer(MinecraftServer server) {
        this.machineServer = server;
        reconfigureWorkers();
    }

    public void setMagicResourceTaskReservation(@Nullable MagicResourceTaskReservation reservation) {
        this.magicResourceTaskReservation = reservation;
        reconfigureWorkers();
    }

    public void setTargetOutput(@Nullable ItemStack targetOutput, boolean plannedOutput) {
        this.plannedOutput = plannedOutput;
        this.targetOutput = targetOutput == null || targetOutput.isEmpty() ? null : targetOutput.copy();
        reconfigureWorkers();
        refreshMaterialSpecs();
    }

    public void setTargetResource(@Nullable IntegrationResourceKey targetResource) {
        this.targetResource = targetResource;
        reconfigureWorkers();
        refreshMaterialSpecs();
    }

    private void refreshMaterialSpecs() {
        operationPlan = plannedLayout != null ? plannedLayout
                : workers.isEmpty() ? MaterialPlan.privateExtraction() : workers.get(0).delegate.materialPlan();
    }

    private ChildPreparation prepareChildDelegate(BoundMachine machine, ServerPlayer player) {
        ModType executionType = machine.type() == null ? modType : machine.type();
        IBatchDelegate delegate = delegateFactory == null
                ? createChildDelegate(executionType) : delegateFactory.apply(machine);
        if (delegate == null) {
            return ChildPreparation.fatal("delegate factory returned null for " + executionType.id());
        }
        try {
            configureDelegate(delegate, machine);
            IBatchDelegate.PreparationResult result;
            Component capturedPrepError;
            try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(player)) {
                result = PreparationMessageScope.prepare(delegate, player, recipeId, machine.dim(), machine.pos());
                capturedPrepError = capture.firstError();
            }
            if (result.state() != IBatchDelegate.PreparationState.READY) {
                releasePreparationQuietly(delegate, machine);
                Component userError = result.userMessage() != null ? result.userMessage() : capturedPrepError;
                String encoded = CraftFailureUserReason.encode(userError, result.detail());
                return result.state() == IBatchDelegate.PreparationState.FATAL
                        ? ChildPreparation.fatal(encoded) : ChildPreparation.retry(encoded);
            }
            configureDelegate(delegate, machine);
            return ChildPreparation.ready(delegate);
        } catch (Exception e) {
            releasePreparationQuietly(delegate, machine);
            RsiCore.LOGGER.debug("[RSI-ParallelGroup] Worker preparation failed at {}", machine.pos(), e);
            return ChildPreparation.retry("worker preparation temporarily failed at " + machine.pos());
        }
    }

    private static void releasePreparationQuietly(IBatchDelegate delegate, BoundMachine machine) {
        try {
            delegate.releasePreparationResources();
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.debug("[RSI-ParallelGroup] Preparation cleanup failed at {}", machine.pos(), exception);
        }
    }

    private void configureDelegate(IBatchDelegate delegate, BoundMachine machine) {
        if (!(delegate instanceof AbstractBatchDelegate abstractDelegate)) return;
        abstractDelegate.setStorageEndpoint(storageEndpoint);
        if (nodeFluidAccess != null) abstractDelegate.setNodeFluidAccess(nodeFluidAccess);
        abstractDelegate.setMachineDim(machine.dim());
        if (machineServer != null) abstractDelegate.setMachineServer(machineServer);
        abstractDelegate.setMagicResourceTaskReservation(magicResourceTaskReservation);
        if (targetOutput != null) abstractDelegate.setTargetOutput(targetOutput, plannedOutput);
        if (targetResource != null) abstractDelegate.setTargetResource(targetResource);
    }

    private boolean acquireOperationResources(WorkerSlot worker, IBatchDelegate delegate, int operationId) {
        if (operationKernel == null || craftId == null || nodeId == null || craftOperationBudget == null) {
            if (worker.hasStartedOperation && craftOperationBudget != null && globalOperationBudget != null) {
                return OperationBudget.tryRecordStart(craftOperationBudget, globalOperationBudget);
            }
            armLegacyCapture(worker, delegate, true);
            return true;
        }
        GraphConcurrencyPolicy.Decision concurrency = GraphConcurrencyPolicy.decide(
                modType.id(), delegate, concurrencyCapabilities);
        if (!operationGroupAcceptsChild(concurrency.exclusive(), workers.size())) {
            RsiCore.LOGGER.debug("[RSI-ParallelGroup] Rejecting capability-exclusive child delegate={} "
                    + "for {} workers reason={}", delegate.getClass().getSimpleName(), workers.size(), concurrency.reason());
            return false;
        }
        ItemStack expected = delegate.getExpectedOutput();
        var region = delegate.getOutputCaptureRegion();
        boolean hasExpectedOutput = expected != null && !expected.isEmpty();
        if (!concurrency.exclusive() && hasExpectedOutput) {
            OutputOwnership ownership = concurrency.capabilities().outputOwnership();
            // 直接交付的产物也有预期数量，但不需要从世界捕获掉落物。
            if (ownership != OutputOwnership.OWNED_WORLD_CAPTURE
                    && (ownership != OutputOwnership.DELEGATE_RESULT || region != null)) return false;
        }
        OperationResourceCoordinator.CaptureRequest capture = hasExpectedOutput && region != null
                ? new OperationResourceCoordinator.CaptureRequest(worker.machine.dim(), region, expected,
                "malum".equals(modType.id()) || delegate.allowsOverlappingOutputCaptureOrigins())
                : null;
        List<MachineLeaseRegistry.MachineKey> machineScope = new ArrayList<>();
        if (!modType.isVirtual()) {
            BlockPos operationMachinePos = delegate.getOperationMachinePos(worker.machine.pos());
            machineScope.add(new MachineLeaseRegistry.MachineKey(worker.machine.dim(), operationMachinePos, modType.id()));
            if (concurrency.capabilities() != null) {
                for (BlockPos offset : concurrency.capabilities().supportOffsets()) {
                    machineScope.add(new MachineLeaseRegistry.MachineKey(
                            worker.machine.dim(), operationMachinePos.offset(offset), modType.id() + ":support"));
                }
            }
        }
        try {
            worker.operationSession = operationKernel.tryPrepare(
                    new OperationId(craftId, nodeId, operationSequenceBase + operationId),
                    craftOperationBudget, machineScope, capture);
            return worker.operationSession != null;
        } catch (RuntimeException exception) {
            worker.operationSession = null;
            return false;
        }
    }

    static boolean operationGroupAcceptsChild(boolean exclusive, int workerCount) {
        return !exclusive || workerCount == 1;
    }

    private void armLegacyCapture(WorkerSlot worker, IBatchDelegate delegate, boolean clearSession) {
        if (!clearSession && legacyCaptureHandles.containsKey(worker.id)) return;
        ItemStack expected = delegate.getExpectedOutput();
        if (expected == null || expected.isEmpty()) return;
        var region = delegate.getOutputCaptureRegion();
        if (region == null) return;
        ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, worker.machine.dim());
        CraftOutputInterceptor.CaptureHandle handle = CraftOutputInterceptor.arm(
                dimension, region, expected, delegate.allowsOverlappingOutputCaptureOrigins());
        if (handle == null) return;
        if (clearSession) worker.operationSession = null;
        legacyCaptureHandles.put(worker.id, handle);
    }

    private boolean hasCapturedExpectedOutput(WorkerSlot worker) {
        List<ItemStack> captured = capturedSnapshot(worker);
        if (captured.isEmpty()) return false;
        long count = 0;
        for (int i = 0, n = captured.size(); i < n; i++) count += captured.get(i).getCount();
        if (count > worker.observedCapturedCount) {
            worker.observedCapturedCount = count;
            productionSequence++;
        }
        ExpectedProduction production = worker.delegate.getExpectedProduction();
        return production != null
                ? containsExpectedWorldProduction(captured, production)
                : containsExpectedWorldOutput(captured, worker.delegate.getExpectedOutput());
    }

    private List<ItemStack> capturedSnapshot(WorkerSlot worker) {
        List<ItemStack> captured = worker.operationSession == null
                ? List.of() : worker.operationSession.capturedSnapshot();
        CraftOutputInterceptor.CaptureHandle handle = legacyCaptureHandles.get(worker.id);
        if (handle == null) return captured;
        List<ItemStack> legacy = handle.snapshot();
        if (captured.isEmpty()) return legacy;
        if (legacy.isEmpty()) return captured;
        List<ItemStack> combined = new ArrayList<>(captured.size() + legacy.size());
        combined.addAll(captured);
        combined.addAll(legacy);
        return combined;
    }

    static boolean containsExpectedWorldOutput(List<ItemStack> captured, ItemStack expected) {
        return expected != null && !expected.isEmpty()
                && countExpectedWorldOutput(captured, expected) >= expected.getCount();
    }

    private static long countExpectedWorldOutput(List<ItemStack> captured, ItemStack expected) {
        // 与捕获器使用同一份产物声明：无 NBT 的声明允许机器继承输入状态，
        // 带 NBT 的声明仍校验具体变体。不能把声明当作待合并的实物栈严格比较。
        MaterialKey declaration = MaterialKey.of(expected);
        long total = 0L;
        for (int i = 0, n = captured.size(); i < n; i++) {
            ItemStack stack = captured.get(i);
            if (MaterialMatcher.matchesCaptureExpectation(declaration, stack)) total += stack.getCount();
        }
        return total;
    }

    static boolean containsExpectedWorldProduction(List<ItemStack> captured, ExpectedProduction expected) {
        return expected != null && expected.count() > 0 && !expected.item().isEmpty()
                && containsExpectedWorldOutput(captured, expected.item().copyWithCount(expected.count()));
    }

    private List<ItemStack> drainCapture(WorkerSlot worker) {
        List<ItemStack> captured = new ArrayList<>();
        if (worker.operationSession != null) captured.addAll(worker.operationSession.drainCapture());
        CraftOutputInterceptor.CaptureHandle handle = legacyCaptureHandles.remove(worker.id);
        if (handle != null) captured.addAll(handle.drainAndClose());
        return List.copyOf(captured);
    }

    private void closeOperationResources(WorkerSlot worker) {
        if (worker.delegate != null) settledResults.addAll(worker.operation.retireHolding());
        OperationExecutionKernel.Session session = worker.operationSession;
        worker.operationSession = null;
        if (session != null) session.close();
        CraftOutputInterceptor.CaptureHandle handle = legacyCaptureHandles.remove(worker.id);
        if (handle != null) handle.drainAndClose();
    }

    private void settleReservations(List<Integer> operationIds) {
        if (operationIds.isEmpty()) return;
        if (countedMaterials != null || bulkOperationMaterials != null) {
            for (var range : unsettledOperations.remove(operationIds.get(0),
                    operationIds.get(0) + operationIds.size())) {
                sharedLedger.releaseCommittedEntries(initialMaterials(range.first(), range.count()));
            }
            return;
        }
        if (sharedMaterialMode) {
            for (int i = 0, n = operationIds.size(); i < n; i++) {
                sharedLedger.settleCommitted(reservationTokens.get(operationIds.get(i)));
            }
        }
    }

    private void handleFailedStart(WorkerSlot worker, String detail, boolean rejectedWithoutInputChanges) {
        List<ItemStack> captured = drainCapture(worker);
        preserveCapturedProgress(worker, captured);
        // 已捕获的产出先结算；其余在途材料等待清理结果证明，不能凭 false 推断机器未接收。
        int completed = completedExecutionsFromCapture(worker.delegate, worker.operationIds.size(), captured);
        int first = worker.operationIds.get(0);
        // 只有未调用启动入口，或正常拒绝且能保证没有消耗时，才按原来源退回。
        boolean rejectedSafely = rejectedWithoutInputChanges && captured.isEmpty();
        if (!worker.startAttempted || rejectedSafely) {
            safelyRecoverableVirtual.add(first + completed, first + worker.operationIds.size());
        }
        if (worker.running()) {
            operations.abandonBatch(worker.id);
            worker.clearOperations();
            worker.needsFailureCleanup = true;
        }
        if (rejectedSafely) {
            worker.startAttempted = false;
            worker.needsFailureCleanup = false;
        }
        beginDraining(detail);
    }

    private void beginDraining(String detail) {
        if (!draining) failureDetail = detail;
        draining = true;
        operations.stopDispatch();
    }

    private IBatchDelegate createChildDelegate(ModType type) {
        if (type == ModType.GENERIC) return null;
        if (inferMode) return BatchDelegateRegistry.createInferDelegate(type);
        Class<? extends IBatchDelegate> versioned = ModVersionDelegateRegistry.resolve(type);
        if (versioned != null) {
            try {
                return versioned.getDeclaredConstructor().newInstance();
            } catch (Exception e) {
                RsiCore.LOGGER.error("[RSI-ParallelGroup] Versioned delegate instantiation failed: {}",
                        versioned.getName(), e);
            }
        }
        return BatchDelegateRegistry.createDelegate(type);
    }
}
