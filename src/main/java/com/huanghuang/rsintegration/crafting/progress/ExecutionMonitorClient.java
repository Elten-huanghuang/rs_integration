package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.plan.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.planning.PlanningTasksScreen;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageReference;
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
        BatchCraftNetworkHandler.CHANNEL.sendToServer(new MonitorOpenPacket(
                pending.request(), target.network(), target.craftId(), terminal == null ? -1 : terminal.containerId));
    }

    static void accept(MonitorNavigationResultPacket packet) {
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
            minecraft.setScreen(new CraftProgressScreen(source, packet.network(), request.selected()));
        } else if (packet.result().messageKey != null) {
            var message = Component.translatable(packet.result().messageKey);
            if (source instanceof PlanningTasksScreen tasks) tasks.showMonitorNotice(message);
            else if (minecraft.player != null) minecraft.player.displayClientMessage(message, false);
        }
    }

    static boolean matchesNetwork(@Nullable StorageReference scope, @Nullable StorageReference taskNetwork) {
        return scope == null || scope.equals(taskNetwork);
    }

    @Nullable
    static Screen returnScreen(@Nullable Screen previous, @Nullable AbstractContainerMenu currentMenu) {
        return previous instanceof MenuAccess<?> access && currentMenu != access.getMenu() ? null : previous;
    }

    static void clear() { pending = null; }
}
