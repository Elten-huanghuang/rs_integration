package com.huanghuang.rsintegration.mods.botania;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import vazkii.botania.api.block.PetalApothecary;
import vazkii.botania.api.recipe.PetalApothecaryRecipe;
import vazkii.botania.common.block.block_entity.PetalApothecaryBlockEntity;
import javax.annotation.Nonnull;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
public final class PetalApothecaryBatchDelegate extends AbstractBatchDelegate {
 private ServerLevel level; private BlockPos pos; private PetalApothecaryRecipe recipe; private ItemStack expected=ItemStack.EMPTY; private boolean started; private long startTick; private Set<UUID> entitiesBefore=Set.of();
 @Override public boolean validateAndInit(@Nonnull ServerPlayer p,@Nonnull ResourceLocation id,ResourceLocation dim,@Nonnull BlockPos at){pos=at;machineDim=dim;machineServer=p.getServer();level=dim==null?p.serverLevel():p.getServer().getLevel(ResourceKey.create(Registries.DIMENSION,dim));if(level==null||!(level.getBlockEntity(pos) instanceof PetalApothecaryBlockEntity))return false;var r=level.getRecipeManager().byKey(id).orElse(null);if(!(r instanceof PetalApothecaryRecipe rr))return false;recipe=rr;expected=rr.getResultItem(level.registryAccess()).copy();if(storageEndpoint()==null)setStorageEndpoint(CraftEndpointSelection.resolveEndpointForCraft(p,level.dimension(),pos).orElse(null));return hasStorageAccess()&&!expected.isEmpty();}
 @Override
 public MaterialPlan materialPlan() {
     return MaterialPlan.graphSlots(recipeSlots());
 }

 List<IngredientSpec> recipeSlots() {if(recipe==null)return null;List<IngredientSpec>s=new ArrayList<>();for(Ingredient i:recipe.getIngredients())if(!i.isEmpty())s.add(new IngredientSpec(i,1));if(!recipe.getReagent().isEmpty())s.add(new IngredientSpec(recipe.getReagent(),1));return s;}
 @Override public boolean startSingleOperation(@Nonnull ServerPlayer p){if(storageEndpoint()==null)return false;List<ItemStack> materials=BotaniaDelegateSupport.extractAtomically(materialAccess(), storageEndpoint(),p,recipeSlots());if(materials.isEmpty())return false;if(start(p,materials))return true;BotaniaDelegateSupport.refund(materialAccess(), storageEndpoint(),p,materials);return false;}
 @Override public boolean startSingleOperation(@Nonnull ServerPlayer p,@Nonnull ExtractionLedger l){return false;}
 @Override public boolean startPreparedOperation(@Nonnull ServerPlayer p,@Nonnull List<ItemStack>m,@Nonnull ExtractionLedger l){useSharedLedger(l);return start(p,m);}
 private boolean start(ServerPlayer player,List<ItemStack>m){entitiesBefore=BotaniaDelegateSupport.snapshot(level,new AABB(pos).inflate(1.5));if(!(level.getBlockEntity(pos) instanceof PetalApothecaryBlockEntity be))return false;if(be.getFluid()==PetalApothecary.State.LAVA)return false;if(be.getFluid()==PetalApothecary.State.EMPTY&&!MachineWaterSupply.fillProperty(materialAccess(), "botania_petal_apothecary",1000,storageEndpoint(),player,()->{be.setFluid(PetalApothecary.State.WATER,false);be.setChanged();return be.getFluid()==PetalApothecary.State.WATER;}))return false;for(ItemStack s:m){ItemEntity e=new ItemEntity(level,pos.getX()+.5,pos.getY()+1.1,pos.getZ()+.5,s.copy());e.setDeltaMovement(0,0,0);BotaniaDelegateSupport.protectOperationInput(e);level.addFreshEntity(e);be.collideEntityItem(e);}started=true;startTick=level.getGameTime();markCraftStarted();return true;}
 @Override protected boolean isMachineCraftFinished(@Nonnull ServerLevel l,@Nonnull BlockEntity be){return started&&l.getEntitiesOfClass(ItemEntity.class,new AABB(pos).inflate(1.5),e->BotaniaDelegateSupport.isNew(e,entitiesBefore)&&e.isAlive()&&!e.getItem().isEmpty()&&ItemStack.isSameItem(e.getItem(),expected)&&l.getGameTime()>=startTick).stream().findAny().isPresent();}
 @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(@Nonnull ServerPlayer p) {for(ItemEntity e:level.getEntitiesOfClass(ItemEntity.class,new AABB(pos).inflate(1.5),x->BotaniaDelegateSupport.isNew(x,entitiesBefore)&&x.isAlive()&&ItemStack.isSameItem(x.getItem(),expected))){ItemStack s=e.getItem().copy();e.discard();return s;}return ItemStack.EMPTY;}
 @Override public ItemStack getExpectedOutput(){return expected.isEmpty()?null:expected;}@Override public AABB getOutputCaptureRegion(){return new AABB(pos).inflate(1.5);}@Override public BlockPos getMachinePos(){return pos;}@Override public void cleanup(@Nonnull ServerPlayer p){resetState();}
}
