package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.crafting.endpoint.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.util.SharedText;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;

import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.storage.StorageRestockSupport;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.TagParser;
import net.minecraftforge.common.util.FakePlayer;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.ProtectionChecker;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.batch.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.*;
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
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player == null || player instanceof FakePlayer) {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> {
            try {
                tryCraft(player, packet.ritualId, packet.dim, packet.pos);
            } catch (Exception | LinkageError e) {
                RSIntegrationMod.LOGGER.error("[RSI-FA] Ritual craft failed for {}:", packet.ritualId, e);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
            }
        });
        context.setPacketHandled(true);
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
        CraftStorageEndpoint endpoint = CraftEndpointSelection.resolveEndpointForCraft(
                player, level.dimension(), pos).orElse(null);
        if (RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            Map<StackKey, Long> available = MaterialSources.listAllAvailable(player, endpoint);
            List<String> missing = new ArrayList<>();
            CraftPlanGraph prefix;
            try {
                prefix = CraftPlanningApplicationService.planImmediateMaterials(needed, available, level, missing);
            } catch (CraftingPlanningTimeoutException timeout) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
                return;
            } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return;
            } catch (CancellationException stale) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                return;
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
        ServerLevel level = resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.dim_not_found"));
            return null;
        }

        Object ritual = FaRitualHelper.getRitualById(ritualId, level);
        if (ritual == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.ritual_not_found", ritualId.toString()));
            return null;
        }

        // 访问远程祭坛前核对绑定。
        if (dim != null) {
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, dim);
            if (!AltarBindingRegistry.isBound(key, pos, player)) {
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.not_bound"));
                return null;
            }
        }

        if (!level.hasChunkAt(pos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.chunk_unloaded"));
            return null;
        }
        if (!ProtectionChecker.canInteract(player, level, pos)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.error.protection_denied"));
            return null;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || !FAReflection.hephaestusForgeBEClass.isInstance(be)) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.forge_not_found"));
            return null;
        }

        BlockState state = level.getBlockState(pos);

        // 检查锻炉等级。
        int forgeTier = FaRitualHelper.getForgeTier(state, be);
        int requiredTier = FaRitualHelper.getRitualRequiredTier(ritual);
        if (forgeTier < requiredTier) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.tier_insufficient", requiredTier, forgeTier));
            return null;
        }

        // 升级仪式要求锻炉当前等级精确匹配。
        try {
            Object result = FaRitualHelper.invoke(ritual, "result");
            if (result != null && FAReflection.upgradeTierResultClass.isInstance(result)) {
                int upgradeReqTier = FaRitualHelper.readUpgradeRequiredTier(result);
                if (upgradeReqTier >= 0 && forgeTier != upgradeReqTier) {
                    CraftChatNotifier.sendError(player, Component.translatable(
                            "rsi.fa.error.tier_exact_required", upgradeReqTier, forgeTier));
                    return null;
                }
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI-FA] Reflection probe failed", e); }

        // 确认没有正在进行的仪式。
        Object ritualManager = FaRitualHelper.invoke(be, "getRitualManager");
        if (ritualManager == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.ritual_manager"));
            return null;
        }
        try {
            Boolean active = (Boolean) Reflect.getMethodOrThrow(FAReflection.ritualManagerClass, "isRitualActive", "isRitualActive").invoke(ritualManager);
            if (Boolean.TRUE.equals(active)) {
                CraftChatNotifier.sendWarn(player, Component.translatable("rsi.fa.warn.ritual_active"));
                return null;
            }
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }

        // 检查所需强化器。
        try {
            Object requirements = FaRitualHelper.invoke(ritual, "requirements");
            if (requirements != null) {
                List<?> requiredEnhancers = FaRitualHelper.invokeList(requirements, "enhancers");
                if (requiredEnhancers != null && !requiredEnhancers.isEmpty()) {
                    Field accessorField = Reflect.findField(
                            FAReflection.ritualManagerClass, "enhancerAccessor").orElse(null);
                    List<?> installedEnhancers = null;
                    if (accessorField != null) {
                        accessorField.setAccessible(true);
                        Object ea = accessorField.get(ritualManager);
                        if (ea != null) {
                            installedEnhancers = (List<?>) Reflect.getMethodOrThrow(FAReflection.enhancerAccessorClass, "getEnhancers", "getEnhancers").invoke(ea);
                        }
                    }
                    for (Object holder : requiredEnhancers) {
                        Object reqDef = Reflect.extractHolderValue(holder);
                        if (reqDef == null) continue;
                        boolean found = false;
                        if (installedEnhancers != null) {
                            for (Object e : installedEnhancers) {
                                if (e == reqDef || e.equals(reqDef)) { found = true; break; }
                            }
                        }
                        if (!found) {
                            CraftChatNotifier.sendError(player, Component.translatable(
                                    "rsi.fa.error.missing_enhancer", reqDef.toString()));
                            return null;
                        }
                    }
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-FA] Enhancer check failed", e);
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.fa.error.enhancer_check_failed", e.toString()));
            return null;
        }

        if (!FaRitualHelper.checkEssences(player, ritual, be, ritualManager)) return null;
        return new VerifiedAltar(level, be, ritual, ritualManager);
    }

    private static void prepareRitual(ServerPlayer player, ResourceLocation ritualId, BlockPos pos,
            VerifiedAltar altar, @Nullable CraftStorageEndpoint endpoint) {
        ServerLevel level = altar.level();
        ResourceKey<Level> altarDim = level.dimension();
        BlockEntity be = altar.forge();
        Object ritual = altar.ritual();
        Object ritualManager = altar.manager();

        // 重新检查基座是否可用。
        List<Object> pedestals = FaRitualHelper.findPedestals(pos, level);
        if (pedestals == null) {
            CraftChatNotifier.sendError(player, SharedText.RITUAL_PEDESTALS_NOT_FOUND.text());
            return;
        }

        List<Object> emptyPedestals = new ArrayList<>();
        for (Object ped : pedestals) {
            try {
                ItemStack stack = (ItemStack) Reflect.getMethodOrThrow(FAReflection.pedestalBEClass, "getStack", "getStack").invoke(ped);
                if (stack.isEmpty()) {
                    emptyPedestals.add(ped);
                }
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
        }

        // 读取本次仪式的现行材料条件。
        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        Ingredient mainIng = (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient");
        int inputEntryCount = inputs != null ? inputs.size() : 0;

        int totalSlotsNeeded = 0;
        int[] inputAmounts = new int[inputEntryCount];
        for (int i = 0; i < inputEntryCount; i++) {
            int amt = (int) FaRitualHelper.invoke(inputs.get(i), "amount");
            inputAmounts[i] = amt;
            totalSlotsNeeded += amt;
        }
        if (totalSlotsNeeded > emptyPedestals.size()) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.pedestals_insufficient", totalSlotsNeeded, emptyPedestals.size()));
            return;
        }

        // 使用新账本逐项核验并预留现货。
        if (endpoint == null) endpoint = StorageRestockSupport.resolve(player).orElse(null);

        List<Object> filledPedestals = new ArrayList<>();
        ItemStack mainTemplate = ItemStack.EMPTY;
        List<ItemStack> inputTemplates = new ArrayList<>();
        try (ExtractionLedger ledger = ExtractionLedger.external()) {
            ledger.setStorageEndpoint(endpoint);
            if (mainIng != null && !mainIng.isEmpty()) {
                mainTemplate = MaterialAccess.ensureMaterialAvailable(player, altarDim, pos, mainIng, 1, ledger);
                if (mainTemplate.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials",
                            CraftingText.describeIngredient(mainIng)));
                    return;
                }
            }

            for (int i = 0; i < inputEntryCount; i++) {
                Object ri = inputs.get(i);
                Ingredient ing = (Ingredient) FaRitualHelper.invoke(ri, "ingredient");
                int amt = inputAmounts[i];
                if (ing == null) continue;
                ItemStack t = MaterialAccess.ensureMaterialAvailable(player, altarDim, pos, ing, amt, ledger);
                if (t.isEmpty()) {
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.missing_materials",
                            CraftingText.describeIngredient(ing)));
                    return;
                }
                inputTemplates.add(t);
            }

            // 材料齐备后才放入祭坛与基座。
            try {
                if (!mainTemplate.isEmpty()) {
                    int mainSlot = FaRitualHelper.getMainSlot();
                    FaRitualHelper.setForgeSlot(be, mainSlot, mainTemplate);
                }

                int pedIdx = 0;
                for (int i = 0; i < inputEntryCount && i < inputTemplates.size(); i++) {
                    ItemStack template = inputTemplates.get(i);
                    int amt = inputAmounts[i];
                    for (int p = 0; p < amt && p < template.getCount(); p++) {
                        ItemStack single = template.copy();
                        single.setCount(1);
                        Object ped = emptyPedestals.get(pedIdx++);
                        Reflect.getMethodOrThrow(FAReflection.pedestalBEClass, "setStackAndSync", "setStackAndSync", ItemStack.class)
                                .invoke(ped, single);
                        filledPedestals.add(ped);
                    }
                }
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.error("[RSI-FA] Placement failed for ritual {}:", ritualId, e);
                rollbackAll(player, be, filledPedestals, endpoint);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.generic.error.prepare_failed"));
                return;
            }

            // 更新仪式管理器中的材料缓存。
            try {
                Object curEssences = Reflect.getMethodOrThrow(FAReflection.hephaestusForgeBEClass, "getEssences", "getEssences").invoke(be);
                Method updateIngredient = Reflect.getMethodOrThrow(FAReflection.ritualManagerClass, "updateIngredient", "updateIngredient",
                        FAReflection.pedestalBEClass, ItemStack.class, FAReflection.essencesDefinitionClass);
                for (Object ped : pedestals) {
                    if (!filledPedestals.contains(ped)) {
                        updateIngredient.invoke(ritualManager, ped, ItemStack.EMPTY, curEssences);
                    }
                }
                for (Object ped : filledPedestals) {
                    ItemStack stack = (ItemStack) Reflect.getMethodOrThrow(FAReflection.pedestalBEClass, "getStack", "getStack").invoke(ped);
                    updateIngredient.invoke(ritualManager, ped, stack, curEssences);
                }
                Reflect.getMethodOrThrow(FAReflection.ritualManagerClass, "updateValidRitual", "updateValidRitual", FAReflection.essencesDefinitionClass)
                        .invoke(ritualManager, curEssences);
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.debug("[RSI-FA] cachedIngredients/updateValidRitual failed", e);
            }

            // 查找可用的仪式启动道具。
            final FaRitualHelper.StarterResult starterResult =
                    FaRitualHelper.findRitualStarterItem(MaterialAccess.EXTERNAL, player, endpoint);
            final ItemStack starterStack = starterResult.stack();
            final CraftStorageEndpoint starterEndpoint = starterResult.sourceEndpoint();
            if (starterStack.isEmpty()) {
                RSIntegrationMod.LOGGER.debug("[RSI-FA] tryCraft: no usable RitualStarterItem in inventory or RS");
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.missing_starter_item"));
                rollbackAll(player, be, filledPedestals, endpoint);
                return;
            }

            // 扣除预留材料后才请求启动仪式。
            if (!ledger.commitToEndpoint(endpoint, player)) {
                RSIntegrationMod.LOGGER.error("[RSI-FA] Ledger commit failed for ritual {}", ritualId);
                rollbackAll(player, be, filledPedestals, endpoint);
                if (starterEndpoint != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEndpoint);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                return;
            }

            // 启动仪式。
            try {
                Object essenceMgr = Reflect.getMethodOrThrow(FAReflection.hephaestusForgeBEClass, "getEssenceManager", "getEssenceManager").invoke(be);
                Object essencesStorage = Reflect.getMethodOrThrow(FAReflection.essenceManagerClass, "getStorage", "getStorage").invoke(essenceMgr);
                BooleanConsumerProxy callback = new BooleanConsumerProxy(
                        player, be, filledPedestals, starterStack);
                Object proxy = Proxy.newProxyInstance(
                        FAReflection.booleanConsumerClass.getClassLoader(),
                        new Class<?>[]{FAReflection.booleanConsumerClass},
                        callback);

                Reflect.getMethodOrThrow(FAReflection.ritualManagerClass, "tryStartRitual", "tryStartRitual", FAReflection.essencesStorageClass, FAReflection.booleanConsumerClass)
                        .invoke(ritualManager, essencesStorage, proxy);

                if (callback.rejected) {
                    RSIntegrationMod.LOGGER.debug("[RSI-FA] tryStartRitual: ritual rejected by forge");
                    rollbackAll(player, be, filledPedestals, endpoint);
                    if (starterEndpoint != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEndpoint);
                    CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.warn.ritual_rejected"));
                    return;
                }
            } catch (InvocationTargetException e) {
                Throwable root = e.getCause() != null ? e.getCause() : e;
                RSIntegrationMod.LOGGER.error("[RSI-FA] tryStartRitual failed — forge rejected", root);
                rollbackAll(player, be, filledPedestals, endpoint);
                if (starterEndpoint != null) FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEndpoint);
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                return;
            } catch (Exception e) {
                RSIntegrationMod.LOGGER.error("[RSI-FA] Failed to start ritual {}:", ritualId, e);
                rollbackAll(player, be, filledPedestals, endpoint);
                if (starterEndpoint != null) {
                    FaRitualHelper.returnStarterToSource(MaterialAccess.EXTERNAL, starterStack, player, starterEndpoint);
                }
                CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.craft_failed"));
                return;
            }

            // 只有仪式成功启动才扣道具耐久。
            FaRitualHelper.consumeRitualStarterUse(MaterialAccess.EXTERNAL, starterStack, player, starterEndpoint);

            Object result = FaRitualHelper.invoke(FaRitualHelper.invoke(ritual, "result"), "getResult");
            Component resultName = Component.literal("???");
            if (result instanceof ItemStack rs && !rs.isEmpty()) {
                resultName = rs.getDisplayName();
            }
            player.displayClientMessage(Component.translatable("rsi.fa.info.ritual_started", resultName), true);
            RSIntegrationMod.LOGGER.debug("[RSI-FA] Player {} started FA ritual '{}'",
                    player.getName().getString(), ritualId);
        }
    }

    private static List<ItemStack> collectNeededItems(Object ritual) {
        List<ItemStack> result = new ArrayList<>();
        Ingredient mainIng = (Ingredient) FaRitualHelper.invoke(ritual, "mainIngredient");
        if (mainIng != null) {
            ItemStack[] options = mainIng.getItems();
            if (options.length > 0 && !options[0].isEmpty()) {
                result.add(options[0].copyWithCount(1));
            }
        }
        List<?> inputs = FaRitualHelper.invokeList(ritual, "inputs");
        if (inputs != null) {
            for (Object ri : inputs) {
                Ingredient ing = (Ingredient) FaRitualHelper.invoke(ri, "ingredient");
                int amt = (int) FaRitualHelper.invoke(ri, "amount");
                if (ing != null) {
                    ItemStack[] options = ing.getItems();
                    if (options.length > 0 && !options[0].isEmpty()) {
                        result.add(options[0].copyWithCount(amt));
                    }
                }
            }
        }
        return result;
    }

    private static ServerLevel resolveLevel(MinecraftServer server, ResourceLocation dim,
                                            ServerPlayer player) {
        return ServerLevelLookup.resolveLevel(server, dim, player);
    }

    private static void rollbackAll(ServerPlayer player, Object forge,
                                     List<Object> filledPedestals,
                                     @Nullable CraftStorageEndpoint endpoint) {
        for (Object ped : filledPedestals) {
            try {
                ItemStack stack = (ItemStack) Reflect.getMethodOrThrow(FAReflection.pedestalBEClass, "getStack", "getStack").invoke(ped);
                if (stack != null && !stack.isEmpty()) {
                    ItemStack leftover = endpoint == null ? stack
                            : CraftStorageEndpoint.insertInternal(endpoint, player, stack, false)
                            .remainder().orElse(ItemStack.EMPTY);
                    if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
                }
                Reflect.getMethodOrThrow(FAReflection.pedestalBEClass, "clearStack", "clearStack", Level.class, boolean.class)
                        .invoke(ped, null, false);
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
        }
        try {
            int mainSlot = FaRitualHelper.getMainSlot();
            ItemStack stack = FaRitualHelper.getForgeSlot(forge, mainSlot);
            if (!stack.isEmpty()) {
                ItemStack leftover = endpoint == null ? stack
                        : CraftStorageEndpoint.insertInternal(endpoint, player, stack, false)
                        .remainder().orElse(ItemStack.EMPTY);
                if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
            }
            FaRitualHelper.setForgeSlot(forge, mainSlot, ItemStack.EMPTY);
        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
    }


    private static final class BooleanConsumerProxy implements InvocationHandler {
        private final ServerPlayer player;
        private final Object forge;
        private final List<Object> filledPedestals;
        private final ItemStack starterStack;
        boolean rejected;

        BooleanConsumerProxy(ServerPlayer player, Object forge,
                             List<Object> filledPedestals,
                             @Nullable ItemStack starterStack) {
            this.player = player;
            this.forge = forge;
            this.filledPedestals = filledPedestals;
            this.starterStack = starterStack;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            if (method.getName().equals("accept") && args.length == 1 && args[0] instanceof Boolean success) {
                if (Boolean.TRUE.equals(success)) {
                    // 账本提交成功后再扣除启动道具耐久。
                } else {
                    rejected = true;
                }
            }
            return null;
        }
    }
}
