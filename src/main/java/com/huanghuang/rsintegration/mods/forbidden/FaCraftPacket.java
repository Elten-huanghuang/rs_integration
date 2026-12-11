package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

public final class FaCraftPacket {

    private final ResourceLocation ritualId;
    private final ResourceLocation dim;
    private final BlockPos pos;

    public FaCraftPacket(ResourceLocation ritualId, @Nullable ResourceLocation dim, BlockPos pos) {
        this.ritualId = ritualId;
        this.dim = dim;
        this.pos = pos;
    }

    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(ritualId);
        buf.writeBoolean(dim != null);
        if (dim != null) buf.writeResourceLocation(dim);
        buf.writeBlockPos(pos);
    }

    public static FaCraftPacket decode(FriendlyByteBuf buf) {
        ResourceLocation id = buf.readResourceLocation();
        ResourceLocation d = buf.readBoolean() ? buf.readResourceLocation() : null;
        return new FaCraftPacket(id, d, buf.readBlockPos());
    }

    public static void handle(FaCraftPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context ctx = contextSupplier.get();
        ServerPlayer player = ctx.getSender();
        if (player != null && !(player instanceof FakePlayer)) {
            ctx.enqueueWork(() -> {
                try { tryCraft(player, packet.ritualId, packet.dim, packet.pos); }
                catch (Exception | LinkageError e) {
                    RsiCore.LOGGER.error("[RSI-FA] Ritual craft failed for {}:", packet.ritualId, e);
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                }
            });
        }
        ctx.setPacketHandled(true);
    }

    static void tryCraft(ServerPlayer player, ResourceLocation ritualId,
                         @Nullable ResourceLocation dim, BlockPos pos) {
        VerifiedAltar altar = verifyAltar(player, ritualId, dim, pos);
        if (altar == null) return;
        ServerLevel level = altar.level();
        List<ItemStack> needed = collectNeededItems(altar.ritual());
        if (needed.isEmpty()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.no_materials_required"));
            return;
        }
        CraftStorageEndpoint endpoint = CraftEndpointSelection.resolveEndpointForCraft(player, level.dimension(), pos).orElse(null);
        if (RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            Map<StackKey, Long> available = MaterialSources.listAllAvailable(player, endpoint);
            List<String> missing = new ArrayList<>();
            CraftPlanGraph prefix;
            try {
                prefix = CraftPlanningApplicationService.planImmediateMaterials(needed, available, level, missing);
            } catch (CraftingPlanningTimeoutException t) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit"); return;
            } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException u) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy"); return;
            } catch (CancellationException s) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled"); return;
            }
            if (!missing.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials",
                        CraftingText.formatMissingSummary(missing)));
                return;
            }
            if (!prefix.nodes().isEmpty()) {
                int mainSlot = FaRitualHelper.getMainSlot();
                ItemStack previousMain = FaRitualHelper.getForgeSlot(altar.forge(), mainSlot).copy();
                CraftChatNotifier.sendInfo(player, "rsi.generic.info.auto_crafting", prefix.nodes().size());
                if (!CraftExecutionService.completeImmediateMaterials(player, prefix, endpoint)) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.auto_craft_failed"));
                    return;
                }
                MaterialSources.invalidateFor(player, endpoint);
                VerifiedAltar current = verifyAltar(player, ritualId, dim, pos);
                if (current == null) return;
                if (current.forge() != altar.forge() || current.ritual() != altar.ritual()
                        || !ItemStack.matches(previousMain, FaRitualHelper.getForgeSlot(current.forge(), mainSlot))) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.prepare_failed"));
                    return;
                }
                altar = current;
            }
        }
        prepareRitual(player, ritualId, pos, altar, endpoint);
    }

    private record VerifiedAltar(ServerLevel level, BlockEntity forge, Object ritual, Object manager) {}

    @Nullable
    private static VerifiedAltar verifyAltar(ServerPlayer player, ResourceLocation ritualId,
                                             @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) return err(player, "rsi.generic.error.dim_not_found");
        Object ritual = FaRitualHelper.getRitualById(ritualId, level);
        if (ritual == null) return err(player, "rsi.fa.error.ritual_not_found", ritualId.toString());
        if (dim != null && !AltarBindingRegistry.isBound(ResourceKey.create(Registries.DIMENSION, dim), pos, player)) {
            return err(player, "rsi.generic.error.not_bound");
        }
        if (!level.hasChunkAt(pos)) return err(player, "rsi.error.chunk_unloaded");
        if (!ProtectionChecker.canInteract(player, level, pos)) return err(player, "rsi.error.protection_denied");
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !FAReflection.hephaestusForgeBEClass.isInstance(be)) return err(player, "rsi.fa.error.forge_not_found");

        int forgeTier = FaRitualHelper.getForgeTier(level.getBlockState(pos), be);
        int reqTier = FaRitualHelper.getRitualRequiredTier(ritual);
        if (forgeTier < reqTier) return err(player, "rsi.fa.error.tier_insufficient", reqTier, forgeTier);

        Object result = FaRitualHelper.invoke(ritual, "result");
        if (result != null && FAReflection.upgradeTierResultClass != null && FAReflection.upgradeTierResultClass.isInstance(result)) {
            int upgradeReq = FaRitualHelper.readUpgradeRequiredTier(result);
            if (upgradeReq >= 0 && forgeTier != upgradeReq) {
                return err(player, "rsi.fa.error.tier_exact_required", upgradeReq, forgeTier);
            }
        }

        Object rm = FaRitualHelper.invoke(be, "getRitualManager");
        if (rm == null) return err(player, "rsi.fa.error.ritual_manager");
        if (Boolean.TRUE.equals(FaRitualHelper.invoke(rm, "isRitualActive"))) {
            CraftChatNotifier.sendWarn(player, Component.translatable("rsi.fa.warn.ritual_active"));
            return null;
        }

        Object requirements = FaRitualHelper.invoke(ritual, "requirements");
        List<?> reqEnhancers = requirements == null ? null : FaRitualHelper.invokeList(requirements, "enhancers");
        if (reqEnhancers != null && !reqEnhancers.isEmpty()) {
            Object ea = Reflect.read(Reflect.getterHandle(FAReflection.ritualManagerClass, "enhancerAccessor"), rm);
            List<?> installed = ea == null ? null : FaRitualHelper.invokeList(ea, "getEnhancers");
            for (Object holder : reqEnhancers) {
                Object def = Reflect.extractHolderValue(holder);
                if (def == null) continue;
                boolean found = false;
                if (installed != null) for (Object e : installed) if (e == def || def.equals(e)) { found = true; break; }
                if (!found) return err(player, "rsi.fa.error.missing_enhancer", def.toString());
            }
        }
        return FaRitualHelper.checkEssences(player, ritual, be, rm) ? new VerifiedAltar(level, be, ritual, rm) : null;
    }

    @Nullable private static VerifiedAltar err(ServerPlayer player, String key, Object... args) {
        CraftChatNotifier.sendError(player, Component.translatable(key, args));
        return null;
    }

    private static void prepareRitual(ServerPlayer player, ResourceLocation ritualId, BlockPos pos,
                                      VerifiedAltar altar, @Nullable CraftStorageEndpoint endpoint) {
        ServerLevel level = altar.level();
        ResourceKey<Level> altarDim = level.dimension();
        BlockEntity be = altar.forge();
        Object ritual = altar.ritual();
        Object rm = altar.manager();

        List<Object> pedestals = FaRitualHelper.findPedestals(pos, level);
        if (pedestals == null) { CraftChatNotifier.sendError(player, SharedText.RITUAL_PEDESTALS_NOT_FOUND.text()); return; }
        List<Object> emptyPedestals = new ArrayList<>();
        for (Object ped : pedestals) {
            Object s = FaRitualHelper.invoke(ped, "getStack");
            if (s instanceof ItemStack st && st.isEmpty()) emptyPedestals.add(ped);
        }

        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        Ingredient mainIng = (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient");
        int entryCount = inputs == null ? 0 : inputs.size();
        int[] amounts = new int[entryCount];
        int totalSlots = 0;
        for (int i = 0; i < entryCount; i++) {
            amounts[i] = FaRitualHelper.invokeInt(inputs.get(i), "amount");
            totalSlots += amounts[i];
        }
        if (totalSlots > emptyPedestals.size()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.pedestals_insufficient", totalSlots, emptyPedestals.size()));
            return;
        }

        if (endpoint == null) endpoint = StorageRestockSupport.resolve(player).orElse(null);
        List<Object> filledPedestals = new ArrayList<>();
        ItemStack mainTemplate = ItemStack.EMPTY;
        List<ItemStack> inputTemplates = new ArrayList<>();
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setStorageEndpoint(endpoint);
            if (mainIng != null && !mainIng.isEmpty()) {
                mainTemplate = MaterialAccess.ensureMaterialAvailable(player, altarDim, pos, mainIng, 1, ledger);
                if (mainTemplate.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials", CraftingText.describeIngredient(mainIng)));
                    return;
                }
            }
            for (int i = 0; i < entryCount; i++) {
                Ingredient ing = (Ingredient) FaRitualHelper.invoke(inputs.get(i), "ingredient");
                if (ing == null) continue;
                ItemStack t = MaterialAccess.ensureMaterialAvailable(player, altarDim, pos, ing, amounts[i], ledger);
                if (t.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials", CraftingText.describeIngredient(ing)));
                    return;
                }
                inputTemplates.add(t);
            }

            MethodHandle setPed = Reflect.methodHandle(FAReflection.pedestalBEClass, "setStackAndSync", ItemStack.class);
            try {
                if (!mainTemplate.isEmpty()) FaRitualHelper.setForgeSlot(be, FaRitualHelper.getMainSlot(), mainTemplate);
                int pedIdx = 0;
                for (int i = 0; i < entryCount && i < inputTemplates.size(); i++) {
                    ItemStack t = inputTemplates.get(i);
                    for (int p = 0; p < amounts[i] && p < t.getCount(); p++) {
                        Object ped = emptyPedestals.get(pedIdx++);
                        Reflect.callWithArgs(setPed, ped, t.copyWithCount(1));
                        filledPedestals.add(ped);
                    }
                }
            } catch (Exception e) {
                rollbackAll(player, be, filledPedestals, endpoint);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.prepare_failed"));
                return;
            }

            Object curEss = FaRitualHelper.invoke(be, "getEssences");
            MethodHandle updateIng = Reflect.methodHandle(FAReflection.ritualManagerClass, "updateIngredient",
                    FAReflection.pedestalBEClass, ItemStack.class, FAReflection.essencesDefinitionClass);
            for (Object ped : pedestals) {
                if (!filledPedestals.contains(ped)) Reflect.callWithArgs(updateIng, rm, ped, ItemStack.EMPTY, curEss);
            }
            for (Object ped : filledPedestals) {
                Object st = FaRitualHelper.invoke(ped, "getStack");
                Reflect.callWithArgs(updateIng, rm, ped, st instanceof ItemStack is ? is : ItemStack.EMPTY, curEss);
            }
            Reflect.callWithArgs(Reflect.methodHandle(FAReflection.ritualManagerClass, "updateValidRitual",
                    FAReflection.essencesDefinitionClass), rm, curEss);

            FaRitualHelper.StarterResult starterRes = FaRitualHelper.findRitualStarterItem(MaterialAccess.EXTERNAL, player, endpoint);
            ItemStack starterStack = starterRes.stack();
            CraftStorageEndpoint starterEp = starterRes.sourceEndpoint();
            if (starterStack.isEmpty()) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.missing_starter_item"));
                rollbackAll(player, be, filledPedestals, endpoint);
                return;
            }
            if (!ledger.commitToEndpoint(endpoint, player)) {
                rollbackAll(player, be, filledPedestals, endpoint);
                if (starterEp != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEp);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                return;
            }

            boolean[] rejected = {false};
            try {
                Object essenceMgr = FaRitualHelper.invoke(be, "getEssenceManager");
                Object storage = essenceMgr == null ? null : FaRitualHelper.invoke(essenceMgr, "getStorage");
                Object proxy = Proxy.newProxyInstance(FAReflection.booleanConsumerClass.getClassLoader(),
                        new Class<?>[]{ FAReflection.booleanConsumerClass },
                        (p, m, a) -> { if ("accept".equals(m.getName()) && a.length == 1 && Boolean.FALSE.equals(a[0])) rejected[0] = true; return null; });
                MethodHandle tryStart = Reflect.methodHandle(FAReflection.ritualManagerClass, "tryStartRitual",
                        FAReflection.essencesStorageClass, FAReflection.booleanConsumerClass);
                if (tryStart == null) throw new IllegalStateException("tryStartRitual missing");
                tryStart.invokeWithArguments(rm, storage, proxy);
                if (rejected[0]) {
                    rollbackAll(player, be, filledPedestals, endpoint);
                    if (starterEp != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEp);
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.warn.ritual_rejected"));
                    return;
                }
            } catch (Throwable t) {
                RsiCore.LOGGER.error("[RSI-FA] Failed to start ritual {}:", ritualId, t);
                rollbackAll(player, be, filledPedestals, endpoint);
                if (starterEp != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEp);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                return;
            }

            FaRitualHelper.consumeRitualStarterUse(MaterialAccess.EXTERNAL, starterStack, player, starterEp);
            Object res = FaRitualHelper.invoke(FaRitualHelper.invoke(ritual, "result"), "getResult");
            Component name = res instanceof ItemStack rs && !rs.isEmpty() ? rs.getDisplayName() : Component.literal("???");
            player.displayClientMessage(Component.translatable("rsi.fa.info.ritual_started", name), true);
        }
    }

    private static List<ItemStack> collectNeededItems(Object ritual) {
        List<ItemStack> result = new ArrayList<>();
        addFirst(result, (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient"), 1);
        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        if (inputs != null) {
            for (Object ri : inputs) {
                addFirst(result, (Ingredient) FaRitualHelper.invoke(ri, "ingredient"), FaRitualHelper.invokeInt(ri, "amount"));
            }
        }
        return result;
    }

    private static void addFirst(List<ItemStack> out, @Nullable Ingredient ing, int amt) {
        if (ing == null || amt <= 0) return;
        ItemStack[] opts = ing.getItems();
        if (opts.length > 0 && !opts[0].isEmpty()) out.add(opts[0].copyWithCount(amt));
    }

    private static void rollbackAll(ServerPlayer player, Object forge, List<Object> filledPedestals,
                                    @Nullable CraftStorageEndpoint endpoint) {
        MethodHandle clear = Reflect.methodHandle(FAReflection.pedestalBEClass, "clearStack", Level.class, boolean.class);
        for (Object ped : filledPedestals) {
            Object st = FaRitualHelper.invoke(ped, "getStack");
            if (st instanceof ItemStack stack && !stack.isEmpty()) returnToEndpointOrPlayer(player, endpoint, stack);
            Reflect.callWithArgs(clear, ped, null, false);
        }
        int mainSlot = FaRitualHelper.getMainSlot();
        ItemStack main = FaRitualHelper.getForgeSlot(forge, mainSlot);
        if (!main.isEmpty()) returnToEndpointOrPlayer(player, endpoint, main);
        FaRitualHelper.setForgeSlot(forge, mainSlot, ItemStack.EMPTY);
    }

    private static void returnToEndpointOrPlayer(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint, ItemStack stack) {
        ItemStack leftover = endpoint == null ? stack
                : CraftStorageEndpoint.insertInternal(endpoint, player, stack, false).remainder().orElse(ItemStack.EMPTY);
        if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
    }
}
