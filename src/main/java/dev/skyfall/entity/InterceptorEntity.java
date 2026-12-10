package dev.skyfall.entity;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.phys.Vec3;

public final class InterceptorEntity extends PathfinderMob {
 private enum Phase { PURSUIT, TELEGRAPH, DIVE, RECOVERY }
 private static final double RANGE=48.0, SAFE_CLEARANCE=8.0;
 private Phase phase=Phase.PURSUIT;
 private int phaseTicks, targetRefresh;
 private boolean hit;
 private Vec3 recovery=Vec3.ZERO;

 public InterceptorEntity(EntityType<? extends PathfinderMob> type, Level level) {
  super(type,level); setPersistenceRequired(); setNoGravity(true);
  setItemSlot(EquipmentSlot.CHEST,new ItemStack(Items.ELYTRA));
  setItemSlot(EquipmentSlot.MAINHAND,new ItemStack(Items.MACE));
  setDropChance(EquipmentSlot.CHEST,0.0F); setDropChance(EquipmentSlot.MAINHAND,0.0F);
 }
 public static AttributeSupplier.Builder createAttributes() {
  return Mob.createMobAttributes().add(Attributes.MAX_HEALTH,120.0).add(Attributes.MOVEMENT_SPEED,0.35)
   .add(Attributes.FLYING_SPEED,0.75).add(Attributes.ATTACK_DAMAGE,10.0).add(Attributes.FOLLOW_RANGE,RANGE)
   .add(Attributes.KNOCKBACK_RESISTANCE,0.45).add(Attributes.ARMOR,6.0);
 }
 @Override public void tick() {
  super.tick();
  if(level().isClientSide || !(level() instanceof ServerLevel server)) return;
  setNoGravity(true); refreshTarget(server);
  Player target=getTarget() instanceof Player p && p.isAlive() ? p : null;
  if(target==null) { setDeltaMovement(getDeltaMovement().scale(0.92)); return; }
  if((horizontalCollision || verticalCollision) && phase!=Phase.RECOVERY) beginRecovery(server,target);
  switch(phase) {
   case PURSUIT -> pursue(target);
   case TELEGRAPH -> telegraph(server,target);
   case DIVE -> dive(server,target);
   case RECOVERY -> recover(server, target);
  }
  faceVelocity();
 }
 private void refreshTarget(ServerLevel server) {
  targetRefresh++;
  Player current=getTarget() instanceof Player p ? p : null;
  if(targetRefresh<20 && current!=null && current.isAlive() && current.distanceToSqr(this)<=RANGE*RANGE) return;
  targetRefresh=0; Player nearest=server.getNearestPlayer(this,RANGE);
  setTarget(nearest==null || nearest.isSpectator() || nearest.isCreative() ? null : nearest);
 }
 private void pursue(Player target) {
  phaseTicks++;
  double a=tickCount*0.035+getId();
  steer(target.position().add(Math.cos(a)*10,9,Math.sin(a)*10),0.72,0.11);
  if(phaseTicks>=70 || (distanceTo(target)<15 && phaseTicks>=35)) { phase=Phase.TELEGRAPH; phaseTicks=0; hit=false; }
 }
 private Vec3 impact(ServerLevel server,Player target) {
  Vec3 p=target.position().add(target.getDeltaMovement().scale(6));
  int y=server.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,Mth.floor(p.x),Mth.floor(p.z));
  return new Vec3(p.x,y+0.2,p.z);
 }
 private void telegraph(ServerLevel server,Player target) {
  phaseTicks++; Vec3 mark=impact(server,target); steer(mark.add(0,8,0),0.52,0.16);
  if(phaseTicks==1) server.playSound(null,blockPosition(),SoundEvents.ENDER_DRAGON_GROWL,SoundSource.HOSTILE,0.55F,1.45F);
  if(phaseTicks%4==0 || phaseTicks==1) {
   for(int i=0;i<16;i++){ double a=Math.PI*2*i/16; server.sendParticles(ParticleTypes.END_ROD,mark.x+Math.cos(a)*2.7,mark.y,mark.z+Math.sin(a)*2.7,1,0,0.05,0,0); }
   server.sendParticles(ParticleTypes.CRIT,mark.x,mark.y+0.4,mark.z,8,0.45,0.15,0.45,0.03);
  }
  if(phaseTicks>=28){ phase=Phase.DIVE; phaseTicks=0; hit=false; server.playSound(null,blockPosition(),SoundEvents.TRIDENT_THROW.value(),SoundSource.HOSTILE,0.8F,0.75F); }
 }
 private void dive(ServerLevel server,Player target) {
  phaseTicks++; Vec3 aim=target.position().add(0,target.getBbHeight()*0.45,0).add(target.getDeltaMovement().scale(5));
  steer(aim,1.65,0.28);
  if(getY()>target.getY()+1.5 && getDeltaMovement().y>-1.1) setDeltaMovement(getDeltaMovement().x,-1.1,getDeltaMovement().z);
  if(!hit && distanceTo(target)<=2.0) {
   target.hurt(damageSources().mobAttack(this),(float)getAttributeValue(Attributes.ATTACK_DAMAGE));
   hit=true; server.playSound(null,target.blockPosition(),SoundEvents.MACE_SMASH_GROUND_HEAVY,SoundSource.HOSTILE,0.9F,0.9F);
  }
  if(hit || phaseTicks>=30 || onGround()) beginRecovery(server,target);
 }
 private void beginRecovery(ServerLevel server,Player target) {
  phase=Phase.RECOVERY; phaseTicks=0; double side=getRandom().nextBoolean()?1:-1;
  double x=target.getX()+side*10,z=target.getZ()-side*8;
  int ground=server.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,Mth.floor(x),Mth.floor(z));
  recovery=new Vec3(x,Math.max(target.getY()+10,ground+SAFE_CLEARANCE),z);
 }
 private void recover(ServerLevel server,Player target) {
  phaseTicks++; int ground=server.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,Mth.floor(getX()),Mth.floor(getZ()));
  double clearance=getY()-ground;
  Vec3 destination=clearance<SAFE_CLEARANCE?new Vec3(recovery.x,Math.max(recovery.y,ground+12),recovery.z):recovery;
  steer(destination,0.9,clearance<SAFE_CLEARANCE?0.24:0.16);
  if(clearance<SAFE_CLEARANCE && getDeltaMovement().y<0.35) setDeltaMovement(getDeltaMovement().x,0.35,getDeltaMovement().z);
  else if(getY()>recovery.y+2.5 && getDeltaMovement().y>-0.45) setDeltaMovement(getDeltaMovement().x,-0.45,getDeltaMovement().z);
  if(phaseTicks%5==0) server.sendParticles(ParticleTypes.CLOUD,getX(),getY()-0.6,getZ(),3,0.35,0.15,0.35,0.01);
  if(distanceToSqr(recovery)<6.25 && clearance>=SAFE_CLEARANCE){ phase=Phase.PURSUIT; phaseTicks=0; }
 }
 private void steer(Vec3 destination,double speed,double response) {
  Vec3 offset=destination.subtract(position());
  if(offset.lengthSqr()<0.04){ setDeltaMovement(getDeltaMovement().scale(0.8)); return; }
  setDeltaMovement(getDeltaMovement().lerp(offset.normalize().scale(speed),response));
 }
 private void faceVelocity() {
  Vec3 v=getDeltaMovement(); if(v.horizontalDistanceSqr()>0.0025) { setYRot((float)(Mth.atan2(v.z,v.x)*180/Math.PI)-90); yRotO=getYRot(); }
 }
 @Override public boolean isPersistenceRequired(){ return true; }
}
