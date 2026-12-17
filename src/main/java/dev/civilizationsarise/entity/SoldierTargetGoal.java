package dev.civilizationsarise.entity;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.ZombifiedPiglin;
import net.minecraft.world.entity.player.Player;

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
        if (this.npc.isOrderedToSit()) return false;

        double range = this.npc.isWallGuard() ? 40.0 : 24.0;
        List<LivingEntity> candidates = this.npc.level().getEntitiesOfClass(LivingEntity.class,
                this.npc.getBoundingBox().inflate(range, 8.0, range), this::isEnemy);
        if (candidates.isEmpty()) return false;

        // Count how many nearby allies are already fighting each enemy, once per scan.
        Map<LivingEntity, Integer> pressure = new HashMap<>();
        for (BasicNpc ally : this.npc.level().getEntitiesOfClass(BasicNpc.class,
                this.npc.getBoundingBox().inflate(range), other -> other != this.npc && this.npc.isAllyOf(other))) {
            LivingEntity allyTarget = ally.getTarget();
            if (allyTarget != null) pressure.merge(allyTarget, 1, Integer::sum);
        }

        LivingEntity current = this.npc.getTarget();
        boolean currentValid = current != null && current.isAlive() && this.npc.canAttack(current);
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
        if (currentValid && score(current, pressure.getOrDefault(current, 0) - 1) <= bestScore + SWITCH_MARGIN) {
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
        score += 3.0 * Math.max(0, alliesOnIt);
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
        // Soldiers holding formation only take on enemies that come close to their commander.
        LivingEntity owner = this.npc.getOwner();
        if (this.npc.isInFormation() && owner != null && entity.distanceTo(owner) > 12.0) return false;
        // Kingdom soldiers ignore enemies too far from their post to chase.
        if (!this.npc.withinHomeLeash(entity)) return false;
        if (entity instanceof BasicNpc other) {
            return !this.npc.isAllyOf(other);
        }
        if (entity instanceof Player player) {
            return (this.npc.isOpposing() || this.npc.isWallGuard()) && !this.npc.isOwnedBy(player);
        }
        // Soldiers clear hostile mobs too, but leave creepers (they explode on melee) and neutral mobs alone.
        return entity instanceof Enemy && !(entity instanceof Creeper)
                && !(entity instanceof EnderMan) && !(entity instanceof ZombifiedPiglin)
                && !this.npc.isOpposing();
    }

}
