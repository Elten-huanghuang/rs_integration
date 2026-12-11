package com.huanghuang.rsintegration.mixin.refinedstorage.accessor;

import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingRequestInfo;
import com.refinedmods.refinedstorage.screen.CraftingMonitorScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import java.util.List;
import java.util.UUID;

@Mixin(value = CraftingMonitorScreen.Task.class, remap = false)
public interface MonitorTaskAccessor {
    @Accessor("id") UUID rsi$id();
    @Accessor("requested") ICraftingRequestInfo rsi$requested();
    @Accessor("qty") int rsi$quantity();
    @Accessor("executionStarted") long rsi$executionStarted();
    @Accessor("completionPercentage") int rsi$completionPercentage();
    @Accessor("elements") List<ICraftingMonitorElement> rsi$elements();
}
