package dev.civilizationsarise.entity;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Picks targets like a squad instead of everyone charging the nearest enemy.
 *
 * Every half second or so it scores each visible enemy: closer is better, enemies already hitting this NPC or
 * its owner are urgent, wounded enemies are worth finishing, and enemies that several allies are already on are
 * worth less, so the squad spreads out instead of 20 soldiers dogpiling one target. It only switches away from
 * the current target when a clearly better one appears, so soldiers do not flip-flop mid-fight.
 */
final class SoldierTargetGoal extends Goal {
    private static final double SWITCH_MARGIN = 4.0;
    private static final double GUARD_RANGE = 48.0;
    private static final double PLAYER_RANGE = 32.0;
    private static final double MOB_RANGE = 24.0;

    private final BasicNpc npc;
    private int scanDelay;
    private LivingEntity chosen;

    SoldierTargetGoal(BasicNpc npc) {
        this.npc = npc;
        this.setFlags(EnumSet.of(Flag.TARGET));
    }

    @Override
    public boolean canUse() {
        if (this.scanDelay > 0) {
            this.scanDelay--;
            return false;
        }
        this.scanDelay = reducedTickDelay(8 + this.npc.getRandom().nextInt(6));

        // Let go of targets that died, cannot be attacked (creative mode, outside current orders) or got far away.
        LivingEntity current = this.npc.getTarget();
        if (current != null && (!current.isAlive() || !this.npc.canAttack(current)
                || this.npc.distanceToSqr(current) > GUARD_RANGE * GUARD_RANGE)) {
            this.npc.setTarget(null);
            current = null;
        }

        boolean guard = this.npc.isWallGuard();
        double range = guard ? GUARD_RANGE : MOB_RANGE;
        // Guards stand about 17 blocks up, so they must look much further down than soldiers on the ground.
        List<LivingEntity> candidates = new ArrayList<>(this.npc.level().getEntitiesOfClass(LivingEntity.class,
                this.npc.getBoundingBox().inflate(range, guard ? 32.0 : 8.0, range),
                entity -> !(entity instanceof Player) && isEnemy(entity)));
        // Players are checked separately, at longer range and at any height.
        double playerRange = guard ? GUARD_RANGE : PLAYER_RANGE;
        for (Player player : this.npc.level().players()) {
            if (this.npc.distanceToSqr(player) <= playerRange * playerRange && isEnemy(player)) candidates.add(player);
        }
        if (candidates.isEmpty()) return false;

        // Count how many nearby allies are already fighting each enemy, once per scan.
        Map<LivingEntity, Integer> pressure = new HashMap<>();
        for (BasicNpc ally : this.npc.level().getEntitiesOfClass(BasicNpc.class,
                this.npc.getBoundingBox().inflate(range), other -> other != this.npc && this.npc.isAllyOf(other))) {
            LivingEntity allyTarget = ally.getTarget();
            if (allyTarget != null) pressure.merge(allyTarget, 1, Integer::sum);
        }

        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity candidate : candidates) {
            double score = score(candidate, pressure.getOrDefault(candidate, 0) - (candidate == current ? 1 : 0));
            if (score < bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        if (best == null || best == current) return false;
        if (current != null && score(current, pressure.getOrDefault(current, 0) - 1) <= bestScore + SWITCH_MARGIN) {
            return false;
        }
        this.chosen = best;
        return true;
    }

    @Override
    public void start() {
        this.npc.setTarget(this.chosen);
        this.chosen = null;
    }

    @Override
    public boolean canContinueToUse() {
        return false;
    }

    private double score(LivingEntity enemy, int alliesOnIt) {
        double score = this.npc.distanceTo(enemy);
        // Crowding matters less for players, and they always count as a threat, so their NPCs cannot distract everyone.
        boolean player = enemy instanceof Player;
        score += (player ? 1.0 : 3.0) * Math.max(0, alliesOnIt);
        if (player) score -= 4.0;
        score += 4.0 * (enemy.getHealth() / Math.max(1.0F, enemy.getMaxHealth()));
        LivingEntity owner = this.npc.getOwner();
        if (enemy instanceof Mob mob) {
            if (mob.getTarget() == this.npc) score -= 4.0;
            if (owner != null && mob.getTarget() == owner) score -= 6.0;
        }
        if (enemy == this.npc.getLastHurtByMob()) score -= 4.0;
        if (owner != null && enemy == owner.getLastHurtByMob()) score -= 6.0;
        return score;
    }

    private boolean isEnemy(LivingEntity entity) {
        if (entity == this.npc || !entity.isAlive() || !this.npc.canAttack(entity)) return false;
        if (!this.npc.getSensing().hasLineOfSight(entity)) return false;
        // canAttack already rules out allies, players who are not enemies, and anything outside current orders.
        if (entity instanceof BasicNpc || entity instanceof Player) return true;
        // Soldiers clear hostile mobs too, but leave creepers (they explode on melee) and neutral mobs alone.
        return entity instanceof Enemy && !(entity instanceof Creeper)
                && !(entity instanceof EnderMan) && !(entity instanceof ZombifiedPiglin)
                && !this.npc.isOpposing();
    }

}
