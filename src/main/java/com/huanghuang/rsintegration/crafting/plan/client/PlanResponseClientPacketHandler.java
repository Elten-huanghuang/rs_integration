package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;

import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.CraftClientChat;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;

@OnlyIn(Dist.CLIENT)
public final class PlanResponseClientPacketHandler {
    /** 相同失败提示的最小间隔，避免预览连续重算时刷屏。 */
    private static final long DUPLICATE_MESSAGE_WINDOW_MS = 3000L;
    private static String lastErrorMessage;
    private static long lastErrorMessageAt;
    private static Map<String, ResourceLocation> descriptionItemIds = Map.of();
    private static int descriptionItemRegistrySize = -1;

    private PlanResponseClientPacketHandler() {}

    public static void handle(PlanResponse plan, long requestId) {
        long replacedPreview = PlanBackgroundClient.takeRequote(requestId);
        if (replacedPreview == 0L) {
            if (!PlanningProgressTracker.acceptsResponse(requestId)) return;
            if (requestId > 0L && !PlanningProgressTracker.isSelected(requestId)) {
                PlanBackgroundClient.detach(requestId);
            }
        }
        RsiCore.LOGGER.debug(
                "[RSI-PlanPkt] enqueueWork running on client thread: recipeId={}",
                plan.recipeId());
        // 成功、失败和取消都必须结束本地 loading，不能只处理成功响应。
        PlanningProgressTracker.responseReceived(requestId);
        // 空目标的错误包不打开计划页；有明确目标的缺料计划仍可展示。
        if (!plan.success()
                && (plan.recipeId() == null || plan.recipeId().isEmpty())
                && plan.targetResult().isEmpty()) {
            if (replacedPreview > 0L) PlanBackgroundClient.dismiss(replacedPreview);
            var mc = Minecraft.getInstance();
            // 页面内的候选切换必须把错误交回页面状态机，才能回滚这次草稿选择并
            // 重开原节点。旧实现只发聊天栏消息，pending 选择会永久残留。
            CraftingPlanScreen existing = CraftingPlanScreen.current();
            if (existing != null) {
                if (existing.acceptResponse(requestId, plan)) return;
                // 其他独立任务的失败仍需提示；已取消请求已在入口过滤。
            }
            if (mc.player != null) {
                Component message = firstDiagnosticMessage(plan)
                        .orElseGet(() -> plan.modWarnings().isEmpty()
                                ? Component.translatable("rsi.generic.error.craft_failed_generic")
                                : plan.modWarnings().get(0));
                if (!isDuplicateMessage(message)) {
                    CraftClientChat.sendError(message);
                }
            }
            return;
        }
        List<String> missing = localizeItemNames(plan.missing());
        String targetName = plan.isQuestSubmission() || plan.targetResult().isEmpty()
                ? plan.targetName()
                : plan.displayTargetResult().getHoverName().getString();
        PlanResponse localized = new PlanResponse(
                plan.success(), targetName, plan.targetResult(), plan.steps(), plan.materials(), missing,
                plan.recipeId(), plan.executionModTypeId(), plan.executionDim(), plan.executionPosX(),
                plan.executionPosY(), plan.executionPosZ(), plan.modWarnings(), plan.repeatCount(),
                plan.embersCode(), plan.embersAspectNames(), plan.embersInputNames(), plan.embersSeed(),
                plan.embersCanInfer(), plan.embersCodeFromCache(), plan.executionMachineSupportsGui(),
                plan.baseItem(), plan.boundMachineTypes(), plan.leftovers(), plan.clickedOutput(), plan.graph(),
                plan.executionBlocked(), plan.machineCandidates(), plan.stepIssues(),
                plan.storageReference(), plan.storageNetworks(),
                plan.outcome(), plan.diagnostics());
        if (replacedPreview > 0L) {
            PlanBackgroundClient.replaceRevision(replacedPreview, requestId);
            PlanBackgroundClient.detach(requestId);
            cacheBackgroundPlan(Minecraft.getInstance(), localized, requestId);
            return;
        }
        PlanBackgroundClient.remember(requestId, localized);
        openScreen(localized, requestId);
    }

    private static Optional<Component> firstDiagnosticMessage(PlanResponse plan) {
        return plan.diagnostics().stream()
                .filter(diagnostic -> diagnostic.severity()
                        == IntegrationDiagnostic.Severity.ERROR)
                .map(IntegrationDiagnostic::clientMessage)
                .findFirst();
    }

    /**
     * 预览每次重算都会回包同一条失败原因（例如玩家滚动数量触发的重复请求），
     * 相同文案在短窗口内只提示一次；页面状态回滚不依赖这条聊天消息。
     */
    private static boolean isDuplicateMessage(Component message) {
        long now = Util.getMillis();
        String text = message.getString();
        boolean duplicate = text.equals(lastErrorMessage)
                && now - lastErrorMessageAt < DUPLICATE_MESSAGE_WINDOW_MS;
        if (!duplicate) {
            lastErrorMessage = text;
            lastErrorMessageAt = now;
        }
        return duplicate;
    }

