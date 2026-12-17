package dev.civilizationsarise.entity;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * Melee combat that fights like a PvP player instead of walking straight in and swinging every second.
 *
 * <ul>
 *   <li>Respects the weapon's real attack cooldown (swords fast, axes slow) instead of a fixed timer.</li>
 *   <li>Jumps before swinging so the hit lands on the way down as a critical hit.</li>
 *   <li>Steps back out of reach after each hit, then comes back in when the weapon is ready.</li>
 *   <li>Circles the target between swings instead of standing still, swapping direction when blocked.</li>
 *   <li>Raises its shield while its own weapon recharges, and drops it just before swinging.</li>
 *   <li>Gives up on targets it cannot see for a while, or that drag it too far from its owner.</li>
 * </ul>
 *
 * Higher equipment tiers get better at crits, blocking and footwork, so far-out civilizations fight harder.
 */
final class SoldierCombatGoal extends Goal {
    private static final double ENGAGE_RANGE = 5.0;
    private static final double IDEAL_SPACING_MIN = 2.2;
    private static final double IDEAL_SPACING_MAX = 3.4;
    private static final int MAX_UNSEEN_TICKS = 100;
    private static final double OWNER_LEASH = 32.0;
    private static final double FORMATION_LEASH = 12.0;
    // Like a player: sprint to reach the fight and to step into a swing (see BasicNpc.WALK_SPEED).
    private static final double APPROACH_SPEED = BasicNpc.SPRINT_MULTIPLIER;
    private static final double STRIKE_SPEED = BasicNpc.SPRINT_MULTIPLIER;

    private final BasicNpc npc;
    private int attackCooldown;
    private int repathDelay;
    private int unseenTicks;
    private int strafeTicks;
    private float strafeSide = 1.0F;
    private int backOffTicks;
    private int readyTicks;
    private boolean critPlanned;

    SoldierCombatGoal(BasicNpc npc) {
        this.npc = npc;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
    }

    @Override
    public boolean canUse() {
        if (!this.npc.usesMelee() || this.npc.isOrderedToSit()) return false;
        LivingEntity target = this.npc.getTarget();
        return target != null && target.isAlive() && this.npc.canAttack(target) && withinLeash(target);
    }

    @Override
    public boolean canContinueToUse() {
        if (!this.npc.usesMelee() || this.npc.isOrderedToSit()) return false;
        LivingEntity target = this.npc.getTarget();
        if (target == null || !target.isAlive() || !this.npc.canAttack(target)) return false;
        if (this.unseenTicks > MAX_UNSEEN_TICKS || !withinLeash(target)) {
            // Lost the target or chased it too far: drop it so the NPC regroups with its owner.
            this.npc.disengage(target);
            return false;
        }
        return true;
    }

