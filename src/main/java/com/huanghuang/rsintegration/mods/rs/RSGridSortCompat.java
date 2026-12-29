package com.huanghuang.rsintegration.mods.rs;

import com.refinedmods.refinedstorage.screen.grid.view.IGridView;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** RS 1.12.4 将强制排序从 sort 中拆出；旧版仅能使用原生可排序入口。 */
@OnlyIn(Dist.CLIENT)
public final class RSGridSortCompat {
    private static final MethodHandle FORCE_SORT = findForceSort();

    private RSGridSortCompat() {}

    private static MethodHandle findForceSort() {
        try {
            return MethodHandles.publicLookup().findVirtual(IGridView.class, "forceSort",
                    MethodType.methodType(void.class));
        } catch (NoSuchMethodException absent) {
            return null;
        } catch (IllegalAccessException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static String versionIfNeeded() {
        return FORCE_SORT != null ? "" : RuntimeVersion.VALUE;
    }

    private static final class RuntimeVersion {
        private static final String VALUE = ModList.get().getModContainerById("refinedstorage")
                .map(mod -> mod.getModInfo().getVersion().toString()).orElse("");
    }

    private static boolean legacy(String version) {
        if (FORCE_SORT != null) return false;
        if ("1.12.3".equals(version)) return true;
        throw new IllegalStateException("未验证的缺少 forceSort 的 RS 版本: " + version);
    }

    public static boolean canRefresh(boolean screenCanSort) {
        return canRefresh(screenCanSort, versionIfNeeded());
    }

    static boolean canRefresh(boolean screenCanSort, String version) {
        return !legacy(version) || screenCanSort;
    }

    public static void refresh(IGridView view) {
        refresh(view, versionIfNeeded());
    }

    static void refresh(IGridView view, String version) {
        if (legacy(version)) {
            view.sort();
            return;
        }
        try {
            FORCE_SORT.invokeExact(view);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("RS 原生强制排序调用失败", failure);
        }
    }
}
