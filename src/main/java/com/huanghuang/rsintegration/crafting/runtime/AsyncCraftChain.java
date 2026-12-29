package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.StackCopies;
import com.huanghuang.rsintegration.crafting.TaskFluidKey;
import com.huanghuang.rsintegration.crafting.graph.CaptureSession;
import com.huanghuang.rsintegration.crafting.graph.CraftingCatalystState;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.graph.GraphMaterialWakeIndex;
import com.huanghuang.rsintegration.crafting.graph.InitialMaterialPlan;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OperationResourceCoordinator;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.progress.model.CraftFailureUserReason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.WaitingInput;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.execution.CancelReason;
import com.huanghuang.rsintegration.util.ExternalItemProgressHooks;
import com.huanghuang.rsintegration.api.execution.RecursiveCraftSucceededEvent;
import net.minecraftforge.common.MinecraftForge;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.graph.InferenceModeHooks;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.magic.MagicResourceCostCatalog;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.MagicResourceTaskReservation;
import java.util.LinkedHashMap;
import java.util.Optional;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPublisher;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftExecutionClock;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageIdentityChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.batch.PreparationMessageScope;
import net.minecraftforge.network.NetworkDirection;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.CaptureLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.graph.OperationId;
import com.huanghuang.rsintegration.crafting.graph.OperationBudget;
import com.huanghuang.rsintegration.crafting.batch.GraphConcurrencyPolicy;
import com.huanghuang.rsintegration.crafting.batch.GraphConcurrencyEligibility;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.graph.RootAllocation;
import com.huanghuang.rsintegration.crafting.graph.RootDemand;
import com.huanghuang.rsintegration.crafting.graph.SupplementalGraph;
import com.huanghuang.rsintegration.crafting.graph.SupplementalPlanningPort;
import com.huanghuang.rsintegration.crafting.graph.NodeId;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.ModVersionDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Origin;
import com.huanghuang.rsintegration.crafting.batch.CountedOperationMaterials.Pool;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources.Plan;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.loadbalancer.LoadBalancer;
import com.huanghuang.rsintegration.crafting.loadbalancer.MachinePriorityRegistry;
import com.huanghuang.rsintegration.crafting.loadbalancer.ParallelCraftGroup;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.util.CraftLogContext;
import com.huanghuang.rsintegration.util.Diagnostics;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;
import javax.annotation.Nullable;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Predicate;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

import static com.huanghuang.rsintegration.crafting.support.CraftingText.craftCompletedMessage;
import static com.huanghuang.rsintegration.crafting.support.CraftingText.describeIngredient;
import static com.huanghuang.rsintegration.crafting.support.ProductionTargetDisplay.displayProductionTarget;

/**
 * Orchestrates execution of a crafting chain that may contain both vanilla
 * (instant) and multi-block (async) steps.
 *
 * <p>Called every server tick by {@link AsyncCraftManager}. Each tick advances
 * the chain: vanilla steps are executed in batches inline, multi-block steps
 * start and then poll for completion.</p>
 *
 * <p>Uses UUID player identification with dynamic lookup to prevent crashes
 * when a player disconnects mid-craft. All player interactions are
 * null-guarded via {@link #resolvePlayer()}.</p>
 */
public final class AsyncCraftChain {
    private static final int MATERIAL_ADMISSION_POLL_TICKS = 20;
    private static final int SUBSCRIBED_MATERIAL_FALLBACK_TICKS = 100;
    private static final LogSampler GRAPH_RETRY_LOGS = new LogSampler(2_000L);
    private static final LogSampler SLOW_EXECUTION_LOGS = new LogSampler(10_000L);
    private static final long SLOW_EXECUTION_PHASE_NANOS = 50_000_000L;
    private static final int GRAPH_RETRY_MAX_DELAY_TICKS = 40;
    /**
     * 机器被占用时的重试上限。机器通常几个 tick 内就会释放，用 40 tick 的退避会让
     * 一条需要同一台机器的链退化成“每 2 秒才推进一步”（例如切石机连环切割）。
     */
    private static final int GRAPH_RETRY_MACHINE_BUSY_MAX_DELAY_TICKS = 6;
    /** 绑定机器全被占用/未加载时的等待原因。 */
    private static final String MACHINE_BUSY_DETAIL =
            "所有已绑定机器都在忙碌、未加载或不可用";
    /** 属于“机器暂时不可用”的等待原因；这些原因不需要长时间退避。 */
    private static final List<String> MACHINE_WAIT_DETAILS = List.of(
            MACHINE_BUSY_DETAIL,
            "operation budget, machine, or capture is temporarily unavailable");
    /** 同一个节点连续等待到达这个次数后，向玩家提示一次具体原因，避免只看到“准备中”。 */
    private static final int GRAPH_RETRY_NOTIFY_ATTEMPTS = 5;
    /** 材料连续重试的兜底；正常等机器不使用这个固定窗口。 */
    private static final int GRAPH_RETRY_ABORT_TICKS = 600;

    public enum State {
        PENDING,        // Created, not yet started
        EXECUTING,      // Running vanilla or mod steps
        WAITING_PLAYER_TRANSFORMATION, // Waiting for inventory tick to taint Earth Heart
        COMPLETING,     // Final commit + flush in progress
        COMPLETED,      // Successfully finished
        ABORTED         // Failed
    }

    private final UUID craftId;
    private final UUID playerId;
    private final MinecraftServer server;
    /** 当前合成链固定使用的存储端点。 */
    @Nullable
    private final CraftStorageEndpoint storageEndpoint;
    private final InitialMaterialPlan initialMaterialPlan;
    private RegisteredMaterialSources.StockSnapshot initialSourceQuote;
    @Nullable private RuntimeMaterialAccount materialAccount;
    private final MaterialSourceSelection materialSources = MaterialSourceSelection.current();
    @Nullable private GlobalMaterialCoordinator materialCoordinator;
    private boolean initialMaterialsReady;
    @Nullable private Runnable initialQuoteChanged;
    private int nextMaterialAdmissionTick;
    private int lastMaterialAdmissionTick = Integer.MIN_VALUE;
    private int nextMaterialSubscriptionTick;
    private int materialInventoryRevision = Integer.MIN_VALUE;
    private int materialAdmissionStartedTick;
    private boolean waitingForInitialMaterials;
    private volatile boolean materialStorageChanged = true;
    private volatile boolean materialAdmissionInProgress;
    private volatile Set<MaterialKey> materialWakeKeys = Set.of();
    private volatile Set<TaskFluidKey> fluidWakeKeys = Set.of();
    @Nullable private StorageItemSubscription materialStorageSubscription;

    private final List<ItemStack> virtualInventory = new ArrayList<>();
    private final List<ItemStack> deliveredFinalOutputs = new ArrayList<>();
    private final List<ItemStack> recoveryFinalOutputs = new ArrayList<>();
    private final List<CollectedOutput> reportedResources = new ArrayList<>();
    /**
     * Snapshot of {@link #virtualInventory} at the last <i>settled</i> commit
     * boundary -i.e. the set of intermediate products whose backing inputs were
     * already irreversibly consumed (a committed vanilla batch, a started mod
     * step, or a completed mod step). On abort this is the exact set owed to the
     * player: it excludes in-flight products from reservations that get rolled
     * back, and excludes materials already locked into a physical machine, so
     * flushing it never overlaps the ledger refund.
     */
    private final List<ItemStack> committedVirtual = new ArrayList<>();
    private MaterialAccess materialAccess = MaterialAccess.EXTERNAL;
    private ExtractionLedger ledger = materialAccess.newLedger();
    private final CraftLogContext ctx;

    private Map<ResourceLocation, ResourceLocation> supplementalForcedRecipes = Map.of();
    private Map<String, ItemStack> supplementalMaterialLocks = Map.of();
    private State state = State.PENDING;
    private int taintSlot = -1;
    private int taintRemaining;
    private int taintWaitTicks;
    @Nullable
    private NodeId earthHeartTaintNodeId;
    /** 图模式下从 MaterialBroker 预留里取出、等待逐个污染的大地之心。 */
    private final List<ItemStack> taintHeartQueue = new ArrayList<>();
    private String abortReason = "";
    @Nullable
    private Component abortUserReason;
    private CraftFailureCode failureCode = CraftFailureCode.NONE;
    private TerminationCoordinator.Cause terminalCause;
    private final TerminalListeners terminalListeners;
    private final TerminationService terminationService = new TerminationService();
    private final MachineWaitNotifier machineWaitNotifier = new MachineWaitNotifier();
    /** Final delivery is deliberately cursor-based so a deep chain cannot monopolize one tick. */
    private boolean finalSettlementPrepared;
    private int finalSettlementCursor;

    /**
     * The concrete output the player asked for, captured from the JEI ghost
     * output slot. Applied to the delegate that produces the primary recipe
     * (step 0) so it can distinguish NBT-variant outputs sharing one recipe id
     * (e.g. WR arcane iterator "Curse II" vs "Curse I"). Null when unsupplied.
     */
    @Nullable
    private ItemStack targetOutput;
    @Nullable
    private IntegrationResourceKey targetResource;
    private OutputDestination outputDestination = OutputDestination.RS_NETWORK;
    @Nullable
    private MachinePreference machinePreference;

    private record MachinePreference(ResourceLocation recipeId,
                                     MachineSelectionMode mode,
                                     @Nullable ResourceLocation dimension,
                                     @Nullable BlockPos position) {}

    private final CraftPlanGraph graph;
    private final DagScheduler graphScheduler;
    @Nullable
    private ConcurrentNodeExecutor graphExecutor;
    private final Map<NodeId, CraftNodeRuntime> nodeRuntimes = new HashMap<>();
    /** 节点步骤投影与独占判定缓存，避免每 tick 调度重试时反复投影或构造探测 delegate。 */
    private final Map<NodeId, ResolutionStep> graphStepCache = new HashMap<>();
    private final Map<NodeId, Boolean> nodeExclusiveCache = new HashMap<>();
    private final Map<NodeId, TargetNodeProduction> productionAttempts = new HashMap<>();
    private final Map<NodeId, SupplementalSearch> supplementalSearches = new HashMap<>();
    /** 累计真实发布的产物；最终交付或取消清理不能使 HUD 的已完成数量倒退。 */
    private final Map<OutputPortId, Long> publishedOutputQuantities = new HashMap<>();
    private final CraftProductionHistory productionHistory = new CraftProductionHistory();
    private boolean publishSuccessEvent = true;
    private boolean immediateWorkbenchPrefix;
    private final Map<NodeId, String> graphFailureDetails = new HashMap<>();
    private final Map<NodeId, CraftFailureCode> graphFailureCodes = new HashMap<>();
    /** Prevents an unavailable machine/material from being rescanned every tick. */
    private final Map<NodeId, Integer> graphRetryUntilTick = new HashMap<>();
    private final Map<NodeId, Integer> graphRetryAttempts = new HashMap<>();
    private final Map<String, Integer> graphRetryCounts = new HashMap<>();
    /** 每个节点第一次进入等待的 tick，用于判定“卡死”。 */
    private final Map<NodeId, Integer> graphRetrySinceTick = new HashMap<>();
    /** 已经提示过的等待原因（按原因去重）：同一条链上十几个节点等同一台机器时只提示一次。 */
    private final Set<String> graphRetryNotified = new HashSet<>();
    /** 正在等机器的节点，机器租约一释放就立刻给它们一次机会。 */
    private final Set<NodeId> graphMachineWaits = new HashSet<>();
    /** 只跟踪本节点实际等待的已租用机器，不响应无关机器的释放。 */
    private final Map<NodeId, List<MachineLeaseRegistry.MachineKey>> graphWaitingMachines = new HashMap<>();
    /** 监控证据与调度重试状态分离，避免展示逻辑影响租约和超时。 */
    private final Map<NodeId, NodeDiagnostic> graphMonitorDiagnostics = new HashMap<>();
    private record NodeDiagnostic(Reason reason, String detail, String machineLabel) {}
    @Nullable
    private final MaterialBroker graphMaterials;
    @Nullable private final PatternChainExecution patternExecution;
    private long graphRefreshedAvailabilityRevision = -1L;
    @Nullable
    private final NodeAdmissionCoordinator graphAdmissions;
    private final Map<NodeId, List<MaterialBroker.Request>> graphRequests = new HashMap<>();
    private final Map<OutputPortId, Long> graphRequiredOutputs = new HashMap<>();
    private final Map<OutputPortId, List<Ingredient>> graphRootOutputIngredients = new HashMap<>();
    private final GraphMaterialWakeIndex graphMaterialWakeIndex = new GraphMaterialWakeIndex();
    private final BitSet graphRefreshCandidates = new BitSet();
    private final Consumer<MaterialSource> graphMaterialIncrease = this::includeGraphMaterialConsumers;
    private final Predicate<NodeId> graphMaterialReadiness = this::canReserveGraphNodeMaterials;
    private final Map<NodeId, CraftNode> graphNodes = new HashMap<>();
    private final ProgressWatchdog graphProgressWatchdog;
    private final int graphRunningNodeCap;
    private final int graphDispatchPerTick;
    private final int graphDispatchPerCraft;
    private final OperationBudget craftOperationBudget;
    private final OperationBudget globalOperationBudget;
    private final MachineLeaseRegistry machineLeases;
    private final CaptureLeaseRegistry captureLeases;
    private final OperationResourceCoordinator operationResources;
    private final OperationExecutionKernel operationKernel;
    @Nullable
    private MagicResourceTaskReservation magicResourceTaskReservation;
    private int progressTickCounter;
    private boolean waitingForVanillaBudget;
    private BooleanSupplier dispatchAllowed = () -> true;
    private int vanillaBatchDeferredTicks;
    private final Map<NodeId, GraphVanillaJob> graphVanillaJobs = new LinkedHashMap<>();
    private final CraftProgressPublisher progressPublisher;
    private final CraftExecutionClock executionClock = new CraftExecutionClock();
    private long confirmedPreviewRequestId;
    private int progressSequence;
    @Nullable
    private TerminationCoordinator.Report terminationReport;

    /**
     * 一个已准入 GENERIC 图节点的跨 tick 执行租约。
     *
     * <p>节点材料仍按整节点一次性预留，避免其他节点看到半完成的材料状态；
     * 配方执行则严格按 tick 预算切片，全部分片成功后才发布节点产物。</p>
     */
    private static final class GraphVanillaJob {
        private final NodeId nodeId;
        private final ResolutionStep step;
        private final NodeAdmissionCoordinator.Admission admission;
        private final ExtractionLedger nodeLedger;
        private final OperationExecutionKernel.Session operation;
        private final List<ItemStack> inventory;
        private final CraftingCatalystState catalystState;
        private int remainingExecutions;

        private GraphVanillaJob(
                NodeId nodeId,
                ResolutionStep step,
                NodeAdmissionCoordinator.Admission admission,
                ExtractionLedger nodeLedger,
                OperationExecutionKernel.Session operation,
                List<ItemStack> inventory,
                int remainingExecutions,
                List<InputDemand> inputs
        ) {
            this.nodeId = nodeId;
            this.step = step;
            this.admission = admission;
            this.nodeLedger = nodeLedger;
            this.operation = operation;
            this.inventory = inventory;
            this.remainingExecutions = remainingExecutions;
            this.catalystState = new CraftingCatalystState(inputs);
        }
    }

    public void enableMaterialAccount(GlobalMaterialCoordinator coordinator) {
        if (materialAccount != null) return;
        closeMagicReservation();
        materialCoordinator = coordinator;
        materialAccount = coordinator.open(craftId, playerId, server, storageEndpoint);
        materialAccount.setMaterialSources(materialSources);
        if (patternExecution != null) materialAccount.setPatternNetworkRecovery(patternExecution);
        materialAccess = materialAccount.access;
        ledger = materialAccess.newLedger();
        ledger.setLogContext(ctx);
        if (storageEndpoint != null) ledger.setStorageEndpoint(storageEndpoint);
        materialAdmissionStartedTick = server.getTickCount();
        nextMaterialAdmissionTick = materialAdmissionStartedTick;
        bindMaterialStorageChanges();
    }

    private void releaseMaterialAccount() {
        closeMaterialStorageSubscription();
        if (materialCoordinator != null) materialCoordinator.release(craftId);
    }

    private void bindMaterialStorageChanges() {
        if (storageEndpoint == null) return;
        try {
            materialStorageSubscription = storageEndpoint.session().subscribeItemChanges(
                    new StorageIdentityChangeListener() {
                        @Override public void onItemIdentityChanged(ItemStack stack) {
                            if (stack == null || stack.isEmpty()) return;
                            MaterialKey key = MaterialKey.of(stack);
                            if (materialWakeKeys.contains(key)) signalMaterialStorageChange();
                        }

                        @Override public void onFluidIdentityChanged(FluidStack stack) {
                            if (stack != null && !stack.isEmpty()) {
                                try {
                                    if (fluidWakeKeys.contains(TaskFluidKey.of(stack))) {
                                        signalMaterialStorageChange();
                                    }
                                } catch (RuntimeException ignored) {
                                    // 无效或未注册流体的通知由兜底轮询处理。
                                }
                            }
                        }

                        @Override public void onInvalidated() {
                            signalMaterialStorageChange();
                        }
                    }).orElse(null);
        } catch (RuntimeException | LinkageError failure) {
            materialStorageSubscription = null;
            RsiCore.LOGGER.debug("[RSI-Materials] 任务 {} 无法订阅存储变化，使用轮询", craftId, failure);
        }
    }

    private void ensureMaterialStorageSubscription(int tick) {
        if (storageEndpoint == null) return;
        if (materialStorageSubscription != null) {
            try {
                if (materialStorageSubscription.isValid()) return;
            } catch (RuntimeException | LinkageError ignored) {
                // 后端句柄失效后重新订阅。
            }
            signalMaterialStorageChange();
        } else if (tick < nextMaterialSubscriptionTick) {
            return;
        }
        nextMaterialSubscriptionTick = tick + MATERIAL_ADMISSION_POLL_TICKS;
        closeMaterialStorageSubscription();
        bindMaterialStorageChanges();
    }

