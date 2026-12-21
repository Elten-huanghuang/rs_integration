package com.huanghuang.rsintegration.feature.goety.menu;

import com.huanghuang.rsintegration.feature.goety.brewing.BrewCatalog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import java.util.List;

/** 共用客户端快照和槽位布局，避免依赖可选模组的坩埚类。 */
public abstract class BrewNotebookMenu extends AbstractContainerMenu {
    public static final int WIDTH = 580, HEIGHT = 314;
    public static final int BAG_X = 401, BAG_Y = 197;

    public CompoundTag clientState = new CompoundTag();
    public List<BrewCatalog.Entry> clientCatalog = List.of();
    public int clientRevision;

    protected BrewNotebookMenu(MenuType<?> type, int id) {
        super(type, id);
    }
}
