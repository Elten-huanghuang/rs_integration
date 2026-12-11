package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.execution.CraftObservation;
import com.huanghuang.rsintegration.api.execution.ExecutionClaim;
import com.huanghuang.rsintegration.api.execution.ExecutionPlan;
import com.huanghuang.rsintegration.api.execution.ExecutionResult;
import com.huanghuang.rsintegration.api.execution.ExecutionStartStatus;
import com.huanghuang.rsintegration.api.execution.FailureReason;
import com.huanghuang.rsintegration.api.execution.MaterialDisposition;
import com.huanghuang.rsintegration.api.execution.MaterialOutcome;
import com.huanghuang.rsintegration.api.execution.OperationCleanupResult;
import com.huanghuang.rsintegration.api.execution.OperationCollection;
import com.huanghuang.rsintegration.api.execution.OperationContext;
import com.huanghuang.rsintegration.api.execution.OperationSnapshot;
import com.huanghuang.rsintegration.api.execution.RecipeExecutionIntegration;
import com.huanghuang.rsintegration.api.execution.ReservedMaterial;
import com.huanghuang.rsintegration.api.execution.ReservedMaterialView;
import com.huanghuang.rsintegration.api.execution.RunningOperation;
import com.huanghuang.rsintegration.api.machine.MachineClaim;
import com.huanghuang.rsintegration.api.machine.MachineContext;
import com.huanghuang.rsintegration.api.machine.MachineDescriptor;
import com.huanghuang.rsintegration.api.machine.MachineDescriptorResult;
import com.huanghuang.rsintegration.api.machine.MachineIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeClaim;
import com.huanghuang.rsintegration.api.recipe.RecipeExecutionKind;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 服务端主线程上的公共自定义操作恢复驱动。
 *
 * <p>恢复只使用 journal 中的身份、计划、材料和快照；配方、机器和执行器
 * 每次都会重新 claim，绝不反序列化旧世界对象。</p>
 */
public final class ExternalOperationRecoveryService {
    private static final Logger LOGGER = LogManager.getLogger("RS Integration");
    private static final int MAX_DRIVERS = 8;
    private static final Map<MinecraftServer, Runtime> RUNTIMES = new ConcurrentHashMap<>();

    private ExternalOperationRecoveryService() {}

    public static void serverStarted(MinecraftServer server) {
        Runtime runtime = new Runtime(server);
        RUNTIMES.put(server, runtime);
        runtime.enqueueRecoverable();
    }

    public static void serverStopping(MinecraftServer server) {
        Runtime runtime = RUNTIMES.remove(server);
        if (runtime != null) runtime.clear();
    }

    public static void tick(MinecraftServer server) {
        Runtime runtime = RUNTIMES.get(server);
        if (runtime != null) runtime.tick();
    }

    private static final class Runtime {
        private final MinecraftServer server;
        private final ExternalOperationJournal journal;
        private final Deque<UUID> pending = new ArrayDeque<>();
        private final Set<UUID> queued = new HashSet<>();
        private final Map<UUID, Driver> drivers = new LinkedHashMap<>();

        private Runtime(MinecraftServer server) {
            this.server = server;
            journal = ExternalOperationJournal.get(server);
        }

        private void enqueueRecoverable() {
            for (ExternalOperationJournal.Entry entry : journal.recoverableEntries()) {
                enqueue(entry.operationId());
            }
        }

        private void enqueue(UUID operationId) {
            if (operationId == null || !queued.add(operationId)) return;
            pending.addLast(operationId);
        }

        private void tick() {
            if (!drivers.isEmpty()) {
                List<Driver> snapshot = List.copyOf(drivers.values());
                for (int i = 0, n = snapshot.size(); i < n; i++) snapshot.get(i).tick(server, this);
            }
            if (drivers.size() >= MAX_DRIVERS) return;
            UUID operationId = pending.pollFirst();
            if (operationId == null) return;
            queued.remove(operationId);
            ExternalOperationJournal.Entry entry = journal.find(operationId);
            if (entry == null || !entry.recoverable()) return;
            if (entry.state() == ExternalOperationJournal.State.ACTIVE && drivers.containsKey(operationId)) {
                enqueue(operationId);
                return;
            }
            recoverOne(server, entry);
        }