    private void closeMaterialStorageSubscription() {
        StorageItemSubscription subscription = materialStorageSubscription;
        materialStorageSubscription = null;
        if (subscription == null) return;
        try {
            subscription.close();
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI-Materials] 任务 {} 关闭存储订阅失败", craftId, failure);
        }
    }

    private void signalMaterialStorageChange() {
        if (!materialAdmissionInProgress) materialStorageChanged = true;
    }

    private void refreshMaterialWakeKeys() {
        if (materialAccount == null) {
            materialWakeKeys = Set.of();
            fluidWakeKeys = Set.of();
            return;
        }
        Set<MaterialKey> itemKeys = new HashSet<>();
        Set<TaskFluidKey> fluidKeys = new HashSet<>();
        initialMaterialPlan.materials().forEach((key, required) -> {
            if (materialAccount.count(key) >= required) return;
            ItemStack stack = key.toStack(1);
            if (FluidTokenItem.isToken(stack)) {
                FluidStack fluid = FluidTokenItem.fluid(stack);
                if (!fluid.isEmpty()) fluidKeys.add(TaskFluidKey.of(fluid));
            } else {
                itemKeys.add(key);
            }
        });
        materialWakeKeys = Set.copyOf(itemKeys);
        fluidWakeKeys = Set.copyOf(fluidKeys);
    }

    public void useInitialSourceQuote(RegisteredMaterialSources.StockSnapshot quote) {
        initialSourceQuote = quote;
    }

    public void onInitialQuoteChanged(@Nullable Runnable refresh) {
        initialQuoteChanged = refresh;
    }

    private boolean acquireInitialMaterials() {
        if (materialAccount == null) return true;
        if (materialAccount.uncertain()) {
            abort("材料转移结果不明，已停止自动重试：" + craftId,
                    Component.translatable("rsi.async.abort.material_transfer_unknown"));
            return false;
        }
        if (initialMaterialsReady) return true;
        ServerPlayer player = resolvePlayer();
        if (player == null) { abortOffline("Player disconnected"); return false; }
        int tick = server.getTickCount();
        ensureMaterialStorageSubscription(tick);
        int inventoryRevision = player.getInventory().getTimesChanged();
        if (materialInventoryRevision != Integer.MIN_VALUE
                && materialInventoryRevision != inventoryRevision) signalMaterialStorageChange();
        materialInventoryRevision = inventoryRevision;
        if (lastMaterialAdmissionTick == tick) return false;
        if (tick < nextMaterialAdmissionTick && !materialStorageChanged) return false;
        lastMaterialAdmissionTick = tick;
        materialStorageChanged = false;
        nextMaterialAdmissionTick = tick + (materialStorageSubscription == null
                ? MATERIAL_ADMISSION_POLL_TICKS : SUBSCRIBED_MATERIAL_FALLBACK_TICKS);
        refreshMaterialWakeKeys();
        boolean admitted;
        long start = System.nanoTime();
        materialAdmissionInProgress = true;
        try {
            admitted = initialSourceQuote == null || initialMaterialPlan.sourceShares().isEmpty()
                    ? materialAccount.ensure(initialMaterialPlan.materials(), initialMaterialPlan.reusable(),
                            initialMaterialPlan.sourceShares(), player)
                    : materialAccount.ensure(initialMaterialPlan.materials(), initialMaterialPlan.reusable(),
                            initialMaterialPlan.sourceShares(), initialSourceQuote, player);
        } finally {
            materialAdmissionInProgress = false;
            // 本次提取和回滚产生的库存通知不能唤醒自己的下一次准入。
            materialStorageChanged = false;
            materialInventoryRevision = player.getInventory().getTimesChanged();
            logSlowExecutionPhase("initial_materials", start);
        }
        if (admitted) {
            initialQuoteChanged = null;
            initialMaterialsReady = true;
            waitingForInitialMaterials = false;
            materialWakeKeys = Set.of();
            fluidWakeKeys = Set.of();
            closeMaterialStorageSubscription();
            if (patternExecution == null && (storageEndpoint == null || CraftStorageEndpoints.isRefinedStorage(storageEndpoint))) {
                long magicStart = System.nanoTime();
                try {
                    magicResourceTaskReservation = MagicResourceTaskReservation.reserve(
                            server, craftId, magicCostsForPlan());
                } finally {
                    logSlowExecutionPhase("initial_magic", magicStart);
                }
            }
            return true;
        }
        waitingForInitialMaterials = true;
        if (materialAccount.uncertain()) {
            abort("材料转移结果不明：" + craftId, Component.translatable("rsi.async.abort.material_transfer_unknown"));
        } else if (materialAccount.admissionFailure() != null) {
            Component failure = materialAccount.admissionFailure();
            abort(failure.getString(), failure);
            if (failure == ExtractionLedger.QUOTE_CHANGED && initialQuoteChanged != null) {
                initialQuoteChanged.run();
                initialQuoteChanged = null;
            }
        } else if ((long) tick - materialAdmissionStartedTick >= GRAPH_RETRY_ABORT_TICKS) {
            var shortage = materialAccount.admissionShortage();
            String detail = shortage == null ? "" : "：" + shortage.describe();
            abort("初始材料等待超时" + detail, Component.translatable("rsi.async.abort.initial_material_timeout"));
        } else maybeSendProgress(player, false);
        return false;
    }

    public AsyncCraftChain(UUID playerId, MinecraftServer server,
                           @Nullable CraftStorageEndpoint storageEndpoint, CraftPlanGraph graph) {
        UUID craftId = UUID.randomUUID();
        this.craftId = Objects.requireNonNull(craftId, "craftId");
        this.progressPublisher = new CraftProgressPublisher(craftId);
        this.playerId = playerId;
        this.server = server;
        this.storageEndpoint = storageEndpoint;
        this.graph = Objects.requireNonNull(graph, "graph");
        this.patternExecution = PatternChainExecution.create(craftId, playerId, server, storageEndpoint, graph);
        this.initialMaterialPlan = InitialMaterialPlan.from(graph);
        ResourceLocation primaryRecipe = graph.nodes().isEmpty() ? new ResourceLocation("rsintegration", "empty_chain")
                : graph.nodes().get(0).recipeId();
        this.ctx = CraftLogContext.forTask(craftId, playerId, primaryRecipe);
        this.terminalListeners = new TerminalListeners(
                error -> RsiCore.LOGGER.error(ctx.format("onDone callback threw"), error),
                OperationServices::enqueueCompletion);
        this.ledger.setLogContext(ctx);
        if (this.storageEndpoint != null) this.ledger.setStorageEndpoint(this.storageEndpoint);
        // 并行/派发上限不再由配置写死：图节点、每 tick 派发和机器操作都由
        // DAG 依赖、机器租约与材料预留自然决定。
        this.graphRunningNodeCap = Integer.MAX_VALUE;
        this.graphDispatchPerTick = Integer.MAX_VALUE;
        this.graphDispatchPerCraft = Integer.MAX_VALUE;
        this.craftOperationBudget = new OperationBudget(
                Integer.MAX_VALUE, Integer.MAX_VALUE);
        OperationServices services = OperationServices.current();
        this.globalOperationBudget = services.globalBudget();
        this.machineLeases = services.machines();
        this.captureLeases = services.captures();
        this.operationResources = services.resources();
        this.operationKernel = services.kernel();
        int globalTimeoutSeconds;
        try { globalTimeoutSeconds = RSIntegrationConfig.CRAFTING_CHAIN_GLOBAL_TIMEOUT_SECONDS.get(); }
        catch (Exception e) { globalTimeoutSeconds = 900; }
        this.graphProgressWatchdog = new ProgressWatchdog(
                Math.max(1, globalTimeoutSeconds) * 20);
        this.graphScheduler = new DagScheduler(graph, graphMaterialWakeIndex::unsubscribe, graphMaterialReadiness);
        this.graphMaterials = new MaterialBroker();
        this.graphAdmissions = new NodeAdmissionCoordinator(graphScheduler, graphMaterials);
        initialiseGraphMaterialFlow(graph);
        logGraphNodeMappings(graph);
        this.magicResourceTaskReservation =
                patternExecution == null && (this.storageEndpoint == null
                        || CraftStorageEndpoints.isRefinedStorage(this.storageEndpoint))
                ? MagicResourceTaskReservation.reserve(server, craftId, magicCostsForPlan())
                : null;
    }

    private void initialiseGraphMaterialFlow(CraftPlanGraph plan) {
        int orderOffset = graphScheduler.nodeOrder().size() - plan.topologicalOrder().size();
        for (CraftNode node : plan.nodes()) graphNodes.put(node.id(), node);
        Map<InitialLotKey, Long> initial = new LinkedHashMap<>();
        for (MaterialAllocation allocation : plan.allocations()) {
            addBrokerRequests(
                    graphRequests.computeIfAbsent(allocation.consumer().nodeId(),
                            ignored -> new ArrayList<>()),
                    allocation.source(), allocation.material(), allocation.quantity());
            if (allocation.source() instanceof MaterialSource.InitialPool source) {
                initial.merge(new InitialLotKey(source, allocation.material()),
                        allocation.quantity(), SaturatingLongMath::add);
            } else if (allocation.source() instanceof MaterialSource.ProducerOutput source) {
                graphRequiredOutputs.merge(source.outputPort(), allocation.quantity(), SaturatingLongMath::add);
            }
        }
        // 预先索引输出口需求，催化剂结算时只访问本端口，避免逐节点扫描整张图。
        for (RootDemand root : plan.rootDemands()) {
            for (RootAllocation allocation : root.allocations()) {
                if (!(allocation.source() instanceof MaterialSource.ProducerOutput source)) continue;
                graphRequiredOutputs.merge(source.outputPort(), allocation.quantity(), SaturatingLongMath::add);
                graphRootOutputIngredients.computeIfAbsent(source.outputPort(), ignored -> new ArrayList<>())
                        .add(root.ingredient());
            }
        }
        for (CraftNode node : plan.nodes()) {
            // 原生叶有独立一次性启动与产物契约，不参与普通目标产出重试。
            if (node.isPatternLeaf()) continue;
            OutputDeclaration target = targetPort(node);
            if (target != null) {
                var production = new TargetNodeProduction(node, target,
                        CraftExecutionPolicy.probabilityAttemptLimit(graphStep(node.id())), plan.allocations());
                productionAttempts.put(node.id(), production);
                var first = production.next();
                graphRequests.put(node.id(), first.assigned());
                if (first.missing().isEmpty()) production.admittedRound();
            }
        }
        for (int index = 0; index < plan.topologicalOrder().size(); index++) {
            NodeId nodeId = plan.topologicalOrder().get(index);
            if (graphScheduler.state(nodeId) != DagScheduler.NodeState.BLOCKED) continue;
            for (MaterialBroker.Request request : graphRequests.getOrDefault(nodeId, List.of())) {
                graphMaterialWakeIndex.subscribe(request, nodeId, orderOffset + index);
            }
        }
        if (graphMaterials != null) {
            for (Map.Entry<InitialLotKey, Long> entry : initial.entrySet()) {
                graphMaterials.publish(
                        entry.getKey().source(), entry.getKey().material(), entry.getValue());
            }
        }
    }

    public static void addBrokerRequests(List<MaterialBroker.Request> requests,
                                  MaterialSource source, MaterialKey material,
                                  long quantity) {
        requests.add(new MaterialBroker.Request(source, material, quantity));
    }

    private record InitialLotKey(MaterialSource.InitialPool source, MaterialKey material) {}

    /**
     * Set the concrete output the player asked for (from the JEI ghost slot).
     * Threaded to the delegate producing the primary recipe so it can pick the
     * correct NBT variant among outputs that share one recipe id. Must be called
     * before the chain starts ticking.
     */
    public void setTargetOutput(@Nullable ItemStack target) {
        this.targetOutput = target != null && !target.isEmpty() ? target.copy() : null;
        this.targetResource = this.targetOutput == null
                ? null
                : IntegrationResourceKey.item(this.targetOutput);
    }

    public void setTargetResource(
            @Nullable IntegrationResourceKey target
    ) {
        this.targetResource = target;
        this.targetOutput = target != null
                && target.kind()
                == IntegrationResourceKey.ResourceKind.ITEM
                ? itemStack(target)
                : null;
    }

    private static ItemStack itemStack(
            IntegrationResourceKey resource
    ) {
        ItemStack stack = new ItemStack(
                BuiltInRegistries.ITEM.get(resource.id()), 1);
        if (stack.isEmpty()) return ItemStack.EMPTY;
        if (!resource.identity().isEmpty()) {
            stack.setTag(resource.identity());
        }
        return stack;
    }

    public void setOutputDestination(@Nullable OutputDestination destination) {
        this.outputDestination = destination == null ? OutputDestination.RS_NETWORK : destination;
    }

    public void setSupplementalPlanningPreferences(Map<String, String> forcedRecipes,
                                                   Map<String, ItemStack> materialLocks) {
        Map<ResourceLocation, ResourceLocation> forced = new HashMap<>();
        forcedRecipes.forEach((output, recipe) -> {
            ResourceLocation itemId = ResourceLocation.tryParse(output);
            ResourceLocation recipeId = ResourceLocation.tryParse(recipe);
            if (itemId != null && recipeId != null) forced.put(itemId, recipeId);
        });
        supplementalForcedRecipes = Map.copyOf(forced);
        supplementalMaterialLocks = MaterialLocks.immutableCopy(materialLocks);
    }

    /** Applies only to the target recipe and is matched against server-owned bindings. */
    public void setMachineSelection(ResourceLocation recipeId, MachineSelectionMode mode,
                                    @Nullable ResourceLocation dimension,
                                    @Nullable BlockPos position) {
        if (recipeId == null || mode == null || mode == MachineSelectionMode.AUTO) {
            machinePreference = null;
            return;
        }
        machinePreference = new MachinePreference(recipeId, mode, dimension,
                position == null ? null : position.immutable());
    }

    private List<BoundMachine> applyMachineSelection(
            List<BoundMachine> machines, ResourceLocation recipeId) {
        MachinePreference preference = machinePreference;
        if (preference == null || !preference.recipeId().equals(recipeId)) return machines;
        return MachineDispatchPlanner.routeCandidates(machines, preference.mode(),
                preference.dimension(), preference.position());
    }

    public ItemStack displayTarget() {
        if (targetOutput != null && !targetOutput.isEmpty()) return targetOutput.copy();
        if (graph != null) {
            ItemStack declared = graph.rootDemands().stream()
                    .flatMap(root -> root.allocations().stream()
                            .filter(allocation -> allocation.source() instanceof MaterialSource.ProducerOutput)
                            .map(allocation -> allocation.material().toStack(1)))
                    .filter(stack -> !stack.isEmpty())
                    .findFirst().orElse(ItemStack.EMPTY);
            if (!declared.isEmpty()) return declared;
        }
        // 仅补展示信息，不改 targetOutput 的运行时配方选择与产物路由语义。
        List<NodeId> order = graph.topologicalOrder();
        return order.isEmpty() ? ItemStack.EMPTY : displayOutput(graphNodes.get(order.get(order.size() - 1)));
    }

    //  player resolution

    /**
     * Look up the player by UUID. Returns null if the player is offline
     * or the server reference is unavailable.
     */
    private ServerPlayer resolvePlayer() {
        if (server == null) return null;
        return server.getPlayerList().getPlayer(playerId);
    }

    //  tick

    /**
     * Advance the chain by one tick. Returns true when the chain is done
     * (either finished successfully or aborted).
     */
    public boolean tick() {
        VanillaCraftingTickBudget fallback = new VanillaCraftingTickBudget(Integer.MAX_VALUE);
        return tick(fallback.allowance(Integer.MAX_VALUE));
    }

    public boolean tick(VanillaCraftingTickBudget.ChainAllowance vanillaAllowance) {
        return tick(vanillaAllowance, () -> true);
    }

    public boolean tick(VanillaCraftingTickBudget.ChainAllowance vanillaAllowance,
                 BooleanSupplier dispatchAllowed) {
        if (isDone()) return true;
        try (MaterialSourceSelection.Scope sources = materialSources.enter()) {
            if (patternExecution != null && (materialAccount == null
                    || !patternExecution.mayAdvance(resolvePlayer(), materialSources))) {
                abort("原生样板任务的同网来源或授权已失效",
                        Component.translatable("rsi.async.abort.graph_node_failed", "原生样板任务的同网来源或授权已失效"),
                        CraftFailureCode.CONTRACT_INCOMPATIBLE);
                return true;
            }
            if (!acquireInitialMaterials()) return isDone();
            if (!dispatchAllowed.getAsBoolean()) return false;
            return tickWithMaterials(vanillaAllowance, dispatchAllowed);
        }
    }

    private boolean tickWithMaterials(VanillaCraftingTickBudget.ChainAllowance vanillaAllowance,
                                      BooleanSupplier dispatchAllowed) {
        this.dispatchAllowed = Objects.requireNonNull(dispatchAllowed, "dispatchAllowed");
        waitingForVanillaBudget = false;
        if (state == State.ABORTED || state == State.COMPLETED) return true;

        if (state == State.WAITING_PLAYER_TRANSFORMATION) {
            ServerPlayer online = resolvePlayer();
            if (online == null) {
                abortWithoutRefund("Player disconnected while Earth Heart was in inventory",
                        Component.translatable("rsi.async.earth_heart.error.player_disconnected"),
                        CraftFailureCode.PLAYER_OFFLINE);
                return true;
            }
            return tickEarthHeartTaint(online);
        }

        ServerPlayer online = resolvePlayer();

        if (online == null || storageEndpoint != null && !storageEndpoint.isAvailable()) {
            abortSilently(online == null ? "Player disconnected" : "Storage endpoint removed or network invalidated");
            return true;
        }
        return tickGraph(online, vanillaAllowance);
    }

    private boolean tickGraph(ServerPlayer online,
                              VanillaCraftingTickBudget.ChainAllowance vanillaAllowance) {
        if (graphScheduler == null) {
            abort("Graph scheduler is null",
                    Component.translatable("rsi.async.abort.scheduler_missing"));
            return true;
        }

        if (state == State.PENDING) {
            RsiCore.LOGGER.debug(ctx.format("PENDING ->EXECUTING (graph, {} nodes, cap={})"),
                    graph.topologicalOrder().size(), graphRunningNodeCap);
            state = State.EXECUTING;
            Diagnostics.record(Diagnostics.Category.CHAIN_STATE,
                    "PENDING->XECUTING graph nodes=" + graph.topologicalOrder().size());
            ConcurrentNodeExecutor.AdmissionWorkerFactory graphWorkers =
                    nodeId -> startAdmittedGraphNode(nodeId, online);
            graphExecutor = new ConcurrentNodeExecutor(graphScheduler,
                    graphWorkers, graphRunningNodeCap, this::isNodeExclusive,
                    this::publishIncrementalGraphOutputs, this::completeGraphNode,
                    this::recordGraphRuntimeFailure,
                    graphDispatchPerTick, graphDispatchPerCraft,
                    this::isConcurrentGraphNode);
            long start = System.nanoTime();
            try {
                if (!immediateWorkbenchPrefix) {
                    sendStartedPacket(online);
                    sendProgressSnapshot(online, buildProgressSnapshot(false));
                }
            } finally {
                logSlowExecutionPhase("initial_progress", start);
            }
        }

        if (graphExecutor == null) {
            abort("Graph executor not initialised",
                    Component.translatable("rsi.async.abort.executor_missing"));
            return true;
        }

        if (!dispatchAllowed.getAsBoolean()) return false;
        // 原版节点单独推进，但与机器节点共用服务端时间预算。
        if (!graphExecutor.hasPendingRound()) {
            long start = System.nanoTime();
            try {
                refreshBlockedGraphNodes();
                settleReadyVanillaNodes(online, vanillaAllowance);
                if (dispatchAllowed.getAsBoolean()) refreshBlockedGraphNodes();
            } finally {
                logSlowExecutionPhase("vanilla_nodes", start);
            }
        }

        // 预算耗尽时保留本轮阶段，避免重复观察、发布或结算。
        long start = System.nanoTime();
        try {
            graphExecutor.tick(dispatchAllowed);
            logSlowExecutionPhase("machine_nodes", start);
        } catch (Exception e) {
            RsiCore.LOGGER.error(ctx.format("Graph executor tick error"), e);
            abort("Graph executor error: " + e.getMessage(),
                    Component.translatable("rsi.async.abort.executor_error",
                            String.valueOf(e.getMessage())));
            return true;
        }

        if (graphScheduler.isStopping() && !graphScheduler.allSucceeded()) {
            if (graphExecutor.runningCount() == 0) {
                NodeId failedNode = graphScheduler.failedNode();
                String detail = failedNode == null ? ""
                        : graphFailureDetails.getOrDefault(failedNode, "");
                if (detail.isEmpty()) {
                    abort("Graph execution failed -no running nodes remain",
                            Component.translatable("rsi.async.abort.graph_stalled"),
                            CraftFailureCode.INTERNAL_ERROR);
                } else {
                    abort("Graph step " + (failedNode.value() + 1) + " failed: " + detail,
                            Component.translatable("rsi.async.abort.graph_node_failed", detail),
                            graphFailureCodes.getOrDefault(
                                    failedNode, CraftFailureCode.UNKNOWN));
                }
                return true;
            }
        }

        if (graphNodes.isEmpty() || graphScheduler.allSucceeded()) {
            state = State.COMPLETING;
            return finish(online);
        }

        // 先结算本 tick 的机器产物，截止时刻到账的产物也能刷新空闲时限。
        if (graphMachineWaits.stream().anyMatch(nodeId ->
                hasLeasedMachine(graphWaitingMachines.getOrDefault(nodeId, List.of()), machineLeases))) {
            // 占用方有自己的无进展超时；排队方不因前单正常加工时间长而失败。
            graphProgressWatchdog.markProgress();
        }
        if (graphProgressWatchdog.tick()) {
            abort("Crafting chain made no progress for "
                    + (graphProgressWatchdog.timeoutTicks() / 20) + "s",
                    Component.translatable("rsi.async.abort.global_timeout",
                            graphProgressWatchdog.timeoutTicks() / 20),
                    CraftFailureCode.TIMEOUT);
            return true;
        }

        maybeSendProgress(online, false);
        return false;
    }

    /** Resume bounded GENERIC slices, then admit ready graph nodes in order. */
    private void settleReadyVanillaNodes(
            ServerPlayer online, VanillaCraftingTickBudget.ChainAllowance vanillaAllowance) {
        if (!resumeGraphVanillaJobs(online, vanillaAllowance)) return;
        while (dispatchAllowed.getAsBoolean()) {
            if (vanillaAllowance.remaining() <= 0) {
                waitingForVanillaBudget = !graphVanillaJobs.isEmpty();
                break;
            }
            NodeId vanillaNode = findReadyVanillaNode();
            if (vanillaNode == null) break;
            if (graphAdmissions == null) {
                graphScheduler.fail(vanillaNode);
                return;
            }
            NodeAdmissionCoordinator.Candidate candidate = new NodeAdmissionCoordinator.Candidate(
                    vanillaNode, graphRequests.getOrDefault(vanillaNode, List.of()));
            NodeAdmissionCoordinator.Admission admission = graphAdmissions.tryAdmitClaimed(candidate);
            if (admission == null) {
                retryGraphVanillaNode(vanillaNode, "material admission unavailable", Reason.WAITING_MATERIALS);
                break;
            }

            ResolutionStep step = graphStep(vanillaNode);
            int executions = Math.max(1, step.executions());
            ServerLevel overworld = server.overworld();
            boolean stableBatchEligible = overworld != null
                    && StableRecipeBatch.isEligible(
                    overworld, step, targetOutput, supplementalMaterialLocks);
            int grantedExecutions = claimGraphVanillaExecutions(
                    vanillaAllowance, executions, stableBatchEligible);
            if (grantedExecutions <= 0) {
                graphAdmissions.releaseBeforeDispatch(admission);
                waitingForVanillaBudget = true;
                break;
            }
            GraphVanillaJob job = beginGraphVanillaJob(
                    vanillaNode, step, admission, executions, online);
            if (job == null) break;
            graphVanillaJobs.put(vanillaNode, job);
            if (!runGraphVanillaSlice(job, grantedExecutions, online)) return;
        }
    }

    private boolean resumeGraphVanillaJobs(
            ServerPlayer online,
            VanillaCraftingTickBudget.ChainAllowance vanillaAllowance
    ) {
        for (GraphVanillaJob job : List.copyOf(graphVanillaJobs.values())) {
            if (!dispatchAllowed.getAsBoolean()) return false;
            int granted = claimGraphVanillaExecutions(
                    vanillaAllowance, job.remainingExecutions, false);
            if (granted <= 0) {
                waitingForVanillaBudget = true;
                return false;
            }
            if (!runGraphVanillaSlice(job, granted, online)) return false;
        }
        return true;
    }

    @Nullable
    private GraphVanillaJob beginGraphVanillaJob(
            NodeId nodeId,
            ResolutionStep step,
            NodeAdmissionCoordinator.Admission admission,
            int executions,
            ServerPlayer online
    ) {
        if (graphMaterials == null || graphAdmissions == null) {
            graphScheduler.releaseClaim(nodeId);
            return null;
        }
        ExtractionLedger nodeLedger = materialAccess.newLedger();
        nodeLedger.setLogContext(ctx);
        if (storageEndpoint != null) nodeLedger.setStorageEndpoint(storageEndpoint);
        OperationExecutionKernel.Session operation = operationKernel.prepareLogical();
        MaterialBroker.Checkout checkout = graphMaterials.checkout(admission.materialToken());
        List<ItemStack> operationInventory = new ArrayList<>(checkout.producerStacks());
        for (ItemStack initial : checkout.initialStacks()) {
            ItemStack reserved = reserveExact(nodeLedger, initial, initial.getCount(), online);
            if (reserved.isEmpty()) {
                graphAdmissions.releaseMaterial(admission);
                nodeLedger.rollback(online);
                operation.close();
                retryGraphVanillaNode(nodeId, "initial materials unavailable", Reason.WAITING_MATERIALS);
                return null;
            }
            operationInventory.add(reserved);
        }
        if (!operation.commit(() -> commitLedger(nodeLedger, online))) {
            graphAdmissions.releaseMaterial(admission);
            if (nodeLedger.isCommitted()) refundCommitted(nodeLedger, online);
            else nodeLedger.rollback(online);
            operation.close();
            String detail = nodeLedger.commitFailureDetail();
            if (detail.isEmpty()) detail = "材料提取未完成";
            if (nodeLedger.commitFailureStatus() == StorageOperationStatus.INVALID_REQUEST
                    || nodeLedger.hasUncertainTransfers()) {
                // 无效请求和转移结果不确定时不自动重放，避免每 tick 重建账本。
                rememberGraphDiagnostic(nodeId, Reason.MATERIAL_EXTRACTION_FAILED, detail);
                graphFailureDetails.put(nodeId, detail);
                graphFailureCodes.put(nodeId, CraftFailureCode.MATERIAL_EXTRACTION_FAILED);
                clearGraphRetry(nodeId);
                graphScheduler.fail(nodeId);
            } else {
                retryGraphVanillaNode(nodeId, detail, Reason.MATERIAL_EXTRACTION_FAILED);
            }
            return null;
        }
        graphAdmissions.commit(admission);
        clearGraphRetry(nodeId);
        graphMonitorDiagnostics.remove(nodeId);
        return new GraphVanillaJob(nodeId, step, admission, nodeLedger,
                operation, operationInventory, executions, graphNodes.get(nodeId).inputs());
    }

    /** 普通合成也使用统一退避与截止时间，暂时缺料时保留节点等待恢复。 */
    private void retryGraphVanillaNode(NodeId nodeId, String detail, Reason reason) {
        ConcurrentNodeExecutor.StartResult result = graphRetry(
                nodeId, detail, graphRequests.getOrDefault(nodeId, List.of()), reason);
        if (result.status() == ConcurrentNodeExecutor.StartStatus.FAILED) {
            graphScheduler.fail(nodeId);
        } else {
            graphScheduler.releaseClaim(nodeId);
        }
    }

    private boolean runGraphVanillaSlice(
            GraphVanillaJob job, int executions, ServerPlayer online) {
        boolean executed;
        try {
            executed = executeGraphVanillaSlice(job, executions, online);
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.error(ctx.format("Graph vanilla operation threw for {}"),
                    job.nodeId, exception);
            graphFailureDetails.put(job.nodeId,
                    "synchronous vanilla execution threw: " + exception.getMessage());
            graphFailureCodes.put(job.nodeId, CraftFailureCode.INTERNAL_ERROR);
            executed = false;
        }
        if (!executed || state == State.ABORTED) {
            recoverGraphVanillaJob(job);
            graphFailureDetails.putIfAbsent(job.nodeId,
                    "synchronous vanilla execution failed before producing outputs");
            graphFailureCodes.putIfAbsent(job.nodeId,
                    CraftFailureCode.MATERIAL_EXTRACTION_FAILED);
            if (graphScheduler.state(job.nodeId) == DagScheduler.NodeState.RUNNING) {
                graphScheduler.fail(job.nodeId);
            }
            return false;
        }

        job.remainingExecutions -= executions;
        if (executions > 0) executionClock.markProgress();
        if (job.remainingExecutions > 0) {
            waitingForVanillaBudget = true;
            graphProgressWatchdog.markProgress();
            return true;
        }
        return completeGraphVanillaJob(job);
    }

    private boolean executeGraphVanillaSlice(
            GraphVanillaJob job, int executions, ServerPlayer online) {
        ResolutionStep slice = job.step.withExecutions(executions);
        OperationExecutionKernel.StartAction run = () -> {
            var result = executeWorkbenchNodeSlice(
                    slice, online, job.inventory,
                    job.catalystState, isGraphTerminalNode(job.nodeId) ? slice.recipeId() : null);
            if (result.status() == FlatCraftExecutor.Status.SUCCESS) return true;
            graphFailureDetails.put(job.nodeId, result.detail());
            graphFailureCodes.put(job.nodeId, result.failureCode());
            return false;
        };
        return job.operation.startAttempted() ? run.start() : job.operation.tryStart(run);
    }

    private boolean completeGraphVanillaJob(GraphVanillaJob job) {
        boolean outputsComplete = publishDeclaredNodeOutputs(
                job.nodeId, job.inventory, job.catalystState);
        OperationExecutionKernel.CompletionResult completion = job.operation.complete(
                () -> outputsComplete,
                () -> settleGraphVanillaJob(job));
        closeGraphVanillaJob(job);
        if (completion == OperationExecutionKernel.CompletionResult.OUTPUT_SHORTAGE) {
            String detail = "output shortage after synchronous crafting";
            graphFailureDetails.put(job.nodeId, detail);
            graphFailureCodes.put(job.nodeId, CraftFailureCode.OUTPUT_MISSING);
            RsiCore.LOGGER.warn(ctx.format("Graph node {} completion failed: {}"),
                    job.nodeId, detail);
            graphScheduler.fail(job.nodeId);
            return false;
        }
        snapshotCommittedVirtual();
        graphScheduler.succeed(job.nodeId);
        graphProgressWatchdog.markProgress();
        return true;
    }

    private void recoverGraphVanillaJob(GraphVanillaJob job) {
        for (ItemStack stack : job.inventory) {
            if (stack != null && !stack.isEmpty()) addToVirtualInventory(stack.copy());
        }
        job.inventory.clear();
        try {
            settleGraphVanillaJob(job);
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.error(ctx.format(
                    "Failed to settle recovered graph vanilla node {}"), job.nodeId, exception);
        } finally {
            closeGraphVanillaJob(job);
            snapshotCommittedVirtual();
        }
    }

    private void settleGraphVanillaJob(GraphVanillaJob job) {
        if (graphAdmissions != null
                && graphMaterials != null
                && graphMaterials.state(job.admission.materialToken())
                == MaterialBroker.ReservationState.COMMITTED) {
            graphAdmissions.settleMaterial(job.admission);
        }
        if (job.nodeLedger.isCommitted()) job.nodeLedger.settleAllCommitted();
    }

    private void closeGraphVanillaJob(GraphVanillaJob job) {
        graphVanillaJobs.remove(job.nodeId);
        job.operation.close();
        job.nodeLedger.close();
    }

    private void logGraphNodeMappings(CraftPlanGraph plan) {
        if (!RsiCore.LOGGER.isDebugEnabled()) return;
        for (CraftNode node : plan.nodes()) {
            RsiCore.LOGGER.debug(ctx.format(
                            "[RSI-GraphNode] node={} recipe={} modType={} recipeType={} "
                                    + "executions={} outputs={}"),
                    node.id().value(), node.recipeId(), node.modTypeId(),
                    node.recipeTypeId(), node.executions(),
                    describeOutputDeclarations(node.outputs()));
        }
    }

    public static int claimGraphVanillaExecutions(
            VanillaCraftingTickBudget.ChainAllowance allowance,
            int remainingExecutions,
            boolean stableBatchEligible
    ) {
        if (remainingExecutions <= 0) {
            throw new IllegalArgumentException("remainingExecutions must be positive");
        }
        if (stableBatchEligible) {
            return allowance.tryClaimExact(1) ? remainingExecutions : 0;
        }
        return allowance.claimUpTo(remainingExecutions);
    }

    @Nullable
    private Recipe<?> recipeForNode(CraftNode step) {
        if (server == null || server.getRecipeManager() == null) return null;
        Recipe<?> recipe = server.getRecipeManager().byKey(step.recipeId()).orElse(null);
        if (recipe == null) recipe = VirtualRecipeCatalogs.server().published(server.overworld(), step.recipeId());
        return recipe;
    }

    @Nullable
    public ProbabilisticProduction attachGraphAttempt(CraftNodeRuntime runtime, NodeId nodeId) {
        CraftNode node = graphNodes.get(nodeId);
        if (node == null) return null;
        var state = productionAttempts.get(nodeId);
        if (state == null) {
            runtime.attachOutputs(new NodeOutputAccumulator(node.outputs()));
            return null;
        }
        state.attach(runtime);
        return state.progress;
    }

    private static OutputDeclaration targetPort(CraftNode node) {
        return node.outputs().stream().filter(OutputDeclaration::targetProducing)
                .filter(output -> output.guaranteedMinimum() < output.quantity()).findFirst().orElse(null);
    }

    public enum RetryPreparation { READY, PLANNING, WAITING_DEPENDENCIES, WAITING_MATERIALS, FAILED }

    private static final SupplementalPlanningPort NO_SUPPLEMENTAL_PLANNING =
            (player, request, complete) -> {
                complete.accept(SupplementalPlanningPort.Result.of(SupplementalPlanningPort.Status.UNSUPPORTED));
                return () -> {};
            };
    private static volatile SupplementalPlanningPort defaultSupplementalPlanning = NO_SUPPLEMENTAL_PLANNING;
    private SupplementalPlanningPort supplementalPlanning = defaultSupplementalPlanning;

    public static void installSupplementalPlanning(SupplementalPlanningPort port) {
        defaultSupplementalPlanning = Objects.requireNonNull(port);
    }

    public void setSupplementalPlanning(SupplementalPlanningPort port) {
        supplementalPlanning = Objects.requireNonNull(port);
    }

    private static final class SupplementalSearch {
        public final TargetNodeProduction.Round round;
        public final SupplementalPlanningPort.Request request;
        public Runnable cancel = () -> {};
        @Nullable SupplementalPlanningPort.Result result;

        public SupplementalSearch(TargetNodeProduction.Round round, SupplementalPlanningPort.Request request) {
            this.round = round;
            this.request = request;
        }
    }

    public RetryPreparation prepareRetryRound(NodeId nodeId, ServerPlayer player) {
        if (isDone()) return RetryPreparation.FAILED;
        var production = productionAttempts.get(nodeId);
        var round = production == null ? null : production.pending();
        var search = supplementalSearches.get(nodeId);
        if (search != null && (search.round != round
                || search.request.round() != production.progress.attempts())) {
            supplementalSearches.remove(nodeId);
            search.cancel.run();
            search = null;
        }
        if (round == null) return RetryPreparation.READY;
        if (round.missing().isEmpty()) {
            graphRequests.put(nodeId, round.assigned());
            production.admittedRound();
            return RetryPreparation.READY;
        }
        if (materialAccount == null || materialAccount.uncertain()) {
            return failSupplement(nodeId, CraftFailureCode.MATERIAL_EXTRACTION_FAILED, "补料账户不可用");
        }
        if (!dispatchAllowed.getAsBoolean()) return RetryPreparation.PLANNING;
        if (search == null) search = startSupplementalSearch(nodeId, production, round, player);
        if (!CraftPlanningRevision.isCurrent(search.request.revision())) {
            supplementalSearches.remove(nodeId);
            search.cancel.run();
            return RetryPreparation.PLANNING;
        }
        var result = search.result;
        if (result == null) return RetryPreparation.PLANNING;
        if (result.status() == SupplementalPlanningPort.Status.STALE
                || result.status() == SupplementalPlanningPort.Status.RECAPTURE) {
            supplementalSearches.remove(nodeId);
            return RetryPreparation.WAITING_MATERIALS;
        }
        if (result.status() == SupplementalPlanningPort.Status.BUDGET) {
            return failSupplement(nodeId, CraftFailureCode.TIMEOUT, "补料搜索超出预算");
        }
        if (result.status() == SupplementalPlanningPort.Status.UNSUPPORTED) {
            return failSupplement(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE, "补料无法冻结为纯图");
        }
        if (result.status() == SupplementalPlanningPort.Status.MISSING) {
            return failSupplement(nodeId, CraftFailureCode.PRODUCTION_TARGET_UNMET, "补产缺少下一次尝试的材料");
        }
        CraftPlanGraph supplement = result.graph();
        if (supplement == null || supplement.rootDemands().isEmpty()
                || !supplement.unresolvedDemands().isEmpty()
                || supplement.rootDemands().stream().anyMatch(root -> root.unresolvedQuantity() != 0)) {
            return failSupplement(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE, "补料图不完整");
        }
        if ((long) graphNodes.size() + supplement.nodes().size() > RSIntegrationConfig.CRAFTING_MAX_STEPS.get()) {
            return failSupplement(nodeId, CraftFailureCode.TIMEOUT, "补料图超出节点预算");
        }
        var excluded = unfinishedRecipes();
        if (supplement.planningRevision() != search.request.revision()) {
            supplementalSearches.remove(nodeId);
            return RetryPreparation.PLANNING;
        }
        if (supplement.nodes().stream().anyMatch(node -> excluded.contains(node.recipeId()))) {
            supplementalSearches.remove(nodeId);
            return RetryPreparation.WAITING_MATERIALS;
        }
        var current = search;
        BooleanSupplier valid = () -> acceptsSupplement(nodeId, production, current)
                && graphScheduler.state(nodeId) == DagScheduler.NodeState.RUNNING
                && current.request.excluded().equals(unfinishedRecipes()) && result.contextCurrent().getAsBoolean();
        if (!valid.getAsBoolean()) {
            supplementalSearches.remove(nodeId);
            return RetryPreparation.WAITING_MATERIALS;
        }
        RetryPreparation status;
        try {
            if (!matchesSupplementRoots(nodeId, round, supplement)) {
                return failSupplement(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE, "补料图与当前需求不符");
            }
            status = admitSupplement(nodeId, player, production, round, supplement, result.quote(), valid, current.request);
        } catch (IllegalArgumentException invalid) {
            return failSupplement(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE, "补料图校验失败");
        }
        if (status != RetryPreparation.PLANNING) supplementalSearches.remove(nodeId);
        return status;
    }

    private boolean acceptsSupplement(NodeId nodeId, TargetNodeProduction production, SupplementalSearch search) {
        var state = graphScheduler.state(nodeId);
        return !isDone() && supplementalSearches.get(nodeId) == search && search.round == production.pending()
                && search.request.round() == production.progress.attempts()
                && CraftPlanningRevision.isCurrent(search.request.revision())
                && (state == DagScheduler.NodeState.RUNNING || state == DagScheduler.NodeState.READY);
    }

    private boolean matchesSupplementRoots(NodeId nodeId, TargetNodeProduction.Round round, CraftPlanGraph supplement) {
        if (round.missing().size() != supplement.rootDemands().size()) return false;
        var recipe = graphNodes.get(nodeId).recipeId();
        for (int port = 0; port < round.missing().size(); port++) {
            var missing = round.missing().get(port);
            var root = supplement.rootDemands().get(port);
            var predicate = MaterialLocks.narrow(recipe, missing.spec().ingredient(), supplementalMaterialLocks);
            if (root.quantity() != missing.spec().count()
                    || missing.binding() != root.slotBinding()
                    || root.allocations().stream().anyMatch(a -> !IngredientMatcher.test(predicate, a.material()))) return false;
        }
        return true;
    }

    private RetryPreparation failSupplement(NodeId nodeId, CraftFailureCode code, String detail) {
        var search = supplementalSearches.remove(nodeId);
        if (search != null) search.cancel.run();
        graphFailureDetails.put(nodeId, detail);
        graphFailureCodes.put(nodeId, code);
        return RetryPreparation.FAILED;
    }

    private Map<MaterialKey, Long> protectedHeld(Map<StackKey, Long> heldMaterials) {
        var protectedRoots = new HashMap<MaterialKey, Long>();
        for (RootDemand root : graph.rootDemands()) for (RootAllocation a : root.allocations()) {
            if (a.source() instanceof MaterialSource.InitialPool) protectedRoots.merge(a.material(), a.quantity(), Math::addExact);
        }
        Map<MaterialKey, Long> protectedHeld = new HashMap<>();
        var outstanding = graphMaterials.outstandingInitialMaterials();
        heldMaterials.forEach((key, amount) -> {
            MaterialKey material = MaterialKey.of(key.toStack());
            long held = Math.min(amount, SaturatingLongMath.add(protectedRoots.getOrDefault(material, 0L),
                    outstanding.getOrDefault(material, 0L)));
            protectedHeld.put(material, held);
        });
        return protectedHeld;
    }

    private Set<ResourceLocation> unfinishedRecipes() {
        Set<ResourceLocation> excluded = new HashSet<>();
        graphNodes.forEach((id, n) -> {
            if (graphScheduler.state(id) != DagScheduler.NodeState.SUCCEEDED) excluded.add(n.recipeId());
        });
        return excluded;
    }

    private SupplementalSearch startSupplementalSearch(NodeId nodeId, TargetNodeProduction production,
                                                       TargetNodeProduction.Round round, ServerPlayer player) {
        CraftNode node = graphNodes.get(nodeId);
        Map<StackKey, Long> surplus = new LinkedHashMap<>();
        for (ItemStack stack : virtualInventory) {
            if (!stack.isEmpty()) surplus.merge(StackKey.of(stack, true), (long) stack.getCount(), SaturatingLongMath::add);
        }
        var held = materialAccount.heldMaterials();
        var protectedAmounts = protectedHeld(held);
        Map<StackKey, Long> protectedStock = new HashMap<>();
        held.forEach((key, amount) -> protectedStock.put(key,
                protectedAmounts.getOrDefault(new MaterialKey(key.item(), key.tag()), 0L)));
        Map<String, StackKey> locks = new HashMap<>();
        supplementalMaterialLocks.forEach((key, stack) -> locks.put(key, StackKey.of(stack, true)));
        var dimension = machinePreference == null ? null : machinePreference.dimension();
        var position = machinePreference == null ? null : machinePreference.position();
        if (dimension == null) dimension = player.level().dimension().location();
        if (position == null) position = player.blockPosition();
        var request = new SupplementalPlanningPort.Request(craftId, nodeId, production.progress.attempts(),
                graph.planningRevision(), node.recipeId(), storageEndpoint, dimension, position, locks,
                supplementalForcedRecipes, unfinishedRecipes(), round.missing(), surplus, held, protectedStock, materialSources);
        var search = new SupplementalSearch(round, request);
        supplementalSearches.put(nodeId, search);
        search.cancel = supplementalPlanning.request(player, request, result -> {
            if (acceptsSupplement(nodeId, production, search) && search.result == null) {
                search.result = result;
                graphProgressWatchdog.markProgress();
            }
        });
        return search;
    }

    private RetryPreparation admitSupplement(NodeId nodeId, ServerPlayer player, TargetNodeProduction production,
                                              TargetNodeProduction.Round round, CraftPlanGraph supplement,
                                              RegisteredMaterialSources.StockSnapshot quote, BooleanSupplier valid,
                                              SupplementalPlanningPort.Request request) {
        // 快照只用于搜索。准入必须重新读取余料和下游预留，不能用开始规划时的余额扣料。
        var protectedHeld = protectedHeld(materialAccount.heldMaterials());
        Map<MaterialKey, Long> surplus = new HashMap<>();
        for (ItemStack stack : virtualInventory) {
            if (!stack.isEmpty()) surplus.merge(MaterialKey.of(stack), (long) stack.getCount(), SaturatingLongMath::add);
        }
        int first = Math.addExact(graphNodes.keySet().stream().mapToInt(NodeId::value).max().orElse(-1), 1);
        supplement = SupplementalGraph.relocate(supplement, first);
        var append = graphScheduler.prepareRetryAppend(nodeId, supplement);
        InitialMaterialPlan extension = InitialMaterialPlan.from(supplement);
        Map<MaterialKey, Long> required = new LinkedHashMap<>(extension.materials());
        Map<MaterialKey, Long> nativeRequired = new HashMap<>();
        required.replaceAll((key, amount) -> {
            long quoted = extension.sourceShares().getOrDefault(key, Map.of()).values().stream()
                    .reduce(0L, Math::addExact);
            long nativeCount = amount - quoted;
            nativeRequired.put(key, nativeCount);
            return Math.addExact(amount - Math.min(nativeCount, surplus.getOrDefault(key, 0L)),
                    protectedHeld.getOrDefault(key, 0L));
        });
        // 从准入到发布不可切分；本 tick 已用尽则保留求解结果，下次重新核算准入。
        if (!dispatchAllowed.getAsBoolean()) return RetryPreparation.PLANNING;
        if (!materialAccount.ensureSupplement(required, extension.reusable(), extension.sourceShares(), quote, player, valid,
                new Plan(request.recipeId(), request.revision()))) {
            var failure = materialAccount.admissionFailure();
            if (failure == null) return RetryPreparation.WAITING_MATERIALS;
            graphFailureDetails.put(nodeId, failure.getString());
            graphFailureCodes.put(nodeId, CraftFailureCode.MATERIAL_EXTRACTION_FAILED);
            return RetryPreparation.FAILED;
        }
        // 只交接这次真正获配的余料。账户准入未成功时原物仍由终止恢复负责。
        var toTransfer = nativeRequired;
        for (ItemStack stack : virtualInventory) {
            if (stack.isEmpty()) continue;
            MaterialKey key = MaterialKey.of(stack);
            long remaining = toTransfer.getOrDefault(key, 0L);
            int take = (int) Math.min(remaining, stack.getCount());
            if (take > 0) {
                materialAccount.add(stack.split(take));
                toTransfer.put(key, remaining - take);
            }
        }
        virtualInventory.removeIf(ItemStack::isEmpty);
        snapshotCommittedVirtual();
        append.run();
        initialiseGraphMaterialFlow(supplement);
        List<MaterialBroker.Request> requests = new ArrayList<>(round.assigned());
        for (RootDemand root : supplement.rootDemands()) for (RootAllocation a : root.allocations()) {
            requests.add(new MaterialBroker.Request(a.source(), a.material(), a.quantity()));
            if (a.source() instanceof MaterialSource.InitialPool) graphMaterials.publish(a.source(), a.material(), a.quantity());
        }
        graphRequests.put(nodeId, List.copyOf(requests));
        production.admittedRound();
        return supplement.nodes().isEmpty() ? RetryPreparation.READY : RetryPreparation.WAITING_DEPENDENCIES;
    }

    private int nextGraphOperationSequence(NodeId nodeId) {
        TargetNodeProduction attempt = productionAttempts.get(nodeId);
        return attempt == null ? 0 : attempt.progress.attempts();
    }

    private UUID publicOperationId(OperationId operationId) {
        String identity = operationId.craftId()
                + "|" + operationId.nodeId().value()
                + "|" + operationId.sequence();
        return UUID.nameUUIDFromBytes(
                identity.getBytes(StandardCharsets.UTF_8));
    }

    @Nullable
    private NodeId findReadyVanillaNode() {
        int now = server.getTickCount();
        return graphScheduler.claimFirstReady(nodeId -> isVanillaGraphNode(nodeId)
                && now >= graphRetryUntilTick.getOrDefault(nodeId, now));
    }

    private boolean isVanillaGraphNode(NodeId nodeId) {
        if (graphNodes.get(nodeId).isPatternLeaf()) return false;
        ResolutionStep step = graphStep(nodeId);
        return !productionAttempts.containsKey(nodeId) && step.modType() == ModType.GENERIC
                && !step.recipeId().equals(ResolutionStep.TAINT_EARTH_HEART_STEP);
    }

    private boolean isConcurrentGraphNode(NodeId nodeId) {
        if (graphNodes.get(nodeId).isPatternLeaf()) return true;
        ResolutionStep step = graphStep(nodeId);
        // 大地之心污染虽然不是 GENERIC 普通批处理，但也不能交给
        // settleReadyVanillaNodes 的批处理路径；把它交给图执行器，
        // 由 startAdmittedGraphNode 的同步污染分支处理。
        return productionAttempts.containsKey(nodeId) || step.modType() != ModType.GENERIC
                || isEarthHeartTaintStep(step);
    }

    /**
     * Decide, WITHOUT starting a craft, whether a node must run exclusively.
     * A node is exclusive unless its delegate exposes a complete capability contract.
     * This is the pre-dispatch enforcement behind the capability gate: the
     * probe only instantiates a throwaway delegate (no {@code validateAndInit},
     * no material extraction), so it has no side effects. Synchronous nodes
     * (vanilla GENERIC, Earth Heart) settle outside the executor and never
     * reach this oracle.
     */
    private boolean isNodeExclusive(NodeId nodeId) {
        if (graphNodes.get(nodeId).isPatternLeaf()) return true;
        Boolean cached = nodeExclusiveCache.get(nodeId);
        if (cached != null) return cached;
        ResolutionStep step = graphStep(nodeId);
        if (step.recipeId().equals(ResolutionStep.TAINT_EARTH_HEART_STEP)) {
            nodeExclusiveCache.put(nodeId, Boolean.TRUE);
            return true;
        }
        IBatchDelegate probe = createStepDelegate(step, null,
                InferenceModeHooks.shouldUseInference(graphNodes.get(nodeId)));
        GraphConcurrencyPolicy.Decision decision = concurrencyDecision(step, probe);
        if (decision.exclusive()) {
            RsiCore.LOGGER.debug(
                    "[RSI-GraphConcurrency] nodeId={} recipe={} modType={} delegate={} decision=exclusive reason={}",
                    nodeId, step.recipeId(), step.modType().id(),
                    probe == null ? "none" : probe.getClass().getSimpleName(),
                    decision.reason());
        } else {
            RsiCore.LOGGER.debug(
                    "[RSI-GraphConcurrency] nodeId={} recipe={} modType={} delegate={} decision=parallel capability={}",
                    nodeId, step.recipeId(), step.modType().id(),
                    probe.getClass().getSimpleName(), decision.capabilities());
        }
        boolean exclusive = decision.exclusive();
        nodeExclusiveCache.put(nodeId, exclusive);
        return exclusive;
    }

    private GraphConcurrencyPolicy.Decision concurrencyDecision(
            ResolutionStep step, IBatchDelegate delegate) {
        Recipe<?> recipe = server.overworld().getRecipeManager()
                .byKey(step.recipeId()).orElse(null);
        String recipeClass = recipe == null ? "" : recipe.getClass().getName();
        var recipeCapability = delegate == null ? null
                : delegate.recipeConcurrency(recipe, server.overworld().registryAccess());
        if (recipeCapability == null) recipeCapability = GraphConcurrencyEligibility.capabilities(
                new GraphConcurrencyEligibility.Context(
                        step.modType().id(),
                        recipeClass,
                        ModIds.ID_EMBERS_ALCHEMY.equals(step.modType().id())
                                ? (delegate != null && delegate.isInferenceDelegate()) : step.inferMode()));
        return GraphConcurrencyPolicy.decide(
                step.modType().id(), delegate, recipeCapability);
    }

    private enum PreparationState { READY, RETRY, FATAL }

    private record PreparationResult(PreparationState state,
                                     @Nullable PreparedGraphNode prepared,
                                     String detail,
                                     @Nullable Component userMessage,
                                     Reason reason) {
        public static PreparationResult ready(PreparedGraphNode prepared) {
            return new PreparationResult(PreparationState.READY, prepared, "", null, Reason.NONE);
        }

        public static PreparationResult retry(String detail) {
            return retry(detail, Reason.UNKNOWN);
        }

        public static PreparationResult retry(String detail, Reason reason) {
            return new PreparationResult(PreparationState.RETRY, null, detail, null, reason);
        }

        public static PreparationResult waiting(String detail, @Nullable Component userMessage) {
            return new PreparationResult(PreparationState.RETRY, null, detail, userMessage, Reason.UNKNOWN);
        }

        public static PreparationResult fatal(String detail) {
            return fatal(detail, null);
        }

        public static PreparationResult fatal(String detail, @Nullable Component userMessage) {
            return fatal(detail, userMessage, Reason.CONTRACT_INCOMPATIBLE);
        }

        public static PreparationResult fatal(String detail, @Nullable Component userMessage, Reason reason) {
            return new PreparationResult(PreparationState.FATAL, null, detail, userMessage, reason);
        }
    }

    private enum DispatchState { STARTED, RETRY, FATAL }

    private record GraphDispatchResult(DispatchState state,
                                       @Nullable ConcurrentNodeExecutor.Worker worker,
                                       String detail,
                                       Reason reason) {
        public static GraphDispatchResult started(ConcurrentNodeExecutor.Worker worker) {
            return new GraphDispatchResult(DispatchState.STARTED,
                    Objects.requireNonNull(worker, "worker"), "", Reason.NONE);
        }

        public static GraphDispatchResult retry(String detail) {
            return retry(detail, Reason.UNKNOWN);
        }

        public static GraphDispatchResult retry(String detail, Reason reason) {
            return new GraphDispatchResult(DispatchState.RETRY, null, detail == null ? "" : detail, reason);
        }

        public static GraphDispatchResult fatal(String detail) {
            return new GraphDispatchResult(DispatchState.FATAL, null, detail == null ? "" : detail, Reason.START_REJECTED);
        }
    }

    private record PreparedGraphNode(ResolutionStep step,
                                     IBatchDelegate delegate,
                                     List<BoundMachine> machines,
                                     List<IBatchDelegate> preparedDelegates,
                                     int operationCost,
                                     boolean parallelGroup) {
        private PreparedGraphNode(ResolutionStep step,
                                  IBatchDelegate delegate,
                                  List<BoundMachine> machines,
                                  int operationCost,
                                  boolean parallelGroup) {
            this(step, delegate, machines, List.of(delegate), operationCost, parallelGroup);
        }

        public PreparedGraphNode {
            machines = List.copyOf(machines);
            preparedDelegates = List.copyOf(preparedDelegates);
            if (machines.isEmpty()) throw new IllegalArgumentException("graph node needs a machine");
            if (operationCost <= 0 || operationCost > machines.size()) {
                throw new IllegalArgumentException("invalid operation cost");
            }
            if (!parallelGroup && operationCost != 1) {
                throw new IllegalArgumentException("single graph node must cost one operation");
            }
        }

        public BoundMachine machine() { return machines.get(0); }

        public void releaseAll() {
            for (IBatchDelegate prepared : preparedDelegates) {
                releasePreparationQuietly(prepared);
            }
        }
    }

    private ConcurrentNodeExecutor.StartResult startAdmittedGraphNode(
            NodeId nodeId, ServerPlayer online) {
        if (graphAdmissions == null) return ConcurrentNodeExecutor.StartResult.failed();
        int currentTick = server.getTickCount();
        Integer retryUntil = graphRetryUntilTick.get(nodeId);
        if (retryUntil != null && currentTick < retryUntil && !wakeOnMachineRelease(nodeId)) {
            return ConcurrentNodeExecutor.StartResult.retry();
        }
        if (graph != null && !CraftPlanningRevision.isCurrent(graph.planningRevision())) {
            graphFailureDetails.put(nodeId, "Crafting plan is stale after recipe or matcher reload");
            graphFailureCodes.put(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE);
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        CraftNode node = graphNodes.get(nodeId);
        if (node != null && node.isPatternLeaf()) {
            // 必须先实际提取普通初料进已有任务账户；原生外料由原生任务自身一次性提取。
            var start = patternExecution == null || !initialMaterialsReady
                    ? ConcurrentNodeExecutor.StartResult.failed()
                    : patternExecution.start(node, online, graphAdmissions, operationKernel,
                            () -> !isDone() && initialMaterialsReady && materialAccount != null && materialAccount.usable()
                                    && resolvePlayer() == online && !graphScheduler.isStopping()
                                    && graphScheduler.state(nodeId) == DagScheduler.NodeState.RUNNING
                                    && CraftPlanningRevision.isCurrent(graph.planningRevision()));
            if (start.status() == ConcurrentNodeExecutor.StartStatus.FAILED) {
                graphFailureDetails.put(nodeId, "原生样板启动前复核未通过，未进入普通重试");
                graphFailureCodes.put(nodeId, CraftFailureCode.START_REJECTED);
            } else if (start.status() == ConcurrentNodeExecutor.StartStatus.STARTED) {
                // STARTED 仅是现有图worker已占位等待统一计算额度，不代表原生任务已启动。
                executionClock.markProgress();
                graphProgressWatchdog.markProgress();
            }
            return start;
        }
        ResolutionStep step = graphStep(nodeId);

        // Earth Heart 是同步步骤，但它的 modType 是 GENERIC；必须在通用节点
        // 拒绝逻辑之前识别，否则图执行器会把它当成“同步 generic 节点”直接失败，
        // 导致大地之心永远不会被放进玩家背包。
        if (isEarthHeartTaintStep(step)) {
            NodeAdmissionCoordinator.Candidate candidate = new NodeAdmissionCoordinator.Candidate(
                    nodeId, graphRequests.getOrDefault(nodeId, List.of()));
            NodeAdmissionCoordinator.Admission admission = graphAdmissions.tryAdmitClaimed(candidate);
            if (admission == null) {
                return graphRetry(nodeId, "material admission unavailable",
                        candidate.materialRequests(), Reason.WAITING_MATERIALS);
            }
            // 图模式下上游产物通常保存在 MaterialBroker 的 producer 资产里，
            // 不会自动进入 virtualInventory；必须用本节点的预留取出大地之心。
            taintHeartQueue.clear();
            if (graphMaterials != null) {
                MaterialBroker.Checkout checkout = graphMaterials.checkout(admission.materialToken());
                List<ItemStack> reservedHearts = new ArrayList<>();
                reservedHearts.addAll(checkout.initialStacks());
                reservedHearts.addAll(checkout.producerStacks());
                for (ItemStack stack : reservedHearts) {
                    if (!isPlainEarthHeart(stack)) continue;
                    int take = Math.min(stack.getCount(),
                            Math.max(0, step.executions() - taintHeartQueue.size()));
                    for (int i = 0; i < take; i++) {
                        taintHeartQueue.add(stack.copyWithCount(1));
                    }
                }
            }
            if (!startEarthHeartTaint(online, step.executions(), nodeId)) {
                graphAdmissions.releaseMaterial(admission);
                return ConcurrentNodeExecutor.StartResult.failed();
            }
            clearGraphRetry(nodeId);
            graphMonitorDiagnostics.remove(nodeId);
            executionClock.markProgress();
            graphAdmissions.commit(admission);
            graphAdmissions.settleMaterial(admission);
            // 污染是异步等待玩家背包里的物品被转化，不能立即标记完成；
            // 由 worker 在状态机完成后返回 SUCCEEDED，再发布产物。
            return ConcurrentNodeExecutor.StartResult.started(new EarthHeartTaintWorker());
        }

        switch (prepareRetryRound(nodeId, online)) {
            case FAILED -> { return ConcurrentNodeExecutor.StartResult.failed(); }
            case PLANNING, WAITING_DEPENDENCIES -> { return ConcurrentNodeExecutor.StartResult.retry(); }
            case WAITING_MATERIALS -> {
                return graphRetry(nodeId, "retry materials unavailable", List.of(), Reason.WAITING_MATERIALS);
            }
            case READY -> { }
        }
        if (productionAttempts.containsKey(nodeId)) step = step.withExecutions(1);
        if (step.modType() == ModType.GENERIC && !productionAttempts.containsKey(nodeId)) {
            graphFailureDetails.put(nodeId,
                    "synchronous generic node reached concurrent graph dispatcher");
            graphFailureCodes.put(nodeId, CraftFailureCode.INTERNAL_ERROR);
            return ConcurrentNodeExecutor.StartResult.failed();
        }

        PreparationResult preparation = prepareGraphNode(nodeId, step, online);
        rememberGraphDiagnostic(nodeId, preparation.reason(), preparation.detail());
        if (preparation.state() == PreparationState.RETRY) {
            machineWaitNotifier.notifyWait(online, preparation.userMessage());
            return graphRetry(nodeId, preparation.detail(),
                    graphRequests.getOrDefault(nodeId, List.of()), preparation.reason());
        }
        if (preparation.state() == PreparationState.FATAL || preparation.prepared() == null) {
            String encodedDetail = CraftFailureUserReason.encode(preparation.userMessage(), preparation.detail());
            graphFailureDetails.put(nodeId, encodedDetail);
            graphFailureCodes.put(nodeId, CraftFailureCode.CONTRACT_INCOMPATIBLE);
            RsiCore.LOGGER.warn(ctx.format("Graph node {} preparation failed: {}"),
                    nodeId, preparation.detail());
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        PreparedGraphNode prepared = preparation.prepared();
        NodeAdmissionCoordinator.Candidate candidate = new NodeAdmissionCoordinator.Candidate(
                nodeId, graphRequests.getOrDefault(nodeId, List.of()));
        NodeAdmissionCoordinator.Admission admission = graphAdmissions.tryAdmitClaimed(candidate);
        if (admission == null) {
            prepared.releaseAll();
            return graphRetry(nodeId, "material admission unavailable", candidate.materialRequests(), Reason.WAITING_MATERIALS);
        }

        GraphDispatchResult dispatch = dispatchPreparedGraphNode(
                nodeId, prepared, online, admission);
        if (dispatch.state() == DispatchState.RETRY) {
            graphAdmissions.releaseMaterial(admission);
            return graphRetry(nodeId, dispatch.detail(), candidate.materialRequests(), dispatch.reason());
        }
        if (dispatch.state() == DispatchState.FATAL || dispatch.worker() == null) {
            rememberGraphDiagnostic(nodeId, dispatch.reason(), dispatch.detail());
            graphFailureDetails.put(nodeId, dispatch.detail());
            graphFailureCodes.put(nodeId, CraftFailureCode.START_REJECTED);
            RsiCore.LOGGER.warn(ctx.format("Graph node {} dispatch failed: {}"),
                    nodeId, dispatch.detail());
            graphAdmissions.releaseMaterial(admission);
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        clearGraphRetry(nodeId);
        graphMonitorDiagnostics.remove(nodeId);
        executionClock.markProgress();
        return ConcurrentNodeExecutor.StartResult.started(dispatch.worker());
    }

    private ConcurrentNodeExecutor.StartResult graphRetry(
            NodeId nodeId, String detail, List<MaterialBroker.Request> requests, Reason reason) {
        rememberGraphDiagnostic(nodeId, reason, detail);
        if (isMachineWait(detail) != graphMachineWaits.contains(nodeId)) {
            graphRetrySinceTick.remove(nodeId);
            graphRetryAttempts.remove(nodeId);
        }
        int attempts = Math.min(graphRetryAttempts.merge(nodeId, 1, Integer::sum), 6);
        int now = server.getTickCount();
        int since = graphRetrySinceTick.computeIfAbsent(nodeId, key -> now);
        // 正常机器排队不使用固定总时长；无进展仍由链级看门狗兜底。
        if (shouldAbortGraphRetry(detail, now - since)) {
            RsiCore.LOGGER.warn(ctx.format(
                    "Graph node {} stalled for {} ticks, aborting: {}"),
                    nodeId, now - since, detail);
            graphFailureDetails.put(nodeId, detail);
            graphFailureCodes.put(nodeId, CraftFailureCode.START_REJECTED);
            clearGraphRetry(nodeId);
            return ConcurrentNodeExecutor.StartResult.failed();
        }
        int delay = retryDelayTicks(detail, attempts);
        graphRetryUntilTick.put(nodeId, now + delay);
        if (isMachineWait(detail)) {
            graphMachineWaits.add(nodeId);
        } else {
            graphMachineWaits.remove(nodeId);
            graphWaitingMachines.remove(nodeId);
        }
        logGraphRetry(nodeId, detail, requests);
        notifySlowRetry(nodeId, detail);
        return ConcurrentNodeExecutor.StartResult.retry();
    }

    /** 机器类等待用短退避，材料类等待保留长退避，避免把“等材料”变成忙轮询。 */
    public static int retryDelayTicks(String detail, int attempts) {
        int cap = isMachineWait(detail)
                ? GRAPH_RETRY_MACHINE_BUSY_MAX_DELAY_TICKS
                : GRAPH_RETRY_MAX_DELAY_TICKS;
        int bounded = Math.max(1, Math.min(attempts, 6));
        return Math.min(cap, 1 << bounded);
    }

    public static boolean isMachineWait(String detail) {
        return detail != null && MACHINE_WAIT_DETAILS.contains(detail);
    }

    public static boolean shouldAbortGraphRetry(String detail, int waitedTicks) {
        return !isMachineWait(detail) && waitedTicks > GRAPH_RETRY_ABORT_TICKS;
    }

    public static boolean hasLeasedMachine(List<MachineLeaseRegistry.MachineKey> machines,
                                    MachineLeaseRegistry leases) {
        return machines.stream().anyMatch(leases::isLeased);
    }

    public static boolean machineLeaseReleased(List<MachineLeaseRegistry.MachineKey> machines,
                                        MachineLeaseRegistry leases) {
        return machines.stream().anyMatch(machine -> !leases.isLeased(machine));
    }

    private int rememberWaitingMachines(NodeId nodeId, List<BoundMachine> machines, String logicalType) {
        if (machineLeases.size() == 0) return 0;
        List<MachineLeaseRegistry.MachineKey> leased = new ArrayList<>();
        for (var machine : machines) {
            var key = new MachineLeaseRegistry.MachineKey(machine.dim(), machine.pos(), logicalType);
            if (machineLeases.isLeased(key)) leased.add(key);
        }
        if (!leased.isEmpty()) graphWaitingMachines.put(nodeId, leased);
        return leased.size();
    }

    /** 相关机器真正空闲才提前结束退避，无关租约释放不会唤醒本节点。 */
    private boolean wakeOnMachineRelease(NodeId nodeId) {
        if (!graphMachineWaits.contains(nodeId)) return false;
        return machineLeaseReleased(graphWaitingMachines.getOrDefault(nodeId, List.of()), machineLeases);
    }

    private void clearGraphRetry(NodeId nodeId) {
        graphRetryUntilTick.remove(nodeId);
        graphRetryAttempts.remove(nodeId);
        graphRetrySinceTick.remove(nodeId);
        graphMachineWaits.remove(nodeId);
        graphWaitingMachines.remove(nodeId);
    }

    private void rememberGraphDiagnostic(NodeId nodeId, Reason reason, String detail) {
        var existing = graphMonitorDiagnostics.get(nodeId);
        graphMonitorDiagnostics.put(nodeId, new NodeDiagnostic(reason, detail,
                existing == null ? "" : existing.machineLabel()));
    }

    /** 节点运行结束或失败移除 runtime 前保留其机器位置，避免终态失败报告显示“未记录机器位置”。 */
    private void rememberGraphMachineLabel(NodeId nodeId, @Nullable String machineLabel) {
        if (machineLabel == null || machineLabel.isBlank()) return;
        var existing = graphMonitorDiagnostics.get(nodeId);
        graphMonitorDiagnostics.put(nodeId, new NodeDiagnostic(
                existing == null ? Reason.NONE : existing.reason(),
                existing == null ? "" : existing.detail(),
                machineLabel));
    }

    /**
     * 同一步骤长时间停在同一个等待原因时，把原因告诉玩家。
     * 只提示一次：真正的等待可能很久（机器正在跑别的配方），但玩家至少要能知道在等什么。
     */
    private void notifySlowRetry(NodeId nodeId, String detail) {
        if (graphRetryAttempts.getOrDefault(nodeId, 0) < GRAPH_RETRY_NOTIFY_ATTEMPTS) return;
        // 按原因去重：同一条链上常有十几个节点在等同一台机器，
        // 逐节点提示会让聊天栏出现十几行一模一样的话。
        if (!graphRetryNotified.add(detail)) return;
        ServerPlayer online = resolvePlayer();
        if (online == null) return;
        CraftChatNotifier.sendWarn(online, "rsi.async.wait.slow", detail);
    }

    private void logGraphRetry(NodeId nodeId, String detail,
                               List<MaterialBroker.Request> requests) {
        String key = craftId + ":" + detail;
        int count = graphRetryCounts.merge(key, 1, Integer::sum);
        if (GRAPH_RETRY_LOGS.allow(key)) {
            // 前两次重试按 INFO 输出：现场只有 INFO 级日志，静默重试会让玩家只看到“准备中”。
            if (count <= 2) {
                RsiCore.LOGGER.info(ctx.format(
                        "[RSI-GraphRetry] node={} detail={} attemptsSinceLog={} requests={}"),
                        nodeId, detail, count, requests);
            } else {
                RsiCore.LOGGER.debug(ctx.format(
                        "[RSI-GraphRetry] node={} detail={} attemptsSinceLog={} requests={}"),
                        nodeId, detail, count, requests);
            }
            graphRetryCounts.put(key, 0);
        }
    }

    public static boolean validatePreparedDelegate(
            IBatchDelegate delegate, ServerPlayer player, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, BlockPos position) {
        return prepareDelegate(delegate, player, recipeId, dimension, position)
                .state() == IBatchDelegate.PreparationState.READY;
    }

    public static IBatchDelegate.PreparationResult prepareDelegate(
            IBatchDelegate delegate, ServerPlayer player, ResourceLocation recipeId,
            @Nullable ResourceLocation dimension, BlockPos position) {
        IBatchDelegate.PreparationResult result;
        Component capturedError;
        try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(player)) {
            try {
                result = PreparationMessageScope.prepare(
                        delegate, player, recipeId, dimension, position);
            } catch (RuntimeException exception) {
                releasePreparationQuietly(delegate);
                throw exception;
            }
            capturedError = capture.firstError();
        }
        if (result.state() != IBatchDelegate.PreparationState.READY) {
            releasePreparationQuietly(delegate);
            if (result.userMessage() == null && capturedError != null) {
                result = new IBatchDelegate.PreparationResult(
                        result.state(), result.detail(), capturedError);
            }
        }
        return result;
    }

    private static void releasePreparationQuietly(IBatchDelegate delegate) {
        try {
            delegate.releasePreparationResources();
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.debug(
                    "[RSI-Delegate] Preparation resource cleanup failed for {}",
                    delegate.getClass().getSimpleName(), exception);
        }
    }

    private boolean anyMachineLoaded(List<BoundMachine> machines) {
        ResourceLocation lastDim = null;
        ServerLevel lastLevel = null;
        for (int i = 0, n = machines.size(); i < n; i++) {
            BoundMachine machine = machines.get(i);
            ResourceLocation dim = machine.dim();
            ServerLevel level;
            if (dim.equals(lastDim)) {
                level = lastLevel;
            } else {
                level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dim));
                lastDim = dim;
                lastLevel = level;
            }
            if (level != null && level.isLoaded(machine.pos())) return true;
        }
        return false;
    }

    @Nullable
    private Recipe<?> recipeForDiagnostics(@Nullable ResourceLocation recipeId) {
        if (server == null || recipeId == null) return null;
        return server.getRecipeManager().byKey(recipeId).orElse(null);
    }

    private PreparationResult prepareGraphNode(NodeId nodeId,
                                               ResolutionStep step,
                                               ServerPlayer online) {
        List<BoundMachine> machines = MachineDispatchPlanner.deduplicate(
                AltarBindingRegistry.getBoundMachinesForRecipe(
                online, step.modType(), step.recipeId()));
        int boundCount = machines.size();
        int priorityCount = 0;
        if (boundCount > 1) {
            ResourceLocation playerDim = online.level().dimension().location();
            boolean needsSort = false;
            boolean seenOtherDim = false;
            for (int i = 0; i < boundCount; i++) {
                BoundMachine m = machines.get(i);
                if (MachinePriorityRegistry.hasPriority(m.blockKey())) {
                    needsSort = true;
                    priorityCount++;
                }
                if (!m.dim().equals(playerDim)) {
                    seenOtherDim = true;
                } else if (seenOtherDim) {
                    needsSort = true;
                }
            }
            if (needsSort) {
                machines.sort((a, b) -> {
                    boolean aSame = a.dim().equals(playerDim);
                    boolean bSame = b.dim().equals(playerDim);
                    if (aSame != bSame) return aSame ? -1 : 1;
                    return MachinePriorityRegistry.compare(a, b);
                });
            }
        }
        // 跨维度同种机器也按玩家设置排序，显式指定和锁定仍然优先。
        AltarBindingRegistry.orderByPriority(online, machines);
        var node = graphNodes.get(nodeId);
        machines = MachineDispatchPlanner.frozenCandidates(applyMachineSelection(machines, step.recipeId()), node.physicalRun());
        String label = machines.isEmpty() ? "" : machines.get(0).dim() + "@" + machines.get(0).pos().toShortString()
                + (machines.size() > 1 ? " (+" + (machines.size() - 1) + ")" : "");
        graphMonitorDiagnostics.put(nodeId, new NodeDiagnostic(Reason.NONE, "", label));
        graphWaitingMachines.remove(nodeId);
        boolean useInference = InferenceModeHooks.shouldUseInference(node);
        IBatchDelegate delegate = createStepDelegate(step, null, useInference);
        if (delegate == null) {
            return PreparationResult.fatal("No delegate for mod type " + step.modType().id());
        }
        if (delegate.getClass() == GenericBatchDelegate.class || step.modType().isVirtual()) {
            IBatchDelegate.PreparationResult virtualPrep = prepareDelegate(
                    delegate, online, step.recipeId(), null, BlockPos.ZERO);
            if (virtualPrep.state() != IBatchDelegate.PreparationState.READY) {
                return PreparationResult.fatal("Virtual recipe validation failed for " + step.recipeId(),
                        virtualPrep.userMessage());
            }
            try {
                if (delegate instanceof AbstractBatchDelegate abd) {
                    abd.setMachineServer(server);
                    configureNodeTarget(nodeId, abd);
                }
            } catch (RuntimeException exception) {
                releasePreparationQuietly(delegate);
                return PreparationResult.fatal(
                        "Virtual delegate configuration failed for " + step.recipeId());
            }
            BoundMachine virtual = new BoundMachine(online.level().dimension().location(),
                    BlockPos.ZERO, step.modType(), "virtual");
            return PreparationResult.ready(new PreparedGraphNode(step, delegate,
                    List.of(virtual), 1, true));
        }
        if (machines.isEmpty()) {
            // 诊断：逐层报告绑定过滤结果，便于从日志直接定位是哪一步清空了候选机器。
            RsiCore.LOGGER.warn(
                    "[RSI-Binding] no machine recipe={} type={} subType={} bound={} afterSelection={} diagnostics={}",
                    step.recipeId(), step.modType().id(),
                    AltarBindingRegistry.recipeSubTypeHint(step.recipeId()),
                    boundCount, machines.size(),
                    AltarBindingRegistry.diagnoseMachines(online, step.modType(),
                            step.recipeId(), recipeForDiagnostics(step.recipeId())));
            return PreparationResult.fatal("No bound machine matches " + step.recipeId()
                    + " (type=" + step.modType().id() + ")", Component.translatable("rsi.machine.none_available"), Reason.NO_BOUND_MACHINE);
        }
        boolean single = step.executions() == 1;
        String logicalType = step.modType().id();
        IBatchDelegate availabilityDelegate = delegate;
        delegate = null;
        List<BoundMachine> eligible = new ArrayList<>(single ? 1 : machines.size());
        // 保留全部通过 prepare 的 delegate，交给 ParallelCraftGroup 直接复用，消除多机二次 prepare。
        List<IBatchDelegate> preparedDelegates = new ArrayList<>(single ? 1 : machines.size());
        boolean anyAvailable = false;
        boolean anyLoaded = false;
        boolean validationThrew = false;
        boolean retryableRejection = false;
        boolean protectionRejection = false;
        String fatalDetail = "";
        String firstRetryDetail = "";
        Component fatalUserMessage = null;
        Component retryUserMessage = null;
        ResourceLocation lastDim = null;
        ServerLevel lastLevel = null;
        try (var ignored = PreparationMessageScope.open()) {
            List<BoundMachine> probes = machines;
            // 多次加工在偏好与维度排序后再按等级选机。混合绑定中不同类型比较为相等，
            // 不可用的普通机器可能隔开两台有等级的机器，此时必须先过滤再排序。
            boolean mixedPriority = !single && priorityCount > 0 && priorityCount < boundCount;
            if (mixedPriority) {
                probes = LoadBalancer.filterAvailable(machines, server, availabilityDelegate);
                anyLoaded = !probes.isEmpty() || anyMachineLoaded(machines);
            } else if (!single && priorityCount > 0 && machines.size() > 1) {
                probes = new ArrayList<>(machines);
                probes.sort(MachinePriorityRegistry.comparator());
            }
            // 探测只读租约，实际派发时仍须原子获取。
            boolean checkLeases = machineLeases.size() != 0;
            for (int i = 0, n = probes.size(); i < n; i++) {
                BoundMachine machine = probes.get(i);
                IBatchDelegate candidate = null;
                boolean retained = false;
                try {
                    ResourceLocation dim = machine.dim();
                    ServerLevel machineLevel;
                    if (dim.equals(lastDim)) {
                        machineLevel = lastLevel;
                    } else {
                        machineLevel = server.getLevel(ResourceKey.create(Registries.DIMENSION, dim));
                        lastDim = dim;
                        lastLevel = machineLevel;
                    }
                    if (machineLevel == null || (!mixedPriority && !machineLevel.isLoaded(machine.pos()))) continue;
                    anyLoaded = true;
                    if (checkLeases && machineLeases.isLeased(dim, machine.pos(), logicalType)) continue;
                    if (!mixedPriority && !LoadBalancer.isLoadedMachineAvailable(
                            machineLevel, machine.pos(), availabilityDelegate)) continue;
                    anyAvailable = true;
                    if (!ProtectionChecker.canInteract(online, machineLevel, machine.pos())) {
                        protectionRejection = true;
                        continue;
                    }
                    candidate = MachineDispatchPlanner.configureFrozenRun(createStepDelegate(step, machine.type(), useInference), node.physicalRun());
                    if (candidate == null) {
                        fatalDetail = "delegate factory returned null for " + step.modType().id();
                        continue;
                    }
                    if (candidate instanceof AbstractBatchDelegate abd) {
                        // 燃料和催化剂复核沿用任务的库存端点。
                        abd.setStorageEndpoint(storageEndpoint);
                    }
                    IBatchDelegate.PreparationResult result = candidate.prepare(
                            online, step.recipeId(), dim, machine.pos());
                    if (result.state() == IBatchDelegate.PreparationState.READY) {
                        if (candidate instanceof AbstractBatchDelegate abd) {
                            abd.setMachineDim(machine.dim());
                            abd.setMachineServer(server);
                            configureNodeTarget(nodeId, abd);
                        }
                        if (eligible.isEmpty()) {
                            delegate = candidate;
                        }
                        retained = true;
                        eligible.add(machine);
                        preparedDelegates.add(candidate);
                        // 单次加工只使用首台成功的机器，无需继续准备其他候选。
                        if (single) break;
                    } else if (result.state() == IBatchDelegate.PreparationState.RETRY) {
                        retryableRejection = true;
                        if (firstRetryDetail.isEmpty() && result.detail() != null) {
                            firstRetryDetail = result.detail();
                        }
                        if (retryUserMessage == null) {
                            retryUserMessage = result.userMessage();
                        }
                    } else if (fatalDetail.isEmpty()) {
                        fatalDetail = result.detail();
                        fatalUserMessage = result.userMessage();
                    }
                } catch (RuntimeException exception) {
                    validationThrew = true;
                    RsiCore.LOGGER.debug(ctx.format("Graph node probe failed for {}"),
                            machine.pos(), exception);
                } finally {
                    if (candidate != null && !retained) releasePreparationQuietly(candidate);
                }
            }
        } finally {
            releasePreparationQuietly(availabilityDelegate);
        }
        if (eligible.isEmpty()) {
            if (!anyAvailable) {
                int leased = rememberWaitingMachines(nodeId, machines, logicalType);
                Reason reason = !anyLoaded ? Reason.CHUNK_UNLOADED : leased == machines.size()
                        ? Reason.MACHINE_BUSY : Reason.UNKNOWN;
                return new PreparationResult(PreparationState.RETRY, null, MACHINE_BUSY_DETAIL,
                        Component.translatable("rsi.machine.none_available"), reason);
            }
            if (protectionRejection && !retryableRejection && !validationThrew) {
                return PreparationResult.fatal("all loaded machines denied by protection provider",
                        Component.translatable("rsi.error.protection_denied"));
            }
            if (!retryableRejection && !validationThrew && !fatalDetail.isEmpty()) {
                return PreparationResult.fatal(fatalDetail, fatalUserMessage);
            }
            String retryDetail = validationThrew
                    ? "delegate validation temporarily failed on every available machine"
                    : !firstRetryDetail.isEmpty()
                            ? firstRetryDetail
                            : "no available machine currently accepts the recipe";
            if (isMachineWait(retryDetail)) rememberWaitingMachines(nodeId, machines, logicalType);
            return retryUserMessage == null
                    ? PreparationResult.retry(retryDetail)
                    : PreparationResult.waiting(retryDetail, retryUserMessage);
        }
        int desiredOperations = Math.max(1, step.executions());
        // 配置里的并发上限已经移除，剩余操作数就是可用容量；真正的并行度
        // 由可用机器数、材料复用上限和 delegate 契约共同决定。
        int availableOperations = desiredOperations;
        boolean concurrencySafe = !concurrencyDecision(step, delegate).exclusive();
        // 输入缓冲只能让“一台”机器整批吞下操作；只要存在多台可并行机器，
        // 就应拆成并行组，让每台机器各自缓冲自己的份额，而不是把 11 个
        // 操作全部塞进第一台熔炉。
        boolean bufferedNode = false;
        boolean operationGroup = shouldUseGraphOperationGroup(desiredOperations, availableOperations);
        // 不能并行不是错误：退回单 worker 顺序执行，绝不能让节点无限重试。
        MaterialPlan delegateMaterials = materialPlanFor(delegate);
        boolean workerReusable = !delegateMaterials.reusableEntries().isEmpty();
        int operationCost = operationGroup
                ? graphOperationWorkerCount(desiredOperations, availableOperations,
                        eligible.size(), concurrencySafe, workerReusable)
                : 1;
        if (operationGroup && workerReusable) {
            operationCost = Math.min(operationCost, Math.max(1,
                    reusableWorkerCapacity(delegateMaterials.graphEntries().stream().map(MaterialPlan.Entry::spec).toList(),
                            online, storageEndpoint)));
        }
        RsiCore.debug(
                "[RSI-GraphConcurrency] node={} machines={} eligible={} operations={} buffered={} safe={} workers={} reusable={}",
                step.recipeId(), machines.size(), eligible.size(), desiredOperations,
                bufferedNode, concurrencySafe, operationCost, workerReusable);
        return PreparationResult.ready(
                new PreparedGraphNode(step, delegate, eligible, preparedDelegates, operationCost, operationGroup));
    }

    public void configureNodeTarget(NodeId id, AbstractBatchDelegate delegate) {
        var node = graphNodes.get(id);
        configureGraphDurabilityReturn(node, delegate);
        OutputDeclaration output = nodeTargetDeclaration(node);
        if (output != null) {
            ItemStack display = displayProductionTarget(ProductionTarget.of(output.resource(), 1L));
            if (!display.isEmpty()) delegate.setTargetOutput(display, graphNodes.get(id).syntheticOutput() != null);
            delegate.setTargetResource(output.resource());
        } else if (isGraphTerminalNode(id)) {
            if (targetOutput != null) delegate.setTargetOutput(targetOutput);
            if (targetResource != null) delegate.setTargetResource(targetResource);
        }
    }

    private static void configureGraphDurabilityReturn(CraftNode node, AbstractBatchDelegate delegate) {
        delegate.setPlannedDurabilityReturn(node != null
                && node.outputs().stream().anyMatch(output -> output.kind() == OutputKind.DURABILITY_RETURN));
    }

    @Nullable
    private static OutputDeclaration nodeTargetDeclaration(@Nullable CraftNode node) {
        if (node == null) return null;
        OutputDeclaration targeted = targetPort(node);
        if (targeted != null) return targeted;
        return node.outputs().stream().filter(output -> output.kind() == OutputKind.PRIMARY
                || output.kind() == OutputKind.DYNAMIC).findFirst().orElse(null);
    }

    /** 展示栈仅用于配方选择，不能用它推导流体目标的资源类型。 */
    public static ItemStack graphNodeTargetOutput(@Nullable CraftNode node) {
        OutputDeclaration output = nodeTargetDeclaration(node);
        return output == null ? ItemStack.EMPTY : displayProductionTarget(ProductionTarget.of(output.resource(), 1L));
    }

    public static boolean shouldUseGraphOperationGroup(int executions, int availableOperations) {
        return executions >= 1 && availableOperations >= 1;
    }

    public static boolean requiresGraphOperationSlot(int executions, boolean bufferedNode,
                                              boolean operationGroup) {
        return executions > 1 && !bufferedNode && !operationGroup;
    }

    public static boolean canBufferEntireGraphNode(IBatchDelegate delegate, int executions) {
        if (delegate == null || executions <= 1 || !delegate.supportsInputBuffer()) return false;
        InputBufferPlan plan = delegate.inputBufferPlan(executions);
        return plan != null && plan.enabled() && plan.operations() == executions;
    }

    public static int graphOperationWorkerCount(int executions, int availableOperations,
                                         int eligibleMachines, boolean concurrencySafe,
                                         boolean workerReusable) {
        if (!shouldUseGraphOperationGroup(executions, availableOperations)
                || !concurrencySafe) return 1;
        return Math.max(1, Math.min(Math.min(executions, availableOperations), eligibleMachines));
    }

    /** Reads the structured contract, treating a null legacy override as an empty plan. */
    public static MaterialPlan materialPlanFor(@Nullable IBatchDelegate delegate) {
        if (delegate == null) return MaterialPlan.none();
        MaterialPlan plan = delegate.materialPlan();
        return plan == null ? MaterialPlan.none() : plan;
    }

    /**
     * 耐久输入的物理件数依赖运行时 Damage NBT，规划阶段已经算出精确数量。
     * 返回 null 表示该节点没有耐久输入，继续使用 delegate 的普通缩放路径。
     */
    @Nullable
    private List<IngredientSpec> plannedDurabilityGraphSpecs(NodeId nodeId) {
        CraftNode node = graphNodes.get(nodeId);
        return node == null ? null : plannedDurabilityGraphSpecs(node.inputs());
    }

    @Nullable
    public static List<IngredientSpec> plannedDurabilityGraphSpecs(List<InputDemand> inputs) {
        if (inputs == null || inputs.isEmpty()
                || inputs.stream().noneMatch(input ->
                input.consumption().kind() == InputConsumption.Kind.DURABILITY)) {
            return null;
        }
        // 委托按槽位摆放材料，所以这里按端口索引还原成槽位顺序，
        // 不能直接沿用规划期的解析顺序（先消耗、后可复用），否则工具和原料会互换。
        List<InputDemand> ordered = new ArrayList<>(inputs);
        ordered.sort((left, right) -> Integer.compare(left.id().index(), right.id().index()));
        List<IngredientSpec> specs = new ArrayList<>(ordered.size());
        for (InputDemand input : ordered) {
            specs.add(new IngredientSpec(
                    input.ingredient(),
                    SaturatingLongMath.clampToInt(input.quantity()),
                    input.consumption()));
        }
        return List.copyOf(specs);
    }

    /** 按快照限制并行借用；实际发料仍以图中的材料预留为准。 */
    private int reusableWorkerCapacity(List<IngredientSpec> specs,
                                      ServerPlayer online, @Nullable CraftStorageEndpoint endpoint) {
        if (specs == null || specs.isEmpty() || online == null) return 1;
        return reusableWorkerCapacity(specs,
                materialAccess.available(online, endpoint));
    }

    public static int reusableWorkerCapacity(List<IngredientSpec> specs,
                                      Map<StackKey, ? extends Number> supplied) {
        if (specs == null || specs.isEmpty()) return 1;
        Map<StackKey, Long> available = new LinkedHashMap<>();
        supplied.forEach((key, count) -> {
            if (key != null && count != null && count.longValue() > 0L) {
                available.put(key, count.longValue());
            }
        });
        int capacity = Integer.MAX_VALUE;
        List<IngredientSpec> reusable = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++) {
            IngredientSpec spec = specs.get(i);
            if (spec.isEmpty()) continue;
            if (!spec.consumption().reusableWithinWorkerBatch()) continue;
            reusable.add(spec);
            long matching = 0L;
            for (Map.Entry<StackKey, Long> entry : available.entrySet()) {
                if (IngredientMatcher.test(spec.ingredient(), entry.getKey())) {
                    matching = MaterialSources.saturatedAdd(matching, entry.getValue());
                }
            }
            capacity = Math.min(capacity,
                    SaturatingLongMath.clampToInt(matching / Math.max(1, spec.count())));
        }
        if (reusable.size() <= 1 || capacity <= 1) {
            return reusable.isEmpty() ? 1 : Math.max(1, capacity);
        }
        // 候选有交集时，不能把同一件实物分别计给多个槽位。
        int low = 1;
        int high = capacity;
        while (low < high) {
            int workers = low + (high - low + 1) / 2;
            var demands = reusable.stream().map(spec ->
                    ScaledIngredientSpec.of(spec, (long) spec.count() * workers)).toList();
            if (DirectMaterialAllocator.allocateScaled(demands, available).feasible()) low = workers;
            else high = workers - 1;
        }
        return low;
    }

    /** 单机、多机、虚拟配方和补做使用同一个执行组，区别只在材料归属与依赖调度。 */
    private ParallelCraftGroup createExecutionGroup(PreparedGraphNode prepared,
                                                     NodeId nodeId, ServerPlayer online) {
        ResolutionStep step = prepared.step();
        var capability = concurrencyDecision(step, prepared.delegate()).capabilities();
        // 同一组后续操作继续使用已经预留的材料布局，不能因首轮写入密码缓存而换代理。
        boolean useInference = ModIds.ID_EMBERS_ALCHEMY.equals(step.modType().id())
                ? prepared.delegate().isInferenceDelegate() : step.inferMode();
        var node = graphNodes.get(nodeId);
        var declaredInputs = node.inputs();
        boolean atomicBatch = prepared.delegate().usesAtomicMaterialBatch(declaredInputs);
        int materialOperations = atomicBatch ? 1 : step.executions();
        MaterialPlan plannedLayout = null;
        if (declaredInputs.stream().anyMatch(input -> input.slotBinding() != null && !FluidTokenItem.isToken(input.displayHint()))
                || prepared.delegate().usesPlannedCategoryMaterials()) {
            List<MaterialPlan.Entry> layout = new ArrayList<>();
            List<InputDemand> inputs = new ArrayList<>(declaredInputs.stream().filter(input -> !FluidTokenItem.isToken(input.displayHint())).toList());
            inputs.sort((left, right) -> Integer.compare(left.id().index(), right.id().index()));
            for (InputDemand input : inputs) {
                if (input.quantity() % materialOperations != 0L) {
                    throw new IllegalArgumentException("planned input cannot be divided into declared operations");
                }
                var spec = new IngredientSpec(input.ingredient(),
                        Math.toIntExact(input.quantity() / materialOperations), input.consumption());
                int index = input.id().index();
                var identity = input.slotBinding() == null ? null : StackKey.of(input.displayHint(), true);
                layout.add(new MaterialPlan.Entry("slot:" + index, spec, MaterialPlan.Allocation.GRAPH, index, identity));
            }
            plannedLayout = new MaterialPlan(layout);
        }
        // 从初始化起沿用图中已冻结的布局，并直接复用所有已 prepare 的 delegate，避免多机二次扫描。
        ParallelCraftGroup group = new ParallelCraftGroup(prepared.machines(), step.modType(),
                step.recipeId(), online, materialOperations, useInference, capability,
                storageEndpoint, atomicBatch ? 1 : prepared.operationCost(),
                machine -> {
                    var child = MachineDispatchPlanner.configureFrozenRun(
                            createStepDelegate(step, machine.type(), useInference), node.physicalRun());
                    if (child instanceof AbstractBatchDelegate delegate) configureGraphDurabilityReturn(node, delegate);
                    return child;
                }, prepared.preparedDelegates(), materialAccess, plannedLayout);
        if (atomicBatch) group.setAtomicBatchOperations(step.executions());
        group.setMachineServer(server);
        group.setMachineLeases(machineLeases);
        group.setDispatchAllowed(() -> dispatchAllowed.getAsBoolean());
        attachMagicReservation(group);
        ItemStack nodeTarget = graphNodeTargetOutput(graphNodes.get(nodeId));
        OutputDeclaration declaration = nodeTargetDeclaration(graphNodes.get(nodeId));
        IntegrationResourceKey resource = declaration == null ? null : declaration.resource();
        ItemStack display = !nodeTarget.isEmpty() ? nodeTarget
                : step.productionTarget() != null ? displayProductionTarget(step.productionTarget())
                : step.syntheticOutput() != null ? step.syntheticOutput()
                : isGraphTerminalNode(nodeId)
                        && targetOutput != null ? targetOutput : ItemStack.EMPTY;
        if (!display.isEmpty()) {
            group.setTargetOutput(display, step.syntheticOutput() != null);
            if (resource == null) resource = IntegrationResourceKey.item(display);
        }
        if (resource == null && isGraphTerminalNode(nodeId)) {
            resource = targetResource;
        }
        if (resource != null) group.setTargetResource(resource);
        return group;
    }

    private GraphDispatchResult dispatchPreparedGraphNode(
            NodeId nodeId, PreparedGraphNode prepared, ServerPlayer online,
            NodeAdmissionCoordinator.Admission admission) {
        ExtractionLedger nodeLedger = materialAccess.newLedger();
        nodeLedger.setLogContext(ctx);
        if (storageEndpoint != null) nodeLedger.setStorageEndpoint(storageEndpoint);
        ParallelCraftGroup group = null;
        boolean ownershipTransferred = false;
        try {
            Component outputFailure = prepared.delegate().validateOutputStorage(online);
            if (outputFailure != null) {
                return GraphDispatchResult.fatal(
                        CraftFailureUserReason.encode(outputFailure, "output storage preflight rejected"));
            }
            group = createExecutionGroup(prepared, nodeId, online);
            group.setOperationKernel(operationKernel, craftId, nodeId,
                    craftOperationBudget, nextGraphOperationSequence(nodeId));
            if (!validatePreparedDelegate(group, online, prepared.step().recipeId(), null, BlockPos.ZERO)) {
                return GraphDispatchResult.retry("execution worker temporarily unavailable");
            }
            if (shouldUsePrivateLedgerGraphDispatch(group, group.materialPlan())) {
                GraphDispatchResult result = dispatchPrivateLedgerGraphNode(
                        nodeId, prepared, group, online, admission, nodeLedger);
                ownershipTransferred = result.state() == DispatchState.STARTED;
                return result;
            }
            GraphNodeMaterials reserved = reserveCountedOperationMaterials(
                    group, online, nodeLedger, admission.materialToken());
            if (reserved == null) return GraphDispatchResult.retry("exact graph materials are temporarily unavailable", Reason.WAITING_MATERIALS);
            group.setReusableReservationTokens(reserved.reusableTokens());
            if (!group.validateExecutionContext(online)) return GraphDispatchResult.fatal("execution context changed before commit");
            if (!commitLedger(nodeLedger, online)) return GraphDispatchResult.retry("node ledger commit did not complete", Reason.MATERIAL_EXTRACTION_FAILED);
            CraftNodeRuntime runtime = new CraftNodeRuntime(nodeId, prepared.step().recipeId().toString(),
                    group, nodeLedger, admission, null);
            ProbabilisticProduction attempt = attachGraphAttempt(runtime, nodeId);
            runtime.setChainContext(virtualInventory, online);
            graphAdmissions.commit(admission);
            nodeRuntimes.put(nodeId, runtime);
            runtime.markDispatched();
            ownershipTransferred = true;
            if (group.usesTaskFluidInputs() && materialAccount != null) {
                group.setNodeFluidAccess(TaskFluidAccess.admitNode(materialAccount,
                        graphMaterials.transferCommitted(admission.materialToken(), FluidTokenItem::isToken), graphNodes.get(nodeId).inputs()));
            }
            boolean started;
            Component capturedStartError;
            try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(playerId)) {
                started = runtime.start(OperationStartContext.chainReserved(online, nodeLedger,
                        MaterialPlan.none(), List.of(), InputBufferPlan.none()));
                capturedStartError = capture.firstError();
            }
            if (!started) {
                runtime.markStartFailed(CraftFailureUserReason.encode(
                        capturedStartError, "execution group rejected graph dispatch"));
            } else if (attempt != null) attempt.started();
            return GraphDispatchResult.started(runtime);
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.error(ctx.format("Graph node {} dispatch failed"), nodeId, exception);
            CraftNodeRuntime runtime = nodeRuntimes.get(nodeId);
            if (runtime != null) {
                ownershipTransferred = true;
                runtime.markStartFailed("execution group start threw: " + exception.getMessage());
                return GraphDispatchResult.started(runtime);
            }
            return GraphDispatchResult.fatal("execution group preparation failed: " + exception.getMessage());
        } finally {
            if (!ownershipTransferred) {
                if (nodeLedger.isCommitted()) refundCommitted(nodeLedger, online);
                else nodeLedger.rollback(online);
                nodeLedger.close();
                if (group != null) releasePreparationQuietly(group);
                else prepared.releaseAll();
            }
        }
    }

    public static boolean shouldUsePrivateLedgerGraphDispatch(
            IBatchDelegate delegate, MaterialPlan plan) {
        return delegate != null
                && plan.graphEntries().isEmpty()
                && delegate.requiresPrivateLedgerGraphDispatch();
    }

    /**
     * Attach capture for delegates whose concrete world output is learned only
     * while starting. The operation scope is intentionally acquired before
     * start, so its original capture request can be empty for these machines.
     */
    private void attachDeferredGraphCapture(CraftNodeRuntime runtime,
                                            IBatchDelegate delegate,
                                            BoundMachine machine,
                                            NodeId nodeId) {
        if (runtime == null || delegate == null || machine == null) return;
        ItemStack expected = delegate.getExpectedOutput();
        AABB region = delegate.getOutputCaptureRegion();
        if (expected == null || expected.isEmpty() || region == null) return;
        if (runtime.hasCaptureScope()) return;

        CaptureLeaseRegistry.Lease lease = captureLeases.tryAcquire(
                machine.dim(), region, MaterialKey.of(expected),
                new OperationId(craftId, nodeId, nextGraphOperationSequence(nodeId)),
                delegate.allowsOverlappingOutputCaptureOrigins());
        if (lease == null) {
            RsiCore.LOGGER.warn(ctx.format(
                    "Deferred graph output capture unavailable for node={} recipe={} machine={}"),
                    nodeId, delegate.getClass().getSimpleName(), machine.pos());
            return;
        }
        ResourceKey<Level> dimension = ResourceKey.create(
                Registries.DIMENSION, machine.dim());
        CraftOutputInterceptor.CaptureHandle handle = CraftOutputInterceptor.arm(
                dimension, region, expected,
                delegate.allowsOverlappingOutputCaptureOrigins());
        if (handle == null) {
            captureLeases.release(lease);
            RsiCore.LOGGER.warn(ctx.format(
                    "Deferred graph interceptor unavailable for node={} machine={}"),
                    nodeId, machine.pos());
            return;
        }
        runtime.attachCapture(CaptureSession.arm(captureLeases, lease, handle));
    }

    private GraphDispatchResult dispatchPrivateLedgerGraphNode(
            NodeId nodeId, PreparedGraphNode prepared, IBatchDelegate delegate,
            ServerPlayer online, NodeAdmissionCoordinator.Admission admission,
            ExtractionLedger nodeLedger) {
        if (materialAccount == null) return GraphDispatchResult.fatal("私有取料必须使用任务账户");
        List<MachineLeaseRegistry.MachineKey> machineScope = List.of(
                new MachineLeaseRegistry.MachineKey(prepared.machine().dim(),
                        prepared.machine().pos(), prepared.step().modType().id()));
        OperationExecutionKernel.Session operationSession = delegate instanceof ParallelCraftGroup
                ? operationKernel.prepareLogical() : operationKernel.tryPrepare(
                new OperationId(craftId, nodeId, nextGraphOperationSequence(nodeId)),
                craftOperationBudget, machineScope, null);
        if (operationSession == null) {
            return GraphDispatchResult.retry("operation budget or machine is temporarily unavailable", Reason.RESOURCE_CONFLICT);
        }
        if (!operationSession.commit(() -> nodeLedger.commitToEndpoint(storageEndpoint, online))) {
            operationSession.close();
            return GraphDispatchResult.retry("node ledger commit did not complete", Reason.MATERIAL_EXTRACTION_FAILED);
        }

        CraftNodeRuntime runtime = new CraftNodeRuntime(nodeId,
                prepared.step().recipeId().toString(), delegate, nodeLedger,
                admission, operationSession);
        ProbabilisticProduction attempt = attachGraphAttempt(runtime, nodeId);
        runtime.setChainContext(virtualInventory, online);
        graphAdmissions.commit(admission);
        runtime.markDispatched();
        nodeRuntimes.put(nodeId, runtime);
        materializePrivateLedgerGraphInputs(admission, online);
        attachMagicReservation(delegate);

        boolean accepted;
        Component capturedStartError;
        try (CraftChatNotifier.ErrorCaptureScope capture = CraftChatNotifier.captureErrors(playerId)) {
            accepted = operationSession.tryStart(() -> runtime.start(
                    OperationStartContext.delegateExtracted(online, nodeLedger)));
            capturedStartError = capture.firstError();
        }
        if (!accepted) {
            runtime.markStartFailed(CraftFailureUserReason.encode(
                    capturedStartError, "delegate rejected private-ledger graph dispatch"));
        } else if (attempt != null) attempt.started();
        return GraphDispatchResult.started(runtime);
    }

    /**
     * 私有账本委托通过统一取料入口领取中间产物，因此先将图内产物交给任务账户。
     * 交接后立即结清 broker 领取记录，
     * 由委托账本负责实物恢复，避免失败时 broker 再次退回同一份材料。
     */
    private void materializePrivateLedgerGraphInputs(
            NodeAdmissionCoordinator.Admission admission, ServerPlayer online) {
        MaterialBroker.Checkout checkout = graphMaterials.checkout(admission.materialToken());
        for (ItemStack producer : checkout.producerStacks()) materialAccount.add(producer);
        graphAdmissions.settleMaterialOnce(admission);
    }

    public void publishIncrementalGraphOutputs(NodeId nodeId, ConcurrentNodeExecutor.Worker worker) {
        if (worker instanceof PatternNodeWorker nativeWorker) {
            if (patternExecution == null || !patternExecution.authorized(resolvePlayer())) {
                nativeWorker.stopDispatch();
                return;
            }
            nativeWorker.publish(graphMaterials, () -> state != State.ABORTED && dispatchAllowed.getAsBoolean(),
                    stack -> {
                        recordPublishedOutput(nativeWorker.output().id(), stack);
                        productionHistory.record(stack, nativeWorker.output().kind());
                        ExternalItemProgressHooks.enqueueCrafted(resolvePlayer(), stack);
                        executionClock.markProgress();
                        graphProgressWatchdog.markProgress();
                    });
            if (nativeWorker.consumeProgressSignal()) graphProgressWatchdog.markProgress();
            refreshBlockedGraphNodes();
            return;
        }
        if (!(worker instanceof CraftNodeRuntime runtime) || graphMaterials == null) return;
        runtime.prepareGraphPublications();
        List<CollectedOutput> delivered = runtime.drainDeliveredReports();
        if (!delivered.isEmpty()) {
            reportedResources.addAll(delivered);
            for (int i = 0, n = delivered.size(); i < n; i++) {
                productionHistory.record(delivered.get(i));
            }
        }
        boolean advanced = runtime.consumeProgressSignal();
        if (advanced) executionClock.markProgress();
        if (advanced || runtime.isWaitingForLeasedMachine()) {
            graphProgressWatchdog.markProgress();
        }
        while (runtime.hasPendingPublications()) {
            if (state != State.ABORTED && !dispatchAllowed.getAsBoolean()) break;
            NodeOutputAccumulator.Publication publication = runtime.nextGraphPublication();
            graphMaterials.publishActual(new MaterialSource.ProducerOutput(publication.port()),
                    publication.material(), publication.stack());
            runtime.graphPublicationCompleted();
            recordPublishedOutput(publication.port(), publication.stack());
            CraftNode node = graphNodes.get(nodeId);
            if (node != null && publication.resource().kind() == IntegrationResourceKey.ResourceKind.ITEM) {
                for (OutputDeclaration output : node.outputs()) {
                    if (publication.port().equals(output.id())) {
                        productionHistory.record(publication.stack(), output.kind());
                        break;
                    }
                }
            }
            if (publication.resource().kind()
                    == IntegrationResourceKey.ResourceKind.ITEM
                    && isPrimaryGraphPublication(
                    graphNodes.get(nodeId), publication)) {
                ExternalItemProgressHooks.enqueueCrafted(resolvePlayer(), publication.stack());
            }
            executionClock.markProgress();
            graphProgressWatchdog.markProgress();
        }
        refreshBlockedGraphNodes();
    }

    private void refreshBlockedGraphNodes() {
        if (graphMaterials == null || graphScheduler == null || graphScheduler.isStopping()) return;
        long revision = graphMaterials.availabilityRevision();
        if (revision == graphRefreshedAvailabilityRevision) return;
        graphMaterials.drainIncreasedSources(graphMaterialIncrease);
        if (graphRefreshedAvailabilityRevision == -1L) {
            graphScheduler.refreshBlocked(graphMaterialReadiness);
        } else {
            graphScheduler.refreshBlocked(graphRefreshCandidates, graphMaterialReadiness);
        }
        graphRefreshCandidates.clear();
        graphRefreshedAvailabilityRevision = revision;
    }

    private void includeGraphMaterialConsumers(MaterialSource source) {
        graphMaterialWakeIndex.include(source, graphRefreshCandidates, graphMaterials);
    }

    private boolean canReserveGraphNodeMaterials(NodeId nodeId) {
        return graphMaterials.canReserve(graphRequests.getOrDefault(nodeId, List.of()));
    }

    private void recordGraphRuntimeFailure(NodeId nodeId, ConcurrentNodeExecutor.Worker worker) {
        String detail = worker instanceof PatternNodeWorker nativeWorker ? nativeWorker.failureReason()
                : worker instanceof CraftNodeRuntime runtime ? runtime.failureReason() : null;
        if (detail == null || detail.isBlank()) detail = "runtime worker failed without detail";
        if (worker instanceof CraftNodeRuntime runtime) {
            rememberGraphMachineLabel(nodeId, runtime.machineLabel());
        }
        graphFailureDetails.put(nodeId, detail);
        graphFailureCodes.put(nodeId, worker instanceof CraftNodeRuntime runtime
                ? runtime.failureCode() : CraftFailureCode.UNKNOWN);
        RsiCore.LOGGER.warn(ctx.format("Graph node {} runtime failed: {}"), nodeId, detail);
    }

    public ConcurrentNodeExecutor.CompletionStatus completeGraphNode(
            NodeId nodeId, ConcurrentNodeExecutor.Worker worker) {
        if (worker instanceof PatternNodeWorker nativeWorker) {
            var completion = nativeWorker.complete();
            if (completion != ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED) {
                graphFailureDetails.put(nodeId, nativeWorker.failureReason());
                graphFailureCodes.put(nodeId, CraftFailureCode.OUTPUT_MISSING);
            } else {
                snapshotCommittedVirtual();
                graphProgressWatchdog.markProgress();
            }
            return completion;
        }
        if (!(worker instanceof CraftNodeRuntime runtime) || graphAdmissions == null
                || graphMaterials == null) {
            return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
        }
        try {
            NodeAdmissionCoordinator.Admission admission = runtime.admission();
            ExtractionLedger nodeLedger = runtime.nodeLedger();
            publishIncrementalGraphOutputs(nodeId, runtime);
            OperationExecutionKernel.CompletionResult completion = runtime.completeOperation(
                    runtime::operationOutputsComplete, () -> {
                        if (admission != null) graphAdmissions.settleMaterialOnce(admission);
                        if (nodeLedger != null && nodeLedger.isCommitted()) {
                            nodeLedger.settleAllCommitted();
                        }
                    });
            runtime.markResourcesClosed();
            if (completion == OperationExecutionKernel.CompletionResult.OUTPUT_SHORTAGE
                    || !runtime.productionTargetComplete()) {
                TargetNodeProduction attempt = productionAttempts.get(nodeId);
                boolean targetUnmet = completion == OperationExecutionKernel.CompletionResult.SUCCEEDED
                        && attempt != null && !runtime.productionTargetComplete();
                if (targetUnmet && attempt.progress.hasAttemptBudget()) {
                    attempt.next();
                    settleMachineSurplus(nodeId, runtime);
                    nodeRuntimes.remove(nodeId);
                    snapshotCommittedVirtual();
                    graphProgressWatchdog.markProgress();
                    RsiCore.LOGGER.debug(ctx.format(
                            "Graph node {} retrying targeted production: attempts={}/{} published={}/{}"),
                            nodeId, attempt.progress.attempts(), attempt.progress.maxAttempts(),
                            attempt.progress.produced(),
                            attempt.progress.target().quantity());
                    return ConcurrentNodeExecutor.CompletionStatus.RETRY;
                }
                boolean shortTarget = targetUnmet && !attempt.progress.complete();
                String detail = shortTarget
                        ? "production target unmet after " + attempt.progress.attempts()
                        + " operations: " + attempt.progress.produced()
                        + "/" + attempt.progress.target().quantity() : runtime.outputShortageDetail();
                CraftFailureCode code = shortTarget
                        ? CraftFailureCode.PRODUCTION_TARGET_UNMET : CraftFailureCode.OUTPUT_MISSING;
                runtime.markCompletionFailed(detail, code);
                rememberGraphMachineLabel(nodeId, runtime.machineLabel());
                graphFailureDetails.put(nodeId, detail);
                graphFailureCodes.put(nodeId, code);
                RsiCore.LOGGER.warn(ctx.format("Graph node {} completion failed: {}"),
                        nodeId, detail);
                for (ItemStack stack : runtime.drainOutputSurplus()) addToVirtualInventory(stack);
                nodeRuntimes.remove(nodeId);
                snapshotCommittedVirtual();
                return ConcurrentNodeExecutor.CompletionStatus.FAILED;
            }
            settleMachineSurplus(nodeId, runtime);
            nodeRuntimes.remove(nodeId);
            snapshotCommittedVirtual();
            graphProgressWatchdog.markProgress();
            return ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED;
        } catch (RuntimeException exception) {
            String message = exception.getMessage();
            String detail = "failed to settle graph node: "
                    + (message == null || message.isBlank()
                    ? exception.getClass().getSimpleName() : message);
            runtime.markCompletionFailed(detail, CraftFailureCode.INTERNAL_ERROR);
            rememberGraphMachineLabel(nodeId, runtime.machineLabel());
            graphFailureDetails.put(nodeId, detail);
            graphFailureCodes.put(nodeId, CraftFailureCode.INTERNAL_ERROR);
            RsiCore.LOGGER.error(ctx.format("Failed to settle graph node {}"), nodeId, exception);
            return ConcurrentNodeExecutor.CompletionStatus.FAILED;
        }
    }

    private void settleMachineSurplus(NodeId nodeId, CraftNodeRuntime runtime) {
        CraftNode node = graphNodes.get(nodeId);
        for (ItemStack stack : runtime.drainOutputSurplus()) {
            boolean product = false;
            boolean returned = false;
            for (OutputDeclaration output : node.outputs()) {
                if (output.resource().kind() != IntegrationResourceKey.ResourceKind.ITEM
                        || !MaterialMatcher.matchesOutputDeclaration(output.material(), stack)) continue;
                if (CraftProductionHistory.isProduction(output.kind())) product = true;
                else returned = true;
            }
            if (product && !returned) productionHistory.record(stack);
            addToVirtualInventory(stack);
        }
    }

    private void publishNodeOutputs(NodeId nodeId, List<ItemStack> actualOutputs) {
        if (!publishDeclaredNodeOutputs(nodeId,
                new ArrayList<>(StackCopies.excludingEmpty(actualOutputs)))) {
            throw new IllegalStateException("Graph node output did not satisfy its declarations: " + nodeId);
        }
    }

    /** 核对每个声明后，将实际产物移交图账本。 */
    private boolean publishDeclaredNodeOutputs(NodeId nodeId, List<ItemStack> actualOutputs) {
        return publishDeclaredNodeOutputs(nodeId, actualOutputs, null);
    }

    private boolean publishDeclaredNodeOutputs(NodeId nodeId, List<ItemStack> actualOutputs,
                                               @Nullable CraftingCatalystState catalystState) {
        CraftNode node = graphNodes.get(nodeId);
        if (node == null || graphMaterials == null) return false;

        List<ItemStack> remaining = StackCopies.excludingEmpty(actualOutputs);
        Map<OutputDeclaration, List<ItemStack>> matched = new LinkedHashMap<>();
        List<String> checks = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        for (OutputDeclaration output : node.outputs()) {
            boolean trackedReturn = catalystState != null && catalystState.tracks(output);
            List<ItemStack> fragments = trackedReturn
                    ? catalystState.removeReturned(output, remaining)
                    : removeMatchingFragments(remaining, output);
            long actualCount = fragments.stream().mapToLong(ItemStack::getCount).sum();
            // 最后一次允许按原配方耗尽；仍有后续消费者时必须实际返还足量催化剂。
            long required = trackedReturn
                    ? Math.max(catalystState.returnedQuantity(output),
                            graphRequiredOutputs.getOrDefault(output.id(), 0L))
                    : output.quantity();
            boolean rootsMatch = !trackedReturn || satisfiesCatalystRoots(output, fragments);
            String check = describeOutputCheck(output, required, actualCount)
                    + (rootsMatch ? "" : " root ingredient mismatch");
            checks.add(check);
            if (actualCount != required || !rootsMatch) {
                mismatches.add(check);
            }
            matched.put(output, fragments);
        }
        if (!mismatches.isEmpty()) {
            // 所有声明都先核对完再报告，failed= 才是真实的失败个数，mismatches= 给出逐条明细。
            RsiCore.LOGGER.warn(ctx.format(
                            "[RSI-GraphOutputMismatch] node={} recipe={} modType={} "
                                    + "recipeType={} executions={} failed={} mismatches={} "
                                    + "checks={} declarations={} actual={} unmatched={}"),
                    node.id().value(), node.recipeId(), node.modTypeId(),
                    node.recipeTypeId(), node.executions(), mismatches.size(), mismatches,
                    checks, describeOutputDeclarations(node.outputs()),
                    describeStacksForLogging(actualOutputs),
                    describeStacksForLogging(remaining));
            for (ItemStack stack : actualOutputs) addToVirtualInventory(stack);
            actualOutputs.clear();
            return false;
        }

        for (Map.Entry<OutputDeclaration, List<ItemStack>> entry : matched.entrySet()) {
            OutputDeclaration output = entry.getKey();
            MaterialSource.ProducerOutput source = new MaterialSource.ProducerOutput(output.id());
            for (ItemStack fragment : entry.getValue()) {
                if (catalystState != null && catalystState.tracks(output)) {
                    graphMaterials.publishCatalystReturn(source, output.material(), fragment);
                } else graphMaterials.publishActual(source, output.material(), fragment);
                recordPublishedOutput(output.id(), fragment);
            }
        }
        remaining.removeIf(ItemStack::isEmpty);
        for (ItemStack extra : remaining) addToVirtualInventory(extra);
        actualOutputs.clear();
        return true;
    }

    private boolean satisfiesCatalystRoots(OutputDeclaration output, List<ItemStack> fragments) {
        return graphRootOutputIngredients.getOrDefault(output.id(), List.of()).stream()
                .allMatch(ingredient -> fragments.stream().allMatch(stack -> IngredientMatcher.test(ingredient, stack)));
    }

    private static List<ItemStack> removeMatchingFragments(
            List<ItemStack> stacks, OutputDeclaration output) {
        MaterialKey material = output.material();
        boolean exact = output.kind() == OutputKind.DURABILITY_RETURN || output.kind() == OutputKind.TRANSFORMED;
        ItemStack expected = exact ? material.toStack(1) : ItemStack.EMPTY;
        long remaining = output.quantity();
        List<ItemStack> removed = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (remaining <= 0) break;
            if (stack.isEmpty() || !(exact ? ItemStack.isSameItemSameTags(expected, stack)
                    : MaterialMatcher.matchesOutputDeclaration(material, stack))) continue;
            int take = (int) Math.min(remaining, stack.getCount());
            removed.add(stack.copyWithCount(take));
            stack.shrink(take);
            remaining -= take;
        }
        return List.copyOf(removed);
    }

    private record GraphNodeMaterials(
            List<ExtractionLedger.ReservationToken> reusableTokens) {
        public GraphNodeMaterials {
            reusableTokens = List.copyOf(reusableTokens);
        }
    }

    /** 图预留负责分配来源和数量，各机器只领取自己的投入和工具。 */
    @Nullable
    private GraphNodeMaterials reserveCountedOperationMaterials(
            ParallelCraftGroup group, ServerPlayer online, ExtractionLedger targetLedger,
            MaterialBroker.ReservationToken graphToken) {
        MaterialPlan plan = group.materialPlan();
        if (plan.delegateExtracted()) return null;
        int mark = targetLedger.reservationMark();
        boolean prepared = false;
        try {
            group.configureMaterialReservation(targetLedger, online);
            MaterialBroker.Checkout checkout = graphMaterials.checkout(graphToken);
            Pool planned = new Pool().add(Origin.PRODUCER, checkout.producerStacks())
                    .add(Origin.INITIAL, checkout.initialStacks());
            Pool available = new Pool();
            boolean needsAvailable = !plan.supplementalEntries().isEmpty()
                    || group.getChildCount() > 1 && !plan.reusableEntries().isEmpty();
            if (needsAvailable) {
                for (Map.Entry<StackKey, Long> entry : materialAccess.available(online, storageEndpoint).entrySet()) {
                    available.add(Origin.INITIAL, entry.getKey().toStack(), entry.getValue());
                }
            }
            available.subtract(Origin.INITIAL, checkout.initialStacks());
            CountedOperationMaterials.Builder builder = new CountedOperationMaterials.Builder(
                    group.getMaterialOperations(), group.getChildCount());
            for (MaterialPlan.Entry declared : plan.entries()) {
                var entry = declared;
                if (declared.slotIdentity() == null && supplementalMaterialLocks != null
                        && !supplementalMaterialLocks.isEmpty()) {
                    var spec = declared.spec();
                    entry = new MaterialPlan.Entry(declared.id(), new IngredientSpec(
                            MaterialLocks.narrow(group.recipeId(), spec.ingredient(), supplementalMaterialLocks),
                            spec.count(), spec.consumption()), declared.allocation(), declared.inputSlot());
                }
                boolean graphOwned = entry.allocation() == MaterialPlan.Allocation.GRAPH;
                if (graphOwned && entry.reusable()) builder.addGraphReusable(entry, planned, available);
                else builder.add(entry, graphOwned ? planned : available);
            }
            CountedOperationMaterials counted = builder.build();
            Set<StackKey> boundSlotIdentities = new HashSet<>();
            for (MaterialPlan.Entry entry : plan.entries()) {
                if (entry.slotIdentity() != null) boundSlotIdentities.add(entry.slotIdentity());
            }
            List<ExtractionLedger.ReservationToken> reusableTokens = new ArrayList<>();
            // 工具先记账，普通投入后记账：按数量结算从后往前释放，避免吞掉工具 token。
            for (int worker = 0; worker < group.getChildCount(); worker++) {
                int reusableMark = targetLedger.reservationMark();
                List<ItemStack> reusable = counted.reusableMaterials(Origin.INITIAL, worker);
                if (!reserveCountedInitial(reusable, boundSlotIdentities, targetLedger, online)) return null;
                reusableTokens.add(reusable.isEmpty() ? new ExtractionLedger.ReservationToken(List.of())
                        : targetLedger.tokenSince(reusableMark));
            }
            if (!reserveCountedInitial(counted.materials(Origin.INITIAL, 0, group.getMaterialOperations()),
                    boundSlotIdentities, targetLedger, online)) return null;
            boolean accountFluids = materialAccount != null && group.usesTaskFluidInputs();
            releaseUnusedGraphMaterials(graphToken,
                    planned.remaining(Origin.INITIAL).stream()
                            .filter(stack -> !accountFluids || !FluidTokenItem.isToken(stack)).toList(),
                    planned.remaining(Origin.PRODUCER).stream()
                            .filter(stack -> !accountFluids || !FluidTokenItem.isToken(stack)).toList());
            group.setCountedOperationMaterials(counted);
            prepared = true;
            return new GraphNodeMaterials(reusableTokens);
        } catch (IllegalArgumentException unavailable) {
            RsiCore.LOGGER.debug(ctx.format("图节点材料尚未齐备"), unavailable);
            return null;
        } finally {
            if (!prepared) {
                targetLedger.cancelReservationsSince(mark);
            }
        }
    }

    private boolean reserveCountedInitial(List<ItemStack> materials, Set<StackKey> boundSlotIdentities,
                                          ExtractionLedger targetLedger, ServerPlayer online) {
        for (ItemStack planned : materials) {
            StackKey identity = boundSlotIdentities.isEmpty() ? null : StackKey.of(planned, true);
            boolean strict = identity != null && boundSlotIdentities.contains(identity);
            ItemStack actual = strict
                    ? targetLedger.reserveBoundSlotInput(planned, planned.getCount(), storageEndpoint, online)
                    : reserveExact(targetLedger, planned, planned.getCount(), online);
            if (actual.isEmpty() || actual.getCount() != planned.getCount()
                    || !(strict ? identity.equals(StackKey.of(actual, true))
                            : MaterialMatcher.sameRuntimeFragment(planned, actual))) return false;
        }
        return true;
    }

    private void releaseUnusedGraphMaterials(
            MaterialBroker.ReservationToken materialToken,
            List<ItemStack> initialPool,
            List<ItemStack> producerPool) {
        if (graphMaterialPoolsDrained(initialPool, producerPool)) return;
        if (graphMaterials == null) {
            throw new IllegalStateException("graph materials unavailable for checkout reconciliation");
        }
        List<ItemStack> unusedInitial = StackCopies.excludingEmpty(initialPool);
        List<ItemStack> unusedProducer = StackCopies.excludingEmpty(producerPool);
        graphMaterials.releaseUnusedReservedFragments(
                materialToken, unusedInitial, unusedProducer);
        RsiCore.LOGGER.warn(ctx.format(
                "[RSI-Graph] Released unused planned materials reservation={} "
                        + "initial={} producer={}"),
                materialToken,
                describeStacksForLogging(unusedInitial),
                describeStacksForLogging(unusedProducer));
    }

    public static boolean graphMaterialPoolsDrained(
            List<ItemStack> initialPool, List<ItemStack> producerPool) {
        return MaterialReservationPlanner.graphMaterialPoolsDrained(initialPool, producerPool);
    }

    public static List<IngredientSpec> scaleGraphSpecsForExecutions(
            List<IngredientSpec> specs,
            int executions) {
        return MaterialReservationPlanner.scaleGraphSpecsForExecutions(specs, executions);
    }

    public static List<Integer> reusableMaterialIndices(
            List<IngredientSpec> specs, int specCount) {
        return MaterialReservationPlanner.reusableMaterialIndices(specs, specCount);
    }

    private static List<ItemStack> consumedFragments(
            List<ItemStack> before, List<ItemStack> after) {
        return MaterialReservationPlanner.consumedFragments(before, after);
    }

    private static String describeStackForLogging(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "empty";
        return BuiltInRegistries.ITEM.getKey(stack.getItem())
                + " x" + stack.getCount() + (stack.hasTag() ? " tag=" + stack.getTag() : "");
    }

    public static boolean requiresExactGraphReservation(Ingredient ingredient) {
        return ingredient != null && !ingredient.isEmpty()
                && IngredientMatcher.requiresNbt(ingredient);
    }

    public static ItemStack takeMatching(
            List<ItemStack> pool, Ingredient ingredient, int count, boolean exactNbt) {
        ItemStack selected = findMatching(pool, ingredient, count, exactNbt);
        if (selected.isEmpty()) return ItemStack.EMPTY;

        int remaining = count;
        for (ItemStack stack : pool) {
            if (remaining <= 0) break;
            if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
            if (exactNbt && !MaterialMatcher.sameRuntimeFragment(selected, stack)) continue;
            int take = (int) Math.min(remaining, stack.getCount());
            stack.shrink(take);
            remaining -= take;
        }
        return selected.copyWithCount(count);
    }

    public static ItemStack findMatching(
            List<ItemStack> pool, Ingredient ingredient, int count, boolean exactNbt) {
        ItemStack selected = ItemStack.EMPTY;
        int available = 0;
        for (ItemStack stack : pool) {
            if (stack.isEmpty() || !IngredientMatcher.test(ingredient, stack)) continue;
            if (selected.isEmpty()) {
                selected = stack.copyWithCount(1);
            } else if (exactNbt && !MaterialMatcher.sameRuntimeFragment(selected, stack)) {
                continue;
            }
            available += stack.getCount();
            if (available >= count) break;
        }
        if (selected.isEmpty() || available < count) return ItemStack.EMPTY;
        return selected.copyWithCount(count);
    }

    public static boolean takeExactMatching(List<ItemStack> pool, ItemStack template, int count) {
        int available = 0;
        for (ItemStack stack : pool) {
            if (MaterialMatcher.sameRuntimeFragment(stack, template)) available += stack.getCount();
        }
        if (available < count) return false;
        int remaining = count;
        for (ItemStack stack : pool) {
            if (remaining <= 0) break;
            if (!MaterialMatcher.sameRuntimeFragment(stack, template)) continue;
            int take = Math.min(remaining, stack.getCount());
            stack.shrink(take);
            remaining -= take;
        }
        return true;
    }

    private static String describeOutputCheck(OutputDeclaration output, long required, long matchedCount) {
        return "{port=" + output.id() + ",kind=" + output.kind()
                + ",material=" + describeMaterialForLogging(output.material())
                + ",declared=" + output.quantity() + ",expected=" + required + ",matched=" + matchedCount + "}";
    }

    private static String describeOutputDeclarations(List<OutputDeclaration> outputs) {
        List<String> descriptions = new ArrayList<>(outputs.size());
        for (OutputDeclaration output : outputs) {
            descriptions.add("{port=" + output.id() + ",kind=" + output.kind()
                    + ",material=" + describeMaterialForLogging(output.material())
                    + ",quantity=" + output.quantity() + "}");
        }
        return descriptions.toString();
    }

    private static String describeMaterialForLogging(MaterialKey material) {
        ResourceLocation id = BuiltInRegistries.ITEM
                .getKey(material.item());
        return id + (material.tag() == null ? "" : " tag=" + material.tag());
    }

    private static String describeStacksForLogging(List<ItemStack> stacks) {
        List<String> descriptions = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (!stack.isEmpty()) descriptions.add(describeStackForLogging(stack));
        }
        return descriptions.toString();
    }

    private boolean isGraphTerminalNode(NodeId nodeId) {
        return graph != null && !graph.topologicalOrder().isEmpty()
                && graph.topologicalOrder().get(graph.topologicalOrder().size() - 1).equals(nodeId);
    }

    private final class EarthHeartTaintWorker implements ConcurrentNodeExecutor.Worker {
        @Override
        public ConcurrentNodeExecutor.Observation observe() {
            if (state == State.ABORTED) return ConcurrentNodeExecutor.Observation.FAILED;
            if (state == State.WAITING_PLAYER_TRANSFORMATION || taintRemaining > 0) {
                return ConcurrentNodeExecutor.Observation.WORKING;
            }
            return ConcurrentNodeExecutor.Observation.SUCCEEDED;
        }
    }

    /**
     * 大地之心污染是同步步骤，但它的配方 id 被建模为 GENERIC；图执行器必须
     * 在拒绝 GENERIC 节点之前先识别它，否则该步骤永远不会真正执行。
     */
    public static boolean isEarthHeartTaintStep(ResolutionStep step) {
        return step != null
                && ResolutionStep.TAINT_EARTH_HEART_STEP.equals(step.recipeId());
    }

    private ResolutionStep graphStep(NodeId nodeId) {
        ResolutionStep cached = graphStepCache.get(nodeId);
        if (cached != null) return cached;
        CraftNode node = graphNodes.get(nodeId);
        if (node == null) throw new IllegalArgumentException("Unknown graph node " + nodeId);
        ResolutionStep step = ExecutionEquivalence.projectStep(node);
        graphStepCache.put(nodeId, step);
        return step;
    }

    public boolean isDone() { return state == State.COMPLETED || state == State.ABORTED; }
    public boolean isAborted() { return state == State.ABORTED; }
    public State state() { return state; }

    /** 同步备料由上层报告结果，不能发布独立任务或发起新的补料轮。 */
    public void configureImmediateWorkbenchPrefix() {
        immediateWorkbenchPrefix = true;
        suppressNativeSuccessEvent();
        setSupplementalPlanning(NO_SUPPLEMENTAL_PLANNING);
    }

    public void suppressNativeSuccessEvent() { publishSuccessEvent = false; }
    public String abortReason() { return abortReason; }
    @Nullable public TerminationCoordinator.Report terminationReport() { return terminationReport; }
    /** @return the stable identity of this craft run */
    public UUID getCraftId() { return craftId; }
    /** @return the player's UUID (migration from stale ServerPlayer reference) */
    public UUID getPlayerId() { return playerId; }
    public long confirmedPreviewRequestId() { return confirmedPreviewRequestId; }
    public void setConfirmedPreviewRequestId(long requestId) {
        if (requestId < 0L) throw new IllegalArgumentException("negative preview request");
        confirmedPreviewRequestId = requestId;
    }
    /** 监控只读取网络身份，不向界面暴露库存端点或执行账本。 */
    @Nullable public StorageReference monitorStorageReference() {
        return storageEndpoint == null || storageEndpoint.session() == null
                ? null : storageEndpoint.session().reference();
    }
    public int currentStep() { return (int) graphScheduler.countSucceeded(); }
    public int stepsCount() { return graphNodes.size(); }
    public boolean isGraphExecution() { return true; }

    /**
     * Build the current server-authoritative progress view for a status request.
     * A status response is an outgoing progress event, so it advances the same
     * monotonic sequence used by periodic updates. This matters on a freshly
     * started craft: the preceding CraftStartedPacket installs sequence 0, and
     * a status snapshot also numbered 0 would correctly be rejected as stale.
     */
    public record StatusSummary(int completedNodes, int totalNodes, int runningNodes,
                                CraftProgressSnapshot.Reason reason) {}

    /** 轻量 O(1) 状态摘要：不构建全量节点快照、不解析 SNBT、也不递增进度序列号。 */
    public StatusSummary statusSummary() {
        boolean terminal = isDone();
        int total = stepsCount();
        int completed = currentStep();
        int running = (graphExecutor == null ? 0 : graphExecutor.runningCount()) + graphVanillaJobs.size();
        CraftProgressSnapshot.Result progressResult = progressResult(terminal);
        CraftProgressSnapshot.Reason progressReason = progressReason(progressResult);
        return new StatusSummary(completed, total, running, progressReason);
    }

    public CraftProgressSnapshot nextStatusSnapshot() {
        return buildProgressSnapshot(isDone());
    }

    /** 发送给客户端的全量状态快照，同时更新增量发布器基线避免后续 delta 失步。 */
    public CraftProgressSnapshot nextSentStatusSnapshot() {
        CraftProgressSnapshot snapshot = buildProgressSnapshot(isDone());
        progressPublisher.recordSent(snapshot);
        return snapshot;
    }

    /** 监控器沿用进度发布节奏，只为当前选中任务采样。 */
    public int monitorMaterialRevision() { return progressSequence; }

    public CraftMaterialView monitorMaterialView() {
        var view = new CraftMaterialView.Builder();
        view.held(virtualInventory);
        for (GraphVanillaJob job : graphVanillaJobs.values()) view.held(job.inventory);
        if (graphMaterials != null) {
            graphMaterials.visitMonitorMaterials((material, available, toExtract) ->
                    view.add(material, available, 0, 0, 0, toExtract, 0, false));
        }
        for (CraftNode node : graphNodes.values()) {
            CraftNodeRuntime runtime = nodeRuntimes.get(node.id());
            int running = runtime == null ? 0 : runtime.runningOperations();
            for (OutputDeclaration output : node.outputs()) {
                // dynamicIdentity 只表示 NBT 身份可能由输入继承，不代表产量是概率结果。
                // 监控材料数量按必出数量展示，真正的随机产物才标记为不确定。
                boolean uncertain = !output.probability().isGuaranteed()
                        || output.minimumQuantity() != output.maximumQuantity()
                        || output.quantity() % node.executions() != 0;
                long produced = publishedOutputQuantities.getOrDefault(output.id(), 0L);
                long remaining = Math.max(0L, output.quantity() - produced);
                long crafting = uncertain ? 0 : Math.min(remaining,
                        SaturatingLongMath.multiply(output.quantity() / node.executions(), running));
                long scheduled = uncertain ? 0 : remaining - crafting;
                view.add(output.material(), 0, 0, crafting, scheduled, 0, produced, uncertain);
            }
            if (runtime != null && runtime.delegate() instanceof ParallelCraftGroup group) {
                if (!group.appendMonitorMaterials(view)) view.incomplete();
            } else if (running > 0 && !graphVanillaJobs.containsKey(node.id())) {
                // 尚未提供只读持料快照的适配器，不能将缺少的信息显示成确定的零。
                view.incomplete();
            }
        }
        return view.build();
    }

    private CraftProgressSnapshot buildProgressSnapshot(boolean terminal) {
        int total = stepsCount();
        int completed = currentStep();
        int running = (graphExecutor == null ? 0 : graphExecutor.runningCount()) + graphVanillaJobs.size();
        CraftProgressSnapshot.Result progressResult = progressResult(terminal);
        CraftProgressSnapshot.Reason progressReason = progressReason(progressResult);
        int sequence = terminal ? CraftProgressSnapshot.TERMINAL_SEQUENCE : ++progressSequence;
        var nodes = buildNodeProgress();
        var output = outputProgress();
        String taskDetail = abortReason.isEmpty()
                ? null : CraftFailureUserReason.encode(abortUserReason, abortReason);
        return new CraftProgressSnapshot(craftId, sequence, progressResult, progressReason,
                completed, total, running, taskDetail,
                nodes, output, executionClock.sample(nodes, output, terminal));
    }

    private void recordPublishedOutput(OutputPortId port, ItemStack stack) {
        if (!stack.isEmpty()) executionClock.markProgress();
        publishedOutputQuantities.merge(port, (long) stack.getCount(), SaturatingLongMath::add);
    }

    public CraftOutputProgress outputProgress() {
        if (productionAttempts.isEmpty()) {
            return CraftOutputProgress.fromGraph(graph, displayTarget(), publishedOutputQuantities);
        }
        Map<OutputPortId, Long> quantities = new HashMap<>(publishedOutputQuantities);
        productionAttempts.values().forEach(attempt -> quantities.put(attempt.targetPort, attempt.progress.produced()));
        return CraftOutputProgress.fromGraph(graph, displayTarget(), quantities);
    }

    private CraftProgressSnapshot.Result progressResult(boolean terminal) {
        if (terminal || state == State.COMPLETED || state == State.ABORTED) {
            if (state == State.COMPLETED) return CraftProgressSnapshot.Result.SUCCEEDED;
            if (terminalCause == TerminationCoordinator.Cause.CANCELLED) {
                return CraftProgressSnapshot.Result.CANCELLED;
            }
            return CraftProgressSnapshot.Result.FAILED;
        }
        if (graphScheduler != null && graphScheduler.isStopping()) {
            return CraftProgressSnapshot.Result.STOPPING;
        }
        if (waitingForInitialMaterials) return CraftProgressSnapshot.Result.WAITING;
        if (state == State.WAITING_PLAYER_TRANSFORMATION) {
            return CraftProgressSnapshot.Result.WAITING;
        }
        return CraftProgressSnapshot.Result.RUNNING;
    }

    private CraftProgressSnapshot.Reason progressReason(CraftProgressSnapshot.Result result) {
        if (result == CraftProgressSnapshot.Result.CANCELLED) {
            return CraftProgressSnapshot.Reason.PLAYER_CANCELLED;
        }
        if (terminalCause == TerminationCoordinator.Cause.OFFLINE) {
            return CraftProgressSnapshot.Reason.PLAYER_OFFLINE;
        }
        if (terminalCause == TerminationCoordinator.Cause.SERVER_STOP) {
            return CraftProgressSnapshot.Reason.SERVER_STOP;
        }
        if (terminalCause == TerminationCoordinator.Cause.INTERNAL_ERROR) {
            return CraftProgressSnapshot.Reason.INTERNAL_ERROR;
        }
        CraftProgressSnapshot.Reason detailReason = failureCode.progressReason();
        if (detailReason != CraftProgressSnapshot.Reason.NONE) return detailReason;
        if (result == CraftProgressSnapshot.Result.FAILED) {
            return CraftProgressSnapshot.Reason.UNKNOWN;
        }
        if (waitingForInitialMaterials) return CraftProgressSnapshot.Reason.WAITING_MATERIALS;
        return CraftProgressSnapshot.Reason.NONE;
    }

    private List<CraftProgressSnapshot.NodeProgress> buildNodeProgress() {
        int maximum = CraftProgressSnapshot.MAX_NODE_DETAILS;
        List<NodeId> order = graphScheduler.nodeOrder();
        if (order.size() <= maximum) {
            List<CraftProgressSnapshot.NodeProgress> result = new ArrayList<>(order.size());
            for (NodeId nodeId : order) result.add(buildGraphNodeProgress(nodeId));
            return List.copyOf(result);
        }

        List<CraftProgressSnapshot.NodeProgress> result = new ArrayList<>(maximum);
        Set<Integer> selected = new HashSet<>(maximum);
        addGraphNodeProgress(result, selected, maximum, nodeId -> {
            DagScheduler.NodeState state = graphScheduler.state(nodeId);
            CraftNodeRuntime runtime = nodeRuntimes.get(nodeId);
            return state == DagScheduler.NodeState.RUNNING
                    || state == DagScheduler.NodeState.FAILED
                    || runtime != null && runtime.isDraining()
                    || !graphFailureDetails.getOrDefault(nodeId, "").isEmpty();
        });
        addGraphNodeProgress(result, selected, maximum,
                nodeId -> graphScheduler.state(nodeId) == DagScheduler.NodeState.READY);
        addGraphNodeProgress(result, selected, maximum,
                nodeId -> graphScheduler.state(nodeId) == DagScheduler.NodeState.BLOCKED);
        addGraphNodeProgress(result, selected, maximum, nodeId -> true);
        return List.copyOf(result);
    }

    private void addGraphNodeProgress(List<CraftProgressSnapshot.NodeProgress> result,
                                      Set<Integer> selected,
                                      int maximum,
                                      Predicate<NodeId> predicate) {
        if (result.size() >= maximum) return;
        for (NodeId nodeId : graphScheduler.nodeOrder()) {
            if (result.size() >= maximum) return;
            if (!predicate.test(nodeId) || !selected.add(nodeId.value())) continue;
            result.add(buildGraphNodeProgress(nodeId));
        }
    }

    private CraftProgressSnapshot.NodeProgress buildGraphNodeProgress(NodeId nodeId) {
        CraftNode node = graphNodes.get(nodeId);
        DagScheduler.NodeState schedulerState = graphScheduler.state(nodeId);
        CraftNodeRuntime runtime = nodeRuntimes.get(nodeId);
        int totalOps = runtime != null ? runtime.totalOperations()
                : node != null ? Math.max(1, node.executions()) : 1;
        int completedOps = runtime != null ? runtime.completedOperations()
                : schedulerState == DagScheduler.NodeState.SUCCEEDED ? totalOps : 0;
        int runningOps = runtime != null ? runtime.runningOperations() : 0;
        if (schedulerState != DagScheduler.NodeState.SUCCEEDED && completedOps < totalOps) {
            int publishedCompleted = incrementalCompletedOperations(node, totalOps, publishedOutputQuantities);
            if (publishedCompleted > completedOps) {
                completedOps = publishedCompleted;
                runningOps = Math.min(runningOps, Math.max(0, totalOps - completedOps));
            }
        }
        String detail = runtime != null && runtime.failureReason() != null
                ? runtime.failureReason() : graphFailureDetails.getOrDefault(nodeId, "");
        CraftFailureCode nodeFailureCode = runtime != null
                ? runtime.failureCode()
                : graphFailureCodes.getOrDefault(nodeId, CraftFailureCode.NONE);
        var diagnostic = graphMonitorDiagnostics.get(nodeId);
        boolean diagnosticAvailable = runtime == null && diagnostic != null
                && schedulerState != DagScheduler.NodeState.SUCCEEDED && schedulerState != DagScheduler.NodeState.CANCELLED;
        boolean diagnosticReasonAvailable = diagnosticAvailable && (nodeFailureCode == CraftFailureCode.NONE
                || detail.equals(diagnostic.detail()));
        if (diagnosticAvailable && detail.isBlank()) detail = diagnostic.detail();
        PatternNodeWorker nativeWorker = patternExecution == null ? null : patternExecution.worker(nodeId);
        if (nativeWorker != null) {
            // 原生一组是一次逻辑操作；真实交付件数只进入状态详情，不冒充已完成操作。
            totalOps = 1;
            completedOps = schedulerState == DagScheduler.NodeState.SUCCEEDED ? 1 : 0;
            runningOps = schedulerState == DagScheduler.NodeState.RUNNING ? 1 : 0;
            detail = CraftFailureUserReason.encode(nativeWorker.monitorDetail(), detail);
        }
        return new CraftProgressSnapshot.NodeProgress(nodeId.value(),
                progressNodeState(schedulerState),
                node != null ? node.recipeId().toString() : "",
                node != null ? node.modTypeId() : "",
                displayOutput(node),
                completedOps, totalOps, runningOps,
                runtime != null ? runtime.machineLabel() : diagnosticAvailable ? diagnostic.machineLabel() : "",
                diagnosticReasonAvailable && diagnostic.reason() != Reason.NONE ? diagnostic.reason() : nodeFailureCode.progressReason(), detail,
                runtime != null && runtime.isDraining(),
                graphWaitingInputs(nodeId, schedulerState, runtime == null), false,
                runtime != null && runtime.delegate() != null ? runtime.delegate().monitorCycleProgress() : MachineCycleProgress.UNKNOWN);
    }

    /** 对支持单批缓冲的机器（如原版熔炉一次投入 52 个矿），按主产物已入账数量实时反映已完成操作数。 */
    public static int incrementalCompletedOperations(@Nullable CraftNode node, int totalOps,
                                              Map<OutputPortId, Long> publishedQuantities) {
        if (node == null || totalOps <= 1 || publishedQuantities == null || publishedQuantities.isEmpty()) return 0;
        for (OutputDeclaration output : node.outputs()) {
            if (output.kind() != OutputKind.PRIMARY) continue;
            long expected = output.guaranteedMinimum();
            if (expected <= 0L) expected = output.quantity();
            if (expected <= 0L) continue;
            long produced = publishedQuantities.getOrDefault(output.id(), 0L);
            if (produced <= 0L) return 0;
            if (produced >= expected) return totalOps - 1;
            if (produced <= Long.MAX_VALUE / totalOps) return (int) (produced * totalOps / expected);
            return BigInteger.valueOf(produced).multiply(BigInteger.valueOf(totalOps))
                    .divide(BigInteger.valueOf(expected)).intValueExact();
        }
        return 0;
    }

    private List<WaitingInput> graphWaitingInputs(NodeId nodeId, DagScheduler.NodeState state, boolean notStarted) {
        if (!notStarted || graphMaterials == null
                || state != DagScheduler.NodeState.BLOCKED && state != DagScheduler.NodeState.READY) return List.of();
        // 以执行时的材料请求和资产池缺口为准；不能用整张静态依赖图冒充当前等待关系。
        var missing = graphMaterials.monitorShortages(graphRequests.getOrDefault(nodeId, List.of()),
                CraftProgressSnapshot.MAX_WAITING_INPUTS + 1);
        return missing.stream().map(request -> new WaitingInput(request.material().toStack(1), request.quantity(),
                request.source() instanceof MaterialSource.ProducerOutput producer
                        ? producer.outputPort().nodeId().value() : -1)).toList();
    }

    private ItemStack displayOutput(@Nullable CraftNode node) {
        if (node == null) return ItemStack.EMPTY;
        return node.outputs().stream()
                .filter(output -> output.kind() == OutputKind.PRIMARY
                        || output.kind() == OutputKind.DYNAMIC)
                .findFirst()
                .map(output -> output.material().toStack(SaturatingLongMath.clampToInt(
                        Math.max(1L, output.quantity() / Math.max(1, node.executions())))))
                .orElseGet(() -> {
                    if (node.syntheticOutput() != null) return node.syntheticOutput().copy();
                    Recipe<?> recipe = recipeForNode(node);
                    return recipe == null || server.overworld() == null ? ItemStack.EMPTY
                            : ModRecipeHandlers.tryGetResultItem(recipe, server.overworld().registryAccess());
                });
    }

    private static CraftProgressSnapshot.NodeState progressNodeState(
            DagScheduler.NodeState state) {
        if (state == null) return CraftProgressSnapshot.NodeState.UNKNOWN;
        return switch (state) {
            case BLOCKED -> CraftProgressSnapshot.NodeState.BLOCKED;
            case READY -> CraftProgressSnapshot.NodeState.READY;
            case RUNNING -> CraftProgressSnapshot.NodeState.RUNNING;
            case SUCCEEDED -> CraftProgressSnapshot.NodeState.SUCCEEDED;
            case FAILED -> CraftProgressSnapshot.NodeState.FAILED;
            case CANCELLED -> CraftProgressSnapshot.NodeState.CANCELLED;
        };
    }

    public ExtractionLedger ledger() { return ledger; }
    public List<ItemStack> virtualInventory() { return virtualInventory; }

    /** Final outputs fully accepted by the player inventory or selected storage. */
    public List<ItemStack> deliveredFinalOutputs() {
        return StackCopies.excludingEmpty(deliveredFinalOutputs);
    }

    /** Final outputs retained in recovery or dropped because no safe sink accepted them. */
    public List<ItemStack> recoveryFinalOutputs() {
        return StackCopies.excludingEmpty(recoveryFinalOutputs);
    }

    public boolean belongsTo(UUID playerId) {
        return this.playerId.equals(playerId);
    }

    private boolean startEarthHeartTaint(ServerPlayer player, int count) {
        return startEarthHeartTaint(player, count, null);
    }

    private boolean startEarthHeartTaint(ServerPlayer player, int count, @Nullable NodeId nodeId) {
        // 旧语义要求手动把大地之心放进玩家背包再污染；没有诅咒之戒也应
        // 保留这条路径，只提示玩家，而不是直接中止整个合成。
        if (!hasEquippedCursedRing(player)) {
            CraftChatNotifier.sendWarn(player, "rsi.async.earth_heart.warn.cursed_ring_missing");
        }
        int slot = player.getInventory().getFreeSlot();
        if (slot < 0 || slot >= player.getInventory().items.size()) {
            abort("Earth Heart tainting requires an empty main-inventory slot", Component.translatable("rsi.async.earth_heart.error.empty_slot_required"));
            return false;
        }
        ItemStack heart = ItemStack.EMPTY;
        while (!taintHeartQueue.isEmpty()) {
            ItemStack queued = taintHeartQueue.remove(0);
            if (isPlainEarthHeart(queued)) {
                heart = queued.copyWithCount(1);
                break;
            }
        }
        if (heart.isEmpty()) {
            for (ItemStack vi : virtualInventory) {
                if (isPlainEarthHeart(vi)) {
                    heart = vi.split(1);
                    break;
                }
            }
        }
        if (heart.isEmpty()) {
            abort("The crafted Earth Heart was not available for tainting", Component.translatable("rsi.async.earth_heart.error.source_missing"));
            return false;
        }
        player.getInventory().items.set(slot, heart);
        player.getInventory().setChanged();
        this.taintSlot = slot;
        this.taintRemaining = Math.max(1, count);
        this.taintWaitTicks = 0;
        this.earthHeartTaintNodeId = nodeId;
        this.state = State.WAITING_PLAYER_TRANSFORMATION;
        RsiCore.LOGGER.info(ctx.format(
                "Earth Heart taint started: slot={} count={}"), slot, taintRemaining);
        // Heart is now physically in the player's slot, not virtualInventory -
        // snapshot so an abort mid-taint doesn't re-mint it into the network
        // while it also sits in the player's inventory.
        snapshotCommittedVirtual();
        CraftChatNotifier.sendInfo(player, "rsi.async.earth_heart.info.waiting");
        return true;
    }

    /**
     * 图执行器不会为纯 worker 节点做增量产物发布；污染完成的大地之心必须
     * 主动写回该节点的 ProducerOutput，否则下游节点永远等不到材料。
     */
    private void publishTaintedEarthHeart(NodeId nodeId, ItemStack tainted, ServerPlayer player) {
        productionHistory.record(tainted);
        CraftNode node = graphNodes.get(nodeId);
        if (graphMaterials == null || node == null || node.outputs().isEmpty()) {
            addToVirtualInventory(tainted);
            return;
        }
        OutputDeclaration output = node.outputs().get(0);
        ItemStack published = MaterialMatcher.alignToDeclaration(output.material(), tainted);
        try {
            graphMaterials.publishActual(
                    new MaterialSource.ProducerOutput(output.id()), output.material(), published);
            recordPublishedOutput(output.id(), published);
        } catch (RuntimeException exception) {
            RsiCore.LOGGER.warn(ctx.format(
                    "Failed to publish tainted Earth Heart for node={}; falling back to virtual inventory"),
                    nodeId, exception);
            addToVirtualInventory(tainted);
        }
        MaterialSources.invalidateFor(player);
    }

    private static boolean isPlainEarthHeart(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (!new ResourceLocation("enigmaticlegacy", "earth_heart")
                .equals(ForgeRegistries.ITEMS.getKey(stack.getItem()))) return false;
        return stack.getTag() == null || !stack.getTag().getBoolean("isTainted");
    }

    private boolean tickEarthHeartTaint(ServerPlayer player) {
        if (++taintWaitTicks > 1200) {
            abortWithoutRefund("Earth Heart tainting timed out; the heart remains in your inventory",
                    Component.translatable("rsi.async.earth_heart.error.timeout"),
                    CraftFailureCode.TIMEOUT);
            return true;
        }
        if (taintSlot < 0 || taintSlot >= player.getInventory().items.size()) {
            abortWithoutRefund("Earth Heart taint slot became invalid",
                    Component.translatable("rsi.async.earth_heart.error.slot_invalid"),
                    CraftFailureCode.RESOURCE_CONFLICT);
            return true;
        }
        ItemStack stack = player.getInventory().items.get(taintSlot);
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (!new ResourceLocation("enigmaticlegacy", "earth_heart").equals(id)) {
            abortWithoutRefund("Earth Heart was moved; it remains with the player",
                    Component.translatable("rsi.async.earth_heart.error.moved"),
                    CraftFailureCode.RESOURCE_CONFLICT);
            return true;
        }
        if (stack.getTag() == null || !stack.getTag().getBoolean("isTainted")) return false;

        ItemStack recovered = stack.split(1);
        if (stack.isEmpty()) player.getInventory().items.set(taintSlot, ItemStack.EMPTY);
        player.getInventory().setChanged();
        if (earthHeartTaintNodeId != null) {
            publishTaintedEarthHeart(earthHeartTaintNodeId, recovered, player);
        } else {
            addToVirtualInventory(recovered);
        }
        taintRemaining--;
        RsiCore.LOGGER.info(ctx.format(
                "Earth Heart tainted: remaining={} slot={} node={}"),
                taintRemaining, taintSlot, earthHeartTaintNodeId);
        taintSlot = -1;
        if (taintRemaining > 0) {
            state = State.EXECUTING;
            return !startEarthHeartTaint(player, taintRemaining, earthHeartTaintNodeId);
        }
        earthHeartTaintNodeId = null;
        state = State.EXECUTING;
        // Tainted heart is back in virtualInventory and this taint step is done -
        // settled boundary owed to the player on any later abort.
        snapshotCommittedVirtual();
        MaterialSources.invalidateFor(player);
        return false;
    }

    private static boolean hasEquippedCursedRing(ServerPlayer player) {
        try {
            for (ItemStack stack : CuriosAccess
                    .equippedStacks(player)) {
                if (new ResourceLocation("enigmaticlegacy", "cursed_ring")
                        .equals(ForgeRegistries.ITEMS.getKey(stack.getItem()))) return true;
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] Failed to inspect Curios for Cursed Ring", e);
        }
        return false;
    }

    //  vanilla batch execution

    public boolean isWaitingForVanillaBudget() {
        return waitingForVanillaBudget;
    }

    private FlatCraftExecutor.ExecutionResult executeWorkbenchNodeSlice(
            ResolutionStep step, ServerPlayer online, List<ItemStack> workingInventory,
            @Nullable CraftingCatalystState catalystState, @Nullable ResourceLocation terminalRecipe) {
        ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return FlatCraftExecutor.ExecutionResult.failure("overworld unavailable");
        }
        return FlatCraftExecutor.executeDetailed(step, online, workingInventory,
                new FlatCraftExecutor.Context(overworld, ctx, terminalRecipe, targetOutput,
                        new FlatCraftExecutor.Host() {
                            @Override
                            public void onMissing(Ingredient ingredient, ResourceLocation stepId) {
                                logMissingIngredient(ingredient, stepId);
                                logVirtualInventory("at failure for step " + stepId);
                            }

                            @Override
                            public void onCrafted(ItemStack output, long amount) {
                                productionHistory.record(output, amount);
                            }
                        }, supplementalMaterialLocks, catalystState));
    }

    // 多方块节点执行

    public static int genericBatchLimit(IBatchDelegate delegate, int remainingOperations,
                                 int configuredLimit) {
        int delegateLimit = Math.max(1,
                delegate.flatBatchOperationLimit(Math.max(1, configuredLimit)));
        return Math.min(Math.max(1, remainingOperations), delegateLimit);
    }

    /** 失败提示优先显示产物本地化名称，无法解析时才回退到配方 ID。 */
    public static Component stepFailureTarget(ResolutionStep step,
                                       ServerPlayer player) {
        ItemStack output = step.syntheticOutput();
        if ((output == null || output.isEmpty()) && step.productionTarget() != null) {
            output = displayProductionTarget(step.productionTarget());
        }
        if (output == null || output.isEmpty()) {
            Recipe<?> recipe = player.serverLevel().getRecipeManager()
                    .byKey(step.recipeId()).orElse(null);
            if (recipe != null) {
                output = ModRecipeHandlers.tryGetResultItem(
                        recipe, player.serverLevel().registryAccess());
            }
        }
        return output != null && !output.isEmpty()
                ? output.getHoverName()
                : Component.literal(step.recipeId().toString());
    }

    public List<CollectedOutput> reportedResources() {
        return List.copyOf(reportedResources);
    }

    public static int countMatchingProduction(List<ItemStack> results,
                                       @Nullable IBatchDelegate.ExpectedProduction expected) {
        if (expected == null || expected.count() <= 0) return 0;
        int count = 0;
        for (ItemStack stack : results) {
            if (stack != null && !stack.isEmpty()
                    && IBatchDelegate.matchesProducedItem(stack, expected.item())) {
                count = count > Integer.MAX_VALUE - stack.getCount()
                        ? Integer.MAX_VALUE : count + stack.getCount();
            }
        }
        return count;
    }

    public static List<ItemStack> selectCraftedPrimaryOutputs(
            List<ItemStack> results,
            @Nullable IBatchDelegate.ExpectedProduction expected,
            @Nullable ItemStack expectedOutput) {
        if (results == null || results.isEmpty()) return List.of();
        ItemStack prototype = expected != null ? expected.item() : expectedOutput;
        if (prototype == null || prototype.isEmpty()) return List.of();
        int remaining = expected == null ? Integer.MAX_VALUE : expected.count();
        if (remaining <= 0) return List.of();
        List<ItemStack> selected = new ArrayList<>();
        for (ItemStack result : results) {
            if (result != null && !result.isEmpty()
                    && IBatchDelegate.matchesProducedItem(result, prototype)) {
                int accepted = Math.min(remaining, result.getCount());
                if (accepted > 0) {
                    selected.add(result.copyWithCount(accepted));
                    remaining -= accepted;
                }
                if (remaining <= 0) break;
            }
        }
        return List.copyOf(selected);
    }

    public static boolean isPrimaryGraphPublication(
            @Nullable CraftNode node, NodeOutputAccumulator.Publication publication) {
        if (node == null || publication == null) return false;
        return node.outputs().stream().anyMatch(output -> output.id().equals(publication.port())
                && output.kind() == OutputKind.PRIMARY);
    }

    //  virtual inventory

    private void addToVirtualInventory(ItemStack stack) {
        ItemStackUtils.mergeIntoVirtualInventory(virtualInventory, stack);
    }

    /**
     * Restore {@link #virtualInventory} to the last settled baseline WITHOUT
     * flushing -used to undo a failed attempt (e.g. parallel dispatch that
     * pre-reserved from virtualInventory then failed) before retrying via a
     * different path. Safe because the baseline equals virtualInventory at every
     * step boundary, so nothing owed is dropped.
     */
    private void restoreVirtualFromCommitted() {
        virtualInventory.clear();
        for (ItemStack vi : committedVirtual) {
            if (!vi.isEmpty()) virtualInventory.add(vi.copy());
        }
    }

    /**
     * Capture the current {@link #virtualInventory} as the settled-commit
     * baseline. Call ONLY once a step's inputs are irreversibly committed and its
     * products (if any) are already in {@code virtualInventory}, and any materials
     * pulled from {@code virtualInventory} into a physical machine have already
     * been removed. On abort we roll back to this baseline and flush it.
     */
    private void snapshotCommittedVirtual() {
        int write = 0;
        for (int i = 0, n = virtualInventory.size(); i < n; i++) {
            ItemStack vi = virtualInventory.get(i);
            if (vi.isEmpty()) continue;
            if (write < committedVirtual.size()) {
                if (!ItemStack.matches(committedVirtual.get(write), vi)) {
                    committedVirtual.set(write, vi.copy());
                }
            } else {
                committedVirtual.add(vi.copy());
            }
            write++;
        }
        if (committedVirtual.size() > write) {
            committedVirtual.subList(write, committedVirtual.size()).clear();
        }
    }

    /** 终止时只交付已结算产物；离线且存储未接收的部分进入持久恢复队列。 */
    private void recoverCommittedVirtual(@Nullable ServerPlayer online) {
        virtualInventory.clear();
        ServerPlayer storageActor = online != null ? online : resolvePlayer();
        if (patternExecution != null) {
            // 这一阶段仅同原网实物来源。所有已确认父图剩余实物只回原网或原网专属托管。
            for (ItemStack owed : committedVirtual) {
                try { patternExecution.returnOwned(owed); }
                catch (RuntimeException | LinkageError failure) {
                    RsiCore.LOGGER.error("[RSI-Pattern] 父单 {} 实物移交失败，禁止重复退款: {}", craftId, owed, failure);
                }
            }
        } else {
            for (ItemStack owed : committedVirtual) recoverSettledOutput(owed, storageActor, online);
        }
        committedVirtual.clear();
    }

    private void recoverSettledOutput(ItemStack stack, @Nullable ServerPlayer storageActor,
                                      @Nullable ServerPlayer online) {
        if (stack.isEmpty()) return;
        insertIntoStorage(storageActor, stack).ifPresent(leftover -> deliverRemainder(online, leftover, false));
    }

    private void deliverRemainder(@Nullable ServerPlayer online, ItemStack leftover, boolean inventoryTried) {
        if (leftover.isEmpty()) return;
        if (FluidTokenItem.isToken(leftover)) {
            CraftFluidRecovery.retainToEndpoint(server, playerId, online, leftover, storageEndpoint);
        } else if (online != null) {
            if (!inventoryTried && online.level().hasChunkAt(online.blockPosition())) {
                ItemStack rest = insertIntoPlayerInventory(online, leftover);
                recordFinalDelivery(leftover.copyWithCount(leftover.getCount() - rest.getCount()), true);
                leftover = rest;
            }
            PlayerUtils.dropOrRetainItem(online, leftover);
        } else {
            CraftItemRecovery.get(server).retain(playerId, leftover);
        }
        recordFinalDelivery(leftover, false);
    }

    //  lifecycle

    private List<MagicResourceCost> magicCostsForPlan() {
        if (graph != null) {
            List<MagicResourceCost> graphCosts = graph.magicCosts();
            if (!graphCosts.isEmpty()) return graphCosts;
        }
        if (server.overworld() == null) return List.of();
        List<MagicResourceCost> costs = new ArrayList<>();
        RecipeManager recipes = server.overworld().getRecipeManager();
        for (CraftNode step : graphNodes.values()) {
            Recipe<?> recipe = recipes.byKey(step.recipeId()).orElse(null);
            for (MagicResourceCost cost : MagicResourceCostCatalog.costsFor(recipe)) {
                long total = cost.totalFor(step.executions());
                if (total <= 0L) continue;
                costs.add(new MagicResourceCost(cost.kind(), total));
            }
        }
        return MagicResourceCost.merge(costs);
    }

    private void attachMagicReservation(IBatchDelegate delegate) {
        if (delegate instanceof AbstractBatchDelegate abstractDelegate) {
            abstractDelegate.setMagicResourceTaskReservation(magicResourceTaskReservation);
        } else if (delegate instanceof ParallelCraftGroup group) {
            group.setMagicResourceTaskReservation(magicResourceTaskReservation);
        }
    }

    private void closeMagicReservation() {
        if (magicResourceTaskReservation == null) return;
        magicResourceTaskReservation.close();
        magicResourceTaskReservation = null;
    }

    private boolean finish(ServerPlayer online) {
        if (!dispatchAllowed.getAsBoolean()) return false;
        if (patternExecution != null && !patternExecution.authorized(online)) {
            abort("原生样板产物交付授权失效", Component.translatable("rsi.async.abort.material_transfer_unknown"));
            return true;
        }
        if (!finalSettlementPrepared) {
            for (ItemStack stack : graphMaterials.drainAvailableProducerAssets()) {
                addToVirtualInventory(stack);
            }
        }
        if (!finalSettlementPrepared && !commitLedger(ledger, online)) {
            RsiCore.LOGGER.warn(ctx.format("Commit failed for player {} after {} steps"),
                    online.getName().getString(), stepsCount());
            abort("Final commit failed",
                    Component.translatable("rsi.async.abort.final_commit_failed"),
                    CraftFailureCode.MATERIAL_EXTRACTION_FAILED);
            return true;
        }
        finalSettlementPrepared = true;

        int stackBudget = finalSettlementStacksPerTick();
        while (finalSettlementCursor < virtualInventory.size() && stackBudget-- > 0
                && dispatchAllowed.getAsBoolean()) {
            ItemStack vi = virtualInventory.get(finalSettlementCursor++);
            if (!vi.isEmpty()) {
                if (patternExecution != null && !patternExecution.authorized(online)) {
                    finalSettlementCursor--;
                    abort("原生样板产物交付授权失效", Component.translatable("rsi.async.abort.material_transfer_unknown"));
                    return true;
                }
                boolean fluid = FluidTokenItem.isToken(vi);
                boolean playerFirst = !fluid && (storageEndpoint == null
                        || outputDestination == OutputDestination.PLAYER_INVENTORY
                        && (matchesFinalTarget(vi)
                        || (targetOutput != null && !targetOutput.isEmpty() && vi.is(targetOutput.getItem()))));
                ItemStack candidate = playerFirst ? insertIntoPlayerInventory(online, vi) : vi;
                recordFinalDelivery(vi.copyWithCount(vi.getCount() - candidate.getCount()), true);
                var receipt = insertIntoStorage(online, candidate);
                int slot = finalSettlementCursor - 1;
                if (receipt.isEmpty()) {
                    // 已交给对账账本；终止时只回收尚未尝试交付的其他产物。
                    virtualInventory.set(slot, ItemStack.EMPTY);
                    abort("合成产物入库结果不明", Component.translatable("rsi.async.abort.material_transfer_unknown"));
                    return true;
                }
                ItemStack remainder = receipt.orElseThrow();
                if (fluid && storageEndpoint != null && !remainder.isEmpty()) {
                    virtualInventory.set(slot, remainder);
                    finalSettlementCursor--;
                    return false;
                }
                virtualInventory.set(slot, ItemStack.EMPTY);
                if (patternExecution != null && !remainder.isEmpty()) {
                    // 已知拒收的原始实物只进入专属托管，不能冒充已交付或退给个人。
                    patternExecution.escrowOwned(remainder);
                    recordFinalDelivery(remainder, false);
                    abort("原网未接收完整样板产物，余物已托管",
                            Component.translatable("rsi.async.abort.material_transfer_unknown"));
                    return true;
                }
                deliverRemainder(online, remainder, playerFirst);
            }
        }

        if (finalSettlementCursor < virtualInventory.size()) {
            maybeSendProgress(online, false);
            return false;
        }

        state = State.COMPLETED;
        Diagnostics.record(Diagnostics.Category.CHAIN_STATE, "->OMPLETED steps=" + stepsCount());
        RsiCore.LOGGER.info(ctx.format("COMPLETED for player {}: {} steps"),
                online.getName().getString(), stepsCount());
        if (!immediateWorkbenchPrefix) {
            ItemStack completedOutput = displayTarget();
            CraftChatNotifier.sendSuccess(online, craftCompletedMessage(
                    completedOutput, totalExecutionsForNotification()));
        }
        sendTerminalProgress(online);
        closeMagicReservation();
        fireOnDone();
        if (publishSuccessEvent) {
            try {
                MinecraftForge.EVENT_BUS.post(
                        new RecursiveCraftSucceededEvent(online, craftId, productionHistory.snapshot()));
            } catch (RuntimeException exception) {
                RsiCore.LOGGER.error(ctx.format("Recursive craft success listener failed"), exception);
            }
        }
        return true;
    }

    private static int finalSettlementStacksPerTick() {
        try {
            return Math.max(1, RSIntegrationConfig.CRAFTING_SETTLEMENT_STACKS_PER_TICK.get());
        } catch (Exception ignored) {
            return RSIntegrationConfig.DEFAULT_CRAFTING_SETTLEMENT_STACKS_PER_TICK;
        }
    }

    private boolean matchesFinalTarget(ItemStack stack) {
        return matchesFinalTarget(stack, graph, targetOutput);
    }

    public static boolean matchesFinalTarget(ItemStack stack, @Nullable CraftPlanGraph graph,
                                      @Nullable ItemStack targetOutput) {
        if (stack.isEmpty()) return false;
        if (graph != null) {
            return matchesGraphFinalOutput(graph, stack);
        }
        if (targetOutput == null || targetOutput.isEmpty()) return false;
        return IngredientMatcher.matchesProducedOutput(targetOutput, stack);
    }

    public static boolean matchesGraphFinalOutput(CraftPlanGraph graph, ItemStack stack) {
        if (graph == null || stack == null || stack.isEmpty()) return false;
        return graph.rootDemands().stream()
                .flatMap(root -> root.allocations().stream())
                .filter(allocation -> allocation.source() instanceof MaterialSource.ProducerOutput)
                .anyMatch(allocation -> MaterialMatcher.matchesOutputDeclaration(
                        allocation.material(), stack));
    }

    private ItemStack insertIntoPlayerInventory(ServerPlayer player, ItemStack stack) {
        return PlayerUtils.insertIntoPlayerInventory(player, stack);
    }

    /**
     * Backend-neutral storage helpers. All execution paths use the resolved
     * endpoint and its session operations.
     */
    private boolean commitLedger(ExtractionLedger target, @Nullable ServerPlayer player) {
        if (player == null) return false;
        if (storageEndpoint != null) target.setStorageEndpoint(storageEndpoint);
        return target.commitToEndpoint(storageEndpoint, player);
    }

    private void refundCommitted(ExtractionLedger target, @Nullable ServerPlayer player) {
        if (storageEndpoint != null) target.setStorageEndpoint(storageEndpoint);
        target.refundCommittedToEndpoint(storageEndpoint, player);
    }

    private ItemStack reserveExact(ExtractionLedger target, ItemStack template,
                                   int amount, ServerPlayer player) {
        if (storageEndpoint != null) {
            return target.reserveExactAcrossNetworkAndInventory(template, amount, storageEndpoint, player);
        }
        return target.reserveExactAcrossNetworkAndInventory(
                template, amount, storageEndpoint, player);
    }

    private Optional<ItemStack> insertIntoStorage(@Nullable ServerPlayer player, ItemStack stack) {
        var receipt = patternExecution == null
                ? SettledOutputDelivery.store(server, craftId, playerId, storageEndpoint, player, stack)
                : patternExecution.store(player, stack);
        receipt.ifPresent(rest -> recordFinalDelivery(stack.copyWithCount(stack.getCount() - rest.getCount()), true));
        return receipt;
    }

    private void fireOnDone() {
        try {
            releaseMaterialAccount();
        } finally {
            try { if (patternExecution != null) patternExecution.parentSettled(); }
            finally { terminalListeners.fireOnce(); }
        }
    }

    /** Register an additive completion listener. Late listeners are queued on the server tick. */
    public void onDone(@Nullable Runnable callback) {
        terminalListeners.add(callback);
    }

    private int totalExecutionsForNotification() {
        long total = 0;
        for (var step : graphNodes.values()) {
            total += Math.max(1, step.executions());
            if (total >= Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) total;
    }

    /** Abort after a physical machine consumed inputs but its output escaped.
     * Refunding here would duplicate the escaped result. */
    private void abortWithoutRefund(String reason, Component userReason) {
        abortWithoutRefund(reason, userReason, CraftFailureCode.UNKNOWN);
    }

    private void abortWithoutRefund(String reason, Component userReason,
                                    CraftFailureCode code) {
        failureCode = code == null ? CraftFailureCode.UNKNOWN : code;
        terminate(reason, userReason, TerminationService.Policy.NO_REFUND,
                TerminationCoordinator.Cause.FAILURE);
    }

    /**
     * Aborts and refunds. {@code reason} is the log line (English is fine);
     * {@code userReason} is shown to the player and must be a translatable
     * Component — the server cannot resolve translations, so a pre-rendered or
     * literal English string would reach the client untranslated.
     */
    public void abort(String reason, Component userReason) {
        abort(reason, userReason, CraftFailureCode.UNKNOWN);
    }

    public void abort(String reason, Component userReason, CraftFailureCode code) {
        failureCode = code == null ? CraftFailureCode.UNKNOWN : code;
        terminate(reason, userReason, TerminationService.Policy.REFUND_AND_DELIVER,
                TerminationCoordinator.Cause.FAILURE);
    }

    /** @param userReason player-facing text; must be translatable, not literal English. */
    public void cancel(String reason, Component userReason) {
        terminate(reason, userReason, TerminationService.Policy.REFUND_AND_DELIVER,
                TerminationCoordinator.Cause.CANCELLED);
    }

    /**
     * Player is already offline: refund silently. {@code userReason} is unused
     * under {@link SettlementPolicy#SILENT_REFUND} (no chat is sent), so a
     * literal log string is safe here.
     */
    public void abortOffline(String reason) {
        terminate(reason, Component.literal(reason), TerminationService.Policy.SILENT_REFUND,
                TerminationCoordinator.Cause.OFFLINE);
    }

    public void abortForServerStop() {
        if (isDone()) return;
        if (graphExecutor != null) {
            BooleanSupplier previousAllowance = dispatchAllowed;
            try {
                dispatchAllowed = () -> true;
                graphExecutor.quiesceOnce();
            } catch (RuntimeException exception) {
                RsiCore.LOGGER.error(ctx.format("Server-stop quiesce failed"), exception);
            } finally {
                dispatchAllowed = previousAllowance;
            }
        }
        terminate("Server stopping", Component.literal("Server stopping"),
                TerminationService.Policy.SILENT_REFUND, TerminationCoordinator.Cause.SERVER_STOP);
    }

    private void abortSilently(String reason) {
        abortOffline(reason);
    }

    @Nullable
    private static CancelReason cancellationReason(
            TerminationCoordinator.Cause cause
    ) {
        return switch (cause) {
            case CANCELLED -> CancelReason.PLAYER_REQUEST;
            case SERVER_STOP -> CancelReason.SERVER_STOP;
            case OFFLINE -> CancelReason.UNKNOWN;
            case FAILURE, INTERNAL_ERROR -> null;
        };
    }

    /** 统一终止流程（幂等），按策略决定退款、产物回收和玩家通知。 */
    private void terminate(String reason, Component userReason, TerminationService.Policy policy,
                           TerminationCoordinator.Cause cause) {
        if (state == State.ABORTED || state == State.COMPLETED) return;

        ServerPlayer online = policy.silent() ? null : resolvePlayer();
        RsiCore.LOGGER.warn(ctx.format("Aborting chain (state={}, policy={}) for {}: {}"),
                state, policy, online != null ? online.getName().getString() : playerId, reason);
        Diagnostics.record(Diagnostics.Category.CHAIN_STATE,
                "->BORTED policy=" + policy + " reason=" + reason + " atStep=" + currentStep() + "/" + stepsCount());
        state = State.ABORTED;
        supplementalSearches.values().forEach(search -> search.cancel.run());
        supplementalSearches.clear();
        terminalCause = cause;
        abortReason = reason;
        abortUserReason = (cause == TerminationCoordinator.Cause.FAILURE
                || cause == TerminationCoordinator.Cause.INTERNAL_ERROR)
                && userReason != null
                && !isGenericNodeFailureWrapper(userReason)
                && CraftFailureUserReason.extract(reason).userReason() == null
                ? userReason : null;

        if (graphExecutor != null) {
            // 暂停前已收取的产物必须先入账，不能按尚在机器里的投入退款。
            try {
                graphExecutor.settleObservedOnStop();
            } catch (RuntimeException exception) {
                RsiCore.LOGGER.error(ctx.format("Failed to settle paused graph results"), exception);
            }
        }

        terminationReport = terminationService.terminate(craftId, cause, reason, policy,
                new TerminationService.Actions() {
                    @Override public void classify(TerminationService.Session session) {
                        for (CraftNodeRuntime runtime : nodeRuntimes.values()) {
                            runtime.classifyTermination(session.coordinator());
                        }
                    }
                    @Override public void cleanupGraph() { cleanupGraphNodes(online, reason); }
                    @Override public void recoverGraphSurplus() {
                        for (ItemStack stack : graphMaterials.drainAvailableProducerAssets()) {
                            addToVirtualInventory(stack);
                        }
                        snapshotCommittedVirtual();
                    }
                    @Override public void refundLedger() {
                        refundOrRollbackLedger(online, true);
                    }
                    @Override public void deliverSettledAssets() { recoverCommittedVirtual(online); }
                    @Override public void closeLedger() { ledger.close(); }
                    @Override public void notifyOwner() {
                        // 执行失败由紧随其后的终态快照触发客户端统一失败通知（含目标、人话原因与查看详情链接），避免聊天栏双发。
                        if (online != null && cause == TerminationCoordinator.Cause.CANCELLED) {
                            CraftChatNotifier.sendWarn(online, "rsi.async.cancelled");
                        }
                    }
                });
        if (!terminationReport.clean()) {
            RsiCore.LOGGER.error(ctx.format(
                    "Termination audit incomplete: cause={} unknown={} failedSteps={} steps={}"),
                    terminationReport.cause(), terminationReport.unknownOperations(),
                    terminationReport.failedSteps(), terminationReport.steps());
        } else {
            RsiCore.LOGGER.info(ctx.format(
                    "Termination audit complete: cause={} preStart={} inFlight={} settled={}"),
                    terminationReport.cause(), terminationReport.preStartOperations(),
                    terminationReport.inFlightOperations(), terminationReport.settledOperations());
        }
        if (online != null) sendTerminalProgress(online);
        closeMagicReservation();
        fireOnDone();
    }

    private static boolean isGenericNodeFailureWrapper(@Nullable Component userReason) {
        return userReason != null
                && userReason.getContents() instanceof TranslatableContents translated
                && "rsi.async.abort.graph_node_failed".equals(translated.getKey());
    }

    /** Stop graph executor and clean up every running node runtime. */
    private void cleanupGraphNodes(@Nullable ServerPlayer player, String reason) {
        if (graphExecutor != null) {
            graphExecutor.stopScheduling();
        }
        if (patternExecution != null) patternExecution.stop();
        for (GraphVanillaJob job : List.copyOf(graphVanillaJobs.values())) {
            RsiCore.LOGGER.debug(ctx.format(
                    "Recovering interrupted graph vanilla node {} after {}"),
                    job.nodeId, reason);
            recoverGraphVanillaJob(job);
        }
        for (CraftNodeRuntime runtime : List.copyOf(nodeRuntimes.values())) {
            if (runtime.failureReason() != null && !runtime.failureReason().isEmpty()) {
                graphFailureDetails.put(runtime.nodeId(), runtime.failureReason());
                graphFailureCodes.put(runtime.nodeId(), runtime.failureCode());
            }
            try {
                runtime.stopDispatch();
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error stopping graph node {}"), runtime.describe(), e);
            }
            try {
                for (ItemStack s : runtime.drainSettledResults()) addToVirtualInventory(s);
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error recovering settled results from graph node {}"),
                        runtime.describe(), e);
            }
            try {
                for (ItemStack s : runtime.drainQueuedMaterials()) addToVirtualInventory(s);
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error recovering queued materials from graph node {}"),
                        runtime.describe(), e);
            }
            try {
                ExtractionLedger nodeLedger = runtime.nodeLedger();
                if (nodeLedger != null && nodeLedger.isCommitted()) {
                    runtime.refundQueuedBulkMaterials(player);
                    for (ExtractionLedger.ReservationToken token : runtime.queuedReservationTokens()) {
                        try {
                            nodeLedger.refundCommittedToEndpoint(token, storageEndpoint, player);
                        } catch (Exception e) {
                            RsiCore.LOGGER.error(ctx.format(
                                    "Error refunding queued reservation for graph node {}"), runtime.describe(), e);
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error reading queued reservations for graph node {}"),
                        runtime.describe(), e);
            }
            try {
                List<ItemStack> queuedProducer = runtime.drainQueuedProducerMaterials();
                NodeAdmissionCoordinator.Admission admission = runtime.admission();
                if (graphMaterials != null && admission != null && !queuedProducer.isEmpty()) {
                    graphMaterials.refundCommittedProducerFragments(
                            admission.materialToken(), queuedProducer);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error refunding producer materials for graph node {}"),
                        runtime.describe(), e);
            }
            try {
                for (ItemStack s : runtime.disarmCapture()) {
                    recoverSettledOutput(s, player != null ? player : resolvePlayer(), player);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error recovering captured output from graph node {}"),
                        runtime.describe(), e);
            }
            CancelReason cancel = terminalCause == null ? null : cancellationReason(terminalCause);
            if (cancel != null && runtime.hasDelegate()) {
                try {
                    runtime.delegate().prepareCancellation(player, cancel);
                } catch (RuntimeException | LinkageError e) {
                    RsiCore.LOGGER.error(ctx.format("通知图节点取消失败：{}"), runtime.describe(), e);
                }
            }
            try {
                runtime.cleanupFailure(reason);
            } catch (Exception e) {
                RsiCore.LOGGER.error(ctx.format("Error in graph node delegate cleanup {}"),
                        runtime.describe(), e);
            } finally {
                // The delegate has removed the remaining input from a loaded machine,
                // so this in-flight reservation is now safe to refund. Without this
                // handshake, slot-based machines could clear their input while both
                // the node ledger and graph broker still treated it as consumed.
                if (CraftNodeRuntime.shouldRefundInFlightMaterials(
                        runtime.operationTerminalClass(),
                        runtime.physicalFailureCleanupCompleted())
                        || runtime.operationTerminalClass() == OperationExecutionKernel.TerminalClass.IN_FLIGHT
                        && runtime.failureRecoveredInputs() != null) {
                    try {
                        ExtractionLedger cleanupLedger = runtime.nodeLedger();
                        if (cleanupLedger != null && cleanupLedger.isCommitted()) {
                            if (runtime.failureRecoveredInputs() != null) {
                                cleanupLedger.retainCommittedRefunds(
                                        runtime.failureRecoveredInputs());
                            }
                            refundCommitted(cleanupLedger, player);
                        }
                    } catch (Exception e) {
                        RsiCore.LOGGER.error(ctx.format(
                                "Error refunding physically recovered inputs for graph node {}"),
                                runtime.describe(), e);
                    }
                    try {
                        if (graphAdmissions != null && runtime.admission() != null) {
                            if (runtime.failureRecoveredProducerInputs() != null) {
                                graphAdmissions.refundRecoveredMaterial(runtime.admission(),
                                        runtime.failureRecoveredProducerInputs());
                            } else {
                                graphAdmissions.refundCommittedMaterial(runtime.admission());
                            }
                        }
                    } catch (Exception e) {
                        RsiCore.LOGGER.error(ctx.format(
                                "Error releasing recovered graph materials for node {}"),
                                runtime.describe(), e);
                    }
                }
                // Generic recipes have no physical machine that could have
                // accepted the inputs. If their start callback rejects after
                // the node ledger was committed, return those exact stacks;
                // machine-backed delegates are intentionally left to their
                // operation terminal state and cleanup hooks.
                if (runtime.delegate() instanceof GenericBatchDelegate
                        && runtime.failureReason() != null
                        && runtime.nodeLedger() != null
                        && runtime.nodeLedger().isCommitted()) {
                    try {
                        refundCommitted(runtime.nodeLedger(), player);
                        RsiCore.LOGGER.debug(ctx.format(
                                "Refunded committed materials for failed virtual recipe node {}"),
                                runtime.describe());
                    } catch (Exception e) {
                        RsiCore.LOGGER.error(ctx.format(
                                "Error refunding failed virtual recipe node {}"),
                                runtime.describe(), e);
                    }
                }
                try {
                    ExtractionLedger cleanupLedger = runtime.nodeLedger();
                    if (cleanupLedger != null) cleanupLedger.close();
                } catch (Exception e) {
                    RsiCore.LOGGER.error(ctx.format("Error closing ledger for graph node {}"),
                            runtime.describe(), e);
                }
                try {
                    closeGraphRuntimeResources(runtime);
                } catch (Exception e) {
                    RsiCore.LOGGER.error(ctx.format("Error releasing resources for graph node {}"),
                            runtime.describe(), e);
                }
            }
        }
        nodeRuntimes.clear();
    }

    private void closeGraphRuntimeResources(CraftNodeRuntime runtime) {
        if (graphAdmissions == null || !runtime.markResourcesClosed()) return;
        NodeAdmissionCoordinator.Admission admission = runtime.admission();
        if (admission == null) return;
        MaterialBroker.ReservationState state = graphMaterials != null
                ? graphMaterials.state(admission.materialToken()) : null;
        if (state == MaterialBroker.ReservationState.RESERVED) {
            graphAdmissions.releaseMaterial(admission);
        } else if (state == MaterialBroker.ReservationState.COMMITTED) {
            OperationExecutionKernel.TerminalClass terminalClass = runtime.operationTerminalClass();
            if (terminalClass == OperationExecutionKernel.TerminalClass.PRE_START) {
                graphAdmissions.refundCommittedMaterial(admission);
            } else {
                // IN_FLIGHT inputs may already be inside a machine. SETTLED inputs
                // are also final. Neither state permits an optimistic broker refund.
            }
        }
    }

    private void maybeSendProgress(ServerPlayer online, boolean terminal) {
        if (immediateWorkbenchPrefix) return;
        if (terminal) {
            sendTerminalProgress(online);
            return;
        }
        progressTickCounter++;
        if (progressTickCounter % 20 != 0) return;
        long start = System.nanoTime();
        try {
            sendProgressSnapshot(online, buildProgressSnapshot(false));
        } finally {
            logSlowExecutionPhase("periodic_progress", start);
        }
    }

    private void logSlowExecutionPhase(String phase, long start) {
        long elapsed = System.nanoTime() - start;
        if (elapsed < SLOW_EXECUTION_PHASE_NANOS || !SLOW_EXECUTION_LOGS.allow(craftId + ":" + phase)) return;
        RsiCore.LOGGER.warn("[RSI-ExecutionSlow] craft={} tick={} phase={} elapsedMs={} nodes={}",
                craftId, server.getTickCount(), phase, elapsed / 1_000_000L, stepsCount());
    }

    private void sendTerminalProgress(ServerPlayer online) {
        if (immediateWorkbenchPrefix) return;
        sendProgressSnapshot(online, buildProgressSnapshot(true));
    }

    private void sendProgressSnapshot(ServerPlayer online, CraftProgressSnapshot snapshot) {
        progressPublisher.publish(online, snapshot, progressTickCounter);
    }

    private void sendStartedPacket(ServerPlayer online) {
        int total = stepsCount();
        NetworkHandler.CHANNEL.sendTo(
                new CraftStartedPacket(craftId, total, true, displayTarget(), outputProgress(),
                        confirmedPreviewRequestId, monitorStorageReference()),
                online.connection.connection,
                NetworkDirection.PLAY_TO_CLIENT);
    }

    private void refundOrRollbackLedger(@Nullable ServerPlayer player,
                                        boolean refundCommittedInputs) {
        try {
            if (ledger.isCommitted()) {
                if (refundCommittedInputs) {
                    refundCommitted(ledger, player);
                } else {
                    ledger.settleAllCommitted();
                    RsiCore.LOGGER.warn(ctx.format(
                            "Committed inputs were not physically recovered; suppressing abort refund"));
                }
            } else {
                ledger.rollback(player);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.error(ctx.format("Failed to refund or roll back ledger"), e);
        }
    }

    //  delegate factory

    private IBatchDelegate createStepDelegate(ResolutionStep step,
                                               @Nullable ModType machineType, boolean useInference) {
        if (machineType == null || machineType == step.modType()) {
            return bindMaterials(useInference
                    ? BatchDelegateRegistry.createInferDelegate(step.modType()) : createDelegate(step.modType()));
        }
        // Compatible binding aliases describe the recipe using one type and the
        // physical worker using another. Inference is a recipe-type feature and
        // no current alias supports it, so the concrete machine delegate wins.
        return bindMaterials(createDelegate(machineType));
    }

    private IBatchDelegate bindMaterials(IBatchDelegate delegate) {
        if (delegate instanceof AbstractBatchDelegate machine) machine.setMaterialAccess(materialAccess);
        return delegate;
    }

    private static IBatchDelegate createDelegate(ModType type) {
        // 1. Check version-specific delegate registry first
        Class<? extends IBatchDelegate> versioned = ModVersionDelegateRegistry.resolve(type);
        if (versioned != null) {
            try {
                return versioned.getDeclaredConstructor().newInstance();
            } catch (Exception e) {
                RsiCore.LOGGER.error(
                        "[RSI] Failed to instantiate versioned delegate {}",
                        versioned.getName(), e);
            }
        }
        // 2. Fall back to default delegate
        return BatchDelegateRegistry.createDelegate(type);
    }

    //  safe item give

    private void recordFinalDelivery(ItemStack stack, boolean delivered) {
        if (stack == null || stack.isEmpty()) return;
        ItemStackUtils.mergeIntoVirtualInventory(
                delivered ? deliveredFinalOutputs : recoveryFinalOutputs,
                stack
        );
    }

    //  debug helpers

    /** Rendered name — log use only. See {@link #nameIngredientSafe} for player-facing text. */
    private static String describeIngredientSafe(Ingredient ing) {
        return nameIngredientSafe(ing).getString();
    }

    /**
     * Unresolved item name for player-facing messages. Must stay a Component:
     * this runs server-side, where item translation keys cannot be resolved.
     */
    private static Component nameIngredientSafe(Ingredient ing) {
        return describeIngredient(ing);
    }

    private void logMissingIngredient(Ingredient ing, ResourceLocation stepId) {
        StringBuilder sb = new StringBuilder(ctx.format("Missing ingredient for step "));
        sb.append(stepId).append(" -options: ");
        for (ItemStack stack : ing.getItems()) {
            if (!stack.isEmpty()) {
                ResourceLocation rl =
                        BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (rl != null) sb.append(rl).append(" ");
            }
        }
        RsiCore.LOGGER.debug(sb.toString());
    }

    private void logVirtualInventory(String context) {
        if (!RsiCore.LOGGER.isDebugEnabled()) return;
        StringBuilder sb = new StringBuilder(ctx.format("VirtualInventory "));
        sb.append(context).append(" (size=").append(virtualInventory.size()).append("):");
        for (ItemStack vi : virtualInventory) {
            if (vi.isEmpty()) continue;
            ResourceLocation rl =
                    BuiltInRegistries.ITEM.getKey(vi.getItem());
            sb.append(" [").append(rl).append(" x").append(vi.getCount());
            if (vi.hasTag()) sb.append(" +nbt");
            sb.append("]");
        }
        RsiCore.LOGGER.debug(sb.toString());
    }

}
