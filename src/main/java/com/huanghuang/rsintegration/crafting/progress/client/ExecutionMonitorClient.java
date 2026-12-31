package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorNavigationResultPacket;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import com.huanghuang.rsintegration.crafting.ui.CraftClientChat;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

import com.huanghuang.rsintegration.crafting.ui.CraftWorkspaceNavigation;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;

import javax.annotation.Nullable;
import java.util.UUID;

/** 计划中心和存储终端共用入口，网络来源由服务端确认。 */
public final class ExecutionMonitorClient {
    private static long nextRequest;
    private static Pending pending;
    private static Target countTarget;
    private static long countRequest;
    private static long nextCountRefresh;
    private static long countExpires;
    private static int visibleCount = -1;

    static {
        registerNavigation();
    }

    public static void registerNavigation() {
        CraftWorkspaceNavigation.registerMonitorOpener(ExecutionMonitorClient::open);
    }

    private ExecutionMonitorClient() {}

    public record Target(@Nullable StorageReference network, @Nullable UUID craftId) {}
    private record Pending(long request, @Nullable Screen from, @Nullable UUID selected,
                           @Nullable AbstractContainerMenu terminal) {}

    public static Target target() {
        // 待确认计划也能查看所属网络，不能要求先提交订单才能进入 RS 监控。
        for (var plan : PlanBackgroundClient.completedPlans().values()) {
            if (plan.storageReference() != null) return new Target(plan.storageReference(), null);
        }
        UUID latest = null;
        for (var craft : CraftProgressTracker.taskSnapshots()) if (!craft.isTerminal()) latest = craft.craftId();
        return new Target(null, latest);
    }

    /** 独立页没有 RS 菜单监听器，按点击监控时的目标限频查询。宿主页直接读合并列表。 */
    public static int taskCount(@Nullable Screen previous, int localCount) {
        if (CraftWorkspaceNavigation.isMonitorScreen(previous)) return localCount;
        var minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getConnection() == null) return localCount;
        long now = Util.getMillis();
        var current = target();
        if (!current.equals(countTarget)) {
            countTarget = current;
            countRequest = 0;
            visibleCount = -1;
        }
        if (now >= nextCountRefresh) {
            nextCountRefresh = now + 1000;
            countRequest = ++nextRequest;
            NetworkHandler.CHANNEL.sendToServer(new MonitorOpenPacket(
                    countRequest, current.network(), current.craftId(), -1, true));
        }
        return visibleCount >= 0 && now < countExpires ? visibleCount : localCount;
    }

    public static void open() {
        Target target = target();
        send(target, null);
    }

    public static void openBeyondDimensionsTerminal(Screen screen) {
        var minecraft = Minecraft.getInstance();
        if (minecraft.screen == screen && screen instanceof MenuAccess<?> access && minecraft.player != null
                && minecraft.player.containerMenu == access.getMenu()) {
            send(new Target(null, null), access.getMenu());
        }
    }

    private static void send(Target target, @Nullable AbstractContainerMenu terminal) {
        var minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null) return;
        pending = new Pending(++nextRequest, minecraft.screen, target.craftId(), terminal);
        NetworkHandler.CHANNEL.sendToServer(new MonitorOpenPacket(
                pending.request(), target.network(), target.craftId(), terminal == null ? -1 : terminal.containerId));
    }

    public static void accept(MonitorNavigationResultPacket packet) {
        if (packet.result() == MonitorNavigationResultPacket.Result.COUNT) {
            if (countRequest != 0 && packet.requestId() == countRequest) {
                visibleCount = packet.taskCount();
                countExpires = Util.getMillis() + 2500;
                countRequest = 0;
            }
            return;
        }
        if (pending == null || pending.request() != packet.requestId()) return;
        var request = pending;
        pending = null;
        var minecraft = Minecraft.getInstance();
        Screen source = request.from();
        if (minecraft.screen != source) return;
        if (request.terminal() != null && (minecraft.player == null
                || minecraft.player.containerMenu != request.terminal())) return;
        if (packet.result() == MonitorNavigationResultPacket.Result.GENERIC) {
            if (request.terminal() != null && packet.network() == null) return;
            CraftWorkspaceNavigation.openMonitorScreen(source, packet.network(), request.selected());
        } else if (packet.result().messageKey != null) {
            var message = Component.translatable(packet.result().messageKey);
            if (!CraftWorkspaceNavigation.showMonitorNotice(source, message)) {
                CraftClientChat.sendWarn(message);
            }
        }
    }

    public static boolean matchesNetwork(@Nullable StorageReference scope, @Nullable StorageReference taskNetwork) {
        return scope == null || scope.equals(taskNetwork);
    }

    @Nullable
    public static Screen returnScreen(@Nullable Screen previous, @Nullable AbstractContainerMenu currentMenu) {
        return previous instanceof MenuAccess<?> access && currentMenu != access.getMenu() ? null : previous;
    }

    public static void clear() {
        pending = null;
        countTarget = null;
        countRequest = nextCountRefresh = countExpires = 0;
        visibleCount = -1;
    }
}