    static List<String> localizeItemNames(List<String> names) {
        if (names.isEmpty()) return names;
        LinkedHashSet<String> localized = new LinkedHashSet<>(names.size());
        for (String name : names) {
            String translated = name;
            int hintStart = name.indexOf(" \u00a7");
            String key = hintStart >= 0 ? name.substring(0, hintStart) : name;
            String suffix = hintStart >= 0 ? name.substring(hintStart) : "";
            ResourceLocation descriptionItemId = itemIdForDescriptionId(key);
            ResourceLocation itemId = ResourceLocation.tryParse(key);
            var registeredItem = itemId != null ? ForgeRegistries.ITEMS.getValue(itemId) : null;
            if (descriptionItemId != null) {
                // 保留物品 ID，避免提前翻译导致收藏列表无法还原物品。
                translated = descriptionItemId + suffix;
            } else if (registeredItem != null && !new ItemStack(registeredItem).isEmpty()) {
                translated = itemId + suffix;
            } else if (I18n.exists(key)) {
                translated = I18n.get(key) + suffix;
            }
            localized.add(translated);
        }
        return new ArrayList<>(localized);
    }

    @Nullable
    private static ResourceLocation itemIdForDescriptionId(String descriptionId) {
        // 名称键的前缀、命名空间、路径都可能与物品 ID 不同，统一按注册表解析。
        // 缓存索引，避免每项缺料都扫描整个注册表或先翻译成文字而丢失身份。
        int registrySize = ForgeRegistries.ITEMS.getKeys().size();
        if (descriptionItemRegistrySize != registrySize) {
            Map<String, ResourceLocation> indexed = new HashMap<>();
            Set<String> ambiguous = new HashSet<>();
            for (Item item : ForgeRegistries.ITEMS.getValues()) {
                ResourceLocation id = ForgeRegistries.ITEMS.getKey(item);
                if (id == null || item == Items.AIR) continue;
                String key = item.getDescriptionId();
                if (indexed.putIfAbsent(key, id) != null) ambiguous.add(key);
            }
            // 多个物品共用名称键时保留原诊断，不能任意绑定其中一个物品。
            ambiguous.forEach(indexed::remove);
            descriptionItemIds = Map.copyOf(indexed);
            descriptionItemRegistrySize = registrySize;
        }
        return descriptionItemIds.get(descriptionId);
    }

    private static final List<BiPredicate<PlanResponse, Long>> PLAN_INTERCEPTORS =
            new CopyOnWriteArrayList<>();

    public static void registerPlanInterceptor(BiPredicate<PlanResponse, Long> interceptor) {
        if (interceptor != null && !PLAN_INTERCEPTORS.contains(interceptor)) PLAN_INTERCEPTORS.add(interceptor);
    }

    private static void openScreen(PlanResponse plan, long requestId) {
        for (var interceptor : PLAN_INTERCEPTORS) {
            if (interceptor.test(plan, requestId)) return;
        }
        RsiCore.LOGGER.debug(
                "[RSI-PlanPkt] openScreen called: success={} steps={} graphNodes={}",
                plan.success(), plan.steps().size(),
                plan.graph() != null ? plan.graph().nodes().size() : 0);
        var mc = Minecraft.getInstance();
        if (mc.player == null) {
            RsiCore.LOGGER.warn("[RSI-PlanPkt] openScreen ABORT: mc.player is null");
            return;
        }
        CraftingPlanScreen existing = CraftingPlanScreen.current();
        if (existing != null) {
            // 页面按待处理请求校验响应；根节点切换后，响应 ID 会不同于旧方案。
            RsiCore.LOGGER.debug("[RSI-PlanPkt] openScreen UPDATE: refreshing plan for {}",
                    plan.recipeId());
            if (existing.acceptResponse(requestId, plan)) return;
            PlanBackgroundClient.detach(requestId);
            if (cacheBackgroundPlan(mc, plan, requestId)) return;
            return;
        }
        if (cacheBackgroundPlan(mc, plan, requestId)) return;
        if (mc.screen instanceof PlanScreenHost) {
            // 监控其他任务时收到后台结果，保留结果入口，不关闭原生容器。
            PlanBackgroundClient.detach(requestId);
            cacheBackgroundPlan(mc, plan, requestId);
            return;
        }
        try {
            mc.setScreen(new CraftingPlanScreen(plan, requestId));
            RsiCore.LOGGER.debug("[RSI-PlanPkt] CraftingPlanScreen opened successfully");
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI-PlanPkt] Failed to open CraftingPlanScreen:", e);
        }
    }

    private static boolean cacheBackgroundPlan(Minecraft mc, PlanResponse plan, long requestId) {
        if (!PlanBackgroundClient.capture(requestId, plan)) return false;
        Component targetName = plan.targetResult().isEmpty()
                ? Component.literal(plan.targetName())
                : plan.displayTargetResult().getHoverName();
        CraftClientChat.sendRaw(PlanBackgroundClient.readyMessage(targetName, requestId));
        RsiCore.LOGGER.debug(
                "[RSI-PlanPkt] cached background plan: request={} recipe={}",
                requestId, plan.recipeId());
        return true;
    }
}
