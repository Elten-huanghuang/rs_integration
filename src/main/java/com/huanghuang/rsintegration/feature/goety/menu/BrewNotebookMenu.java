package com.huanghuang.rsintegration.feature.goety.menu;

import com.huanghuang.rsintegration.feature.goety.brewing.BrewCatalog;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import java.util.List;

/** Shared client snapshot and slot layout, independent of the optional native cauldron classes. */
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
