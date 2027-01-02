package dev.civilizationsarise.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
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
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.FollowOwnerGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MoveTowardsRestrictionGoal;
import net.minecraft.world.entity.ai.goal.RangedBowAttackGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.target.OwnerHurtTargetGoal;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.player.Player;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.level.Level;

import java.util.EnumSet;

public final class BasicNpc extends TamableAnimal implements RangedAttackMob {
    private static final String TAG_TIER = "CivsTier";
    private static final String TAG_ENCHANTMENT = "CivsEnchantment";
    private static final String TAG_HEALING_SUPPLIES = "CivsHealingSupplies";
    private static final String TAG_HAS_TOTEM = "CivsHasTotem";
    private static final String TAG_OPPOSING = "CivsOpposing";
    private static final String TAG_WALL_GUARD = "CivsWallGuard";
    private static final String TAG_FORMATION_MODE = "CivsFormationMode";
    private static final String TAG_FORMATION_SLOT = "CivsFormationSlot";
    private static final String TAG_HOME = "CivsHome";
    private static final String TAG_HOME_RADIUS = "CivsHomeRadius";
    /** How far past its home area a kingdom soldier will chase an enemy before giving up. */
    private static final double HOME_CHASE_RANGE = 24.0;
    private static final String TAG_HARMING_ARROWS = "CivsHarmingArrows";
    private static final String TAG_HOLD_POSITION = "CivsHoldPosition";
    /** How far an owned NPC may fight from its owner (following), its commander or slot (formation), or its spot (hold). */
    private static final double FOLLOW_LEASH = 32.0;
    private static final double FORMATION_OWNER_LEASH = 16.0;
    private static final double FORMATION_SLOT_LEASH = 10.0;
    private static final double HOLD_LEASH = 16.0;
    private int tier = 0;
    private int enchantmentLevel = 0;
    // Kept as a supply count; the NPC renders one real food item while eating each supply.
    private int healingSupplies = 0;
    private boolean hasTotem = false;
    private boolean opposing = false;
    private boolean wallGuard = false;
    private boolean harmingArrows = false;
    // Formation orders suppress combat chasing and random wandering until another order is given.
    private boolean formationMode = false;
    private int formationSlot = 0;
    private boolean healingInProgress = false;
    private ItemStack weaponBeforeHealing = ItemStack.EMPTY;
    // Combat state: ticks until a disabled shield can be raised again, and a short-lived "let it go"
    // marker so a target dropped for being out of reach is not picked straight back up.
    private static final ResourceLocation CRIT_MODIFIER =
            ResourceLocation.fromNamespaceAndPath("civilizationsarise", "critical_hit");
    private int shieldCooldown = 0;
    private LivingEntity disengagedFrom;
    private int disengageUntil;
    // Where a "hold" order was given; the NPC returns here after a fight.
    private BlockPos holdPosition;
    private int lastAlertTick = -100;
    private float healingStrafeSide = 1.0F;

    /*
     * Movement speeds tuned to match a player. A mob's ground speed in blocks per second is about
     * 44 * s^2, where s = MOVEMENT_SPEED * the goal's speed multiplier (Minecraft applies s twice).
     * A walking player covers 4.32 blocks/s and a sprinting one 5.61, so:
     *   walk:   s = 0.313  (multiplier 1.0)
     *   sprint: s = 0.357  (multiplier 1.14, i.e. sqrt(1.3), the same +30% a player's sprint gives)
     * Vanilla sprinting is never used for speed, because it would add +30% to s and therefore +69% speed.
     */
    static final double WALK_SPEED = 0.313;
    static final double SPRINT_MULTIPLIER = 1.14;
    /** Players move at 20% speed while eating or holding up a shield. */
    static final float USING_ITEM_SLOWDOWN = 0.2F;

    public BasicNpc(EntityType<? extends TamableAnimal> type, Level level) {
        super(type, level);
        this.moveControl = new PlayerPaceMoveControl(this);
    }

