package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.mods.common.WorldDropRitualDelegate;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Batch delegate for Forbidden & Arcanus Hephaestus Forge rituals. */
public final class FaBatchDelegate extends WorldDropRitualDelegate {

    private Object forge;
    private Object ritual;
    private Object ritualManager;
    private Object essencesStorage;
    private List<Object> filledPedestals;
    private boolean ritualEverSeenActive;
    private boolean tierUpgradeRitual;
    private int upgradeInitialTier = -1;
    private int upgradeTargetTier = -1;
    private transient ItemStack starterFromEndpoint;

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.forge = null; this.ritual = null; this.ritualManager = null; this.essencesStorage = null;
        this.filledPedestals = null; this.ritualEverSeenActive = false;
        this.tierUpgradeRitual = false; this.upgradeInitialTier = -1; this.upgradeTargetTier = -1;

        if (FAReflection.hephaestusForgeBEClass == null || FAReflection.ritualManagerClass == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.batch.error.mod_missing", "Forbidden Arcanus"));
            return false;
        }
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.myLevel = level;
        this.myDim = level.dimension();
        this.myPos = pos;
        this.player = player;
        this.machineDim = level.dimension().location();
        this.machineServer = player.server;

        this.ritual = FaRitualHelper.getRitualById(recipeId, level);
        if (this.ritual == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.ritual_not_found", recipeId.toString()));
            return false;
        }
        if (!level.hasChunkAt(pos)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !FAReflection.hephaestusForgeBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.forge_not_found"));
            return false;
        }
        this.forge = be;

