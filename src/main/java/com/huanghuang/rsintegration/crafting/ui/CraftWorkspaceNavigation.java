package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 合成控制中心多页签（计划列表 / 计划详情 / 机器管理 / 执行监控）的客户端导航路由器。
 * 各页面与启动器向此处注册工厂，避免四个页面之间互相直接引用形成类环和包环。
 */
@OnlyIn(Dist.CLIENT)
public final class CraftWorkspaceNavigation {

    @FunctionalInterface
    public interface CraftingPlanFactory {
        Screen create(PlanResponse plan, long requestId, @Nullable Runnable returnToParent);
    }

    @FunctionalInterface
    public interface MonitorScreenFactory {
        Screen create(@Nullable Screen source, @Nullable StorageReference network, @Nullable UUID selected);
    }

    @FunctionalInterface
    public interface PlansScreenFactory {
        Screen create(@Nullable Screen parent, @Nullable StorageReference scope);
    }

    private static volatile CraftingPlanFactory craftingPlanFactory;
    private static volatile PlansScreenFactory plansScreenFactory;
    private static volatile Predicate<Screen> plansScreenCheck = s -> false;
    private static volatile BiConsumer<Screen, Component> plansMonitorNotice = (s, m) -> {};

    private static volatile BiFunction<Screen, PlanScreenHost, Screen> machinesScreenFactory;
    private static volatile java.util.function.Supplier<Screen> guiMachinesScreenFactory;
    private static volatile Predicate<Screen> machinesScreenCheck = s -> false;

    private static volatile Runnable openHudPreferences = () -> {};
    private static volatile Runnable monitorOpener = () -> {};
    private static volatile MonitorScreenFactory monitorScreenFactory;
    private static volatile Predicate<Screen> monitorScreenCheck = s -> false;

    private CraftWorkspaceNavigation() {}

    public static void registerCraftingPlan(CraftingPlanFactory factory) {
        craftingPlanFactory = factory;
    }

    public static void registerPlans(PlansScreenFactory factory,
                                     Predicate<Screen> screenCheck,
                                     BiConsumer<Screen, Component> noticeHandler) {
        plansScreenFactory = factory;
        plansScreenCheck = screenCheck;
        plansMonitorNotice = noticeHandler;
    }

    public static void registerMachines(BiFunction<Screen, PlanScreenHost, Screen> factory,
                                        java.util.function.Supplier<Screen> guiOnlyFactory,
                                        Predicate<Screen> screenCheck) {
        machinesScreenFactory = factory;
        guiMachinesScreenFactory = guiOnlyFactory;
        machinesScreenCheck = screenCheck;
    }

    public static void openGuiMachines() {
        var factory = guiMachinesScreenFactory;
        if (factory != null) Minecraft.getInstance().setScreen(factory.get());
    }

    public static void registerHudPreferences(Runnable open) {
        openHudPreferences = open;
    }

    public static void openHudPreferences() {
        openHudPreferences.run();
    }

    public static void registerMonitorOpener(Runnable opener) {
        monitorOpener = opener;
    }

    public static void registerMonitorScreen(MonitorScreenFactory factory,
                                             Predicate<Screen> screenCheck) {
        monitorScreenFactory = factory;
        monitorScreenCheck = screenCheck;
    }

    public static boolean isPlansScreen(@Nullable Screen screen) {
        return screen != null && plansScreenCheck.test(screen);
    }

    public static boolean isMachinesScreen(@Nullable Screen screen) {
        return screen != null && machinesScreenCheck.test(screen);
    }

    public static boolean isMonitorScreen(@Nullable Screen screen) {
        return screen != null && monitorScreenCheck.test(screen);
    }

    public static boolean isWorkspaceScreen(@Nullable Screen screen) {
        return isPlansScreen(screen) || isMachinesScreen(screen) || isMonitorScreen(screen);
    }

    public static void openCraftingPlan(PlanResponse plan, long requestId, @Nullable Runnable returnToParent) {
        CraftingPlanFactory factory = craftingPlanFactory;
        if (factory != null) {
            Minecraft.getInstance().setScreen(factory.create(plan, requestId, returnToParent));
        }
    }

    public static void openPlans() {
        Minecraft minecraft = Minecraft.getInstance();
        openPlans(minecraft.screen, null);
    }

    public static void openPlans(@Nullable Screen parent, @Nullable StorageReference scope) {
        PlansScreenFactory factory = plansScreenFactory;
        if (factory != null) {
            Minecraft.getInstance().setScreen(factory.create(parent, scope));
        }
    }

    public static void openPlansOrReturn(@Nullable Screen parent, Screen current, Consumer<Screen> showPage) {
        if (isPlansScreen(parent)) {
            showPage.accept(parent);
            return;
        }
        PlansScreenFactory factory = plansScreenFactory;
        if (factory != null) {
            showPage.accept(factory.create(current, null));
        }
    }

    public static void openMachines(Screen parent, @Nullable PlanScreenHost host, Consumer<Screen> showPage) {
        BiFunction<Screen, PlanScreenHost, Screen> factory = machinesScreenFactory;
        if (factory != null) {
            showPage.accept(factory.apply(parent, host));
        }
    }

    public static void openMachinesOrReturn(@Nullable Screen previous, Screen current) {
        Minecraft minecraft = Minecraft.getInstance();
        if (isMachinesScreen(previous)) {
            minecraft.setScreen(previous);
            return;
        }
        BiFunction<Screen, PlanScreenHost, Screen> factory = machinesScreenFactory;
        if (factory != null) {
            minecraft.setScreen(factory.apply(current, null));
        }
    }

    public static void openMonitorOrReturn(@Nullable Screen previous) {
        Minecraft minecraft = Minecraft.getInstance();
        if (isMonitorScreen(previous)) {
            minecraft.setScreen(previous);
        } else {
            monitorOpener.run();
        }
    }

    public static void openMonitorScreen(@Nullable Screen source, @Nullable StorageReference network,
                                         @Nullable UUID selected) {
        MonitorScreenFactory factory = monitorScreenFactory;
        if (factory != null) {
            Minecraft.getInstance().setScreen(factory.create(source, network, selected));
        }
    }

    public static boolean showMonitorNotice(@Nullable Screen source, Component message) {
        if (!isPlansScreen(source)) return false;
        plansMonitorNotice.accept(source, message);
        return true;
    }
}
