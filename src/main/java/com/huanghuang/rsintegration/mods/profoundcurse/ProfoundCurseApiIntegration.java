package com.huanghuang.rsintegration.mods.profoundcurse;

import com.example.profound_curse.block.CursedPedestalBlockEntity;
import com.example.profound_curse.block.QuartzDisplayStandBlockEntity;
import com.example.profound_curse.recipe.PedestalCraftingRecipe;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIIntegrationApi;
import com.huanghuang.rsintegration.api.RegistrationResult;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnostic;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationSeverity;
import com.huanghuang.rsintegration.api.execution.*;
import com.huanghuang.rsintegration.api.machine.*;
import com.huanghuang.rsintegration.api.recipe.*;
import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.*;

/** Public Integration API adapter for Profound Curse's Cursed Pedestal crafting. */
public final class ProfoundCurseApiIntegration {
    static final ResourceLocation PROCESS_ID = id("profound_curse/pedestal_crafting");
    static final ResourceLocation RECIPE_INTEGRATION_ID = id("profound_curse/pedestal_crafting/recipe");
    static final ResourceLocation MACHINE_INTEGRATION_ID = id("profound_curse/pedestal_crafting/machine");
    static final ResourceLocation EXECUTION_INTEGRATION_ID = CursedPedestalOperation.EXECUTION_INTEGRATION_ID;
    static final ResourceLocation MACHINE_ID = id("profound_curse/cursed_pedestal");
    static final ResourceLocation OUTPUT_PORT_ID = id("profound_curse/pedestal_crafting/output");
    static final ResourceLocation CATALYST_ENTRY_ID = id("profound_curse/pedestal_crafting/catalyst");

    private static final ResourceLocation CURSED_PEDESTAL_BLOCK_ID = ResourceLocation.fromNamespaceAndPath("profound_curse", "cursed_pedestal");
    private static final long DESCRIPTOR_REVISION = 1L;
    private static final String OUTPUT_GROUP = "result";
    private static final SupportScope SUPPORT_SCOPE = new SupportScope(CursedPedestalStructure.DISPLAY_OFFSETS, List.of(), true);
    private static final ConcurrencyCapabilities CONCURRENCY = new ConcurrencyCapabilities(
            ConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED, ConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
            ConcurrencyCapabilities.CleanupContract.ONLINE_ONLY, ConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
            ConcurrencyCapabilities.PreparationContract.RETRY_SAFE);

    private ProfoundCurseApiIntegration() {}

    public static void register() {
        RSIIntegrationApi api = RSIIntegrationApi.get().orElseThrow(() -> new IllegalStateException("RSI Integration API is unavailable"));
        if (!api.version().supports(1, 1, 0)) throw new IllegalStateException("RSI Integration API 1.1 or newer is required, found " + api.version());
        requireAccepted("Profound Curse recipe", api.registerRecipe(recipeIntegration()));
        requireAccepted("Profound Curse machine", api.registerMachine(machineIntegration()));
        requireAccepted("Profound Curse execution", api.registerExecution(executionIntegration()));
        RsiCore.LOGGER.info("[RSI-ProfoundCurse] 已通过公共 API 注册诅咒基座兼容");
    }

    static RecipeIntegration<PedestalCraftingRecipe> recipeIntegration() { return new PedestalRecipeIntegration(); }
    static MachineIntegration machineIntegration() { return new PedestalMachineIntegration(); }
    static RecipeExecutionIntegration executionIntegration() { return new PedestalExecutionIntegration(); }

    static MachineDescriptor descriptor() {
        return new MachineDescriptor(MACHINE_ID, DESCRIPTOR_REVISION, Set.of(PROCESS_ID), List.of(), List.of(), List.of(),
                MachineExecutionMode.CUSTOM, false, CONCURRENCY, SUPPORT_SCOPE, false);
    }

    private static final class PedestalRecipeIntegration implements RecipeIntegration<PedestalCraftingRecipe> {
        @Override public ResourceLocation id() { return RECIPE_INTEGRATION_ID; }
        @Override public boolean supports(Recipe<?> recipe) { return recipe instanceof PedestalCraftingRecipe; }
        @Override public RecipeExecutionKind executionKind() { return RecipeExecutionKind.CUSTOM; }

