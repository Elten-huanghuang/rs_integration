package com.huanghuang.rsintegration.mixin.itemcollectors;


import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Method;

/** Prevents a nearby Item Collectors block from stealing delayed machine output. */
@Pseudo
@Mixin(targets = "com.supermartijn642.itemcollectors.CollectorBlockEntity", remap = false)
public abstract class CollectorBlockEntityMixin {
    @Unique
    private static final ClassValue<Method> RSI_AFFECTED_AREA = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            try {
                Method m = type.getMethod("getAffectedArea");
                m.setAccessible(true);
                return m;
            } catch (ReflectiveOperationException ignored) {
                return null;
            }
        }
    };

    @Inject(method = "update", at = @At("HEAD"), cancellable = true, remap = false)
    private void rsi$skipActiveCraftOutputZone(CallbackInfo ci) {
        BlockEntity self = (BlockEntity) (Object) this;
        Level level = self.getLevel();
        if (level == null || level.isClientSide || !CraftOutputInterceptor.hasActiveZones(level)) return;
        Method method = RSI_AFFECTED_AREA.get(self.getClass());
        if (method == null) return;
        try {
            Object area = method.invoke(self);
            if (area instanceof AABB bounds
                    && CraftOutputInterceptor.intersectsActiveZone(level, bounds)) {
                ci.cancel();
            }
        } catch (ReflectiveOperationException ignored) {
            // A future Item Collectors version with no affected-area accessor
            // simply keeps its normal behavior instead of blocking its tick.
        }
    }
}
