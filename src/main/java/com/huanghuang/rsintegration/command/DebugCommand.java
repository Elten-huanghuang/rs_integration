package com.huanghuang.rsintegration.command;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserSlowCallDiagnostics;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.MaterialTransferAuditLedger;
import com.huanghuang.rsintegration.crafting.recovery.delivery.FluidRecoveryDelivery;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.magic.MagicResourceTaskLedger;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.magic.route.*;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyLock;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyProgressSavedData;
import com.huanghuang.rsintegration.mods.embers.KnownCodeSavedData;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.Diagnostics;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.*;

@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class DebugCommand {
    private DebugCommand() {}

    private static void say(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendSuccess(() -> Component.literal(text), false);
    }

    private static void sayBroadcast(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendSuccess(() -> Component.literal(text), true);
    }

    private static int fail(CommandContext<CommandSourceStack> ctx, String text) {
        ctx.getSource().sendFailure(Component.literal(text));
        return 0;
    }

    private static UUID parseUuid(CommandContext<CommandSourceStack> ctx, String arg, String errPrefix) {
        String raw = StringArgumentType.getString(ctx, arg);
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException e) { fail(ctx, errPrefix + raw); return null; }
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> d = event.getDispatcher();
        d.register(Commands.literal("rsi_debug").requires(src -> src.hasPermission(2))
                .then(Commands.literal("dump")
                        .then(Commands.literal("chain").executes(c -> dumpChainFor(c.getSource().getPlayerOrException(), c))
                                .then(Commands.argument("player", EntityArgument.player()).executes(c -> dumpChainFor(EntityArgument.getPlayer(c, "player"), c))))
                        .then(Commands.literal("index").executes(DebugCommand::dumpIndex))
                        .then(Commands.literal("handlers").executes(DebugCommand::dumpHandlers))
                        .then(Commands.literal("ledger").executes(c -> dumpLedgerFor(c.getSource().getPlayerOrException(), c))
                                .then(Commands.argument("player", EntityArgument.player()).executes(c -> dumpLedgerFor(EntityArgument.getPlayer(c, "player"), c)))))
                .then(Commands.literal("trace")
                        .then(Commands.literal("--no-inventory").then(Commands.argument("item", StringArgumentType.greedyString()).executes(c -> doTrace(c, true))))
                        .then(Commands.argument("item", StringArgumentType.greedyString()).executes(c -> doTrace(c, false))))
                .then(Commands.literal("audit").executes(DebugCommand::audit))
                .then(Commands.literal("embers_clearcache").executes(DebugCommand::embersClearCache))
                .then(Commands.literal("embers_clearlocks").executes(DebugCommand::embersClearLocks))
                .then(Commands.literal("perf").executes(DebugCommand::perfSnapshot)
                        .then(Commands.literal("reset").executes(c -> { RecipeBrowserSlowCallDiagnostics.reset(); say(c, "已清理有界配方浏览器慢调用去重状态。"); return 1; })))
                .then(Commands.literal("diagnostics")
                        .then(Commands.literal("on").executes(c -> { Diagnostics.clear(); Diagnostics.setEnabled(true); say(c, "已开启 RSI 诊断；复现合成后执行 /rsi_debug diagnostics dump"); return 1; }))
                        .then(Commands.literal("off").executes(c -> { Diagnostics.setEnabled(false); say(c, "已关闭 RSI 诊断"); return 1; }))
                        .then(Commands.literal("dump").executes(c -> { Diagnostics.dumpToLog(); say(c, "RSI 诊断已写入 latest.log"); return 1; })))
                .then(Commands.literal("magic").then(Commands.literal("route").executes(DebugCommand::magicRoute)))
                .then(Commands.literal("pending").executes(DebugCommand::dumpPendingAudits)
                        .then(Commands.literal("resolve").then(Commands.argument("id", StringArgumentType.word()).executes(DebugCommand::resolvePendingAudit)))
                        .then(Commands.literal("clear").executes(DebugCommand::clearPendingAudits)))
                .then(Commands.literal("materials")
                        .then(Commands.literal("pending").executes(DebugCommand::dumpPendingMaterialAudits))
                        .then(Commands.literal("query").then(Commands.argument("id", StringArgumentType.word()).executes(DebugCommand::queryMaterialAudit)))
                        .then(Commands.literal("resolve").then(Commands.argument("id", StringArgumentType.word())
                                .then(Commands.argument("resolution", StringArgumentType.word())
                                        .suggests((ctx, b) -> b.suggest("consumed").suggest("refund").buildFuture())
                                        .executes(DebugCommand::resolveMaterialAudit)
                                        .then(Commands.argument("amount", LongArgumentType.longArg(1)).executes(DebugCommand::resolveMaterialAudit))))))
                .then(Commands.literal("bindings").executes(DebugCommand::dumpBindings)));
    }

    private static int dumpChainFor(ServerPlayer player, CommandContext<CommandSourceStack> ctx) {
        AsyncCraftChain chain = AsyncCraftManager.getInstance().getChain(player);
        if (chain == null) { say(ctx, "No active craft chain for " + player.getName().getString()); return 0; }
        say(ctx, "=== Chain State ===");
        say(ctx, "Player: " + player.getName().getString());
        say(ctx, "State: " + chain.state());
        say(ctx, "Step: " + chain.currentStep() + "/" + chain.stepsCount());
        if (chain.isAborted()) say(ctx, "Abort reason: " + chain.abortReason());
        ExtractionLedger ledger = chain.ledger();
        say(ctx, "Ledger: " + ledger.size() + " entries, state=" + ledger.state() + ", committed=" + ledger.isCommitted());
        say(ctx, "Pending: " + ledger.describePending());
        say(ctx, "Virtual Inventory:");
        for (ItemStack vi : chain.virtualInventory()) {
            if (vi.isEmpty()) continue;
            ResourceLocation rl = ForgeRegistries.ITEMS.getKey(vi.getItem());
            say(ctx, "  " + (rl != null ? rl : "?") + " x" + vi.getCount() + (vi.hasTag() ? " +nbt" : ""));
        }
        return 1;
    }

    private static int dumpLedgerFor(ServerPlayer player, CommandContext<CommandSourceStack> ctx) {
        AsyncCraftChain chain = AsyncCraftManager.getInstance().getChain(player);
        if (chain == null || chain.ledger() == null) { say(ctx, "No active ledger for " + player.getName().getString()); return 0; }
        ExtractionLedger ledger = chain.ledger();
        say(ctx, "=== Ledger for " + player.getName().getString() + " ===");
        say(ctx, "State: " + ledger.state() + ", Committed: " + ledger.isCommitted() + ", Entries: " + ledger.size());
        for (String desc : ledger.describeEntries()) say(ctx, "  " + desc);
        say(ctx, "Pending reservations: " + ledger.describePending());
        return 1;
    }

    private static int dumpPendingAudits(CommandContext<CommandSourceStack> ctx) {
        MinecraftServer srv = ctx.getSource().getServer();
        var pending = MagicResourceTaskLedger.get(srv).pendingAudits();
        if (pending.isEmpty()) { say(ctx, "魔法资源待核对记录：无"); return 0; }
        long now = srv.overworld().getGameTime();
        say(ctx, "魔法资源待核对记录 " + pending.size() + " 条：");
        for (var e : pending) {
            long ageTicks = e.recordedAt() <= 0 ? -1L : Math.max(0L, now - e.recordedAt());
            say(ctx, "  " + e.id() + " task=" + (e.taskId() == null ? "-" : e.taskId())
                    + " kind=" + e.kind().id() + " amount=" + e.amount()
                    + (e.bdNetworkId() >= 0 ? " bd=" + e.bdNetworkId() : " bd=-")
                    + " reason=" + e.reason() + " " + (ageTicks < 0L ? "时间未知" : formatAge(ageTicks)));
        }
        say(ctx, "核对完成后执行 /rsi_debug pending resolve <id> 移除记录。");
        return pending.size();
    }

    private static int resolvePendingAudit(CommandContext<CommandSourceStack> ctx) {
        UUID id = parseUuid(ctx, "id", "无效的记录 ID：");
        if (id == null) return 0;
        boolean removed = MagicResourceTaskLedger.get(ctx.getSource().getServer()).resolvePending(id);
        say(ctx, (removed ? "已移除待核对记录 " : "没有找到待核对记录 ") + id);
        return removed ? 1 : 0;
    }

    private static int clearPendingAudits(CommandContext<CommandSourceStack> ctx) {
        var ledger = MagicResourceTaskLedger.get(ctx.getSource().getServer());
        var pending = ledger.pendingAudits();
        for (var e : pending) ledger.resolvePending(e.id());
        say(ctx, "已清空 " + pending.size() + " 条待核对记录");
        return pending.size();
    }

    private static int dumpPendingMaterialAudits(CommandContext<CommandSourceStack> ctx) {
        var pending = MaterialTransferAuditLedger.get(ctx.getSource().getServer()).pendingAttempts();
        if (pending.isEmpty()) { say(ctx, "材料转移待核对记录：无"); return 0; }
        say(ctx, "材料转移待核对记录 " + pending.size() + " 条：");
        for (var a : pending) {
            String res = a.resourceId() == null ? "unknown" : a.type().name().toLowerCase(Locale.ROOT) + ":" + a.resourceId();
            say(ctx, "  " + a.attemptId() + " task=" + a.taskId() + " owner=" + a.ownerId()
                    + " resource=" + res + (a.identity().isEmpty() ? "" : " nbt=" + a.identity())
                    + " amount=" + a.amount() + " reason=" + a.reason() + " tick=" + a.recordedAt());
        }
        say(ctx, "使用 /rsi_debug materials resolve <id> consumed 或 refund <数量> 记录人工结论。");
        return pending.size();
    }

    private static int queryMaterialAudit(CommandContext<CommandSourceStack> ctx) {
        UUID id = parseUuid(ctx, "id", "无效的材料核对 ID。");
        if (id == null) return 0;
        var ledger = MaterialTransferAuditLedger.get(ctx.getSource().getServer());
        var pending = ledger.pendingAttempt(id);
        var resolved = ledger.resolvedAttempt(id);
        if (pending == null && resolved == null) return fail(ctx, "没有找到材料转移记录 " + id);
        var a = pending != null ? pending : resolved.attempt();
        var intent = ledger.refundIntent(id);
        String state = pending != null
                ? (intent == null ? "待核对" : "退款入队未完成，已锁定数量=" + intent.refundAmount())
                : resolved.resolution().name() + " refundAmount=" + resolved.refundAmount()
                        + " resolver=" + resolved.resolvedBy() + " resolvedAt=" + resolved.resolvedAt();
        say(ctx, "attempt=" + id + " task=" + a.taskId() + " owner=" + a.ownerId() + " type=" + a.type()
                + " resource=" + a.resourceId() + " nbt=" + a.identity() + " amount=" + a.amount()
                + " recordedAt=" + a.recordedAt() + " reason=" + a.reason() + " state=" + state);
        return 1;
    }

    private static int resolveMaterialAudit(CommandContext<CommandSourceStack> ctx) {
        UUID id = parseUuid(ctx, "id", "无效的材料核对 ID：");
        if (id == null) return 0;
        var res = switch (StringArgumentType.getString(ctx, "resolution")) {
            case "consumed" -> MaterialTransferAuditLedger.Resolution.CONSUMED;
            case "refund" -> MaterialTransferAuditLedger.Resolution.REFUND;
            default -> null;
        };
        if (res == null) return fail(ctx, "结算选项必须是 consumed 或 refund。");
        MinecraftServer srv = ctx.getSource().getServer();
        var ledger = MaterialTransferAuditLedger.get(srv);
        var attempt = ledger.pendingAttempt(id);
        if (attempt == null) return fail(ctx, "没有找到待核对材料记录 " + id);
        if (res == MaterialTransferAuditLedger.Resolution.REFUND
                && (attempt.type() == MaterialTransferAuditLedger.ResourceType.UNKNOWN || attempt.resourceId() == null || attempt.amount() <= 0L)) {
            return fail(ctx, "该记录缺少可退款的确定资源身份或数量，只能按 consumed 结清。");
        }
        long refundAmount = 0L;
        try { refundAmount = LongArgumentType.getLong(ctx, "amount"); }
        catch (IllegalArgumentException ignored) {
            if (res == MaterialTransferAuditLedger.Resolution.REFUND) return fail(ctx, "退款必须指定核对后的实际数量：refund <数量>。");
        }
        if ((res == MaterialTransferAuditLedger.Resolution.REFUND && (refundAmount <= 0L || refundAmount > attempt.amount()))
                || (res == MaterialTransferAuditLedger.Resolution.CONSUMED && refundAmount != 0L)) {
            return fail(ctx, "退款数量必须在 1 到 " + attempt.amount() + " 之间；consumed 不接受退款数量。");
        }
        var intent = ledger.refundIntent(id);
        if (intent != null && (res != MaterialTransferAuditLedger.Resolution.REFUND || refundAmount != intent.refundAmount())) {
            return fail(ctx, "该记录已经开始退款，只能按原数量重试：refund " + intent.refundAmount());
        }
        UUID resolver = ctx.getSource().getEntity() instanceof ServerPlayer p ? p.getUUID() : null;
        if (!ledger.resolve(srv, id, res, refundAmount, resolver, srv.overworld().getGameTime())) {
            return fail(ctx, "材料核对结算失败，记录仍保留：" + id);
        }
        if (!ledger.hasPendingForTask(attempt.taskId())) AsyncCraftManager.getInstance().materialAuditResolved(attempt.taskId());
        if (res == MaterialTransferAuditLedger.Resolution.REFUND) {
            ServerPlayer rcpt = srv.getPlayerList().getPlayer(attempt.ownerId());
            if (rcpt == null) say(ctx, "已为离线玩家 " + attempt.ownerId() + " 排队退款凭证。");
            else {
                int claimed = attempt.type() == MaterialTransferAuditLedger.ResourceType.FLUID
                        ? FluidRecoveryDelivery.claim(rcpt) : CraftItemRecovery.get(srv).claim(rcpt);
                say(ctx, "已处理玩家 " + attempt.ownerId() + " 的退款，发放凭证 " + claimed + " 个；背包无法接收的部分仍在退款队列中。");
            }
        } else {
            say(ctx, "已按已消费结清材料记录 " + id);
        }
        return 1;
    }

    private static String formatAge(long ticks) {
        long s = ticks / 20L;
        if (s < 60L) return s + "s";
        long m = s / 60L;
        if (m < 60L) return m + "m";
        long h = m / 60L;
        return h < 24L ? h + "h" + (m % 60L) + "m" : (h / 24L) + "d" + (h % 24L) + "h";
    }

    private static int dumpIndex(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Map<Item, List<RecipeCatalogEntry>> index = RecipeIndex.get(ctx.getSource().getPlayerOrException().serverLevel());
        int total = 0, generic = 0, mod = 0;
        for (var list : index.values()) {
            total += list.size();
            for (var e : list) if (e.modType() == ModType.GENERIC) generic++; else mod++;
        }
        say(ctx, "RecipeIndex: " + index.size() + " items, " + total + " entries");
        say(ctx, "  Generic: " + generic + ", Mod: " + mod);
        return 1;
    }

    private static int dumpHandlers(CommandContext<CommandSourceStack> ctx) {
        say(ctx, "Registered handlers:");
        for (ModType mt : ModType.values()) {
            var h = ModRecipeHandlers.handlerFor(mt);
            say(ctx, "  " + mt.id() + " → " + (h != null ? h.getClass().getSimpleName() : "NONE"));
        }
        return 1;
    }

    private static int doTrace(CommandContext<CommandSourceStack> ctx, boolean noInventory) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        String itemName = StringArgumentType.getString(ctx, "item");
        ResourceLocation rl = ResourceLocation.tryParse(itemName);
        if (rl == null) return fail(ctx, "Invalid item: " + itemName);
        Item item = ForgeRegistries.ITEMS.getValue(rl);
        if (item == null) return fail(ctx, "Item not found: " + itemName);

        var ingredient = Ingredient.of(new ItemStack(item));
        var network = noInventory ? null : RSIntegrationNetwork.resolveNetworkFromPlayer(player);
        CraftStorageEndpoint endpoint = network == null ? null : CraftStorageEndpoints.fromResolvedNetwork(network);
        Map<StackKey, Long> available = noInventory ? Map.of() : MaterialSources.listAllAvailable(player, endpoint);
        var diag = CraftPlanningApplicationService.traceCandidates(ingredient, player.serverLevel(), player);

        say(ctx, "=== Trace: " + itemName + (noInventory ? " (no-inventory)" : "") + " ===");
        int considered = 0, skipped = 0;
        for (var d : diag) if (d.skipped()) skipped++; else considered++;
        say(ctx, "Candidates: " + considered + " considered, " + skipped + " skipped");
        for (var d : diag) {
            say(ctx, (d.skipped() ? "  [排除] " : "  [候选] ") + d.recipeId() + " (" + d.modType().id() + ")"
                    + (d.skipped() ? " — " + d.reason() : ""));
        }

        var rm = player.serverLevel().getRecipeManager();
        var recipeIndex = RecipeIndex.get(player.serverLevel());
        say(ctx, "--- Recipe ingredients ---");
        for (var d : diag) {
            if (d.skipped()) continue;
            var recipe = rm.byKey(d.recipeId()).orElse(null);
            if (recipe == null) continue;
            ItemStack res = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
            say(ctx, "  " + d.recipeId() + ": result " + (res.isEmpty() ? "EMPTY"
                    : res.getCount() + "x " + ForgeRegistries.ITEMS.getKey(res.getItem()) + (res.hasTag() ? " tag=" + res.getTag() : "")));
            List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
            if (specs == null || specs.isEmpty()) { say(ctx, "  " + d.recipeId() + ": no ingredient specs"); continue; }
            Map<String, Integer> grouped = new LinkedHashMap<>();
            for (IngredientSpec sp : specs) if (!sp.isEmpty()) grouped.merge(describeIngredientSpec(sp), sp.count(), Integer::sum);
            grouped.forEach((desc, count) -> say(ctx, "  " + d.recipeId() + " needs " + count + "x " + desc));
        }

        int alreadyHave = 0;
        for (var e : available.entrySet()) if (e.getValue() > 0 && IngredientMatcher.test(ingredient, e.getKey())) alreadyHave += e.getValue();
        if (alreadyHave > 0) say(ctx, "--- Inventory: " + alreadyHave + "x already available ---");

        List<String> missingOut = new ArrayList<>();
        List<ResolutionStep> steps = CraftPlanningApplicationService.traceMaterialSteps(ingredient, available, player, endpoint, missingOut);
        say(ctx, "--- Resolution result (" + steps.size() + " steps, network=" + (noInventory ? "disabled" : network != null ? "found" : "not found") + ") ---");
        if (steps.isEmpty()) {
            if (alreadyHave > 0) {
                say(ctx, "  Already available (" + alreadyHave + "x in inventory/network). No crafting needed.");
                say(ctx, "  Use --no-inventory to force full resolution chain.");
            } else say(ctx, "  Unresolvable.");
        } else {
            for (int i = 0; i < steps.size(); i++) {
                var step = steps.get(i);
                say(ctx, "  [" + i + "] " + step.recipeId() + " via " + step.modType().id()
                        + (step.recipeTypeId() != null ? " (" + step.recipeTypeId() + ")" : ""));
                var sr = rm.byKey(step.recipeId()).orElse(null);
                ItemStack so = sr == null ? ItemStack.EMPTY : ModRecipeHandlers.tryGetResultItem(sr, player.serverLevel().registryAccess());
                List<RecipeCatalogEntry> alts = so.isEmpty() ? null : recipeIndex.get(so.getItem());
                if (alts != null && alts.size() > 1) {
                    say(ctx, "      OR alternatives for " + ForgeRegistries.ITEMS.getKey(so.getItem()) + ":");
                    for (var alt : alts) if (!alt.recipe().getId().equals(step.recipeId())) {
                        say(ctx, "        - " + alt.recipe().getId() + " (" + alt.modType().id() + ")");
                    }
                }
            }
        }
        if (!missingOut.isEmpty()) {
            say(ctx, "--- Missing ingredients (" + missingOut.size() + ") ---");
            for (String m : missingOut) say(ctx, "  MISS: " + m);
        }
        return 1;
    }

    private static String describeIngredientSpec(IngredientSpec spec) {
        ItemStack[] items = spec.ingredient().getItems();
        if (items.length == 0 || items[0].isEmpty()) return "?";
        ResourceLocation rl = ForgeRegistries.ITEMS.getKey(items[0].getItem());
        if (items.length == 1) return rl != null ? rl.toString() : "?";
        return (rl != null ? rl : "?") + " +" + (items.length - 1) + " variants";
    }

    private static int audit(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        var rm = ctx.getSource().getPlayerOrException().serverLevel().getRecipeManager();
        int total = 0, handled = 0, unhandled = 0;
        for (var recipe : rm.getRecipes()) {
            ModType type = ModType.classifyRecipe(recipe);
            if (type == null) continue;
            total++;
            var handler = ModRecipeHandlers.claimFor(recipe).winner();
            if (handler != null && handler.getIngredients(recipe) != null) handled++;
            else {
                unhandled++;
                RsiCore.LOGGER.info("[RSI-Audit] Unhandled: {} (type={}, class={})", recipe.getId(), type.id(), recipe.getClass().getName());
            }
        }
        say(ctx, "Audit: " + total + " mod recipes, " + handled + " handled, " + unhandled + " unhandled");
        say(ctx, "Check logs for unhandled recipe details.");
        return 1;
    }

    private static int embersClearCache(CommandContext<CommandSourceStack> ctx) {
        var ow = ctx.getSource().getServer().overworld();
        var data = KnownCodeSavedData.get(ow);
        var progress = EreAlchemyProgressSavedData.get(ow);
        int codes = data.size(), progs = progress.size();
        data.clearAll(); progress.clearAll();
        sayBroadcast(ctx, "Cleared " + codes + " Embers alchemy code entries and " + progs + " inference progress entries.");
        return 1;
    }

    private static int embersClearLocks(CommandContext<CommandSourceStack> ctx) {
        sayBroadcast(ctx, "Cleared " + EreAlchemyLock.clearAll() + " Embers tablet lock(s).");
        return 1;
    }

    private static int perfSnapshot(CommandContext<CommandSourceStack> ctx) {
        say(ctx, PerformanceMonitor.snapshot());
        say(ctx, "  " + RecipeBrowserSlowCallDiagnostics.summary());
        say(ctx, "  backend_route_total=" + MagicResourceRouteCounters.routeTotal()
                + " backend_unsupported_total=" + MagicResourceRouteCounters.unsupportedTotal()
                + " backend_unreachable_total=" + MagicResourceRouteCounters.unreachableTotal()
                + " backend_ambiguous_total=" + MagicResourceRouteCounters.ambiguousTotal());
        String last = MagicResourceRouteCounters.lastRoute();
        say(ctx, "  last_route=" + (last.isEmpty() ? "无" : last));
        return 1;
    }

    private static int magicRoute(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        MagicScope scope = MagicScope.of(ctx.getSource().getPlayerOrException(), null);
        say(ctx, "=== 魔法资源路由 ===");
        say(ctx, "  当前玩家=" + scope.player().getName().getString() + " 链路=" + MagicResourceDiagnostics.linkName(scope));
        boolean soulUnreachable = false;
        for (MagicResourceKind kind : MagicResourceKind.values()) {
            var res = MagicResourceRouter.global().resolveCounted(kind, scope, false);
            var sb = new StringBuilder();
            for (var desc : MagicResourceRouter.global().candidates(kind)) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(desc.id()).append("(channel=").append(desc.channel(kind)).append(')');
            }
            say(ctx, "  " + kind.id() + " 状态=" + res.kind() + " 权威后端=" + (res.backend() == null ? "无" : res.backend().id())
                    + " 通道=" + res.channel() + " 候选=[" + sb + "]");
            if (kind == MagicResourceKind.SOUL && res.kind() == BackendResolution.Kind.UNREACHABLE) soulUnreachable = true;
        }
        return soulUnreachable ? 1 : 0;
    }

    private static int dumpBindings(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        say(ctx, "=== Player: " + player.getName().getString() + " ===");
        List<ItemStack> stacks = new ArrayList<>();
        stacks.addAll(player.getInventory().items);
        stacks.addAll(player.getInventory().offhand);
        stacks.addAll(player.getInventory().armor);
        stacks.addAll(CuriosAccess.stacks(player));
        int total = 0;
        for (ItemStack s : stacks) {
            if (s.isEmpty()) continue;
            var rl = ForgeRegistries.ITEMS.getKey(s.getItem());
            String itemId = rl != null ? rl.toString() : "unknown";
            for (var e : BindingStorage.getBindings(player.server, s)) {
                total++;
                ModType mt = ModType.fromBlockKey(e.blockKey());
                say(ctx, "  [" + (mt != null ? mt.id() : "UNKNOWN") + "] " + itemId + " → " + e.blockKey()
                        + " @ dim=" + e.dim() + " pos=" + e.pos().getX() + "," + e.pos().getY() + "," + e.pos().getZ());
            }
        }
        say(ctx, total == 0 ? "  (no bindings found)" : "  Total: " + total + " binding(s)");
        return 1;
    }
}
