package com.huanghuang.rsintegration.mods.botania;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

import java.util.*;

final class BotaniaDelegateSupport {
 private BotaniaDelegateSupport(){}
 static List<ItemStack> extractAtomically(MaterialAccess access, CraftStorageEndpoint endpoint, ServerPlayer player,
                                          List<IngredientSpec> specs) {
  List<ItemStack> out = new ArrayList<>();
  for (IngredientSpec spec : specs) {
   var result = access.extractMatching(player, endpoint, spec.ingredient(), spec.count(), false);
   ItemStack combined = ItemStack.EMPTY;
   for (ItemStack stack : result.extractedStacks()) {
    if (stack == null || stack.isEmpty()) continue;
    if (combined.isEmpty()) combined = stack.copy();
    else if (MaterialMatcher.equivalentRuntimeFragment(combined, stack)) combined.grow(stack.getCount());
   }
   if (combined.isEmpty() || combined.getCount() < spec.count()) {
    refund(access, endpoint, player, result.extractedStacks());
    refund(access, endpoint, player, out);
    return List.of();
   }
   out.add(combined);
  }
  return out;
 }
 static void refund(MaterialAccess access, CraftStorageEndpoint endpoint, ServerPlayer player, List<ItemStack> stacks){for(ItemStack s:stacks)if(!s.isEmpty())access.refund(player,endpoint,s);}
 static Set<UUID> snapshot(ServerLevel l,AABB b){Set<UUID>s=new HashSet<>();for(ItemEntity e:l.getEntitiesOfClass(ItemEntity.class,b))s.add(e.getUUID());return s;}
 static boolean isNew(ItemEntity e,Set<UUID> before){return e.isAlive()&&!before.contains(e.getUUID());}
 static void protectOperationInput(ItemEntity entity) {
  entity.setPickUpDelay(Integer.MAX_VALUE);
  entity.setThrower(entity.getUUID());
  // 次元磁铁和普通背包磁铁直接收取实体，不检查玩家拾取延迟。
  entity.getPersistentData().putBoolean("PreventRemoteMovement", true);
 }
}
