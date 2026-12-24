package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.util.SharedText;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import com.huanghuang.rsintegration.mods.bd.BeyondDimensionsVersion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 超越维度 0.8 起终端换成了 Compose 页面系统，机器中心、共振背包与自动进食入口不能再往窗口上叠浮动按钮，
 * 需要通过 {@code BdPages.register} 注册成侧边栏页签。
 *
 * <p>这三个页签是“按钮式页签”：点下去不切换页面（切页会让存储内容消失、窗口还会因为
 * {@code BdPageSize} 变化而缩放），而是由 {@link #handleRailClick(String)} 拦下点击，
 * 在当前存储界面上开关对应面板。点击拦截在 {@code BdPageSelection#open(String)} 的混入里完成。</p>
 *
 * <p>本类用动态代理实现 {@code BdPage}：0.7 里这些类型根本不存在，直接编译期引用会在
 * 加载类时抛 {@code NoClassDefFoundError}，因此所有 0.8+ 类型都按名字反射获取；
 * 同时按 {@code BdPage} 的实际方法签名兼容 0.8（{@code getIcon() -> BdPixelIcon}）
 * 与 0.9+（{@code @Composable Icon(Composer, int)} + ComPixel {@code OrePixelArt} / {@code OreIcon}）。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class MachineHubPage {
    private static final Logger LOGGER = LoggerFactory.getLogger("rs_integration/bd-pages");
    private static final String MOD_PAGE_PACKAGE = "com.wintercogs.beyonddimensions.api.ui.page.";
    private static final String LEGACY_ICON_CLASS = "com.wintercogs.beyonddimensions.client.ui.kit.BdPixelIcon";
    private static final String COMPIXEL_PIXEL_ART_CLASS = "dev.compixel.ui.ore.display.OrePixelArt";
    private static final String COMPIXEL_ICON_KT_CLASS = "dev.compixel.ui.ore.display.OreIconKt";
    /**
     * ComPixel {@code OreIcon(art, modifier, color, shadowColor)} 的默认参数掩码：
     * 跳过 modifier(bit1)、color(bit2)、shadowColor(bit3)，沿用当前主题的默认内容色与阴影色。
     */
    private static final int ORE_ICON_DEFAULT_MASK = 0b1110;
    /**
     * 页签只挂到网络终端菜单上。BdPages 按 {@code menuClass.isInstance(menu)} 过滤，
     * 早先传 {@code AbstractContainerMenu} 会让机器中心出现在主网络切换器、能量/熔炉等所有 BD 界面里。
     * 终端菜单 {@code DimensionsNetTerminalMenu} 继承自 {@code DimensionsNetMenu}，因此注册一次即可覆盖两者。
     */
    private static final String TERMINAL_MENU_CLASS =
            "com.wintercogs.beyonddimensions.common.menu.DimensionsNetMenu";
    /** 机器中心页签。 */
    public static final ResourceLocation MACHINE_PAGE_ID =
            new ResourceLocation("rs_integration", "machine_hub");
    /** 共振背包页签：点开直接关闭存储、打开共振背包界面。 */
    public static final ResourceLocation BACKPACK_PAGE_ID =
            new ResourceLocation("rs_integration", "resonance_backpack");
    /** 自动进食页签：注册在最后，位置正好在“设置”上面。 */
    public static final ResourceLocation AUTO_EAT_PAGE_ID =
            new ResourceLocation("rs_integration", "auto_eat");
    private static final ResourceLocation MONITOR_PAGE_ID = new ResourceLocation("rs_integration", "crafting_monitor");
    private static final String MONITOR_KEY = "rsi.monitor.open_crafting_monitor";
    private static final String[] MONITOR_ICON = {
            "................", "................", "..############..", "..#..........#..",
            "..#.########.#..", "..#..........#..", "..#.########.#..", "..#..........#..",
            "..#.########.#..", "..#..........#..", "..############..", "......####......",
            "....########....", "................", "................", "................"
    };
    /**
     * 机器中心图标：纯字符像素画，不引用任何贴图。
     * '#' 点亮、'.' 留空，四块方块表示机器网格。
     */
    private static final String[] MACHINE_ICON = {
            "................",
            "..####....####..",
            "..####....####..",
            "..####....####..",
            "..####....####..",
            "................",
            "................",
            "................",
            "................",
            "..####....####..",
            "..####....####..",
            "..####....####..",
            "..####....####..",
            "................",
            "................",
            "................"
    };
    /** 共振背包图标：一个背包轮廓。 */
    private static final String[] BACKPACK_ICON = {
            "................",
            ".....######.....",
            "....########....",
            "...##......##...",
            "...##......##...",
            ".##############.",
            ".##############.",
            ".####..##..####.",
            ".####..##..####.",
            ".##############.",
            ".##############.",
            ".##############.",
            ".##############.",
            "................",
            "................",
            "................"
    };
    /** 自动进食图标：一只饭碗。 */
    private static final String[] AUTO_EAT_ICON = {
            "................",
            "................",
            ".....####.......",
            ".....####.......",
            ".....####.......",
            "...##########...",
            "..############..",
            "..############..",
            "..############..",
            "...##########...",
            "................",
            "................",
            "................",
            "................",
            "................",
            "................"
    };

    /** 页面尺寸类型与已解析默认尺寸，四页共用缓存，避免每帧 UI 布局重复反射。 */
    private static volatile Class<?> sizeType;
    private static volatile PageSize cachedDefaultSize;
    private record PageSize(Class<?> type, Object value, long retryAfter) {}
    private static boolean installed;

    private static final ClassValue<Method> RETURN_OPEN_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                return type.getMethod("open", String.class);
            } catch (NoSuchMethodException ignored) {
                return null;
            }
        }
    };

    private MachineHubPage() {}

    /** 在客户端初始化阶段注册页签；0.8 以下或缺少依赖时什么都不做。 */
    public static void install() {
        if (installed) return;
        try {
            if (!BeyondDimensionsVersion.isModernTerminalUi()) return;
            installed = true;
            ClassLoader loader = MachineHubPage.class.getClassLoader();
            Class<?> menuType = terminalMenuType(loader);
            if (menuType == null) {
                LOGGER.warn("超越维度 0.8 找不到网络终端菜单 {}，跳过页面注册", TERMINAL_MENU_CLASS);
                return;
            }
            sizeType = Class.forName(MOD_PAGE_PACKAGE + "BdPageSize", true, loader);
            PageRegistrationContext ctx = PageRegistrationContext.resolve(loader, menuType);
            if (ctx == null) {
                LOGGER.warn("超越维度 0.8 缺少 BdPages#register，跳过页面注册");
                return;
            }
            registerPage(ctx, MACHINE_PAGE_ID, "rsi.machine_hub.page", MACHINE_ICON);
            registerPage(ctx, BACKPACK_PAGE_ID, SharedText.RESONANCE_BACKPACK.key(), BACKPACK_ICON);
            registerPage(ctx, MONITOR_PAGE_ID, MONITOR_KEY, MONITOR_ICON);
            // 最后注册，侧边栏里正好落在“设置”上面。
            registerPage(ctx, AUTO_EAT_PAGE_ID, SharedText.AUTO_EAT.key(), AUTO_EAT_ICON);
        } catch (Throwable error) {
            LOGGER.warn("无法注册超越维度页面", error);
        }
    }

    /**
     * 侧边栏页签被点击。返回 true 表示这次点击已经处理完毕，调用方应取消原本的切页动作，
     * 让存储内容继续留在屏幕上。
     */
    public static boolean handleRailClick(String pageId) {
        if (pageId == null || pageId.isEmpty()) return false;
        if (pageId.equals(MACHINE_PAGE_ID.toString())) {
            MachineTabHandler.toggleMachineCenter();
            return true;
        }
        if (pageId.equals(BACKPACK_PAGE_ID.toString())) {
            // 交给服务端打开背包界面：新界面会顶掉当前终端，等于“关闭存储、打开背包”。
            MachineTabHandler.toggleResonanceBackpack(true);
            return true;
        }
        if (pageId.equals(AUTO_EAT_PAGE_ID.toString())) {
            autoEatToggle.run();
            return true;
        }
        if (pageId.equals(MONITOR_PAGE_ID.toString())) {
            monitorOpener.accept(Minecraft.getInstance().screen);
            return true;
        }
        return false;
    }

    private static volatile Consumer<Screen> monitorOpener = s -> {};

    public static void registerMonitorOpener(Consumer<Screen> opener) {
        if (opener != null) monitorOpener = opener;
    }

    /** 机器中心面板当前是否展开；展开时机器网格覆盖绘制在存储界面上。 */
    public static boolean isOpen() {
        return MachineHub.isVisible();
    }

    /** 屏幕关闭时收起面板并清掉自动进食面板状态，避免下次打开沿用旧状态。 */
    public static void reset() {
        if (MachineHub.isVisible()) MachineHub.hide();
        autoEatReset.run();
    }

    private static volatile Runnable autoEatToggle = () -> {};
    private static volatile Runnable autoEatReset = () -> {};

    public static void registerAutoEatControls(Runnable toggle, Runnable reset) {
        if (toggle != null) autoEatToggle = toggle;
        if (reset != null) autoEatReset = reset;
    }

    /** 供测试检查字符画尺寸，避免出现长短不一的图标。 */
    static String[] machineIconArt() {
        return MACHINE_ICON.clone();
    }

    /** 页签 id 按注册顺序排列。 */
    public static List<String> pageIds() {
        return List.of(MACHINE_PAGE_ID.toString(),
                BACKPACK_PAGE_ID.toString(), MONITOR_PAGE_ID.toString(), AUTO_EAT_PAGE_ID.toString());
    }

    /** 页签标题翻译键按注册顺序排列。 */
    public static List<String> actionKeys() {
        return List.of("rsi.machine_hub.page",
                SharedText.RESONANCE_BACKPACK.key(), MONITOR_KEY, SharedText.AUTO_EAT.key());
    }

    static String[] backpackIconArt() {
        return BACKPACK_ICON.clone();
    }

    static String[] autoEatIconArt() {
        return AUTO_EAT_ICON.clone();
    }

    static String[] monitorIconArt() {
        return MONITOR_ICON.clone();
    }

    private static void registerPage(PageRegistrationContext ctx, ResourceLocation id, String titleKey, String[] art)
            throws ReflectiveOperationException {
        Object page = createPageProxy(ctx.loader(), ctx.pageType(), ctx.iconStrategy(), titleKey, art);
        Object placement = ctx.createPlacement();
        ctx.registerMethod().invoke(ctx.registerTarget(), id, ctx.menuType(), page, placement);
        LOGGER.info("[RSI-bd] 已注册超越维度页签 {}", id);
    }

    static Object createPageProxy(ClassLoader loader, Class<?> pageType, PageIconStrategy iconStrategy,
                                  String titleKey, String[] art) throws ReflectiveOperationException {
        Object icon = iconStrategy.createIcon(art);
        PageHandler handler = new PageHandler(icon, iconStrategy, titleKey);
        return Proxy.newProxyInstance(loader, new Class<?>[] {pageType}, handler);
    }

    /** 屏蔽 BD 0.8（BdPixelIcon）与 0.9+（ComPixel OrePixelArt + OreIcon）的图标接口差异。 */
    record PageIconStrategy(Constructor<?> iconConstructor, Method composableIconMethod) {
        static PageIconStrategy resolve(ClassLoader loader, Class<?> pageType)
                throws ReflectiveOperationException {
            return resolve(loader, pageType, LEGACY_ICON_CLASS, COMPIXEL_PIXEL_ART_CLASS, COMPIXEL_ICON_KT_CLASS);
        }

        static PageIconStrategy resolve(ClassLoader loader, Class<?> pageType,
                                        String legacyIconClass, String pixelArtClass, String iconKtClass)
                throws ReflectiveOperationException {
            if (hasComposableIconMethod(pageType)) {
                Class<?> artType = Class.forName(pixelArtClass, true, loader);
                Constructor<?> artConstructor = artType.getConstructor(String[].class);
                Class<?> iconKtType = Class.forName(iconKtClass, true, loader);
                Method oreIcon = findOreIconMethod(iconKtType, artType);
                if (oreIcon == null) {
                    throw new NoSuchMethodException(iconKtClass + "#OreIcon(" + pixelArtClass + ", ...)");
                }
                oreIcon.setAccessible(true);
                return new PageIconStrategy(artConstructor, oreIcon);
            }
            Class<?> legacyType = Class.forName(legacyIconClass, true, loader);
            return new PageIconStrategy(legacyType.getConstructor(String[].class), null);
        }

        boolean isComposable() {
            return composableIconMethod != null;
        }

        Object createIcon(String[] art) throws ReflectiveOperationException {
            return iconConstructor.newInstance((Object) art.clone());
        }

        void renderComposableIcon(Object icon, Object composer) throws Throwable {
            if (composableIconMethod == null || composer == null) return;
            try {
                composableIconMethod.invoke(null, icon, null, 0L, null, composer, 0, ORE_ICON_DEFAULT_MASK);
            } catch (InvocationTargetException error) {
                throw error.getCause();
            }
        }

        private static boolean hasComposableIconMethod(Class<?> pageType) {
            for (Method method : pageType.getMethods()) {
                if ("Icon".equals(method.getName())
                        && method.getParameterCount() == 2
                        && method.getParameterTypes()[1] == int.class) {
                    return true;
                }
            }
            return false;
        }

        private static Method findOreIconMethod(Class<?> iconKtType, Class<?> artType) {
            for (Method method : iconKtType.getMethods()) {
                String name = method.getName();
                if (!Modifier.isStatic(method.getModifiers())) continue;
                if (!"OreIcon".equals(name) && !name.startsWith("OreIcon-")) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 7
                        && params[0] == artType
                        && params[2] == long.class
                        && params[5] == int.class
                        && params[6] == int.class) {
                    return method;
                }
            }
            return null;
        }
    }

    /** 一次解析四页共用的超越维度 0.8+ 反射句柄。 */
    private record PageRegistrationContext(
            ClassLoader loader,
            Class<?> menuType,
            Class<?> pageType,
            PageIconStrategy iconStrategy,
            Method registerMethod,
            Object registerTarget,
            Method lastMethod,
            Object lastTarget
    ) {
        static PageRegistrationContext resolve(ClassLoader loader, Class<?> menuType)
                throws ReflectiveOperationException {
            Class<?> pageType = Class.forName(MOD_PAGE_PACKAGE + "BdPage", true, loader);
            Class<?> pagesType = Class.forName(MOD_PAGE_PACKAGE + "BdPages", true, loader);
            PageIconStrategy iconStrategy = PageIconStrategy.resolve(loader, pageType);
            Object pagesInstance = instanceOf(pagesType);
            Method register = findMethod(pagesType, "register", 4);
            if (register == null) return null;
            register.setAccessible(true);
            Object registerTarget = Modifier.isStatic(register.getModifiers()) ? null : pagesInstance;
            Method last = null;
            Object lastTarget = null;
            try {
                last = pagesType.getMethod("last");
                last.setAccessible(true);
                lastTarget = Modifier.isStatic(last.getModifiers()) ? null : pagesInstance;
            } catch (ReflectiveOperationException | RuntimeException ignored) {
            }
            return new PageRegistrationContext(
                    loader, menuType, pageType, iconStrategy, register, registerTarget, last, lastTarget);
        }

        Object createPlacement() {
            if (lastMethod == null) return null;
            try {
                return lastMethod.invoke(lastTarget);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return null;
            }
        }
    }

    /** 按名字取网络终端菜单类型；缺失时返回 {@code null}，由调用方跳过注册。 */
    private static Class<?> terminalMenuType(ClassLoader loader) {
        try {
            return Class.forName(TERMINAL_MENU_CLASS, false, loader);
        } catch (ClassNotFoundException | LinkageError error) {
            return null;
        }
    }

    /**
     * 页面尺寸沿用 BD 主页面尺寸。BdTabbedWindow 会按页面 size 动画缩放窗口，
     * 早先返回“内容自适应”会让终端在切到我们的页签时整窗变小，看着像触发了 BD 界面变化。
     */
    private static Object createDefaultSize() {
        Class<?> type = sizeType;
        if (type == null) return null;
        PageSize cached = cachedDefaultSize;
        if (cached != null && cached.type() == type
                && (cached.value() != null || System.nanoTime() - cached.retryAfter() < 0)) {
            return cached.value();
        }
        // 首次布局时再解析，避免注册阶段尚未就绪；全部失败时限频重试。
        Object resolved = resolveDefaultSize(type);
        cachedDefaultSize = new PageSize(type, resolved, System.nanoTime() + 5_000_000_000L);
        return resolved;
    }

    private static Object resolveDefaultSize(Class<?> type) {
        if (type == null) return null;
        Object main = mainPageSize(type);
        if (main != null) return main;
        try {
            Class<?> contentType = Class.forName(MOD_PAGE_PACKAGE + "BdPageSize$Content", true,
                    type.getClassLoader());
            try {
                Constructor<?> constructor = contentType.getDeclaredConstructor();
                constructor.setAccessible(true);
                return constructor.newInstance();
            } catch (NoSuchMethodException ignored) {
                Constructor<?> constructor = contentType.getDeclaredConstructor(Integer.class, Integer.class);
                constructor.setAccessible(true);
                return constructor.newInstance(null, null);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // 下面用固定尺寸兜底。
        }
        try {
            Class<?> fixedType = Class.forName(MOD_PAGE_PACKAGE + "BdPageSize$Fixed", true,
                    type.getClassLoader());
            Constructor<?> constructor = fixedType.getDeclaredConstructor(int.class, int.class);
            constructor.setAccessible(true);
            return constructor.newInstance(200, 180);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            LOGGER.warn("无法构造超越维度页面尺寸，使用默认值", error);
            return null;
        }
    }

    /** {@code BdPageSize$Main.INSTANCE}，即 BD 主页面的窗口尺寸。 */
    private static Object mainPageSize(Class<?> sizeType) {
        try {
            Class<?> mainType = Class.forName(MOD_PAGE_PACKAGE + "BdPageSize$Main", true,
                    sizeType.getClassLoader());
            Field instance = mainType.getField("INSTANCE");
            instance.setAccessible(true);
            return instance.get(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /** Kotlin object 取 INSTANCE；纯静态类返回 null。 */
    private static Object instanceOf(Class<?> type) {
        try {
            Field field = type.getField("INSTANCE");
            field.setAccessible(true);
            return field.get(null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, int parameterCount) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                return method;
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                return method;
            }
        }
        return null;
    }

    /**
     * BdPage 的代理实现：只提供页签图标、标题与尺寸。
     * 这些页签不会被真正选中（点击已被拦截），所以内容回调保持空实现。
     */
    private static final class PageHandler implements InvocationHandler {
        private final Object icon;
        private final PageIconStrategy iconStrategy;
        private final String titleKey;

        private PageHandler(Object icon, PageIconStrategy iconStrategy, String titleKey) {
            this.icon = icon;
            this.iconStrategy = iconStrategy;
            this.titleKey = titleKey;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "getIcon":
                    return icon;
                case "Icon":
                    if (args != null && args.length >= 1) {
                        iconStrategy.renderComposableIcon(icon, args[0]);
                    }
                    return null;
                case "title":
                    return Component.translatable(titleKey);
                case "appliesTo":
                    return Boolean.TRUE;
                case "size":
                    return createDefaultSize();
                case "snapshot":
                    return null;
                case "handle":
                    return null;
                case "Content":
                    // 兜底：正常情况下点击已在 BdPageSelection#open 里被拦下，页面永远不会被选中。
                    // 万一拦截没生效（例如 BD 改了切页入口），这里立刻切回主页面，
                    // 至少保证存储内容还在屏幕上，而不是变成一个空白页。
                    returnToMainPage(args);
                    return null;
                case "toString":
                    return "RSI page " + titleKey;
                case "hashCode":
                    return System.identityHashCode(proxy);
                case "equals":
                    return proxy == (args == null || args.length == 0 ? null : args[0]);
                default:
                    if (method.isDefault()) {
                        try {
                            return InvocationHandler.invokeDefault(proxy, method, args);
                        } catch (InvocationTargetException error) {
                            throw error.getCause();
                        }
                    }
                    return defaultReturn(method.getReturnType());
            }
        }

        /** 把页面切回 BD 主页面（存储界面）。参数顺序见 {@code BdPage#Content} 的签名。 */
        private static void returnToMainPage(Object[] args) {
            if (args == null || args.length < 3 || args[2] == null) return;
            Method open = RETURN_OPEN_METHOD.get(args[2].getClass());
            if (open == null) return;
            try {
                open.invoke(args[2], "main");
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 拿不到作用域就什么都不做，保持 BD 自己的行为。
            }
        }

        private static Object defaultReturn(Class<?> returnType) {            if (returnType == boolean.class) return Boolean.FALSE;
            if (returnType == int.class) return 0;
            if (returnType == long.class) return 0L;
            if (returnType == float.class) return 0f;
            if (returnType == double.class) return 0d;
            return null;
        }
    }
}