        private void recoverOne(MinecraftServer server, ExternalOperationJournal.Entry entry) {
            RecoveryContext context = resolve(server, entry);
            if (context == null) return;
            try {
                ExecutionResult result;
                if (entry.state() == ExternalOperationJournal.State.PRE_START) {
                    result = context.execution.start(context.operationContext(), entry.plan());
                } else {
                    if (entry.snapshot() == null) {
                        markUncertain(entry, "active operation has no snapshot");
                        return;
                    }
                    result = context.execution.resume(context.operationContext(), entry.plan(), entry.snapshot());
                }
                if (result.status() == ExecutionStartStatus.RETRY) {
                    journal.put(entry.withAttempt(entry.attempt() + 1, context.level().getGameTime()));
                    enqueue(entry.operationId());
                    return;
                }
                if (result.status() != ExecutionStartStatus.STARTED || result.operation() == null) {
                    markUncertain(entry, describe(result.diagnostics()));
                    return;
                }
                Driver driver = new Driver(entry, entry.plan(), context.materials(), result.operation());
                drivers.put(entry.operationId(), driver);
                driver.persistActive(journal, context.level(), "");
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.warn("[RSI-API] failed to resume custom operation {}", entry.operationId(), failure);
                markUncertain(entry, "resume exception: " + failure.getClass().getName());
            }
        }

