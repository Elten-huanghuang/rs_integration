package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureDiagnosis;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftFailureHistory;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

import javax.annotation.Nullable;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

public final class CraftFailureLinks {
    public static final String COMMAND = "rsi_failure_report";
    private UUID pending;
    private long generation;
    private boolean defer;

    public static String localCommand(Style style) {
        ClickEvent click = style == null ? null : style.getClickEvent();
        if (click == null || click.getAction() != ClickEvent.Action.RUN_COMMAND) return null;
        String prefix = "/" + COMMAND;
        String command = click.getValue();
        return command.equals(prefix) || command.startsWith(prefix + " ") ? command.substring(1) : null;
    }

    public static Component message(UUID id) {
        return message(id, CraftProgressTracker.failure(id));
    }

    public static Component message(UUID id, @Nullable CraftFailureHistory.Entry entry) {
        Component summary;
        Component hover;
        if (entry != null) {
            CraftFailureDiagnosis diagnosis = CraftFailureDiagnosis.analyze(entry.snapshot(), entry.target());
            if (!entry.target().isEmpty()) {
                summary = Component.translatable("rsi.diagnostic.chat_failure_target",
                        diagnosis.targetName(), diagnosis.headlineReasonText());
                hover = Component.translatable("rsi.diagnostic.chat_hover_target", diagnosis.targetName());
            } else {
                summary = Component.translatable("rsi.diagnostic.chat_failure_reason",
                        diagnosis.headlineReasonText());
                hover = Component.translatable("rsi.diagnostic.chat_hover_generic");
            }
        } else {
            summary = Component.translatable("rsi.diagnostic.chat_failure");
            hover = Component.translatable("rsi.diagnostic.chat_hover_generic");
        }
        Component link = Component.translatable("rsi.diagnostic.chat_link").withStyle(style -> style
                .withColor(ChatFormatting.GREEN).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/" + COMMAND + " " + id))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover)));
        MutableComponent body = CraftChatNotifier.format(CraftChatNotifier.Level.ERROR, summary);
        return body.append(" ").append(link);
    }

    public static <Source> void register(CommandDispatcher<Source> dispatcher, Consumer<String> request) {
        dispatcher.register(LiteralArgumentBuilder.<Source>literal(COMMAND)
                .executes(context -> { request.accept(""); return 0; })
                .then(RequiredArgumentBuilder.<Source, String>argument("task", StringArgumentType.word())
                        .executes(context -> {
                            request.accept(StringArgumentType.getString(context, "task"));
                            return 1;
                        })));
    }

    public boolean request(String text, long currentGeneration, Function<UUID, CraftFailureHistory.Entry> lookup) {
        pending = null;
        try {
            UUID id = UUID.fromString(text);
            if (!id.toString().equalsIgnoreCase(text) || lookup.apply(id) == null) return false;
            pending = id;
            generation = currentGeneration;
            defer = true;
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public void tick(long currentGeneration, Function<UUID, CraftFailureHistory.Entry> lookup,
              Consumer<CraftFailureHistory.Entry> open, Runnable expired) {
        if (pending == null) return;
        if (currentGeneration != generation) { clear(); return; }
        if (defer) { defer = false; return; }
        CraftFailureHistory.Entry entry = lookup.apply(pending);
        clear();
        if (entry == null) expired.run();
        else open.accept(entry);
    }

    public void clear() { pending = null; }
}