        BlockState state = level.getBlockState(pos);
        int forgeTier = FaRitualHelper.getForgeTier(state, be);
        int requiredTier = FaRitualHelper.getRitualRequiredTier(ritual);
        if (forgeTier < requiredTier) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.tier_insufficient", requiredTier, forgeTier));
            return false;
        }

        Object res = FaRitualHelper.invoke(ritual, "result");
        if (res != null && FAReflection.upgradeTierResultClass != null && FAReflection.upgradeTierResultClass.isInstance(res)) {
            tierUpgradeRitual = true;
            upgradeInitialTier = forgeTier;
            int upgradeReqTier = FaRitualHelper.readUpgradeRequiredTier(res);
            upgradeTargetTier = FaRitualHelper.readUpgradeTargetTier(res);
            if (upgradeReqTier >= 0 && forgeTier != upgradeReqTier) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.tier_exact_required", upgradeReqTier, forgeTier));
                return false;
            }
        }

        ritualManager = call0(forge, "getRitualManager");
        if (ritualManager == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.ritual_manager"));
            return false;
        }

        Object requirements = FaRitualHelper.invoke(ritual, "requirements");
        if (requirements != null) {
            List<?> reqEnhancers = FaRitualHelper.invokeList(requirements, "enhancers");
            if (reqEnhancers != null && !reqEnhancers.isEmpty()) {
                List<?> installed = readInstalledEnhancers(ritualManager);
                for (Object holder : reqEnhancers) {
                    Object reqDef = Reflect.extractHolderValue(holder);
                    if (reqDef != null && !containsDef(installed, reqDef)) {
                        CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.missing_enhancer", reqDef.toString()));
                        return false;
                    }
                }
            }
        }

        if (!isForgeIdle(level)) {
            CraftChatNotifier.sendWarn(player, Component.translatable("rsi.fa.warn.ritual_active"));
            return false;
        }
        this.filledPedestals = new ArrayList<>();
        return true;
    }

    private boolean isForgeIdle(ServerLevel level) {
        Boolean active = (Boolean) call0(ritualManager, "isRitualActive");
        if (active == null || active) return false;
        try {
            if (!FaRitualHelper.getForgeSlot(forge, FaRitualHelper.getMainSlot()).isEmpty()) return false;
            List<Object> peds = FaRitualHelper.findPedestals(myPos, level);
            if (peds != null) {
                for (Object ped : peds) if (!pedStack(ped).isEmpty()) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected List<IngredientSpec> recipeSlots() {
        if (ritual == null) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        Ingredient mainIng = (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient");
        if (mainIng != null && !mainIng.isEmpty()) specs.add(new IngredientSpec(mainIng, 1));
        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        if (inputs != null) {
            for (Object ri : inputs) {
                Ingredient ing = (Ingredient) FaRitualHelper.invoke(ri, "ingredient");
                int amt = (int) FaRitualHelper.invoke(ri, "amount");
                if (ing != null && !ing.isEmpty()) specs.add(new IngredientSpec(ing, amt));
            }
        }
        return specs.isEmpty() ? null : specs;
    }

    @Override
    public boolean startSingleOperation(ServerPlayer player) {
        this.player = player;
        this.ledger = materialAccess().newLedger();
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        }
        this.ledger.setStorageEndpoint(storageEndpoint());
        this.usingSharedLedger = false;

        if (!verifyForgeReady(player, false)) return false;
        List<IngredientSpec> specs = recipeSlots();
        if (specs == null) return false;
        List<ItemStack> templates = new ArrayList<>(specs.size());
        for (IngredientSpec spec : specs) {
            ItemStack t = MaterialAccess.ensureMaterialAvailable(player, myDim, myPos, spec.ingredient(), spec.count(), ledger);
            if (t.isEmpty()) return false;
            templates.add(t);
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        if (!executePlacementAndStart(player, templates, false)) {
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
            return false;
        }
        return true;
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.player = player;
        this.sharedLedger = sharedLedger;
        if (sharedLedger != null && sharedLedger.storageEndpoint() != null) setStorageEndpoint(sharedLedger.storageEndpoint());
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection.resolveEndpointForCraft(player, myDim, myPos).orElse(null));
        this.usingSharedLedger = true;
        if (!verifyForgeReady(player, true)) return false;
        return executePlacementAndStart(player, materials, true);
    }

    private boolean verifyForgeReady(ServerPlayer player, boolean notifyErrors) {
        ServerLevel level = resolveMachineLevel(player);
        if (myPos != null && level.isLoaded(myPos)) {
            BlockEntity cur = level.getBlockEntity(myPos);
            if (cur == null || cur.isRemoved()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.error.machine_missing"));
                if (ledger != null && ledger.isCommitted()) ledger.refundCommittedToEndpoint(storageEndpoint(), player);
                return false;
            }
        }
        if (!FaRitualHelper.checkEssences(player, ritual, forge, ritualManager)) return false;
        if (Boolean.TRUE.equals(call0(ritualManager, "isRitualActive"))) {
            if (notifyErrors) CraftChatNotifier.sendWarn(player, Component.translatable("rsi.fa.warn.ritual_active"));
            return false;
        }
        return true;
    }

    private boolean executePlacementAndStart(ServerPlayer player, List<ItemStack> materials, boolean shared) {
        this.filledPedestals = new ArrayList<>();
        List<Object> foundPedestals = FaRitualHelper.findPedestals(myPos, resolveMachineLevel(player));
        if (foundPedestals == null) {
            if (shared) CraftChatNotifier.sendError(player, SharedText.RITUAL_PEDESTALS_NOT_FOUND.text());
            return false;
        }
        List<Object> available = new ArrayList<>();
        for (Object ped : foundPedestals) if (pedStack(ped).isEmpty()) available.add(ped);

        Ingredient mainIng = (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient");
        boolean hasMain = mainIng != null && !mainIng.isEmpty();
        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        int entryCount = inputs == null ? 0 : inputs.size();
        int[] amounts = new int[entryCount];
        int slotsNeeded = 0;
        for (int i = 0; i < entryCount; i++) {
            amounts[i] = (int) FaRitualHelper.invoke(inputs.get(i), "amount");
            slotsNeeded += amounts[i];
        }
        if (slotsNeeded > available.size()) {
            if (shared) CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.fa.error.pedestals_insufficient", slotsNeeded, available.size()));
            return false;
        }

        MethodHandle setPedStack = Reflect.methodHandle(FAReflection.pedestalBEClass, "setStackAndSync", ItemStack.class);
        try {
            int matIdx = 0;
            if (hasMain && matIdx < materials.size()) {
                ItemStack main = materials.get(matIdx++);
                if (!main.isEmpty()) FaRitualHelper.setForgeSlot(forge, FaRitualHelper.getMainSlot(), main);
            }
            int pedIdx = 0;
            for (int i = 0; i < entryCount && matIdx < materials.size(); i++) {
                ItemStack stack = materials.get(matIdx++);
                if (stack.isEmpty()) continue;
                for (int p = 0; p < amounts[i] && p < stack.getCount(); p++) {
                    Object ped = available.get(pedIdx++);
                    Reflect.callWithArgs(setPedStack, ped, stack.copyWithCount(1));
                    filledPedestals.add(ped);
                }
            }
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-Batch-FA] Placement failed", e);
            if (shared) { rollbackAll(); CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed")); }
            else rollbackPhysical();
            return false;
        }

        // Sync ritualManager cachedIngredients & validRitual
        Object curEssences = call0(forge, "getEssences");
        MethodHandle updateIng = Reflect.methodHandle(FAReflection.ritualManagerClass, "updateIngredient",
                FAReflection.pedestalBEClass, ItemStack.class, FAReflection.essencesDefinitionClass);
        for (Object ped : foundPedestals) {
            if (!filledPedestals.contains(ped)) Reflect.callWithArgs(updateIng, ritualManager, ped, ItemStack.EMPTY, curEssences);
        }
        for (Object ped : filledPedestals) {
            Reflect.callWithArgs(updateIng, ritualManager, ped, pedStack(ped), curEssences);
        }
        Reflect.callWithArgs(Reflect.methodHandle(FAReflection.ritualManagerClass, "updateValidRitual",
                FAReflection.essencesDefinitionClass), ritualManager, curEssences);

        FaRitualHelper.StarterResult starterRes = FaRitualHelper.findRitualStarterItem(materialAccess(), player, storageEndpoint());
        starterFromEndpoint = starterRes.sourceEndpoint() != null ? starterRes.stack() : null;
        ItemStack starterStack = starterRes.stack();
        if (starterStack.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.missing_starter_item"));
            if (shared) rollbackAll(); else rollbackPhysical();
            return false;
        }

        try {
            Object essenceMgr = call0(forge, "getEssenceManager");
            this.essencesStorage = essenceMgr == null ? null : call0(essenceMgr, "getStorage");
            DelegateBooleanConsumer callback = new DelegateBooleanConsumer(this, starterStack, player);
            Object proxy = Proxy.newProxyInstance(FAReflection.booleanConsumerClass.getClassLoader(),
                    new Class<?>[]{ FAReflection.booleanConsumerClass }, callback);
            MethodHandle tryStart = Reflect.methodHandle(FAReflection.ritualManagerClass, "tryStartRitual",
                    FAReflection.essencesStorageClass, FAReflection.booleanConsumerClass);
            if (tryStart == null) throw new IllegalStateException("tryStartRitual missing");
            tryStart.invokeWithArguments(ritualManager, essencesStorage, proxy);
            if (callback.wasCalled && !callback.accepted) {
                if (shared) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.warn.ritual_rejected"));
                    clearFilledPedestals(true);
                    clearMainSlotNoRefund();
                } else {
                    rollbackPhysical();
                }
                returnStarterToSource(starterStack);
                return false;
            }
        } catch (Throwable t) {
            RsiCore.LOGGER.error("[RSI-Batch-FA] tryStartRitual failed", t);
            if (shared) { rollbackAll(); CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed")); }
            else rollbackPhysical();
            returnStarterToSource(starterStack);
            return false;
        }

        FaRitualHelper.consumeRitualStarterUse(materialAccess(), starterStack, player,
                starterFromEndpoint != null ? storageEndpoint() : null);
        starterFromEndpoint = null;
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(ServerLevel level, BlockEntity be) {
        if (ritualManager != null && Boolean.TRUE.equals(call0(ritualManager, "isRitualActive"))) {
            ritualEverSeenActive = true;
            return false;
        }
        if (!ritualEverSeenActive) return false;
        if (!tierUpgradeRitual) return true;
        int currentTier = FaRitualHelper.getForgeTier(level.getBlockState(myPos), be);
        return upgradeTargetTier >= 0 ? currentTier >= upgradeTargetTier : currentTier > upgradeInitialTier;
    }

    @Override public boolean publishesDeclaredGraphOutputs() { return !tierUpgradeRitual; }
    @Override public OperationOutputSource outputSource() { return OperationOutputSource.single(this::takeResult, outputContract()); }

    private ItemStack takeResult(ServerPlayer player) {
        Object res = FaRitualHelper.invoke(ritual, "result");
        if (res != null && FAReflection.createItemResultClass != null && FAReflection.createItemResultClass.isInstance(res)) {
            ItemStack itemResult = (ItemStack) call0(res, "getResult");
            if (itemResult != null && !itemResult.isEmpty()) { clearMainSlotNoRefund(); return itemResult.copy(); }
        }
        if (res != null && FAReflection.upgradeTierResultClass != null && FAReflection.upgradeTierResultClass.isInstance(res)) {
            return ItemStack.EMPTY;
        }
        try {
            int mainSlot = FaRitualHelper.getMainSlot();
            ItemStack slot = FaRitualHelper.getForgeSlot(forge, mainSlot);
            if (!slot.isEmpty()) FaRitualHelper.setForgeSlot(forge, mainSlot, ItemStack.EMPTY);
            return slot;
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        if (starterFromEndpoint != null) {
            ItemStack rem = storageEndpoint() != null ? refundMaterial(player, starterFromEndpoint) : ItemStack.EMPTY;
            if (!rem.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, rem);
            starterFromEndpoint = null;
        }
        rollbackAll();
        resetState();
        starterFromEndpoint = null;
        ritualEverSeenActive = false;
    }

    @Override
    public void cleanup(@NotNull ServerPlayer player) {
        clearFilledPedestals(true);
        clearMainSlotNoRefund();
        resetState();
        starterFromEndpoint = null;
        ritualEverSeenActive = false;
    }

    void rollbackPhysical() { clearFilledPedestals(false); clearMainSlotNoRefund(); }

    void rollbackAll() {
        if (usingSharedLedger) { rollbackPhysical(); return; }
        clearFilledPedestals(true);
        try {
            int mainSlot = FaRitualHelper.getMainSlot();
            ItemStack stack = FaRitualHelper.getForgeSlot(forge, mainSlot);
            if (!stack.isEmpty()) refundToStorageOrPlayer(stack);
            FaRitualHelper.setForgeSlot(forge, mainSlot, ItemStack.EMPTY);
        } catch (Exception ignored) { }
    }

    private void clearFilledPedestals(boolean refund) {
        if (filledPedestals == null) return;
        MethodHandle clear = Reflect.methodHandle(FAReflection.pedestalBEClass, "clearStack", Level.class, boolean.class);
        for (Object ped : filledPedestals) {
            if (refund) {
                ItemStack s = pedStack(ped);
                if (!s.isEmpty()) refundToStorageOrPlayer(s);
            }
            Reflect.callWithArgs(clear, ped, null, false);
        }
    }

    private void clearMainSlotNoRefund() {
        try { FaRitualHelper.setForgeSlot(forge, FaRitualHelper.getMainSlot(), ItemStack.EMPTY); }
        catch (Exception ignored) { }
    }

    private void returnStarterToSource(ItemStack stack) {
        if (!stack.isEmpty() && starterFromEndpoint != null && storageEndpoint() != null) {
            FaRitualHelper.returnStarterToSource(materialAccess(), stack, player, storageEndpoint());
        }
        starterFromEndpoint = null;
    }

    // ── Plan-time warnings ──────────────────────────────────────

    public static List<Component> getPlanWarnings(ServerPlayer player, Recipe<?> recipe,
                                                  @Nullable ResourceLocation dim, @Nullable BlockPos pos) {
        List<Component> warnings = new ArrayList<>();
        if (!(recipe instanceof FaRitualWrapper wrapper) || FAReflection.hephaestusForgeBEClass == null
                || FAReflection.ritualClass == null || FAReflection.essencesDefinitionClass == null) return warnings;
        Object ritual = wrapper.ritual();
        if (ritual == null) return warnings;

        ServerLevel level = dim == null || pos == null ? null : ServerLevelLookup.resolveLevel(player.server, dim, player);
        BlockEntity be = (level != null && level.isLoaded(pos)) ? level.getBlockEntity(pos) : null;
        if (be == null || !FAReflection.hephaestusForgeBEClass.isInstance(be)) {
            BindingStorage.BindingEntry found = findForgeBinding(player);
            if (found != null) {
                dim = found.dim(); pos = found.pos();
                level = ServerLevelLookup.resolveLevel(player.server, dim, player);
                be = (level != null && level.isLoaded(pos)) ? level.getBlockEntity(pos) : null;
            }
        }
        boolean hasForge = be != null && FAReflection.hephaestusForgeBEClass.isInstance(be);
        Object rm = hasForge ? call0(be, "getRitualManager") : null;
        Object requirements = FaRitualHelper.invoke(ritual, "requirements");

        // Essences
        Object ritualEss = FaRitualHelper.invoke(ritual, "essences");
        if (ritualEss != null) {
            if (rm != null) {
                List<Object> mods = FaRitualHelper.collectEnhancerModifiers(rm, ritual);
                if (!mods.isEmpty()) {
                    Object mod = Reflect.callWithArgs(Reflect.methodHandle(
                            FAReflection.essencesDefinitionClass, "applyModifiers", List.class), ritualEss, mods);
                    if (mod != null) ritualEss = mod;
                }
            }
            int[] req = readEssenceQuad(ritualEss);
            int[] cur = hasForge ? readEssenceQuad(call0(be, "getEssences")) : null;
            if (cur != null) {
                String[] keys = { "rsi.fa.warn.insufficient_aureal", "rsi.fa.warn.insufficient_souls",
                        "rsi.fa.warn.insufficient_blood", "rsi.fa.warn.insufficient_experience" };
                for (int i = 0; i < 4; i++) {
                    if (req[i] > 0 && cur[i] < req[i]) warnings.add(Component.translatable(keys[i], req[i], cur[i]));
                }
                Object slotMap = Reflect.read(Reflect.getterHandle(FAReflection.hephaestusForgeBEClass, "SLOT_FROM_ESSENCE_TYPE_MAP"), null);
                if (slotMap instanceof Map<?, ?> map) {
                    for (var e : map.entrySet()) {
                        String typeName = e.getKey().toString();
                        int slot = ((Number) e.getValue()).intValue();
                        int idx = typeName.contains("AUREAL") ? 0 : typeName.contains("SOULS") ? 1
                                : typeName.contains("BLOOD") ? 2 : typeName.contains("EXPERIENCE") ? 3 : -1;
                        if (idx >= 0 && req[idx] > 0 && cur[idx] < req[idx]) {
                            try {
                                if (FaRitualHelper.getForgeSlot(be, slot).isEmpty()) {
                                    warnings.add(Component.translatable("rsi.fa.warn.essence_slot_empty", slot, typeName));
                                }
                            } catch (Exception ignored) { }
                        }
                    }
                }
            } else if (req[0] > 0 || req[1] > 0 || req[2] > 0 || req[3] > 0) {
                warnings.add(Component.translatable("rsi.fa.warn.essence_required", req[0], req[1], req[2], req[3]));
            }
        }

        // Tier & enhancers
        if (requirements == null) {
            warnings.add(Component.translatable("rsi.fa.warn.cant_check_enhancers"));
            return warnings;
        }
        int requiredTier = FaRitualHelper.invokeInt(requirements, "tier");
        if (requiredTier > 1) {
            if (hasForge && level != null && pos != null) {
                int forgeTier = FaRitualHelper.getForgeTier(level.getBlockState(pos), be);
                if (forgeTier < requiredTier) {
                    warnings.add(Component.translatable("rsi.fa.warn.tier_insufficient", requiredTier, forgeTier));
                }
            } else {
                warnings.add(Component.translatable("rsi.fa.warn.tier_required", requiredTier));
            }
        }
        List<?> reqEnhancers = FaRitualHelper.invokeList(requirements, "enhancers");
        if (reqEnhancers == null) {
            warnings.add(Component.translatable("rsi.fa.warn.cant_check_enhancers"));
        } else if (!reqEnhancers.isEmpty()) {
            if (rm != null) {
                List<?> installed = readInstalledEnhancers(rm);
                for (Object holder : reqEnhancers) {
                    Object def = Reflect.extractHolderValue(holder);
                    if (def != null && !containsDef(installed, def)) {
                        warnings.add(Component.translatable("rsi.fa.warn.missing_enhancer", FaRitualHelper.enhancerDefName(def)));
                    }
                }
            } else {
                for (Object holder : reqEnhancers) {
                    Object def = Reflect.extractHolderValue(holder);
                    if (def != null) warnings.add(Component.translatable("rsi.fa.warn.enhancer_required", FaRitualHelper.enhancerDefName(def)));
                }
            }
        }
        return warnings;
    }

    @Nullable private static BindingStorage.BindingEntry findForgeBinding(ServerPlayer player) {
        List<ItemStack> all = new ArrayList<>();
        all.addAll(player.getInventory().items);
        all.addAll(player.getInventory().offhand);
        all.addAll(player.getInventory().armor);
        all.addAll(CuriosAccess.stacks(player));
        for (ItemStack s : all) {
            if (s.isEmpty()) continue;
            for (BindingStorage.BindingEntry e : BindingStorage.getBindings(player.server, s)) {
                if (e.blockKey() != null && e.blockKey().contains("hephaestus_forge")) return e;
            }
        }
        return null;
    }

    private static int[] readEssenceQuad(@Nullable Object ess) {
        if (ess == null) return new int[4];
        return new int[]{
                FaRitualHelper.invokeInt(ess, "aureal"), FaRitualHelper.invokeInt(ess, "souls"),
                FaRitualHelper.invokeInt(ess, "blood"), FaRitualHelper.invokeInt(ess, "experience")
        };
    }

    @Nullable private static List<?> readInstalledEnhancers(Object rm) {
        Object ea = Reflect.read(Reflect.getterHandle(FAReflection.ritualManagerClass, "enhancerAccessor"), rm);
        return ea == null ? null : (List<?>) call0(ea, "getEnhancers");
    }

    private static boolean containsDef(@Nullable List<?> installed, Object def) {
        if (installed == null) return false;
        for (Object e : installed) if (e == def || def.equals(e)) return true;
        return false;
    }

    private static ItemStack pedStack(Object ped) {
        Object v = call0(ped, "getStack");
        return v instanceof ItemStack s ? s : ItemStack.EMPTY;
    }

    @Nullable private static Object call0(@Nullable Object target, String method) {
        return target == null ? null : Reflect.call(Reflect.methodHandle(target.getClass(), method), target);
    }

    static final class DelegateBooleanConsumer implements InvocationHandler {
        private final FaBatchDelegate delegate;
        boolean accepted;
        boolean wasCalled;

        DelegateBooleanConsumer(FaBatchDelegate delegate) { this(delegate, null, null); }
        DelegateBooleanConsumer(FaBatchDelegate delegate, @Nullable ItemStack starterStack, @Nullable ServerPlayer starterPlayer) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if ("accept".equals(method.getName()) && args.length == 1 && args[0] instanceof Boolean success) {
                wasCalled = true;
                accepted = success;
                if (success) delegate.ritualEverSeenActive = true;
            }
            return null;
        }
    }
}