        @Nullable
        private RecoveryContext resolve(MinecraftServer server, ExternalOperationJournal.Entry entry) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.ownerId());
            if (player == null || player.hasDisconnected()) return requeue(entry);
            ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, entry.dimension()));
            if (level == null || !level.hasChunkAt(entry.machinePos())) return requeue(entry);
            BlockEntity blockEntity = level.getBlockEntity(entry.machinePos());
            if (blockEntity == null || blockEntity.isRemoved()) return markUncertain(entry, "machine block entity is missing");
            RSIIntegrationApi api = RSIIntegrationApi.get().orElse(null);
            if (api == null) return requeue(entry);
            Recipe<?> liveRecipe = level.getRecipeManager().byKey(entry.recipeId()).orElse(null);
            if (liveRecipe == null) return markUncertain(entry, "recipe is missing");
            RecipeClaim recipeClaim = api.recipes().claim(liveRecipe);
            RecipeIntegration<?> recipeIntegration = recipeClaim.winner();
            if (recipeIntegration == null || !entry.recipeIntegrationId().equals(recipeIntegration.id())
                    || recipeIntegration.executionKind() != RecipeExecutionKind.CUSTOM) {
                return markUncertain(entry, "recipe integration claim changed");
            }
            ExternalRecipeProjection.Result projection = ExternalRecipeProjection.inspect(
                    recipeIntegration, liveRecipe, level.registryAccess());
            if (!projection.available()) return markUncertain(entry, "recipe projection is unavailable");
            RecipeView view = projection.view();
            if (!view.definitionFingerprint().equals(entry.recipeFingerprint())) {
                return markUncertain(entry, "recipe fingerprint changed");
            }
            MachineClaim machineClaim = api.machines().claim(blockEntity);
            MachineIntegration machine = machineClaim.winner();
            if (machine == null || !entry.machineIntegrationId().equals(machine.id())) {
                return markUncertain(entry, "machine integration claim changed");
            }
            MachineContext machineContext = new MachineContext(machine.id(), level, entry.machinePos(), player);
            MachineDescriptorResult descriptorResult;
            try {
                descriptorResult = machine.describe(machineContext, blockEntity);
            } catch (RuntimeException | LinkageError failure) {
                return markUncertain(entry, "machine descriptor exception: " + failure.getClass().getName());
            }
            MachineDescriptor descriptor = descriptorResult.descriptor();
            if (descriptor == null || !descriptor.acceptedProcesses().contains(view.processId())
                    || descriptor.descriptorRevision() != entry.descriptorRevision()
                    || !descriptor.descriptorFingerprint().equals(entry.descriptorFingerprint())
                    || !descriptor.machineId().equals(entry.plan().machineId())) {
                return markUncertain(entry, "machine descriptor changed");
            }
            ExecutionClaim executionClaim = api.executions().claim(view, machineContext);
            RecipeExecutionIntegration execution = executionClaim.winner();
            if (execution == null || !entry.executionIntegrationId().equals(execution.id())) {
                return markUncertain(entry, "execution integration claim changed");
            }
            ReservedMaterialView materials = ExternalIntegrationBatchDelegate.reservedMaterialView(entry.reservedMaterials());
            ExecutionPlan plan = entry.plan();
            if (!planMatchesEntry(plan, entry)) return markUncertain(entry, "persisted plan identity is inconsistent");
            String planFailure = ExternalIntegrationBatchDelegate.validateCustomPlanAgainstRecipe(view, materials, plan);
            if (planFailure != null) return markUncertain(entry, planFailure);
            OperationContext operationContext = new OperationContext(
                    player, entry.transactionId(), entry.operationId(), entry.attempt(),
                    materials, machineContext, level.getGameTime());
            return new RecoveryContext(level, execution, materials, operationContext);
        }

        private static boolean planMatchesEntry(ExecutionPlan plan, ExternalOperationJournal.Entry entry) {
            return plan.operationId().equals(entry.operationId())
                    && plan.recipeId().equals(entry.recipeId())
                    && plan.recipeIntegrationId().equals(entry.recipeIntegrationId())
                    && plan.machineIntegrationId().equals(entry.machineIntegrationId())
                    && plan.executionIntegrationId().equals(entry.executionIntegrationId())
                    && plan.recipeRevision() == entry.recipeRevision()
                    && plan.descriptorRevision() == entry.descriptorRevision()
                    && plan.recipeFingerprint().equals(entry.recipeFingerprint())
                    && plan.descriptorFingerprint().equals(entry.descriptorFingerprint());
        }

        @Nullable
        private RecoveryContext requeue(ExternalOperationJournal.Entry entry) {
            enqueue(entry.operationId());
            return null;
        }

        @Nullable
        private RecoveryContext markUncertain(ExternalOperationJournal.Entry entry, String detail) {
            long nextTime = Math.max(entry.updatedGameTime(), entry.updatedGameTime() + 1L);
            journal.put(entry.withState(ExternalOperationJournal.State.UNCERTAIN, nextTime, detail));
            LOGGER.warn("[RSI-API] external operation {} marked {}: {}",
                    entry.operationId(), ExternalOperationJournal.State.UNCERTAIN, detail);
            return null;
        }

        private void clear() {
            pending.clear();
            queued.clear();
            drivers.clear();
        }
    }

    private record RecoveryContext(
            ServerLevel level,
            RecipeExecutionIntegration execution,
            ReservedMaterialView materials,
            OperationContext operationContext
    ) {}

    private static final class Driver {
        private ExternalOperationJournal.Entry entry;
        private final ExecutionPlan plan;
        private final ReservedMaterialView materials;
        private final RunningOperation operation;
        private final Map<ResourceLocation, Long> outputTotals = new LinkedHashMap<>();
        private final Map<String, Long> materialTotals = new LinkedHashMap<>();
        private long lastStateRevision = -1L;

        private Driver(ExternalOperationJournal.Entry entry, ExecutionPlan plan,
                       ReservedMaterialView materials, RunningOperation operation) {
            this.entry = entry;
            this.plan = plan;
            this.materials = materials;
            this.operation = operation;
            for (CollectedOutput output : entry.collectedOutputs()) {
                outputTotals.merge(output.portId(), output.amount(), Math::addExact);
            }
            for (MaterialDisposition disposition : entry.collectedDispositions()) {
                materialTotals.merge(disposition.material().entryId(), disposition.material().amount(), Math::addExact);
            }
        }

        private void tick(MinecraftServer server, Runtime runtime) {
            ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, entry.dimension()));
            ServerPlayer player = server.getPlayerList().getPlayer(entry.ownerId());
            if (level == null || player == null || player.hasDisconnected()) return;
            CraftObservation observation;
            try {
                observation = operation.observe(level);
            } catch (RuntimeException | LinkageError failure) {
                cleanup(level, player, runtime, "observe exception: " + failure.getClass().getName());
                return;
            }
            if (observation == null) {
                cleanup(level, player, runtime, "observe returned null");
                return;
            }
            if (lastStateRevision >= 0L && observation.stateRevision() < lastStateRevision) {
                cleanup(level, player, runtime, "state revision moved backwards");
                return;
            }
            lastStateRevision = observation.stateRevision();
            switch (observation.phase()) {
                case READY_TO_COLLECT, COLLECTING -> {
                    String failure;
                    try {
                        failure = collect(runtime, level, player);
                    } catch (RuntimeException | LinkageError exception) {
                        failure = "collection exception: " + exception.getClass().getName();
                    }
                    if (failure != null) {
                        cleanup(level, player, runtime, failure);
                        return;
                    }
                    if (entry.collectionComplete()) finish(server, player, runtime);
                }
                case SETTLING, SUCCEEDED -> {
                    if (!entry.collectionComplete()) {
                        cleanup(level, player, runtime, "operation succeeded before collection completed");
                        return;
                    }
                    finish(server, player, runtime);
                }
                case FAILED, CANCELLED, CANCELLING ->
                        cleanup(level, player, runtime, "resumed operation reported " + observation.phase());
                case QUEUED, PREPARING, WAITING_FOR_MACHINE, WORKING ->
                        persistActive(runtime.journal, level, "");
            }
        }

        @Nullable
        private String collect(Runtime runtime, ServerLevel level, ServerPlayer player) {
            OperationCollection collection;
            try {
                collection = operation.collect(player);
            } catch (RuntimeException | LinkageError failure) {
                return "collect exception: " + failure.getClass().getName();
            }
            long previousSequence = entry.snapshot() == null ? 0L : entry.snapshot().collectionSequence();
            if (collection.collectionSequence() < previousSequence) return "collection sequence moved backwards";
            if (collection.collectionSequence() == previousSequence) return null;
            List<CollectedOutput> addedOutputs = new ArrayList<>(collection.outputs().size());
            List<MaterialDisposition> addedDispositions = new ArrayList<>(collection.materials().size());
            String failure = ExternalIntegrationBatchDelegate.applyCollectionStep(
                    plan, materials, collection, outputTotals, materialTotals,
                    entry.collectedDispositions(), addedOutputs, addedDispositions);
            if (failure != null) return failure;
            List<CollectedOutput> outputs = new ArrayList<>(entry.collectedOutputs().size() + addedOutputs.size());
            outputs.addAll(entry.collectedOutputs());
            outputs.addAll(addedOutputs);
            List<MaterialDisposition> dispositions = new ArrayList<>(
                    entry.collectedDispositions().size() + addedDispositions.size());
            dispositions.addAll(entry.collectedDispositions());
            dispositions.addAll(addedDispositions);
            entry = entry.withCollection(outputs, dispositions, collection.complete(),
                    operation.snapshot(), level.getGameTime());
            runtime.journal.put(entry);
            return null;
        }

        private void finish(MinecraftServer server, ServerPlayer player, Runtime runtime) {
            try {
                putState(runtime.journal, ExternalOperationJournal.State.DELIVERING,
                        server.overworld().getGameTime(), "delivering recovered outputs");
                for (CollectedOutput output : entry.collectedOutputs()) {
                    deliverResource(server, player, output.resource(), output.amount());
                }
                operation.onSettled(player);
                putState(runtime.journal, ExternalOperationJournal.State.COMPLETED,
                        server.overworld().getGameTime(), "recovered and settled");
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.warn("[RSI-API] recovered output delivery failed for {}", entry.operationId(), failure);
                putState(runtime.journal, ExternalOperationJournal.State.UNCERTAIN,
                        server.overworld().getGameTime(), "output delivery exception: " + failure.getClass().getName());
            } finally {
                runtime.drivers.remove(entry.operationId());
            }
        }

        private void cleanup(ServerLevel level, ServerPlayer player, Runtime runtime, String detail) {
            try {
                OperationCleanupResult cleanup = operation.onFailure(FailureReason.EXECUTION_EXCEPTION, player);
                String failure = ExternalIntegrationBatchDelegate.validateCustomCleanup(cleanup, materials);
                if (failure == null) {
                    putState(runtime.journal, ExternalOperationJournal.State.DELIVERING,
                            level.getGameTime(), "delivering recovered materials");
                    for (MaterialDisposition disposition : cleanup.materials()) {
                        if (disposition.outcome() != MaterialOutcome.RECOVERED) continue;
                        ReservedMaterial material = disposition.material();
                        deliverResource(player.server, player, material.resource(), material.amount());
                    }
                    for (CollectedOutput output : cleanup.recoveredOutputs()) {
                        deliverResource(player.server, player, output.resource(), output.amount());
                    }
                    operation.onSettled(player);
                    putState(runtime.journal, ExternalOperationJournal.State.FAILED, level.getGameTime(), detail);
                } else {
                    putState(runtime.journal, ExternalOperationJournal.State.UNCERTAIN,
                            level.getGameTime(), detail + "; " + failure);
                }
            } catch (RuntimeException | LinkageError exception) {
                putState(runtime.journal, ExternalOperationJournal.State.UNCERTAIN,
                        level.getGameTime(), detail + "; cleanup exception: " + exception.getClass().getName());
            } finally {
                runtime.drivers.remove(entry.operationId());
            }
        }

        private void putState(ExternalOperationJournal journal, ExternalOperationJournal.State state,
                              long gameTime, String detail) {
            journal.put(entry.withState(state, gameTime, detail));
        }

        private void deliverResource(MinecraftServer server, ServerPlayer player,
                                     IntegrationResourceKey resource, long amount) {
            if (resource.kind() == IntegrationResourceKey.ResourceKind.ITEM) {
                ExternalIntegrationBatchDelegate.forEachIntChunk(amount, chunk -> {
                    ItemStack uninserted = PlayerUtils.insertIntoPlayerInventory(
                            player, ExternalRecipeProjection.toStack(resource, chunk));
                    if (!uninserted.isEmpty()) CraftItemRecovery.get(player.server).retain(entry.ownerId(), uninserted);
                });
            } else {
                ExternalIntegrationBatchDelegate.retainFluidResource(server, entry.ownerId(), resource, amount);
            }
        }

        private void persistActive(ExternalOperationJournal journal, ServerLevel level, String detail) {
            OperationSnapshot snapshot;
            try {
                snapshot = operation.snapshot();
            } catch (RuntimeException | LinkageError failure) {
                snapshot = entry.snapshot();
            }
            entry = entry.withActiveSnapshot(snapshot, level.getGameTime(), detail);
            journal.put(entry);
        }
    }

    private static String describe(List<IntegrationDiagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) return "resume rejected without diagnostics";
        Set<String> codes = new LinkedHashSet<>(diagnostics.size());
        for (int i = 0, n = diagnostics.size(); i < n; i++) codes.add(diagnostics.get(i).code().name());
        return String.join(",", codes);
    }
}
