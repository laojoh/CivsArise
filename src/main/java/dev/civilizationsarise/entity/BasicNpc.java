package dev.civilizationsarise.entity;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.FollowOwnerGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.SitWhenOrderedToGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtTargetGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.Level;

import java.util.EnumSet;

public final class BasicNpc extends TamableAnimal {
    private static final String TAG_TIER = "CivsTier";
    private static final String TAG_ENCHANTMENT = "CivsEnchantment";
    private static final String TAG_HEALING_SUPPLIES = "CivsHealingSupplies";
    private static final String TAG_HAS_TOTEM = "CivsHasTotem";
    private static final String TAG_OPPOSING = "CivsOpposing";
    private static final String TAG_FORMATION_MODE = "CivsFormationMode";
    private static final String TAG_FORMATION_SLOT = "CivsFormationSlot";
    private static final String TAG_WEAPON_BEFORE_HEALING = "CivsWeaponBeforeHealing";
    /** Each NPC carries at most this many healing items. */
    private static final int MAX_HEALING_SUPPLIES = 32;
    /** At or below this share of max health an NPC in a fight breaks off to heal. */
    private static final float FLEE_HEALTH_FRACTION = 0.4F;
    /** A threat within this many blocks counts as "in the fight". */
    private static final double THREAT_RANGE = 12.0;
    /** Ticks a fleeing NPC runs before it eats anyway, even if it is still being chased. */
    private static final int MAX_FLEE_TICKS = 100;
    private int tier = 0;
    private int enchantmentLevel = 0;
    // Kept as a supply count; the NPC renders one real food item while eating each supply.
    private int healingSupplies = 0;
    private boolean hasTotem = false;
    private boolean opposing = false;
    // Formation orders suppress combat chasing and random wandering until another order is given.
    private boolean formationMode = false;
    private int formationSlot = 0;
    private boolean healingInProgress = false;
    private boolean fleeingToHeal = false;
    private ItemStack weaponBeforeHealing = ItemStack.EMPTY;

