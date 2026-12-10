package dev.skyfall.entity;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

public final class TetherEntity extends Entity {
    private static final EntityDataAccessor<Integer> OWNER_ID = SynchedEntityData.defineId(TetherEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> TARGET_ID = SynchedEntityData.defineId(TetherEntity.class, EntityDataSerializers.INT);
    private ChainwardenEntity owner;
    private int hitsRemaining = 3;

    public TetherEntity(EntityType<? extends TetherEntity> type, Level level) {
        super(type, level);
        noPhysics = true;
    }

    public void bind(ChainwardenEntity owner, Player target) {
        this.owner = owner;
        entityData.set(OWNER_ID, owner.getId());
        entityData.set(TARGET_ID, target.getId());
        setPos(target.getX(), target.getY(), target.getZ());
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        builder.define(OWNER_ID, -1).define(TARGET_ID, -1);
    }

    @Override
    public void tick() {
        super.tick();
        if (!(level() instanceof ServerLevel server)) return;
        if (owner == null && server.getEntity(entityData.get(OWNER_ID)) instanceof ChainwardenEntity warden) owner = warden;
        Entity target = server.getEntity(entityData.get(TARGET_ID));
        if (owner == null || !owner.isAlive() || !(target instanceof Player player) || !player.isAlive()) {
            if (owner != null) owner.onTetherEnded(this, false);
            discard();
            return;
        }
        setPos(player.getX(), player.getY(), player.getZ());
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (!(level() instanceof ServerLevel level)) return false;
        if (!(source.getEntity() instanceof Player player) || !(player.getMainHandItem().getItem() instanceof AxeItem)) return false;
        hitsRemaining--;
        if (hitsRemaining > 0) {
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.CRIT, getX(), getY() + 1.4, getZ(),
                    7, 0.35, 0.55, 0.35, 0.08);
            level.playSound(null, blockPosition(), net.minecraft.sounds.SoundEvents.CHAIN_HIT,
                    net.minecraft.sounds.SoundSource.PLAYERS, 0.8F, 0.8F + 0.12F * (3 - hitsRemaining));
            return true;
        }
        if (owner == null && level.getEntity(entityData.get(OWNER_ID)) instanceof ChainwardenEntity warden) owner = warden;
        if (owner != null) owner.onTetherEnded(this, true);
        level.broadcastEntityEvent(this, (byte) 3);
        level.playSound(null, blockPosition(), net.minecraft.sounds.SoundEvents.CHAIN_BREAK,
                net.minecraft.sounds.SoundSource.PLAYERS, 0.9F, 1.15F);
        discard();
        return true;
    }

    @Override
    public boolean isPickable() { return true; }
    @Override
    public boolean isAttackable() { return true; }
    @Override
    public boolean isPushable() { return false; }
    @Override
    public EntityDimensions getDimensions(Pose pose) { return EntityDimensions.scalable(1.25F, 8.0F); }
    @Override
    public net.minecraft.network.protocol.Packet<net.minecraft.network.protocol.game.ClientGamePacketListener> getAddEntityPacket(net.minecraft.server.level.ServerEntity serverEntity) {
        return super.getAddEntityPacket(serverEntity);
    }
    @Override
    protected void readAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) { }
    @Override
    protected void addAdditionalSaveData(net.minecraft.nbt.CompoundTag tag) { }

    public Entity getOwnerEntity() { return level().getEntity(entityData.get(OWNER_ID)); }
    public Entity getTargetEntity() { return level().getEntity(entityData.get(TARGET_ID)); }
    public Vec3 getOwnerAnchor(float partialTick) {
        Entity source = getOwnerEntity();
        return source == null ? position() : source.getPosition(partialTick).add(0, source.getBbHeight() * 0.72, 0);
    }
    public Vec3 getTargetAnchor(float partialTick) {
        Entity target = getTargetEntity();
        return target == null ? position() : target.getPosition(partialTick).add(0, target.getBbHeight() * 0.55, 0);
    }
}