    // Vanilla ticks most goals on every other tick only; combat timing needs every tick.
    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        this.repathDelay = 0;
        this.unseenTicks = 0;
        this.strafeTicks = 0;
        this.backOffTicks = 0;
        this.readyTicks = 0;
        this.critPlanned = rollCrit();
        this.npc.setAggressive(true);
    }

    @Override
    public void stop() {
        lowerShield();
        this.npc.setSprinting(false);
        this.npc.setAggressive(false);
        this.npc.getNavigation().stop();
        this.npc.getMoveControl().strafe(0.0F, 0.0F);
    }

    @Override
    public void tick() {
        LivingEntity target = this.npc.getTarget();
        if (target == null) return;

        this.npc.getLookControl().setLookAt(target, 30.0F, 30.0F);
        boolean seen = this.npc.getSensing().hasLineOfSight(target);
        this.unseenTicks = seen ? 0 : this.unseenTicks + 1;
        if (this.attackCooldown > 0) this.attackCooldown--;
        double distance = Math.sqrt(this.npc.distanceToSqr(target));

        if (distance > ENGAGE_RANGE || !seen) {
            approach(target, distance);
            return;
        }

        this.npc.getNavigation().stop();
        this.npc.lookAt(target, 30.0F, 30.0F);
        if (this.attackCooldown <= 0) {
            strike(target, distance);
        } else {
            circle(target, distance);
        }
    }

    /** Walks along a path toward a distant or hidden target, without sprinting so players can outrun it. */
    private void approach(LivingEntity target, double distance) {
        lowerShield();
        if (--this.repathDelay <= 0) {
            this.repathDelay = 4 + this.npc.getRandom().nextInt(4) + (distance > 16.0 ? 8 : 0);
            this.npc.getNavigation().moveTo(target, APPROACH_SPEED);
        }
    }

    /** The weapon is charged: close in, jump for a crit if planned, and swing. */
    private void strike(LivingEntity target, double distance) {
        lowerShield();
        this.readyTicks++;
        this.npc.getMoveControl().setWantedPosition(target.getX(), target.getY(), target.getZ(), STRIKE_SPEED);

        boolean inReach = this.npc.isWithinMeleeAttackRange(target);
        boolean falling = !this.npc.onGround() && this.npc.getDeltaMovement().y < 0.0;
        if (this.critPlanned && this.npc.onGround() && distance < 3.6 && this.readyTicks < 12) {
            this.npc.getJumpControl().jump();
        }
        // Swing on the way down for a crit, or straight away if no crit is planned or it is taking too long.
        boolean swing = inReach && (falling || !this.critPlanned || this.readyTicks >= 12);
        if (!swing) return;

        this.npc.swing(InteractionHand.MAIN_HAND);
        this.npc.doHurtTarget(target);
        this.attackCooldown = attackCooldownTicks();
        this.readyTicks = 0;
        this.critPlanned = rollCrit();
        this.backOffTicks = 4 + this.npc.getRandom().nextInt(5);
        if (this.npc.getRandom().nextInt(3) == 0) this.strafeSide = -this.strafeSide;
    }

    /** Waiting for the weapon to recharge: keep spacing, circle the target and block if possible. */
    private void circle(LivingEntity target, double distance) {
        this.npc.setSprinting(false);
        if (--this.strafeTicks <= 0 || this.npc.horizontalCollision) {
            this.strafeTicks = 15 + this.npc.getRandom().nextInt(30);
            this.strafeSide = -this.strafeSide;
        }

        float forward;
        if (this.backOffTicks > 0) {
            this.backOffTicks--;
            forward = -0.6F;
        } else if (distance > IDEAL_SPACING_MAX) {
            forward = 0.5F;
        } else if (distance < IDEAL_SPACING_MIN) {
            forward = -0.4F;
        } else {
            forward = 0.0F;
        }

        boolean blocking = shouldBlock(target, distance);
        if (blocking) raiseShield(); else lowerShield();
        // Strafe inputs are fractions of walking speed; a raised shield slows to 20% like a player's.
        float slow = blocking ? BasicNpc.USING_ITEM_SLOWDOWN : 1.0F;
        // Full sideways input, like a player holding A or D: exactly walking speed (4.3 blocks/s).
        float sideways = this.strafeSide * slow;
        this.npc.getMoveControl().strafe(forward * slow, sideways);
    }

    private boolean shouldBlock(LivingEntity target, double distance) {
        if (!this.npc.canBlock() || distance > 4.5) return false;
        // Drop the shield a few ticks early so the swing is not delayed.
        if (this.attackCooldown <= 4) return false;
        boolean threatened = target instanceof Mob mob ? mob.getTarget() == this.npc : isFacing(target);
        return threatened && this.npc.getRandom().nextFloat() < 0.35F + 0.6F * this.npc.combatSkill();
    }

    private boolean isFacing(LivingEntity attacker) {
        if (!(attacker instanceof Player)) return true;
        Vec3 view = attacker.getViewVector(1.0F).normalize();
        Vec3 toNpc = this.npc.position().subtract(attacker.position()).normalize();
        return view.dot(toNpc) > 0.6;
    }

    private void raiseShield() {
        if (!this.npc.isUsingItem() && this.npc.getOffhandItem().is(Items.SHIELD)) {
            this.npc.startUsingItem(InteractionHand.OFF_HAND);
        }
    }

    private void lowerShield() {
        if (this.npc.isUsingItem() && this.npc.getUseItem().is(Items.SHIELD)) {
            this.npc.stopUsingItem();
        }
    }

    private boolean rollCrit() {
        return this.npc.getRandom().nextFloat() < 0.2F + 0.6F * this.npc.combatSkill();
    }

    /** Matches a player's full-charge timing for the held weapon: about 13 ticks for swords, 20-25 for axes. */
    private int attackCooldownTicks() {
        double speed = this.npc.getAttributeValue(Attributes.ATTACK_SPEED);
        int ticks = (int) Math.ceil(20.0 / Math.max(0.5, speed));
        return Math.max(6, ticks + this.npc.getRandom().nextInt(3));
    }

    private boolean withinLeash(LivingEntity target) {
        if (!this.npc.withinHomeLeash(target)) return false;
        LivingEntity owner = this.npc.getOwner();
        if (owner == null || !this.npc.isTame()) return true;
        if (this.npc.isInFormation()) return target.distanceTo(owner) <= FORMATION_LEASH;
        return this.npc.distanceTo(owner) <= OWNER_LEASH;
    }
}