        @Override public RecipeInspectionResult inspect(RecipeContext context, PedestalCraftingRecipe recipe) {
            if (recipe.getIngredients().isEmpty() || recipe.getIngredients().size() > CursedPedestalStructure.DISPLAY_SLOT_COUNT) {
                return rejected(IntegrationDiagnosticCode.RECIPE_INSPECTION_FAILED, "pedestal_display_ingredient_count_is_unsupported");
            }
            List<MaterialRequirement> materials = new ArrayList<>();
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                ItemIngredientView view = ingredientView(recipe.getIngredients().get(i));
                if (view == null) return rejected(IntegrationDiagnosticCode.RECIPE_INGREDIENT_NOT_ENUMERABLE, "pedestal_display_ingredient_is_empty");
                materials.add(new MaterialRequirement(displayEntryId(i), view, 1L, InputConsumption.consumed(), CursedPedestalStructure.DISPLAY_GROUP, i, true));
            }
            ItemIngredientView catalyst = ingredientView(recipe.getCatalyst());
            if (catalyst == null) return rejected(IntegrationDiagnosticCode.RECIPE_INGREDIENT_NOT_ENUMERABLE, "pedestal_catalyst_is_empty");
            materials.add(new MaterialRequirement(CATALYST_ENTRY_ID, catalyst, 1L, InputConsumption.consumed(),
                    CursedPedestalStructure.CATALYST_GROUP, CursedPedestalStructure.CATALYST_SLOT, true));

            ItemStack result = recipe.getResult().copy();
            if (result.isEmpty()) return rejected(IntegrationDiagnosticCode.OUTPUT_DECLARATION_INVALID, "pedestal_result_is_empty");
            if (result.getCount() != 1) return rejected(IntegrationDiagnosticCode.OUTPUT_DECLARATION_INVALID, "pedestal_native_slot_only_supports_one_result");
            OutputDeclaration output = new OutputDeclaration(OUTPUT_PORT_ID, OUTPUT_GROUP, IntegrationResourceKey.item(result),
                    OutputAmount.exactly(result.getCount()), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, true, null);
            return new RecipeInspectionResult(new RecipeView(recipe.getId(), PROCESS_ID, materials, List.of(), List.of(output),
                    new RecipeFlags(true, true, true, false, false, false, recipe.isOrdered())), List.of());
        }