    /**
     * Makes a strafe input of 1.0 move exactly as fast as a walking player.
     *
     * Unlike pathing, strafing applies the speed only once (the strafe inputs replace the second factor),
     * so its ground speed is about 44 * speedModifier * MOVEMENT_SPEED * input. Using the speed attribute
     * itself as the modifier gives 44 * 0.313^2 = 4.3 blocks/s at full input.
     */
    private static final class PlayerPaceMoveControl extends MoveControl {
        private PlayerPaceMoveControl(Mob mob) {
            super(mob);
        }

        @Override
        public void strafe(float forward, float sideways) {
            // The vanilla bow goal strafes, which would walk guards off the wall.
            if (this.mob instanceof BasicNpc npc && npc.wallGuard) return;
            super.strafe(forward, sideways);
            this.speedModifier = this.mob.getAttributeValue(Attributes.MOVEMENT_SPEED);
        }

        /**
         * Vanilla never clears the sideways input a strafe leaves behind; it only fades by 2% a tick. When the
         * NPC then sprints toward a target, that leftover input is multiplied by its full sprint speed and it
         * slides sideways several times faster than a player can move. Clear it whenever it is not strafing.
         */
        @Override
        public void tick() {
            boolean strafing = this.operation == Operation.STRAFE;
            super.tick();
            if (!strafing) this.mob.setXxa(0.0F);
        }
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 24.0)
                .add(Attributes.MOVEMENT_SPEED, WALK_SPEED)
                .add(Attributes.ATTACK_DAMAGE, 4.0)
                // Players' base attack speed, so weapon modifiers give the real sword/axe cooldowns.
                .add(Attributes.ATTACK_SPEED, 4.0)
                .add(Attributes.FOLLOW_RANGE, 48.0);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new HealingGoal(this));
        // Holding gives way to fighting, then walks the NPC back to its spot.
        this.goalSelector.addGoal(2, new HoldPositionGoal(this));
        // Player-style melee: crits, shields, strafing and weapon cooldowns (see SoldierCombatGoal).
        this.goalSelector.addGoal(3, new SoldierCombatGoal(this));
        // Wall guards use the same target selection and faction rules, but attack with bows.
        this.goalSelector.addGoal(3, new RangedBowAttackGoal<>(this, 1.0, 35, 48.0F) {
            @Override public boolean canUse() { return wallGuard && super.canUse(); }
            @Override public boolean canContinueToUse() { return wallGuard && super.canContinueToUse(); }
            @Override public void tick() {
                super.tick();
                // Vanilla archers walk toward their target; guards must stay on the wall.
                getNavigation().stop();
            }
        });
        this.goalSelector.addGoal(4, new FollowOwnerGoal(this, SPRINT_MULTIPLIER, 6.0F, 2.0F) {
            @Override public boolean canUse() { return !wallGuard && !formationMode && super.canUse(); }
            @Override public boolean canContinueToUse() { return !wallGuard && !formationMode && super.canContinueToUse(); }
        });
        this.goalSelector.addGoal(5, new FormationGoal(this));
        // Kingdom soldiers walk back to their post after a fight; owned NPCs have no home and skip this.
        this.goalSelector.addGoal(5, new MoveTowardsRestrictionGoal(this, 1.0));
        this.goalSelector.addGoal(6, new WaterAvoidingRandomStrollGoal(this, 0.8) {
            @Override public boolean canUse() { return !wallGuard && !formationMode && super.canUse(); }
            @Override public boolean canContinueToUse() { return !wallGuard && !formationMode && super.canContinueToUse(); }
        });
        this.goalSelector.addGoal(7, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(8, new RandomLookAroundGoal(this));

        // Defending the owner comes first; otherwise pick targets as a squad.
        this.targetSelector.addGoal(0, new OwnerHurtByTargetGoal(this));
        this.targetSelector.addGoal(1, new OwnerHurtTargetGoal(this));
        // Above HurtByTargetGoal, which otherwise locks an NPC onto whoever hit it first until that enemy dies.
        this.targetSelector.addGoal(2, new SoldierTargetGoal(this));
        this.targetSelector.addGoal(3, new HurtByTargetGoal(this));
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
            int accepted = Math.min(64 - this.healingSupplies, held.getCount());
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
        return item == healingItem() || (this.tier >= 3 && item == Items.GOLDEN_APPLE);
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
            case 1 -> { helmet = Items.LEATHER_HELMET; chestplate = Items.LEATHER_CHESTPLATE; leggings = Items.LEATHER_LEGGINGS; boots = Items.LEATHER_BOOTS; sword = Items.STONE_SWORD; axe = Items.STONE_AXE; this.healingSupplies = 64; }
            case 2 -> { helmet = Items.IRON_HELMET; chestplate = Items.IRON_CHESTPLATE; leggings = Items.IRON_LEGGINGS; boots = Items.IRON_BOOTS; sword = Items.IRON_SWORD; axe = Items.IRON_AXE; this.healingSupplies = 64; }
            case 3 -> { helmet = Items.DIAMOND_HELMET; chestplate = Items.DIAMOND_CHESTPLATE; leggings = Items.DIAMOND_LEGGINGS; boots = Items.DIAMOND_BOOTS; sword = Items.DIAMOND_SWORD; axe = Items.DIAMOND_AXE; this.healingSupplies = 64; }
            default -> { helmet = Items.NETHERITE_HELMET; chestplate = Items.NETHERITE_CHESTPLATE; leggings = Items.NETHERITE_LEGGINGS; boots = Items.NETHERITE_BOOTS; sword = Items.NETHERITE_SWORD; axe = Items.NETHERITE_AXE; this.healingSupplies = 64; }
        }
        this.setItemSlot(EquipmentSlot.HEAD, new ItemStack(helmet));
        this.setItemSlot(EquipmentSlot.CHEST, new ItemStack(chestplate));
        this.setItemSlot(EquipmentSlot.LEGS, new ItemStack(leggings));
        this.setItemSlot(EquipmentSlot.FEET, new ItemStack(boots));
        this.setItemSlot(EquipmentSlot.MAINHAND, this.wallGuard
                ? createWallGuardBow() : new ItemStack(this.random.nextBoolean() ? sword : axe));
        if (this.tier >= 3 && this.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty()) {
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        }
        if (this.enchantmentLevel > 0) applyEnchantments();
    }

    private void applyEnchantments() {
        int protection = this.enchantmentLevel;
        int sharpness = this.enchantmentLevel == 4 ? 5 : this.enchantmentLevel;
        Holder<Enchantment> protectionType = this.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.PROTECTION);
        Holder<Enchantment> weaponEnchantment = this.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(this.wallGuard ? Enchantments.POWER : Enchantments.SHARPNESS);
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            enchant(this.getItemBySlot(slot), protectionType, protection);
        }
        enchant(this.getItemBySlot(EquipmentSlot.MAINHAND), weaponEnchantment,
                this.wallGuard && sharpness == 5 ? 5 : sharpness);
    }

    /** Creates a bow with a varied, but always useful, enchantment set for a wall defender. */
    private ItemStack createWallGuardBow() {
        ItemStack bow = new ItemStack(Items.BOW);
        var enchantments = this.level().registryAccess().lookupOrThrow(Registries.ENCHANTMENT);
        enchant(bow, enchantments.getOrThrow(Enchantments.POWER), 1 + this.random.nextInt(4));
        if (this.random.nextBoolean()) {
            enchant(bow, enchantments.getOrThrow(Enchantments.PUNCH), 1 + this.random.nextInt(2));
        }
        if (this.random.nextInt(3) == 0) {
            enchant(bow, enchantments.getOrThrow(Enchantments.FLAME), 1);
        }
        enchant(bow, enchantments.getOrThrow(Enchantments.UNBREAKING), 3);
        return bow;
    }

    /** Guard arrows fly nearly as fast as a player's, so they reach the ground from the top of a wall. */
    private static final float GUARD_ARROW_SPEED = 2.5F;
    /** Damage scales with speed; this keeps a guard's unenchanted arrow as strong as a skeleton's. */
    private static final double GUARD_ARROW_DAMAGE = 2.0 * 1.6 / GUARD_ARROW_SPEED;

    /** Fires an arrow carrying the bow stack so Power, Punch, and Flame are applied on hit. */
    @Override
    public void performRangedAttack(LivingEntity target, float velocity) {
        ItemStack bow = this.getItemBySlot(EquipmentSlot.MAINHAND);
        if (!this.wallGuard || !bow.is(Items.BOW)) return;

        // Harming II: a hit only adds the part of the potion's damage above the arrow's own, and Harming I rarely has any.
        ItemStack arrowStack = this.harmingArrows
                ? PotionContents.createItemStack(Items.TIPPED_ARROW, Potions.STRONG_HARMING) : new ItemStack(Items.ARROW);
        Arrow arrow = new Arrow(this.level(), this, arrowStack, bow.copy());
        double dx = target.getX() - this.getX();
        double dz = target.getZ() - this.getZ();
        double horizontalDistance = Math.sqrt(dx * dx + dz * dz);
        double dy = target.getY() + target.getBbHeight() / 3.0 - arrow.getY();
        float speed = GUARD_ARROW_SPEED * velocity;
        // Aim above the target by as much as gravity (0.05 per tick, per tick) pulls the arrow down on the way.
        double flightTicks = Math.sqrt(horizontalDistance * horizontalDistance + dy * dy) / speed;
        dy += 0.025 * flightTicks * flightTicks;
        arrow.setBaseDamage(GUARD_ARROW_DAMAGE);
        arrow.shoot(dx, dy, dz, speed, 14.0F - this.level().getDifficulty().getId() * 4.0F);
        this.playSound(SoundEvents.SKELETON_SHOOT, 1.0F,
                1.0F / (this.random.nextFloat() * 0.4F + 0.8F));
        this.level().addFreshEntity(arrow);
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
            if (this.tickCount % 20 == 0 && this.healingSupplies < 64 && this.tier > 0) {
                pickUpHealingSupplies();
            }
            if (this.shieldCooldown > 0) this.shieldCooldown--;
            // The combat goal handles sprinting and crit jumps; this only hops over obstacles mid-fight.
            boolean fighting = !this.healingInProgress && hasFight();
            if (!fighting && this.isSprinting()) this.setSprinting(false);
            if (fighting && this.onGround() && this.horizontalCollision) {
                this.getJumpControl().jump();
            }
        }
    }

    public boolean isOpposing() { return this.opposing; }

    boolean isWallGuard() { return this.wallGuard; }

    /** True while this NPC has a living target that its current orders allow it to fight. */
    boolean hasFight() {
        LivingEntity target = this.getTarget();
        return target != null && target.isAlive() && this.canAttack(target);
    }

    boolean usesMelee() { return !this.wallGuard; }

    /** 0..1 fighting skill from equipment tier: better-equipped soldiers crit, block and strafe more. */
    float combatSkill() {
        return switch (this.tier) {
            case 1 -> 0.25F;
            case 2 -> 0.5F;
            case 3 -> 0.75F;
            case 4 -> 1.0F;
            default -> 0.1F;
        };
    }

    boolean canBlock() {
        return this.shieldCooldown <= 0 && !this.healingInProgress && this.getOffhandItem().is(Items.SHIELD);
    }

    /** Same side: matching faction, except wall guards and tamed (player-owned) NPCs are always enemies. */
    boolean isAllyOf(BasicNpc other) {
        if (other.opposing != this.opposing) return false;
        return !(this.wallGuard && other.isTame()) && !(other.wallGuard && this.isTame());
    }

    /**
     * Gives a kingdom soldier a post: it wanders only within {@code radius} blocks of {@code home},
     * returns there after fights, and will not chase enemies far beyond it.
     */
    public void setHome(BlockPos home, int radius) {
        this.restrictTo(home, radius);
        this.setPersistenceRequired();
    }

    /** True if the target is close enough to this NPC's home to chase (always true without a home). */
    boolean withinHomeLeash(LivingEntity target) {
        if (this.isTame() || !this.hasRestriction()) return true;
        double reach = this.getRestrictRadius() + HOME_CHASE_RANGE;
        return target.distanceToSqr(this.getRestrictCenter().getCenter()) <= reach * reach;
    }

    /** Whether fighting this target fits the NPC's current orders, so nobody runs off on their own. */
    private boolean withinOrders(LivingEntity target) {
        if (!this.isTame()) return withinHomeLeash(target);
        if (this.isOrderedToSit() && this.holdPosition != null) {
            return target.distanceToSqr(this.holdPosition.getCenter()) <= HOLD_LEASH * HOLD_LEASH;
        }
        LivingEntity owner = this.getOwner();
        if (owner == null) return true;
        if (!this.formationMode) return this.distanceToSqr(owner) <= FOLLOW_LEASH * FOLLOW_LEASH;
        if (target.distanceToSqr(owner) <= FORMATION_OWNER_LEASH * FORMATION_OWNER_LEASH) return true;
        // Large formations stretch far behind the owner, so the back rows also defend their own slots.
        return target.distanceToSqr(formationTargetX(owner), owner.getY(), formationTargetZ(owner))
                <= FORMATION_SLOT_LEASH * FORMATION_SLOT_LEASH;
    }

    /** Remembers where a hold order was given. */
    @Override
    public void setOrderedToSit(boolean orderedToSit) {
        super.setOrderedToSit(orderedToSit);
        this.holdPosition = orderedToSit ? this.blockPosition() : null;
    }

    /** Sets the emerald enchantment level (1-4) directly, for spawned kingdom soldiers. */
    public void setEnchantmentForCommand(int level) {
        if (level < 1 || level > 4 || this.tier <= 0) return;
        this.enchantmentLevel = level;
        applyEnchantments();
    }

    /** Puts a totem of undying in the off hand (Tier III and up only, matching the player upgrade). */
    public void giveTotem() {
        if (this.tier < 3) return;
        this.hasTotem = true;
        this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
    }

    /** Drops a target for a few seconds, so target goals do not immediately re-acquire it. */
    void disengage(LivingEntity target) {
        this.disengagedFrom = target;
        this.disengageUntil = this.tickCount + 60;
        this.setTarget(null);
    }

    public void setOpposing(boolean opposing) {
        this.opposing = opposing;
        this.setPersistenceRequired();
    }

    /** Marks this NPC as a stationary perimeter defender instead of a follower or melee fighter. */
    public void setWallGuard(boolean wallGuard) {
        this.wallGuard = wallGuard;
    }

    /** Makes a wall guard shoot Arrows of Harming instead of plain ones. */
    public void setHarmingArrows(boolean harmingArrows) {
        this.harmingArrows = harmingArrows;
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
        if (this.tier <= 0 || this.healingSupplies <= 0 || this.healingInProgress) return false;
        // Out of combat, top up any missing health. In a fight, keep swinging until below half health.
        LivingEntity target = this.getTarget();
        boolean inCombat = target != null && target.isAlive() && this.distanceToSqr(target) < 256.0;
        float threshold = inCombat ? this.getMaxHealth() * 0.5F : this.getMaxHealth() - 1.0F;
        return this.getHealth() < threshold;
    }

    /** While eating mid-fight, face the enemy and make small side-steps, swapping direction now and then. */
    private void sideStepWhileEating() {
        LivingEntity target = this.getTarget();
        if (target == null || !target.isAlive() || this.distanceToSqr(target) > 144.0) return;
        this.getLookControl().setLookAt(target, 30.0F, 30.0F);
        this.lookAt(target, 30.0F, 30.0F);
        if (this.horizontalCollision || this.random.nextInt(15) == 0) this.healingStrafeSide = -this.healingStrafeSide;
        // Eating slows a player to 20%, so these are small shuffles (under 1 block/s), not a getaway.
        this.getMoveControl().strafe(0.0F, USING_ITEM_SLOWDOWN * this.healingStrafeSide);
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
        @Override public boolean canUse() { return this.npc.canStartHealing(); }
        @Override public boolean canContinueToUse() { return this.npc.healingInProgress; }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { this.npc.beginHealing(); }
        @Override public void tick() {
            this.npc.sideStepWhileEating();
            this.npc.tickHealing();
        }
        @Override public void stop() { this.npc.cancelHealing(); }
    }

    /** Sits at the spot where "hold" was ordered, stepping aside for fights and walking back afterwards. */
    private static final class HoldPositionGoal extends Goal {
        private final BasicNpc npc;
        private int timeToRepath;

        private HoldPositionGoal(BasicNpc npc) {
            this.npc = npc;
            this.setFlags(EnumSet.of(Flag.MOVE, Flag.JUMP));
        }

        @Override public boolean canUse() {
            return this.npc.isTame() && this.npc.isOrderedToSit() && !this.npc.hasFight();
        }
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { this.timeToRepath = 0; }
        @Override public void tick() {
            BlockPos spot = this.npc.holdPosition;
            boolean away = spot != null && this.npc.distanceToSqr(spot.getBottomCenter()) > 2.25;
            this.npc.setInSittingPose(!away);
            if (!away) {
                this.npc.getNavigation().stop();
            } else if (--this.timeToRepath <= 0) {
                this.timeToRepath = 20;
                this.npc.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 1.0);
            }
        }
        @Override public void stop() {
            this.npc.setInSittingPose(false);
            this.npc.getNavigation().stop();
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
        @Override public boolean canUse() { return !this.npc.wallGuard && this.npc.formationMode; }
        @Override public boolean canContinueToUse() { return !this.npc.wallGuard && this.npc.formationMode; }
        // Vanilla ticks most goals only every other tick, on even or odd ticks depending on the
        // entity id. Checking tickCount % 10 then never fired for odd-id NPCs, so about half of
        // them never moved. Tick every time and count our own re-path delay instead.
        @Override public boolean requiresUpdateEveryTick() { return true; }
        @Override public void start() { this.timeToRepath = 0; }
        @Override public void tick() {
            LivingEntity owner = this.owner();
            if (owner == null || this.npc.isOrderedToSit()) {
                this.npc.getNavigation().stop();
                return;
            }
            double targetX = this.npc.formationTargetX(owner);
            double targetZ = this.npc.formationTargetZ(owner);
            double dx = this.npc.getX() - targetX;
            double dz = this.npc.getZ() - targetZ;
            if (dx * dx + dz * dz <= 2.25) {
                this.npc.getNavigation().stop();
            } else if (--this.timeToRepath <= 0) {
                this.timeToRepath = 10;
                this.npc.getNavigation().moveTo(targetX, owner.getY(), targetZ, SPRINT_MULTIPLIER);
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
            int amount = Math.min(64 - this.healingSupplies, stack.getCount());
            this.healingSupplies += amount;
            stack.shrink(amount);
            if (stack.isEmpty()) dropped.discard();
            else dropped.setItem(stack);
            if (this.healingSupplies >= 64) return;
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

    /** Melee hit with player rules: falling hits crit for +50%. No bonus knockback beyond a normal hit. */
    @Override
    public boolean doHurtTarget(Entity target) {
        boolean critical = this.fallDistance > 0.0F && !this.onGround() && !this.onClimbable()
                && !this.isInWater() && !this.isPassenger();
        AttributeInstance damage = this.getAttribute(Attributes.ATTACK_DAMAGE);
        if (critical && damage != null) {
            damage.addOrUpdateTransientModifier(new AttributeModifier(CRIT_MODIFIER, 0.5,
                    AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        }
        boolean hit;
        try {
            hit = super.doHurtTarget(target);
        } finally {
            if (damage != null) damage.removeModifier(CRIT_MODIFIER);
        }
        if (!hit) return false;

        if (critical && this.level() instanceof ServerLevel serverLevel) {
            serverLevel.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY(0.5), target.getZ(),
                    12, 0.3, 0.3, 0.3, 0.2);
            this.playSound(SoundEvents.PLAYER_ATTACK_CRIT, 1.0F, 1.0F);
        } else {
            this.playSound(SoundEvents.PLAYER_ATTACK_STRONG, 1.0F, 1.0F);
        }
        return true;
    }

    /** Axe hits on a raised shield knock it down for 5 seconds, just like against players. */
    @Override
    protected void blockUsingShield(LivingEntity attacker) {
        super.blockUsingShield(attacker);
        if (attacker.canDisableShield()) {
            this.shieldCooldown = 100;
            if (this.isUsingItem() && this.getUseItem().is(Items.SHIELD)) this.stopUsingItem();
            this.playSound(SoundEvents.SHIELD_BREAK, 0.8F, 0.8F + this.random.nextFloat() * 0.4F);
        }
    }

    /** When hit, nearby idle allies join in against the attacker instead of watching. */
    @Override
    public boolean hurt(DamageSource source, float amount) {
        boolean hurt = super.hurt(source, amount);
        if (hurt && !this.level().isClientSide() && source.getEntity() instanceof LivingEntity attacker
                && attacker != this && this.tickCount - this.lastAlertTick > 20) {
            this.lastAlertTick = this.tickCount;
            for (BasicNpc ally : this.level().getEntitiesOfClass(BasicNpc.class, this.getBoundingBox().inflate(12.0, 4.0, 12.0),
                    other -> other != this && this.isAllyOf(other) && other.getTarget() == null)) {
                if (ally.canAttack(attacker)) ally.setTarget(attacker);
            }
        }
        return hurt;
    }

    @Override
    public boolean canAttack(LivingEntity target) {
        if (target == this.disengagedFrom && this.tickCount < this.disengageUntil) return false;
        if (target instanceof BasicNpc other && this.isAllyOf(other)) return false;
        if (target instanceof Player player) {
            if (player.isCreative() || player.isSpectator() || this.isOwnedBy(player)) return false;
            // Hostile NPCs and wall guards attack on sight; owned NPCs only fight players who provoked them.
            if (!this.opposing && !this.wallGuard && !isProvokedBy(player)) return false;
        }
        if (!withinOrders(target)) return false;
        return super.canAttack(target);
    }

    /** A player who hit this NPC or its owner, whom the owner recently hit, or whom it is already fighting. */
    private boolean isProvokedBy(Player player) {
        if (this.getLastHurtByMob() == player || this.getTarget() == player) return true;
        LivingEntity owner = this.getOwner();
        return owner != null && (owner.getLastHurtByMob() == player
                || (owner.getLastHurtMob() == player && owner.tickCount - owner.getLastHurtMobTimestamp() < 200));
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
        tag.putBoolean(TAG_WALL_GUARD, this.wallGuard);
        tag.putBoolean(TAG_HARMING_ARROWS, this.harmingArrows);
        tag.putBoolean(TAG_FORMATION_MODE, this.formationMode);
        tag.putInt(TAG_FORMATION_SLOT, this.formationSlot);
        if (this.holdPosition != null) tag.putLong(TAG_HOLD_POSITION, this.holdPosition.asLong());
        // Vanilla does not save a mob's restriction area, so kingdom soldiers store their post here.
        if (this.hasRestriction()) {
            tag.putLong(TAG_HOME, this.getRestrictCenter().asLong());
            tag.putInt(TAG_HOME_RADIUS, (int) this.getRestrictRadius());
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
        this.wallGuard = tag.getBoolean(TAG_WALL_GUARD);
        this.harmingArrows = tag.getBoolean(TAG_HARMING_ARROWS);
        this.formationMode = tag.getBoolean(TAG_FORMATION_MODE);
        this.formationSlot = Math.max(0, tag.getInt(TAG_FORMATION_SLOT));
        if (this.isOrderedToSit() && tag.contains(TAG_HOLD_POSITION)) {
            this.holdPosition = BlockPos.of(tag.getLong(TAG_HOLD_POSITION));
        }
        if (tag.contains(TAG_HOME) && tag.getInt(TAG_HOME_RADIUS) > 0) {
            this.restrictTo(BlockPos.of(tag.getLong(TAG_HOME)), tag.getInt(TAG_HOME_RADIUS));
        }
    }
}
