package dev.civilizationsarise.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.civilizationsarise.civilization.CivilizationTier;
import dev.civilizationsarise.civilization.CivilizationTierCalculator;
import dev.civilizationsarise.civilization.KingdomGenerator;
import dev.civilizationsarise.civilization.KingdomStructures;
import dev.civilizationsarise.entity.BasicNpc;
import dev.civilizationsarise.entity.ModEntities;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.util.Comparator;
import java.util.List;

public final class CivsCommands {
    private CivsCommands() {}

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civs")
                .then(Commands.literal("tier")
                        .executes(context -> {
                            var player = context.getSource().getPlayerOrException();
                            if (player.level().dimension() != Level.OVERWORLD) {
                                context.getSource().sendFailure(Component.translatable(
                                        "command.civilizationsarise.tier.overworld_only"));
                                return 0;
                            }
                            var position = player.blockPosition();
                            CivilizationTier tier = CivilizationTierCalculator.at(
                                    player.serverLevel().getSeed(), position.getX(), position.getZ());
                            long distance = Math.round(CivilizationTierCalculator.distanceFromOrigin(
                                    position.getX(), position.getZ()));

                            context.getSource().sendSuccess(
                                    () -> Component.translatable(
                                            "command.civilizationsarise.tier.result",
                                            tier.numeral(),
                                            distance),
                                    false);
                            return Command.SINGLE_SUCCESS;
                        }))
                .then(Commands.literal("generate")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("kingdom")
                                .executes(context -> generateKingdom(context.getSource(), -1))
                                // The allowed range depends on the tier, so generateKingdom checks it.
                                .then(Commands.argument("population", IntegerArgumentType.integer(1))
                                        .executes(context -> generateKingdom(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "population"))))))
                .then(castleCommands())
                .then(Commands.literal("spawn")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("opposing")
                                // Usage: /civs spawn opposing [count] [tier]; count is 1-32 and tier is 1-4.
                                .executes(context -> summonOpposing(context.getSource(), 1, 1))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 32))
                                        .executes(context -> summonOpposing(context.getSource(),
                                                IntegerArgumentType.getInteger(context, "count"), 1))
                                        .then(Commands.argument("tier", IntegerArgumentType.integer(1, 4))
                                                .executes(context -> summonOpposing(context.getSource(),
                                                        IntegerArgumentType.getInteger(context, "count"),
                                                        IntegerArgumentType.getInteger(context, "tier")))))))
                .then(Commands.literal("order")
                        .then(Commands.literal("stop").executes(context -> orderOwnedNpcs(context.getSource(), NpcOrder.HOLD)))
                        .then(Commands.literal("hold").executes(context -> orderOwnedNpcs(context.getSource(), NpcOrder.HOLD)))
                        .then(Commands.literal("follow").executes(context -> orderOwnedNpcs(context.getSource(), NpcOrder.FOLLOW)))
                        .then(Commands.literal("formation").executes(context -> orderOwnedNpcs(context.getSource(), NpcOrder.FORMATION)))));
    }

    /** /civs generate t2castle, t3castle and so on, one for every tier with structures. */
    private static LiteralArgumentBuilder<CommandSourceStack> castleCommands() {
        LiteralArgumentBuilder<CommandSourceStack> generate = Commands.literal("generate")
                .requires(source -> source.hasPermission(2));
        for (KingdomStructures set : KingdomStructures.all()) {
            generate.then(Commands.literal("t" + set.tier().level() + "castle")
                    .executes(context -> generateCastle(context.getSource(), set)));
        }
        return generate;
    }

    private static int summonOpposing(net.minecraft.commands.CommandSourceStack source, int count, int tier) {
        ServerLevel level = source.getLevel();
        Vec3 origin = source.getPosition();
        // Evenly space the group around the command source instead of spawning all NPCs in one block.
        double phase = level.random.nextDouble() * Math.PI * 2.0;
        int spawned = 0;
        for (int i = 0; i < count; i++) {
            double angle = phase + Math.PI * 2.0 * i / count;
            double radius = 4.0 + Math.min(8.0, count * 0.25) + level.random.nextDouble() * 2.0;
            int x = (int) Math.floor(origin.x + Math.cos(angle) * radius);
            int z = (int) Math.floor(origin.z + Math.sin(angle) * radius);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BasicNpc npc = ModEntities.BASIC_NPC.get().create(level);
            if (npc == null) continue;
            npc.moveTo(x + 0.5, y, z + 0.5, level.random.nextFloat() * 360.0F, 0.0F);
            npc.setOpposing(true);
            npc.setTierForCommand(tier);
            if (level.addFreshEntity(npc)) spawned++;
        }
        if (spawned == 0) {
            source.sendFailure(Component.literal("Could not summon any opposing NPCs."));
            return 0;
        }
        int result = spawned;
        String tierName = switch (tier) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            default -> "IV";
        };
        source.sendSuccess(() -> Component.literal(
                "Summoned " + result + " opposing Tier " + tierName + " NPCs."), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int orderOwnedNpcs(net.minecraft.commands.CommandSourceStack source, NpcOrder order)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        List<BasicNpc> npcs = new java.util.ArrayList<>();
        // Include every loaded NPC owned by this player in the current dimension, not only nearby ones.
        for (Entity entity : player.serverLevel().getAllEntities()) {
            if (entity instanceof BasicNpc npc && npc.isOwnedBy(player)) npcs.add(npc);
        }
        npcs.sort(Comparator.comparingInt(BasicNpc::getId));
        if (npcs.isEmpty()) {
            source.sendFailure(Component.literal("No loaded owned NPCs found in this dimension."));
            return 0;
        }
        for (int i = 0; i < npcs.size(); i++) {
            BasicNpc npc = npcs.get(i);
            if (order == NpcOrder.HOLD) {
                npc.clearFormationOrder();
                npc.setOrderedToSit(true);
            } else if (order == NpcOrder.FOLLOW) {
                npc.clearFormationOrder();
                npc.setOrderedToSit(false);
            } else {
                // Stable entity-id ordering gives each follower a repeatable three-column formation slot.
                npc.setFormationOrder(i);
            }
        }
        String message = switch (order) {
            case HOLD -> "Your NPCs will hold position.";
            case FOLLOW -> "Your NPCs will follow you.";
            case FORMATION -> "Your NPCs will follow in formation.";
        };
        int count = npcs.size();
        source.sendSuccess(() -> Component.literal(message + " (" + count + ")"), false);
        return Command.SINGLE_SUCCESS;
    }

    private enum NpcOrder { HOLD, FOLLOW, FORMATION }

    private static int generateCastle(CommandSourceStack source, KingdomStructures set)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var player = source.getPlayerOrException();
        CivilizationTier tier = set.tier();
        String tierName = "T" + tier.level();
        if (player.level().dimension() != Level.OVERWORLD) {
            source.sendFailure(Component.literal("The " + tierName + " castle can only be generated in the Overworld."));
            return 0;
        }
        BlockPos playerPos = player.blockPosition();
        if (CivilizationTierCalculator.at(player.serverLevel().getSeed(), playerPos.getX(), playerPos.getZ()) != tier) {
            source.sendFailure(Component.literal("Move to a Tier " + tier.numeral() + " location first."));
            return 0;
        }
        ResourceLocation id = set.castle().id();
        var level = player.serverLevel();
        var template = level.getStructureManager().get(id);
        if (template.isEmpty()) {
            source.sendFailure(Component.literal("Could not load " + id + "."));
            return 0;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, playerPos.getX(), playerPos.getZ());
        BlockPos placementPos = new BlockPos(playerPos.getX(), y, playerPos.getZ()).below(set.depth());
        if (!template.get().placeInWorld(level, placementPos, placementPos, new StructurePlaceSettings(), level.random, 2)) {
            source.sendFailure(Component.literal("The " + tierName + " castle template could not be placed here."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Generated the " + tierName + " castle at "
                + placementPos.toShortString() + "."), false);
        return Command.SINGLE_SUCCESS;
    }

    private static int generateKingdom(net.minecraft.commands.CommandSourceStack source, int requestedPopulation)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        var player = source.getPlayerOrException();
        if (player.level().dimension() != Level.OVERWORLD) {
            source.sendFailure(Component.literal("A kingdom can only be generated in the Overworld."));
            return 0;
        }
        BlockPos playerPos = player.blockPosition();
        CivilizationTier tier = CivilizationTierCalculator.at(
                player.serverLevel().getSeed(), playerPos.getX(), playerPos.getZ());
        KingdomStructures set = KingdomStructures.forTier(tier).orElse(null);
        if (set == null) {
            source.sendFailure(Component.literal("Tier " + tier.numeral()
                    + " has no structures yet. Move further from (0, 0) first."));
            return 0;
        }

        int min = set.minPopulation();
        int max = set.maxPopulation();
        if (requestedPopulation >= 0 && (requestedPopulation < min || requestedPopulation > max)) {
            source.sendFailure(Component.literal("Tier " + tier.numeral() + " population must be " + min + "–" + max + "."));
            return 0;
        }
        int population = requestedPopulation < 0 ? min + player.getRandom().nextInt(max - min + 1) : requestedPopulation;
        int y = player.serverLevel().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                playerPos.getX(), playerPos.getZ());
        BlockPos center = new BlockPos(playerPos.getX(), y, playerPos.getZ());
        var result = KingdomGenerator.generate(player.serverLevel(), center, population, tier);
        if (result.isEmpty()) {
            source.sendFailure(Component.literal(
                    "Could not generate the kingdom. Check that all Tier " + tier.numeral()
                            + " structures loaded (any missing ones are named in the log)."));
            return 0;
        }
        var kingdom = result.get();
        String garrison = ", " + kingdom.soldiers() + " soldiers and " + kingdom.wallGuards() + " wall guards";
        source.sendSuccess(() -> Component.literal("Generated a Tier " + tier.numeral() + " kingdom for " + kingdom.population()
                + " people with " + kingdom.houses() + " houses, " + (set.walls() == null ? "no walls" : "four gates") + ", " + kingdom.roadTiles()
                + " road tiles" + garrison + " at "
                + kingdom.center().toShortString() + "."), false);
        return Command.SINGLE_SUCCESS;
    }
}