        @Override public Optional<Recipe<?>> resolveJeiRecipe(Object jeiRecipe, ItemStack displayed, RegistryAccess registries) {
            return jeiRecipe instanceof PedestalCraftingRecipe r ? Optional.of(r) : Optional.empty();
        }
    }

    private static final class PedestalMachineIntegration implements MachineIntegration {
        @Override public ResourceLocation id() { return MACHINE_INTEGRATION_ID; }
        @Override public List<MachineBinding> bindings() { return List.of(MachineBinding.blocks(Set.of(PROCESS_ID), false, CURSED_PEDESTAL_BLOCK_ID)); }
        @Override public boolean supports(BlockEntity be) { return be instanceof CursedPedestalBlockEntity && !(be instanceof QuartzDisplayStandBlockEntity); }

        @Override public Map<ResourceLocation, PlannedConcurrency> planningConcurrency() {
            return Map.of(PROCESS_ID, new PlannedConcurrency(
                    ConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED, ConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                    ConcurrencyCapabilities.CleanupContract.ONLINE_ONLY, ConcurrencyCapabilities.SideEffects.ADJACENT_MACHINE,
                    ConcurrencyCapabilities.PreparationContract.RETRY_SAFE, CursedPedestalStructure.DISPLAY_OFFSETS));
        }

        @Override public MachineDescriptorResult describe(MachineContext context, BlockEntity be) {
            return supports(be) ? MachineDescriptorResult.ready(descriptor())
                    : MachineDescriptorResult.rejected(diagnostic(IntegrationDiagnosticCode.MACHINE_UNSUPPORTED, "block_entity_is_not_cursed_pedestal"));
        }
    }

    private static final class PedestalExecutionIntegration implements RecipeExecutionIntegration {
        @Override public ResourceLocation id() { return EXECUTION_INTEGRATION_ID; }
        @Override public boolean supports(RecipeView recipe, MachineContext machine) {
            return PROCESS_ID.equals(recipe.processId()) && MACHINE_INTEGRATION_ID.equals(machine.integrationId());
        }

        @Override public ExecutionPlanResult createPlan(ExecutionRequestContext context) {
            if (context.recipe().materials().size() > CursedPedestalStructure.DISPLAY_SLOT_COUNT + 1
                    || context.recipe().outputs().size() != 1
                    || !(context.liveRecipe() instanceof PedestalCraftingRecipe recipe)) {
                return ExecutionPlanResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_PREPARATION_FAILED, "pedestal_recipe_contract_changed"));
            }
            List<InputRoute> inputs = new ArrayList<>();
            for (int i = 0; i < context.recipe().materials().size(); i++) {
                MaterialRequirement m = context.recipe().materials().get(i);
                inputs.add(new InputRoute(m.entryId().toString(), m.inputSlot() == null ? i : m.inputSlot(), m.inputGroup(), m.amount()));
            }
            MachineDescriptor desc = descriptor();
            return ExecutionPlanResult.ready(new ExecutionPlan(context.operationId(), recipe.getId(), MACHINE_ID,
                    RECIPE_INTEGRATION_ID, MACHINE_INTEGRATION_ID, EXECUTION_INTEGRATION_ID, context.recipeContext().recipeRevision(),
                    DESCRIPTOR_REVISION, context.recipe().definitionFingerprint(), desc.descriptorFingerprint(),
                    inputs, List.of(), List.of(), CursedPedestalStructure.CRAFT_DURATION,
                    List.of(outputPort(context.recipe().outputs().get(0))), desc.supportScope(), desc.concurrency()));
        }

        @Override public ExecutionResult start(OperationContext context, ExecutionPlan plan) {
            ServerLevel level = context.machine().level();
            BlockPos pos = context.machine().position();
            if (!CursedPedestalStructure.structureChunksLoaded(level, pos)) {
                return ExecutionResult.retry(20, diagnostic(IntegrationDiagnosticCode.EXECUTION_START_RETRY, "pedestal_structure_chunks_are_not_loaded"));
            }
            CursedPedestalBlockEntity pedestal = CursedPedestalStructure.pedestal(level, pos);
            if (pedestal == null) return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_START_REJECTED, "cursed_pedestal_is_missing"));
            if (!(level.getRecipeManager().byKey(plan.recipeId()).orElse(null) instanceof PedestalCraftingRecipe recipe)) {
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_OPERATION_STALE, "pedestal_recipe_is_missing"));
            }
            List<BlockPos> stands = CursedPedestalStructure.displayPositions(pos);
            boolean anyStandOccupied = false;
            for (BlockPos sp : stands) {
                QuartzDisplayStandBlockEntity st = CursedPedestalStructure.displayStand(level, sp);
                if (st == null) return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.PORT_BINDING_UNAVAILABLE, "eight_quartz_display_stands_are_required"));
                if (st.hasItem()) anyStandOccupied = true;
            }
            if (pedestal.hasItem() || pedestal.isCrafting() || anyStandOccupied) {
                return ExecutionResult.retry(20, diagnostic(IntegrationDiagnosticCode.MACHINE_BUSY, "cursed_pedestal_structure_is_busy"));
            }
            ReservedMaterial[] bySlot = reservedMaterialsBySlot(context, plan);
            if (bySlot == null) return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_PREPARATION_FAILED, "reserved_pedestal_materials_are_incomplete"));

            List<ReservedMaterial> reserved = new ArrayList<>();
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                ReservedMaterial m = bySlot[i];
                ItemStack s = m == null ? ItemStack.EMPTY : stack(m.resource());
                if (s.isEmpty() || !CursedPedestalStructure.placeDisplayItem(level, stands.get(i), s)) {
                    rollbackPlacement(level, pos);
                    return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_START_REJECTED, "pedestal_display_item_placement_failed"));
                }
                reserved.add(m);
            }
            ReservedMaterial catalyst = bySlot[CursedPedestalStructure.CATALYST_SLOT];
            ItemStack catStack = stack(catalyst.resource());
            if (catStack.isEmpty() || !CursedPedestalStructure.placeCatalyst(level, pos, catStack)) {
                rollbackPlacement(level, pos);
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_START_REJECTED, "pedestal_catalyst_placement_failed"));
            }
            reserved.add(catalyst);

            PedestalCraftingRecipe firstMatch = null;
            for (Recipe<?> c : level.getRecipeManager().getRecipes()) {
                if (c instanceof PedestalCraftingRecipe pcr && pcr.matches(level, pos)) { firstMatch = pcr; break; }
            }
            if (firstMatch == null || !recipe.getId().equals(firstMatch.getId())) {
                rollbackPlacement(level, pos);
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_PREPARATION_FAILED, "pedestal_recipe_order_is_ambiguous"));
            }
            try { pedestal.tryStartCrafting(level, pos); }
            catch (RuntimeException | LinkageError failure) {
                rollbackPlacement(level, pos);
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_START_REJECTED, "pedestal_start_threw"));
            }
            if (!pedestal.isCrafting()) {
                rollbackPlacement(level, pos);
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_START_REJECTED, "pedestal_recipe_did_not_start"));
            }
            return ExecutionResult.started(new CursedPedestalOperation(context.machine(), plan.recipeId(), OUTPUT_PORT_ID,
                    IntegrationResourceKey.item(recipe.getResult()), reserved, context.currentTick()));
        }

        @Override public ExecutionResult resume(OperationContext context, ExecutionPlan plan, OperationSnapshot snapshot) {
            ServerLevel level = context.machine().level();
            BlockPos pos = context.machine().position();
            BlockEntity be = level.getBlockEntity(pos);
            if (!(be instanceof CursedPedestalBlockEntity) || be instanceof QuartzDisplayStandBlockEntity) {
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_OPERATION_STALE, "cursed_pedestal_is_missing_after_restart"));
            }
            if (!(level.getRecipeManager().byKey(plan.recipeId()).orElse(null) instanceof PedestalCraftingRecipe recipe)) {
                return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_OPERATION_STALE, "pedestal_recipe_is_missing_after_restart"));
            }
            ReservedMaterial[] bySlot = reservedMaterialsBySlot(context, plan);
            if (bySlot == null) return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_OPERATION_STALE, "reserved_pedestal_materials_are_missing_after_restart"));
            List<ReservedMaterial> reserved = new ArrayList<>();
            for (int i = 0; i < recipe.getIngredients().size(); i++) {
                if (bySlot[i] == null) return ExecutionResult.rejected(diagnostic(IntegrationDiagnosticCode.EXECUTION_OPERATION_STALE, "pedestal_display_material_is_missing_after_restart"));
                reserved.add(bySlot[i]);
            }
            reserved.add(bySlot[CursedPedestalStructure.CATALYST_SLOT]);
            long startedAt = snapshot.state().getLong("started_at");
            return ExecutionResult.started(new CursedPedestalOperation(context.machine(), plan.recipeId(), OUTPUT_PORT_ID,
                    plan.outputPorts().get(0).resource(), reserved, startedAt > 0L ? startedAt : context.currentTick()));
        }
    }

    @Nullable private static ReservedMaterial[] reservedMaterialsBySlot(OperationContext context, ExecutionPlan plan) {
        ReservedMaterial[] materials = new ReservedMaterial[CursedPedestalStructure.DISPLAY_SLOT_COUNT + 1];
        for (InputRoute r : plan.itemInputs()) {
            if (r.slot() < 0 || r.slot() >= materials.length || materials[r.slot()] != null) return null;
            ReservedMaterial m = context.materials().find(r.entryId()).orElse(null);
            if (m == null || m.resource().kind() != IntegrationResourceKey.ResourceKind.ITEM || m.amount() != r.amount()) return null;
            materials[r.slot()] = m;
        }
        if (materials[CursedPedestalStructure.CATALYST_SLOT] == null) return null;
        for (ReservedMaterial m : materials) if (m != null && m.amount() != 1L) return null;
        return materials;
    }

    private static void rollbackPlacement(ServerLevel level, BlockPos pos) {
        CursedPedestalBlockEntity p = CursedPedestalStructure.pedestal(level, pos);
        if (p != null) CursedPedestalStructure.removeStoredItem(level, pos, p);
        for (BlockPos sp : CursedPedestalStructure.displayPositions(pos)) {
            QuartzDisplayStandBlockEntity st = CursedPedestalStructure.displayStand(level, sp);
            if (st != null) CursedPedestalStructure.removeStoredItem(level, sp, st);
        }
        CursedPedestalStructure.refreshAllVisualStates(level, pos);
    }

    @Nullable private static ItemIngredientView ingredientView(@Nullable Ingredient ing) {
        if (ing == null || ing.isEmpty()) return null;
        try { ItemStack[] items = ing.getItems(); return items.length == 0 ? null : ItemIngredientView.anyOf(items); }
        catch (RuntimeException | LinkageError failure) { return null; }
    }

    private static ItemStack stack(IntegrationResourceKey res) {
        Item item = ForgeRegistries.ITEMS.getValue(res.id());
        if (item == null) return ItemStack.EMPTY;
        ItemStack s = new ItemStack(item);
        if (!res.identity().isEmpty()) s.setTag(res.identity());
        return s;
    }

    private static OutputPort outputPort(OutputDeclaration d) {
        return new OutputPort(d.portId(), d.outputGroup(), d.resource(), d.amount(), d.outputKind(), d.probability(),
                d.dynamicIdentity(), d.targetProducing(), d.sourceInputEntryId());
    }

    private static ResourceLocation displayEntryId(int index) { return id("profound_curse/pedestal_crafting/display/" + index); }
    private static RecipeInspectionResult rejected(IntegrationDiagnosticCode code, String reason) {
        return RecipeInspectionResult.rejected(new IntegrationDiagnostic(code, IntegrationSeverity.ERROR, RECIPE_INTEGRATION_ID, Map.of("reason", reason)));
    }
    private static IntegrationDiagnostic diagnostic(IntegrationDiagnosticCode code, String reason) {
        return new IntegrationDiagnostic(code, IntegrationSeverity.ERROR, EXECUTION_INTEGRATION_ID, Map.of("reason", reason));
    }
    private static void requireAccepted(String label, RegistrationResult r) {
        if (!r.accepted()) throw new IllegalStateException(label + " registration failed: status=" + r.status() + ", id=" + r.registeredId() + ", diagnostics=" + r.diagnostics());
    }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, path); }
}
