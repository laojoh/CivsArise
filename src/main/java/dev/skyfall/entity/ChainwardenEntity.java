package dev.skyfall.entity;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;

public final class ChainwardenEntity extends PathfinderMob {
    private static final double TARGET_RANGE = 80.0;
    private int tetherCooldown = 100;
    private int rangedCooldown = 80;
    private int tetherWindup;
    private int rangedWindup;
    private int smashWindup;
    private int smashCooldown = 80;
    private int beamTicks;
    private int beamShotCooldown;
    private int tetherId = -1;
    private int tetherTargetId = -1;
    private boolean tetheredPlayerWasHit;
    private Vec3 beamDirection = Vec3.ZERO;
    private double beamLength;
    private boolean smashAirborne;

    public ChainwardenEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        setPersistenceRequired();
        ItemStack mace = new ItemStack(Items.MACE);
        mace.set(DataComponents.CUSTOM_NAME, Component.literal("Chainwarden's Skybreaker"));
        var enchantments = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        mace.enchant(enchantments.getOrThrow(Enchantments.DENSITY), 4);
        mace.enchant(enchantments.getOrThrow(Enchantments.WIND_BURST), 2);
        ItemStack axe = new ItemStack(Items.IRON_AXE);
        // Keep the held axe's visual while using the tuned mob attack value below.
        axe.set(DataComponents.ATTRIBUTE_MODIFIERS, ItemAttributeModifiers.EMPTY);
        setItemSlot(EquipmentSlot.MAINHAND, axe);
        setItemSlot(EquipmentSlot.OFFHAND, mace);
        setDropChance(EquipmentSlot.MAINHAND, 0.0F);
        setDropChance(EquipmentSlot.OFFHAND, 1.0F);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 200.0)
                .add(Attributes.MOVEMENT_SPEED, 0.5)
                // 27 raw damage resolves to about 4 health (2 hearts) through full Prot IV netherite.
                .add(Attributes.ATTACK_DAMAGE, 27.0)
                .add(Attributes.FOLLOW_RANGE, TARGET_RANGE)
                .add(Attributes.KNOCKBACK_RESISTANCE, 0.55)
                .add(Attributes.ARMOR, 7.0)
                .add(Attributes.STEP_HEIGHT, 1.2);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(2, new MeleeAttackGoal(this, 1.15, false));
        goalSelector.addGoal(7, new WaterAvoidingRandomStrollGoal(this, 0.8));
        goalSelector.addGoal(8, new LookAtPlayerGoal(this, Player.class, 12.0F));
        targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(this, Player.class, 10, true, false,
                entity -> !(entity instanceof Player player) || (!player.isCreative() && !player.isSpectator())));
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide || !(level() instanceof ServerLevel server)) return;

        if (tetherCooldown > 0) tetherCooldown--;
        if (rangedCooldown > 0) rangedCooldown--;
        if (smashCooldown > 0) smashCooldown--;

        if (smashAirborne) {
            navigation.stop();
            if (onGround()) performJumpSmash(server);
            else return;
        }

        LivingEntity target = getTarget();
        if (!(target instanceof Player player) || !player.isAlive() || player.isCreative() || player.isSpectator()) {
            cancelTether(server);
            tetherWindup = 0;
            rangedWindup = 0;
            smashWindup = 0;
            return;
        }

        double distance = distanceTo(player);
        if (smashWindup > 0) {
            navigation.stop();
            setDeltaMovement(getDeltaMovement().scale(0.65));
            smashWindup--;
            telegraphJumpSmash(server, player);
            if (smashWindup == 0) launchJumpSmash(server, player);
            return;
        }
        if (onGround() && smashCooldown == 0 && distance > 2.5 && distance < 9.0) {
            smashWindup = 24;
            server.playSound(null, blockPosition(), SoundEvents.MACE_SMASH_GROUND_HEAVY,
                    SoundSource.HOSTILE, 0.9F, 0.65F);
            return;
        }

        boolean climbingAway = player.getDeltaMovement().x > 0.1 || player.getDeltaMovement().z > 0.1 || player.getDeltaMovement().y > 0.1;
        if (tetherWindup > 0) {
            tetherWindup--;
            telegraph(server, player);
            if (tetherWindup == 0) launchTether(server, player);
        } else if (tetherCooldown == 0 && tetherId < 0 && distance < 25.0 && distance > 4.0 && climbingAway) {
            tetherWindup = 24;
            server.playSound(null, blockPosition(), SoundEvents.CHAIN_STEP, SoundSource.HOSTILE, 0.9F, 0.65F);
        }

        if (tetherId >= 0) {
            Entity tether = server.getEntity(tetherId);
            if (!(tether instanceof TetherEntity chain) || !chain.isAlive()) {
                tetherId = -1;
                tetherTargetId = -1;
            } else if (player.getId() == tetherTargetId) {
                reelPlayer(player);
            } else {
                cancelTether(server);
            }
        }

        // The long-range attack is a clearly telegraphed, single Warden-style sonic shriek.
        if (rangedWindup > 0) {
            rangedWindup--;
            aimBeamAt(player);
            showBeam(server, beamDirection, beamLength, ParticleTypes.ELECTRIC_SPARK);
            if (rangedWindup % 6 == 0) {
                server.playSound(null, blockPosition(), SoundEvents.WARDEN_SONIC_CHARGE,
                        SoundSource.HOSTILE, 0.9F, 0.65F + 0.015F * (48 - rangedWindup));
            }
            if (rangedWindup == 0) {
                releaseSonicShriek(server, player);
                rangedCooldown = 100 + random.nextInt(81);
            }
        } else if (distance > 14.0 && distance < 70.0 && rangedCooldown == 0
                && tetherWindup == 0 && tetherId < 0) {
            rangedWindup = 48;
            aimBeamAt(player);
            server.playSound(null, blockPosition(), SoundEvents.WARDEN_SONIC_CHARGE,
                    SoundSource.HOSTILE, 1.0F, 0.5F);
        }
    }

    private void telegraph(ServerLevel server, Player target) {
        if (tetherWindup % 5 == 0) {
            server.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY() + target.getBbHeight() * 0.6,
                    target.getZ(), 5, 0.35, 0.45, 0.35, 0.04);
        }
    }

    private void launchTether(ServerLevel server, Player target) {
        if (!target.isAlive() || distanceTo(target) > 28.0) return;
        TetherEntity tether = new TetherEntity(dev.skyfall.Skyfall.TETHER.get(), level());
        tether.bind(this, target);
        server.addFreshEntity(tether);
        tetherId = tether.getId();
        tetherTargetId = target.getId();
        tetheredPlayerWasHit = false;
        server.playSound(null, blockPosition(), SoundEvents.CHAIN_BREAK, SoundSource.HOSTILE, 1.0F, 0.7F);
    }

    private void reelPlayer(Player player) {
        Vec3 toward = position().subtract(player.position());
        Vec3 horizontal = new Vec3(toward.x, 0, toward.z);
        if (horizontal.lengthSqr() > 2.25) {
            Vec3 pull = horizontal.normalize().scale(0.9);
            Vec3 current = player.getDeltaMovement();
            player.setDeltaMovement(current.x * 0.25 + pull.x, Math.min(current.y, -0.2), current.z * 0.25 + pull.z);
            player.hurtMarked = true;
        }
    }

    @Override
    public boolean doHurtTarget(Entity target) {
        boolean hit = super.doHurtTarget(target);
        if (hit && target instanceof Player player) {
            noteTetheredPlayerHit(player);
        }
        return hit;
    }

    public static void onLivingDamage(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof Player player)
                || !(event.getSource().getEntity() instanceof ChainwardenEntity warden)
                || event.getSource().getDirectEntity() != warden) return;
        warden.noteTetheredPlayerHit(player);
    }

    private void noteTetheredPlayerHit(Player player) {
        if (player.getId() == tetherTargetId && tetherId >= 0) tetheredPlayerWasHit = true;
    }

    private void telegraphJumpSmash(ServerLevel server, Player target) {
        Vec3 center = target.position();
        for (int i = 0; i < 20; i++) {
            double angle = Math.PI * 2.0 * i / 20.0;
            double radius = 3.8 + (smashWindup % 6) * 0.08;
            server.sendParticles(ParticleTypes.CRIT,
                    center.x + Math.cos(angle) * radius, center.y + 0.08,
                    center.z + Math.sin(angle) * radius, 1, 0, 0, 0, 0);
        }
        if (smashWindup % 6 == 0) {
            server.playSound(null, target.blockPosition(), SoundEvents.MACE_SMASH_GROUND,
                    SoundSource.HOSTILE, 0.65F, 0.7F);
        }
    }

    private void launchJumpSmash(ServerLevel server, Player target) {
        Vec3 toward = target.position().subtract(position());
        Vec3 horizontal = new Vec3(toward.x, 0, toward.z);
        if (horizontal.lengthSqr() > 0.01) horizontal = horizontal.normalize().scale(0.62);
        setDeltaMovement(horizontal.x, 0.95, horizontal.z);
        hasImpulse = true;
        smashAirborne = true;
        smashCooldown = 180;
        server.playSound(null, blockPosition(), SoundEvents.IRON_GOLEM_ATTACK,
                SoundSource.HOSTILE, 1.0F, 0.7F);
    }

    private void performJumpSmash(ServerLevel server) {
        smashAirborne = false;
        Vec3 center = position();
        for (Player player : server.getEntitiesOfClass(Player.class, getBoundingBox().inflate(5.0, 5.0, 5.0),
                p -> p.isAlive() && !p.isCreative() && !p.isSpectator())) {
            if (player.distanceToSqr(this) > 25.0) continue;
            if (player.isBlocking()) player.disableShield();
            player.hurt(damageSources().mobAttack(this), 16.0F);
            Vec3 away = player.position().subtract(center);
            player.knockback(1.35, away.x, away.z);
            Vec3 velocity = player.getDeltaMovement();
            player.setDeltaMovement(velocity.x, Math.min(velocity.y, -0.45), velocity.z);
            player.hurtMarked = true;
        }
        server.playSound(null, blockPosition(), SoundEvents.MACE_SMASH_GROUND_HEAVY,
                SoundSource.HOSTILE, 1.4F, 0.7F);
        server.sendParticles(ParticleTypes.EXPLOSION, getX(), getY() + 0.2, getZ(), 3, 0.8, 0.2, 0.8, 0.05);
        server.sendParticles(ParticleTypes.CLOUD, getX(), getY() + 0.15, getZ(), 36, 2.2, 0.15, 2.2, 0.08);
        for (int i = 0; i < 28; i++) {
            double angle = Math.PI * 2.0 * i / 28.0;
            server.sendParticles(ParticleTypes.CRIT,
                    getX() + Math.cos(angle) * 4.0, getY() + 0.1,
                    getZ() + Math.sin(angle) * 4.0, 1, 0, 0, 0, 0);
        }
    }

    private void aimBeamAt(Player target) {
        Vec3 origin = position().add(0, getBbHeight() * 0.65, 0);
        Vec3 toTarget = target.position().add(0, target.getBbHeight() * 0.55, 0).subtract(origin);
        double flightTicks = Mth.clamp(toTarget.length() / 4.2, 0.0, 24.0);
        Vec3 predicted = target.position().add(0, target.getBbHeight() * 0.55, 0)
                .add(target.getDeltaMovement().scale(flightTicks));
        Vec3 aim = predicted.subtract(origin);
        beamLength = Mth.clamp(aim.length(), 16.0, 80.0);
        beamDirection = aim.normalize();
    }

    private void showBeam(ServerLevel server, Vec3 direction, double length, net.minecraft.core.particles.ParticleOptions particle) {
        if (direction.lengthSqr() < 0.001 || length <= 0.0) return;
        Vec3 origin = position().add(0, getBbHeight() * 0.65, 0);
        int points = Math.max(8, (int) (length / 2.0));
        for (int i = 1; i <= points; i++) {
            Vec3 point = origin.add(direction.scale(length * i / points));
            server.sendParticles(particle, point.x, point.y, point.z, 1, 0.025, 0.025, 0.025, 0.0);
        }
    }

    private void releaseSonicShriek(ServerLevel server, Player target) {
        if (beamDirection.lengthSqr() < 0.001 || beamLength <= 0.0) return;
        Vec3 origin = position().add(0, getBbHeight() * 0.65, 0);
        Vec3 end = origin.add(beamDirection.scale(beamLength));
        server.playSound(null, blockPosition(), SoundEvents.WARDEN_SONIC_BOOM,
                SoundSource.HOSTILE, 1.5F, 0.75F);

        // Sonic boom damage intentionally follows vanilla's armor- and shield-piercing damage type.
        var hitPoint = target.getBoundingBox().inflate(0.35).clip(origin, end);
        if (target.isAlive() && hitPoint.isPresent()) {
            target.hurt(damageSources().sonicBoom(this), 10.0F);
            Vec3 push = beamDirection.scale(0.8);
            target.push(push.x, push.y * 0.35, push.z);
            target.hurtMarked = true;
        }

        // Sweep a visible wave down the locked firing line, with the vanilla shriek at its impact.
        int points = Math.max(8, (int) (beamLength / 2.0));
        for (int i = 1; i <= points; i++) {
            Vec3 point = origin.add(beamDirection.scale(beamLength * i / points));
            server.sendParticles(ParticleTypes.SONIC_BOOM, point.x, point.y, point.z,
                    1, 0.0, 0.0, 0.0, 0.0);
        }
        server.sendParticles(ParticleTypes.SONIC_BOOM, end.x, end.y, end.z, 1, 0, 0, 0, 0);
    }

    public void onTetherEnded(TetherEntity tether, boolean playerBrokeIt) {
        if (tether.getId() == tetherId) {
            tetherId = -1;
            tetherTargetId = -1;
            if (playerBrokeIt && !tetheredPlayerWasHit) tetherCooldown = 280;
            else tetherCooldown = 0;
            tetheredPlayerWasHit = false;
        }
    }

    private void cancelTether(ServerLevel server) {
        cancelTether(server, true);
    }

    private void cancelTether(ServerLevel server, boolean applyCooldown) {
        if (tetherId < 0) return;
        Entity entity = server.getEntity(tetherId);
        if (entity != null) entity.discard();
        tetherId = -1;
        tetherTargetId = -1;
        tetheredPlayerWasHit = false;
        tetherCooldown = applyCooldown ? 280 : 0;
    }

    @Override
    public boolean hurt(net.minecraft.world.damagesource.DamageSource source, float amount) {
        return super.hurt(source, amount);
    }

    @Override
    public boolean isPersistenceRequired() { return true; }
}
