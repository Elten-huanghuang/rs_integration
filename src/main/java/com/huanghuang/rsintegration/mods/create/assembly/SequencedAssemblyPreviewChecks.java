package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.MachineAddress;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeOutcome;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeStatus;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 动力合成器与序列装配的实时状态规则、预览告警及候选机器检查协作者（同包 package-private）。
 *
 * <p>从 {@link SequencedAssemblyMachineSupport} 剥离纯 UI 预览、候选视图与
 * {@link AltarBindingRegistry.RecipeMachineStateRule} 规则，保持运行时机器探测与冲突守卫高内聚。</p>
 */
final class SequencedAssemblyPreviewChecks {
    private SequencedAssemblyPreviewChecks() {}

    // -------------------------------------------------------------------------
    // 实时 RecipeMachineStateRule（AltarBindingRegistry）
    // -------------------------------------------------------------------------

    static final AltarBindingRegistry.RecipeMachineStateRule CRAFTER_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof MechanicalCraftingRecipe;
                }

                @Override
                public boolean accepts(@Nullable BlockEntity be, Recipe<?> recipe) {
                    if (!(be instanceof MechanicalCrafterBlockEntity crafter) || be.getLevel() == null) {
                        return false;
                    }
                    TopologyResult result = MechanicalCrafterTopology.analyzeChain(be.getLevel(), crafter);
                    if (!result.valid()) return false;
                    var specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(recipe);
                    return MechanicalCrafterTopology.fitRecipe(result.layout(), recipe, specs).isPresent();
                }
            };

    static final AltarBindingRegistry.RecipeMachineStateRule SEQUENCED_ASSEMBLY_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof SequencedAssemblyRecipe;
                }

                @Override
                public boolean accepts(@Nullable BlockEntity be, Recipe<?> recipe) {
                    if (!(recipe instanceof SequencedAssemblyRecipe seq) || be == null || be.isRemoved()) {
                        return false;
                    }
                    AssemblyStepKind kind = SequencedAssemblyMachineSupport.stepKindFromBlockEntity(be);
                    if (kind == null) return false;
                    AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
                    if (analyzed == null || !analyzed.requiredKinds().contains(kind)) return false;
                    Level lvl = be.getLevel();
                    if (lvl == null) return true;
                    return switch (kind) {
                        case DEPLOYING -> be.getBlockState().hasProperty(DirectionalKineticBlock.FACING)
                                && be.getBlockState().getValue(DirectionalKineticBlock.FACING) == Direction.DOWN
                                && SequencedAssemblyMachineSupport.validateDepotBelow(lvl, be.getBlockPos()) != null;
                        case PRESSING, FILLING ->
                                SequencedAssemblyMachineSupport.validateDepotBelow(lvl, be.getBlockPos()) != null;
                        case CUTTING -> be.getBlockState().hasProperty(SawBlock.FACING)
                                && be.getBlockState().getValue(SawBlock.FACING) == Direction.UP;
                    };
                }
            };

    // -------------------------------------------------------------------------
    // CraftPrerequisiteChecks（预览检查与候选机器视图）
    // -------------------------------------------------------------------------

    static CraftPrerequisiteChecks.Preview inspectCrafterPreview(
            CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        if (binding == null || binding.player() == null || binding.recipe() == null) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        Recipe<?> recipe = binding.recipe();
        if (!MechanicalCrafterRecipeHandler.isSupportedByCrafter(recipe)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        ServerPlayer player = binding.player();
        MinecraftServer server = player.server;
        if (binding.dimension() != null && binding.position() != null && server != null) {
            ServerLevel lvl = server.getLevel(ResourceKey.create(Registries.DIMENSION, binding.dimension()));
            if (CreateKineticSupport.isPosLoaded(lvl, binding.position())) {
                MechanicalCrafterBlockEntity be = CreateKineticSupport.loadedBlockEntity(
                        lvl, binding.position(), MechanicalCrafterBlockEntity.class);
                if (be != null) {
                    TopologyResult result = MechanicalCrafterTopology.analyzeChain(lvl, be);
                    if (!result.valid()) {
                        warnings.add(MechanicalCrafterTopology.errorComponent(result.error()));
                        blocked = true;
                    } else {
                        GridLayout layout = result.layout();
                        var specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(recipe);
                        if (!CreateMultiMachineLifecycle.canPlayerInteractAll(player, lvl, layout.allPositions())) {
                            warnings.add(Component.translatable("rsi.create.error.structure"));
                            blocked = true;
                        } else if (MechanicalCrafterTopology.fitRecipe(layout, recipe, specs).isEmpty()) {
                            warnings.add(Component.translatable("rsi.create.error.crafter_layout_mismatch"));
                            blocked = true;
                        }
                    }
                }
            }
        }
        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    static CraftPrerequisiteChecks.Preview inspectSequencedAssemblyPreview(
            CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        if (binding == null || binding.player() == null
                || !(binding.recipe() instanceof SequencedAssemblyRecipe seq)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
        if (analyzed == null) {
            return CraftPrerequisiteChecks.Preview.of(
                    List.of(Component.translatable("rsi.create.error.recipe")), true);
        }

        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        ServerPlayer player = binding.player();

        if (analyzed.hasFluidSteps()
                && (binding.endpoint() == null || !MachineWaterSupply.supportsFluidStorage(binding.endpoint()))) {
            warnings.add(Component.translatable("rsi.create.error.fluid_storage"));
            blocked = true;
        }

        for (AssemblyStepKind kind : analyzed.requiredKinds()) {
            List<MachineAddress> addresses = SequencedAssemblyMachineSupport.discoverBoundMachines(
                    player, kind, binding.dimension(), binding.position());
            if (addresses.isEmpty()) {
                warnings.add(Component.translatable(
                        "rsi.create.error.assembly_missing_machine",
                        Component.translatable(kind.displayLangKey())));
                blocked = true;
                continue;
            }
            boolean anyUsable = false;
            Component firstFatal = null;
            for (MachineAddress addr : addresses) {
                ServerLevel lvl = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, addr.dim()));
                if (lvl == null) continue;
                ProbeOutcome outcome = SequencedAssemblyMachineSupport.probeMachine(
                        lvl, addr.pos(), kind, analyzed, null, false, player);
                if (outcome.ready() || outcome.status() == ProbeStatus.UNLOADED
                        || outcome.status() == ProbeStatus.UNPOWERED
                        || outcome.status() == ProbeStatus.BUSY) {
                    anyUsable = true;
                    break;
                }
                if (firstFatal == null && outcome.reason() != null) {
                    firstFatal = outcome.reason();
                }
            }
            if (!anyUsable) {
                warnings.add(firstFatal != null ? firstFatal
                        : Component.translatable(
                                "rsi.create.error.assembly_missing_machine",
                                Component.translatable(kind.displayLangKey())));
                blocked = true;
            }
        }

        if (!CreateProcessingOutputSemantics.isWeightedPoolDeterministic(seq.resultPool)) {
            int pct = (int) Math.round(
                    CreateProcessingOutputSemantics.weightedPoolProbability(seq.resultPool, 0) * 100.0D);
            warnings.add(Component.translatable("rsi.create.warn.assembly_probabilistic", pct));
        }

        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    static CraftPrerequisiteChecks.CandidateResult inspectSequencedAssemblyCandidates(
            CraftPrerequisiteChecks.Binding binding) {
        if (binding == null || binding.player() == null
                || !(binding.recipe() instanceof SequencedAssemblyRecipe seq)) {
            return new CraftPrerequisiteChecks.CandidateResult(List.of(), List.of());
        }
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
        if (analyzed == null) {
            return new CraftPrerequisiteChecks.CandidateResult(List.of(), List.of());
        }

        ServerPlayer player = binding.player();
        Map<MachineAddress, MachineCandidateView> views = new LinkedHashMap<>();
        List<Component> warnings = new ArrayList<>();

        for (AssemblyStepKind kind : analyzed.requiredKinds()) {
            List<MachineAddress> addresses = SequencedAssemblyMachineSupport.discoverBoundMachines(
                    player, kind, binding.dimension(), binding.position());
            if (addresses.isEmpty()) {
                warnings.add(Component.translatable(
                        "rsi.create.error.assembly_missing_machine",
                        Component.translatable(kind.displayLangKey())));
                continue;
            }
            for (MachineAddress addr : addresses) {
                if (views.containsKey(addr)) continue;
                ServerLevel lvl = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, addr.dim()));
                if (lvl == null || !CreateKineticSupport.isPosLoaded(lvl, addr.pos())) {
                    views.put(addr, new MachineCandidateView(
                            addr.dim().toString(), addr.pos().getX(), addr.pos().getY(), addr.pos().getZ(),
                            ItemStack.EMPTY, MachineCandidateView.State.TEMPORARY,
                            Component.translatable("rsi.create.error.chunk_unloaded")));
                    continue;
                }
                ItemStack icon = new ItemStack(lvl.getBlockState(addr.pos()).getBlock());
                ProbeOutcome outcome = SequencedAssemblyMachineSupport.probeMachine(
                        lvl, addr.pos(), kind, analyzed, null, true, player);
                MachineCandidateView.State state = switch (outcome.status()) {
                    case READY -> MachineCandidateView.State.READY;
                    case UNLOADED, UNPOWERED, BUSY -> MachineCandidateView.State.TEMPORARY;
                    case INVALID_STRUCTURE, FILTER_CONFLICT, MODE_CONFLICT -> MachineCandidateView.State.INCOMPATIBLE;
                };
                Component statusText = outcome.ready()
                        ? Component.translatable("rsi.machine_candidate.ready")
                        : (outcome.reason() != null
                                ? outcome.reason()
                                : Component.translatable("rsi.machine_candidate.temporary"));
                views.put(addr, new MachineCandidateView(
                        addr.dim().toString(), addr.pos().getX(), addr.pos().getY(), addr.pos().getZ(),
                        icon, state, statusText));
            }
        }
        return new CraftPrerequisiteChecks.CandidateResult(List.copyOf(views.values()), warnings);
    }
}