    public BasicNpc(EntityType<? extends TamableAnimal> type, Level level) {
        super(type, level);
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 24.0)
                .add(Attributes.MOVEMENT_SPEED, 0.30)
                .add(Attributes.ATTACK_DAMAGE, 4.0)
                .add(Attributes.FOLLOW_RANGE, 24.0);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new HealingGoal(this));
        this.goalSelector.addGoal(2, new SitWhenOrderedToGoal(this));
        // Following and fighting are paused in formation mode so those goals cannot pull NPCs off-slot.
        this.goalSelector.addGoal(3, new MeleeAttackGoal(this, 1.15, true) {
            @Override public boolean canUse() { return !formationMode && super.canUse(); }
            @Override public boolean canContinueToUse() { return !formationMode && super.canContinueToUse(); }
        });
        this.goalSelector.addGoal(4, new FollowOwnerGoal(this, 1.1, 6.0F, 2.0F) {
            @Override public boolean canUse() { return !formationMode && super.canUse(); }
            @Override public boolean canContinueToUse() { return !formationMode && super.canContinueToUse(); }
        });
        this.goalSelector.addGoal(5, new FormationGoal(this));
        this.goalSelector.addGoal(6, new WaterAvoidingRandomStrollGoal(this, 0.8) {
            @Override public boolean canUse() { return !formationMode && super.canUse(); }
            @Override public boolean canContinueToUse() { return !formationMode && super.canContinueToUse(); }
        });
        this.goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(8, new RandomLookAroundGoal(this));

        this.targetSelector.addGoal(0, new NearestAttackableTargetGoal<>(this, BasicNpc.class, 10, true, false,
                // Both sides ignore allies and automatically target the opposing NPC faction.
                target -> target instanceof BasicNpc other && other.opposing != this.opposing));
        this.targetSelector.addGoal(1, new NearestAttackableTargetGoal<>(this, Player.class, 10, true, false,
                target -> this.opposing && target instanceof Player player
                        && !player.isCreative() && !player.isSpectator()));
        this.targetSelector.addGoal(2, new OwnerHurtByTargetGoal(this));
        this.targetSelector.addGoal(3, new OwnerHurtTargetGoal(this));
        this.targetSelector.addGoal(4, new HurtByTargetGoal(this));
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (this.level().isClientSide()) {
            return isUpgradeItem(held.getItem()) || isHealingItem(held.getItem()) || held.is(Items.TOTEM_OF_UNDYING)
                    ? InteractionResult.SUCCESS : super.mobInteract(player, hand);
        }

        if (isHealingItem(held.getItem()) && held.getCount() > 0) {
            // Giving food stocks the NPC; healing happens later through its visible eat action.
            int accepted = Math.min(MAX_HEALING_SUPPLIES - this.healingSupplies, held.getCount());
            if (accepted <= 0) return InteractionResult.PASS;
            this.healingSupplies += accepted;
            held.shrink(accepted);
            this.setPersistenceRequired();
            return InteractionResult.CONSUME;
        }

        if (held.is(Items.TOTEM_OF_UNDYING) && this.tier >= 3
                && (!this.hasTotem || this.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty())) {
            held.shrink(1);
            this.hasTotem = true;
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            this.setPersistenceRequired();
            return InteractionResult.CONSUME;
        }

        int newTier = tierFor(held.getItem());
        if (newTier > this.tier && held.getCount() >= 5) {
            held.shrink(5);
            equipTier(newTier);
            this.setPersistenceRequired();
            return InteractionResult.CONSUME;
        }

        int requestedEnchantment = enchantmentForCount(held);
        if (held.is(Items.EMERALD) && requestedEnchantment > this.enchantmentLevel && this.tier > 0) {
            held.shrink(emeraldCost(requestedEnchantment));
            this.enchantmentLevel = requestedEnchantment;
            applyEnchantments();
            this.setPersistenceRequired();
            return InteractionResult.CONSUME;
        }

        return super.mobInteract(player, hand);
    }

    private boolean isUpgradeItem(Item item) {
        return tierFor(item) > this.tier || item == Items.EMERALD;
    }

    private boolean isHealingItem(Item item) {
        // Tier 0 has no healing item; without this guard an empty hand counted as food.
        Item healing = healingItem();
        return (healing != Items.AIR && item == healing) || (this.tier >= 3 && item == Items.GOLDEN_APPLE);
    }

    private Item healingItem() {
        // Each equipment tier uses the food listed for that tier as its visible healing item.
        return switch (this.tier) {
            case 1 -> Items.CHICKEN;
            case 2 -> Items.COOKED_BEEF;
            case 3 -> Items.GOLDEN_CARROT;
            case 4 -> Items.GOLDEN_APPLE;
            default -> Items.AIR;
        };
    }

    private int tierFor(Item item) {
        if (item == Items.LEATHER) return 1;
        if (item == Items.IRON_INGOT) return 2;
        if (item == Items.DIAMOND) return 3;
        if (item == Items.NETHERITE_SCRAP) return 4;
        return 0;
    }

    private int enchantmentForCount(ItemStack stack) {
        if (!stack.is(Items.EMERALD)) return 0;
        if (stack.getCount() >= 32) return 4;
        if (stack.getCount() >= 20) return 3;
        if (stack.getCount() >= 10) return 2;
        if (stack.getCount() >= 5) return 1;
        return 0;
    }

    private int emeraldCost(int level) {
        return switch (level) { case 1 -> 5; case 2 -> 10; case 3 -> 20; default -> 32; };
    }

    private void equipTier(int newTier) {
        this.tier = newTier;
        Item helmet, chestplate, leggings, boots, sword, axe;
        // Tier upgrades replace the full kit and refill the NPC's internal food supply.
        switch (newTier) {
            case 1 -> { helmet = Items.LEATHER_HELMET; chestplate = Items.LEATHER_CHESTPLATE; leggings = Items.LEATHER_LEGGINGS; boots = Items.LEATHER_BOOTS; sword = Items.STONE_SWORD; axe = Items.STONE_AXE; this.healingSupplies = MAX_HEALING_SUPPLIES; }
            case 2 -> { helmet = Items.IRON_HELMET; chestplate = Items.IRON_CHESTPLATE; leggings = Items.IRON_LEGGINGS; boots = Items.IRON_BOOTS; sword = Items.IRON_SWORD; axe = Items.IRON_AXE; this.healingSupplies = MAX_HEALING_SUPPLIES; }
            case 3 -> { helmet = Items.DIAMOND_HELMET; chestplate = Items.DIAMOND_CHESTPLATE; leggings = Items.DIAMOND_LEGGINGS; boots = Items.DIAMOND_BOOTS; sword = Items.DIAMOND_SWORD; axe = Items.DIAMOND_AXE; this.healingSupplies = MAX_HEALING_SUPPLIES; }
            default -> { helmet = Items.NETHERITE_HELMET; chestplate = Items.NETHERITE_CHESTPLATE; leggings = Items.NETHERITE_LEGGINGS; boots = Items.NETHERITE_BOOTS; sword = Items.NETHERITE_SWORD; axe = Items.NETHERITE_AXE; this.healingSupplies = MAX_HEALING_SUPPLIES; }
        }
        this.setItemSlot(EquipmentSlot.HEAD, new ItemStack(helmet));
        this.setItemSlot(EquipmentSlot.CHEST, new ItemStack(chestplate));
        this.setItemSlot(EquipmentSlot.LEGS, new ItemStack(leggings));
        this.setItemSlot(EquipmentSlot.FEET, new ItemStack(boots));
        this.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(this.random.nextBoolean() ? sword : axe));
        if (this.tier >= 3 && this.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty()) {
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        }
        if (this.enchantmentLevel > 0) applyEnchantments();
    }

    private void applyEnchantments() {
        int protection = this.enchantmentLevel;
        int sharpness = this.enchantmentLevel == 4 ? 5 : this.enchantmentLevel;
        Holder<Enchantment> protectionType = this.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION);
        Holder<Enchantment> sharpnessType = this.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SHARPNESS);
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            enchant(this.getItemBySlot(slot), protectionType, protection);
        }
        enchant(this.getItemBySlot(EquipmentSlot.MAINHAND), sharpnessType, sharpness);
    }

    private void enchant(ItemStack stack, Holder<Enchantment> enchantment, int level) {
        if (stack.isEmpty()) return;
        ItemEnchantments.Mutable enchantments = new ItemEnchantments.Mutable(stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY));
        enchantments.set(enchantment, level);
        stack.set(DataComponents.ENCHANTMENTS, enchantments.toImmutable());
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide()) {
            if (this.tickCount % 20 == 0 && this.healingSupplies < MAX_HEALING_SUPPLIES && this.tier > 0) {
                pickUpHealingSupplies();
            }
            // Sprint and jump are only used while actively pursuing a target, never while holding formation.
            LivingEntity target = this.getTarget();
            boolean chasing = !this.formationMode && target != null && target.isAlive()
                    && !this.healingInProgress && !this.fleeingToHeal;
            this.setSprinting(this.fleeingToHeal || (chasing && this.distanceToSqr(target) > 4.0));
            if (chasing && this.onGround() && (this.horizontalCollision || target.getY() > this.getY() + 0.8)) {
                this.getJumpControl().jump();
            } else if (this.fleeingToHeal && this.onGround() && this.horizontalCollision) {
                this.getJumpControl().jump();
            }
        }
    }

    public boolean isOpposing() { return this.opposing; }

    public void setOpposing(boolean opposing) {
        this.opposing = opposing;
        this.setPersistenceRequired();
    }

    public void setFormationOrder(int slot) {
        this.formationSlot = Math.max(0, slot);
        this.formationMode = true;
        this.setOrderedToSit(false);
        this.setPersistenceRequired();
    }

    public void clearFormationOrder() {
        this.formationMode = false;
        this.setPersistenceRequired();
    }

    public void setTierForCommand(int newTier) {
        if (newTier >= 1 && newTier <= 4) equipTier(newTier);
    }

    private boolean canStartHealing() {
        if (this.tier <= 0 || this.healingSupplies <= 0 || this.healingInProgress || this.isOrderedToSit()) return false;
        if (this.getHealth() >= this.getMaxHealth() - 1.0F) return false;
        // Out of a fight, top up whenever hurt; in a fight, keep swinging until health is low.
        return nearbyThreat() == null || isLowHealth();
    }

    private boolean isLowHealth() {
        return this.getHealth() <= this.getMaxHealth() * FLEE_HEALTH_FRACTION;
    }

    /** The enemy this NPC is fighting or was just hit by, if it is alive and close. */
    private LivingEntity nearbyThreat() {
        LivingEntity threat = this.getTarget();
        if (threat == null || !threat.isAlive()) {
            threat = this.getLastHurtByMob();
            // Forget an attacker that has not hit us for five seconds.
            if (threat != null && this.tickCount - this.getLastHurtByMobTimestamp() > 100) threat = null;
        }
        if (threat == null || !threat.isAlive()) return null;
        return this.distanceToSqr(threat) < THREAT_RANGE * THREAT_RANGE ? threat : null;
    }

    private void beginHealing() {
        Item healingItem = healingItem();
        if (healingItem == Items.AIR || this.healingSupplies <= 0) return;
        // Temporarily swap the weapon for a consumable so vanilla displays the eating animation.
        this.weaponBeforeHealing = this.getItemBySlot(EquipmentSlot.MAINHAND).copy();
        this.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(healingItem));
        this.healingInProgress = true;
        this.startUsingItem(InteractionHand.MAIN_HAND);
    }

    private void tickHealing() {
        if (!this.healingInProgress || this.isUsingItem()) return;
        // Only spend a supply and restore health if the food stack actually finished being consumed.
        boolean consumed = this.getItemBySlot(EquipmentSlot.MAINHAND).isEmpty();
        if (consumed) {
            this.healingSupplies = Math.max(0, this.healingSupplies - 1);
            this.heal(4.0F);
        }
        this.finishHealing();
    }

    private void finishHealing() {
        this.healingInProgress = false;
        this.stopUsingItem();
        this.setItemSlot(EquipmentSlot.MAINHAND, this.weaponBeforeHealing);
        this.weaponBeforeHealing = ItemStack.EMPTY;
    }

    private void cancelHealing() {
        if (!this.healingInProgress) return;
        this.stopUsingItem();
        this.finishHealing();
    }

    private double formationTargetX(LivingEntity owner) {
        double yaw = Math.toRadians(owner.getYRot());
        // Three columns trail behind the owner; each NPC's saved slot gives it a stable position.
        int row = this.formationSlot / 3 + 1;
        int column = this.formationSlot % 3 - 1;
        return owner.getX() + Math.sin(yaw) * row * 1.8 - Math.cos(yaw) * column * 1.8;
    }

    private double formationTargetZ(LivingEntity owner) {
        double yaw = Math.toRadians(owner.getYRot());
        int row = this.formationSlot / 3 + 1;
        int column = this.formationSlot % 3 - 1;
        return owner.getZ() - Math.cos(yaw) * row * 1.8 - Math.sin(yaw) * column * 1.8;
    }

    private static final class HealingGoal extends Goal {
        private final BasicNpc npc;
        private HealingGoal(BasicNpc npc) {
            this.npc = npc;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
        }
        private int fleeTicks;

        @Override public boolean canUse() { return this.npc.canStartHealing(); }
        @Override public boolean canContinueToUse() { return this.npc.fleeingToHeal || this.npc.healingInProgress; }
        @Override public boolean requiresUpdateEveryTick() { return true; }

        @Override public void start() {
            this.fleeTicks = 0;
            // With an enemy close by, run first and eat once safe; otherwise eat on the spot.
            if (this.npc.nearbyThreat() != null && runAway()) {
                this.npc.fleeingToHeal = true;
            } else {
                startEating();
            }
        }

        @Override public void tick() {
            if (!this.npc.fleeingToHeal) {
                this.npc.tickHealing();
                return;
            }
            this.fleeTicks++;
            LivingEntity threat = this.npc.nearbyThreat();
            if (threat == null || this.fleeTicks >= MAX_FLEE_TICKS) {
                // Safe, or cornered for too long: stop and eat.
                startEating();
            } else if (this.npc.getNavigation().isDone() && !runAway()) {
                startEating();
            }
        }

        @Override public void stop() {
            this.npc.fleeingToHeal = false;
            this.npc.getNavigation().stop();
            this.npc.cancelHealing();
        }

        private void startEating() {
            this.npc.fleeingToHeal = false;
            this.npc.getNavigation().stop();
            this.npc.beginHealing();
        }

        /** Paths to a random spot away from the threat; false if there is none. */
        private boolean runAway() {
            LivingEntity threat = this.npc.nearbyThreat();
            if (threat == null) return false;
            Vec3 away = DefaultRandomPos.getPosAway(this.npc, 16, 7, threat.position());
            // Reject spots that do not actually put more distance between the NPC and the threat.
            if (away == null || threat.distanceToSqr(away) < threat.distanceToSqr(this.npc)) return false;
            return this.npc.getNavigation().moveTo(away.x, away.y, away.z, 1.3);
        }
    }

    private static final class FormationGoal extends Goal {
        private final BasicNpc npc;
        private FormationGoal(BasicNpc npc) {
            this.npc = npc;
            this.setFlags(EnumSet.of(Flag.MOVE));
        }
        private int timeToRepath;

        private LivingEntity owner() { return this.npc.getOwner(); }
        // This goal stays active even at the destination to keep random strolling from restarting.
        @Override public boolean canUse() { return this.npc.formationMode; }
        @Override public boolean canContinueToUse() { return this.npc.formationMode; }
        // Without this, vanilla ticks the goal only on every other tick (which ones depends on the
        // entity id), so the old "tickCount % 10" re-path check never fired for odd-id NPCs.
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { this.timeToRepath = 0; }
        @Override public void tick() {
            LivingEntity owner = this.owner();
            if (owner == null || this.npc.unableToMoveToOwner()) {
                this.npc.getNavigation().stop();
                return;
            }
            // Pathfinding only reaches about FOLLOW_RANGE blocks, so a straggler that falls
            // far behind would never path back; teleport it near the owner like vanilla pets.
            if (this.npc.shouldTryTeleportToOwner()) {
                this.npc.tryToTeleportToOwner();
                this.timeToRepath = 0;
                return;
            }
            double targetX = this.npc.formationTargetX(owner);
            double targetZ = this.npc.formationTargetZ(owner);
            double dx = this.npc.getX() - targetX;
            double dz = this.npc.getZ() - targetZ;
            if (dx * dx + dz * dz <= 2.25) {
                this.npc.getNavigation().stop();
                this.npc.getLookControl().setLookAt(owner, 10.0F, this.npc.getMaxHeadXRot());
            } else if (--this.timeToRepath <= 0) {
                this.timeToRepath = this.adjustedTickDelay(10);
                // If the slot itself is unreachable (inside a wall, over a drop), head for the
                // owner instead so the NPC still keeps up.
                if (!this.npc.getNavigation().moveTo(targetX, owner.getY(), targetZ, 1.1)) {
                    this.npc.getNavigation().moveTo(owner, 1.1);
                }
            }
        }
        @Override public void stop() { this.npc.getNavigation().stop(); }
    }

    private void pickUpHealingSupplies() {
        Item wanted = this.tier == 1 ? Items.CHICKEN
                : this.tier == 2 ? Items.COOKED_BEEF : Items.GOLDEN_APPLE;
        for (ItemEntity dropped : this.level().getEntitiesOfClass(ItemEntity.class, this.getBoundingBox().inflate(1.25))) {
            ItemStack stack = dropped.getItem();
            if (!stack.is(wanted)) continue;
            int amount = Math.min(MAX_HEALING_SUPPLIES - this.healingSupplies, stack.getCount());
            this.healingSupplies += amount;
            stack.shrink(amount);
            if (stack.isEmpty()) dropped.discard();
            else dropped.setItem(stack);
            if (this.healingSupplies >= MAX_HEALING_SUPPLIES) return;
        }
    }

    @Override
    public AgeableMob getBreedOffspring(ServerLevel level, AgeableMob partner) {
        return null;
    }

    @Override
    public boolean isFood(ItemStack stack) {
        return false;
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        if (target instanceof BasicNpc other && this.opposing == other.opposing) return false;
        if (target instanceof Player player
                && (!this.opposing || player.isCreative() || player.isSpectator())) return false;
        return super.canAttack(target);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        // Save faction and order state so reloaded NPCs keep their allegiance and marching slot.
        tag.putInt(TAG_TIER, this.tier);
        tag.putInt(TAG_ENCHANTMENT, this.enchantmentLevel);
        tag.putInt(TAG_HEALING_SUPPLIES, this.healingSupplies);
        tag.putBoolean(TAG_HAS_TOTEM, this.hasTotem);
        tag.putBoolean(TAG_OPPOSING, this.opposing);
        tag.putBoolean(TAG_FORMATION_MODE, this.formationMode);
        tag.putInt(TAG_FORMATION_SLOT, this.formationSlot);
        // Mid-meal the main hand holds food, so save the real weapon or it is lost on reload.
        if (this.healingInProgress && !this.weaponBeforeHealing.isEmpty()) {
            tag.put(TAG_WEAPON_BEFORE_HEALING, this.weaponBeforeHealing.save(this.registryAccess()));
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.tier = tag.getInt(TAG_TIER);
        this.enchantmentLevel = tag.getInt(TAG_ENCHANTMENT);
        this.healingSupplies = tag.getInt(TAG_HEALING_SUPPLIES);
        this.hasTotem = tag.getBoolean(TAG_HAS_TOTEM);
        this.opposing = tag.getBoolean(TAG_OPPOSING);
        this.formationMode = tag.getBoolean(TAG_FORMATION_MODE);
        this.formationSlot = Math.max(0, tag.getInt(TAG_FORMATION_SLOT));
        if (tag.contains(TAG_WEAPON_BEFORE_HEALING)) {
            // The meal does not resume after a reload, so hand the weapon straight back.
            this.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.parseOptional(this.registryAccess(),
                    tag.getCompound(TAG_WEAPON_BEFORE_HEALING)));
        }
    }
}
