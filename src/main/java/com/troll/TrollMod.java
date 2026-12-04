package com.troll;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.BlockState;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.command.argument.BlockStateArgumentType;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.scoreboard.Scoreboard;
import net.minecraft.scoreboard.Team;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.RaycastContext;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public class TrollMod implements ModInitializer {
    public static final String MOD_ID = "trollcommands";

    /** Игроки, подброшенные через /troll sky: uuid -> время (мс), до которого глушим урон от падения. */
    private static final Map<UUID, Long> SKY_PROTECTED = new HashMap<>();

    private static CommandRegistryAccess registryAccess;

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, environment) -> {
            registryAccess = access;
            register(dispatcher);
        });

        // Глушим урон от падения для подброшенных игроков
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayerEntity player) {
                Long until = SKY_PROTECTED.get(player.getUuid());
                if (until != null && System.currentTimeMillis() < until && source.isOf(DamageTypes.FALL)) {
                    return false;
                }
            }
            return true;
        });

        // Убираем защиту, когда игрок приземлился (или время вышло)
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (SKY_PROTECTED.isEmpty()) return;
            SKY_PROTECTED.entrySet().removeIf(e -> {
                ServerPlayerEntity p = server.getPlayerManager().getPlayer(e.getKey());
                return p == null || p.isOnGround() || System.currentTimeMillis() > e.getValue();
            });
        });

        // Если игрок вышел посреди падения — аккуратно ставим его на землю, а не бросаем в воздухе
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            Long until = SKY_PROTECTED.remove(handler.player.getUuid());
            if (until != null) {
                ServerPlayerEntity p = handler.player;
                BlockPos ground = p.getServerWorld().getTopPosition(Heightmap.Type.MOTION_BLOCKING, p.getBlockPos());
                p.teleport(p.getServerWorld(), ground.getX() + 0.5, ground.getY() + 1,
                        ground.getZ() + 0.5, Set.of(), p.getYaw(), p.getPitch());
            }
        });
    }

    // ------------------------------------------------------------------
    //  Регистрация команд
    // ------------------------------------------------------------------

    private static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        var root = literal("troll")
                .requires(src -> src.hasPermissionLevel(2))
                .executes(wrap(TrollMod::help));

        root.then(literal("fakejoin")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("nick", StringArgumentType.word())
                                .executes(wrap(TrollMod::fakeJoinNick)))
                        .executes(wrap(TrollMod::fakeJoin))));

        root.then(literal("fakeop")
                .then(argument("player", EntityArgumentType.player())
                        .executes(wrap(TrollMod::fakeOp))));

        root.then(literal("sound")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("sound", StringArgumentType.greedyString())
                                .executes(wrap(TrollMod::sound)))));

        root.then(literal("look")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("angle", IntegerArgumentType.integer(-360, 360))
                                .executes(wrap(TrollMod::lookAngle)))
                        .executes(wrap(TrollMod::look))));

        root.then(literal("fakeblock")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("block", BlockStateArgumentType.blockState(registryAccess))
                                .executes(wrap(TrollMod::fakeBlock)))));

        root.then(literal("thunder")
                .then(argument("player", EntityArgumentType.player())
                        .executes(wrap(TrollMod::thunder))));

        root.then(literal("rename")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("prefix", StringArgumentType.greedyString())
                                .executes(wrap(TrollMod::rename)))));

        root.then(literal("vanish")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("on", BoolArgumentType.bool())
                                .executes(wrap(TrollMod::vanish)))));

        root.then(literal("sky")
                .then(argument("player", EntityArgumentType.player())
                        .then(argument("height", IntegerArgumentType.integer(10, 250))
                                .executes(wrap(TrollMod::skyHeight)))
                        .executes(wrap(TrollMod::sky))));

        dispatcher.register(root);
    }

    // ------------------------------------------------------------------
    //  Команды
    // ------------------------------------------------------------------

    private static int help(CommandContext<ServerCommandSource> ctx) {
        String[] lines = {
                "§6--- TrollCommands (серверные, видят только опы) ---",
                "§e/troll fakejoin <игрок> [ник] §7— фейковое «joined the game»",
                "§e/troll fakeop <игрок> §7— фейковое «Made ... a server operator»",
                "§e/troll sound <игрок> <звук> §7— звук только для него",
                "§e/troll look <игрок> [угол] §7— резко развернуть камеру",
                "§e/troll fakeblock <игрок> <блок> §7— подменить блок у него перед глазами",
                "§e/troll thunder <игрок> §7— гром и вспышка рядом (без урона)",
                "§e/troll rename <игрок> <текст|clear> §7— тихо сменить ник в табе/над головой",
                "§e/troll vanish <игрок> <true|false> §7— невидимость без частиц",
                "§e/troll sky <игрок> [высота] §7— подбросить в небо без урона от падения"
        };
        for (String line : lines) {
            ctx.getSource().sendFeedback(() -> Text.literal(line), false);
        }
        return 1;
    }

    private static int fakeJoin(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return fakeJoinImpl(ctx, name(target(ctx)));
    }

    private static int fakeJoinNick(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return fakeJoinImpl(ctx, StringArgumentType.getString(ctx, "nick"));
    }

    private static int fakeJoinImpl(CommandContext<ServerCommandSource> ctx, String nick) {
        Text msg = Text.literal(nick + " joined the game").styled(s -> s.withColor(Formatting.YELLOW));
        ctx.getSource().getServer().getPlayerManager().getPlayerList()
                .forEach(p -> p.sendMessage(msg, false));
        return feedback(ctx, "Все увидели сообщение: " + nick + " joined the game");
    }

    private static int fakeOp(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        Text msg = Text.literal("[Server: Made " + name(target) + " a server operator]")
                .styled(s -> s.withColor(Formatting.YELLOW));
        target.sendMessage(msg, false);
        return feedback(ctx, name(target) + " получил фейковое сообщение об операторе");
    }

    private static int sound(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        String id = StringArgumentType.getString(ctx, "sound");
        Identifier identifier = Identifier.tryParse(id.contains(":") ? id : "minecraft:" + id);
        SoundEvent soundEvent = identifier == null ? null : Registries.SOUND_EVENT.get(identifier);
        if (soundEvent == null) {
            ctx.getSource().sendError(Text.literal("§cНеизвестный звук: " + id
                    + " §7(примеры: entity.warden.heartbeat, entity.ender_dragon.growl, "
                    + "entity.creeper.primed, block.end_portal.spawn)"));
            return 0;
        }
        target.networkHandler.sendPacket(new PlaySoundS2CPacket(RegistryEntry.of(soundEvent), SoundCategory.PLAYERS,
                target.getX(), target.getY(), target.getZ(), 1.0F, 1.0F, target.getRandom().nextLong()));
        return feedback(ctx, "Звук " + identifier + " проигран только для " + name(target));
    }

    private static int look(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return lookImpl(ctx, 180);
    }

    private static int lookAngle(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return lookImpl(ctx, IntegerArgumentType.getInteger(ctx, "angle"));
    }

    private static int lookImpl(CommandContext<ServerCommandSource> ctx, int angle) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        ServerWorld world = target.getServerWorld();
        target.teleport(world, target.getX(), target.getY(), target.getZ(),
                Set.of(), target.getYaw() + angle, target.getPitch());
        return feedback(ctx, "Камера " + name(target) + " развернута на " + angle + "°");
    }

    private static int fakeBlock(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        BlockState state = BlockStateArgumentType.getBlockState(ctx, "block").getBlockState();
        ServerWorld world = target.getServerWorld();

        Vec3d start = target.getCameraPosVec(1.0F);
        Vec3d end = start.add(target.getRotationVec(1.0F).multiply(8.0));
        BlockHitResult hit = world.raycast(new RaycastContext(start, end,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, target));

        if (hit.getType() != HitResult.Type.BLOCK) {
            ctx.getSource().sendError(Text.literal("§cИгрок смотрит в пустоту — блоку не за что зацепиться"));
            return 0;
        }
        BlockPos pos = hit.getBlockPos();
        target.networkHandler.sendPacket(new BlockUpdateS2CPacket(pos, state));
        return feedback(ctx, "Для " + name(target) + " блок на [" + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                + "] теперь выглядит как " + state.getBlock().getName().getString()
                + " §7(у остальных всё по-старому)");
    }

    private static int thunder(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        ServerWorld world = target.getServerWorld();
        world.playSound(null, target.getBlockPos(), SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER,
                SoundCategory.WEATHER, 2.0F, 1.0F);
        world.spawnParticles(ParticleTypes.END_ROD, target.getX(), target.getY() + 1.0, target.getZ(),
                60, 0.4, 1.2, 0.4, 0.08);
        return feedback(ctx, "Гром и вспышка вокруг " + name(target) + " (без урона и пожара)");
    }

    private static int rename(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        String prefix = StringArgumentType.getString(ctx, "prefix");
        Scoreboard scoreboard = ctx.getSource().getServer().getScoreboard();
        String teamName = teamName(target);

        Team old = scoreboard.getTeam(teamName);
        if (old != null) scoreboard.removeTeam(old);

        if (prefix.equalsIgnoreCase("clear")) {
            return feedback(ctx, "Ник " + name(target) + " возвращён в норму");
        }
        Team team = scoreboard.addTeam(teamName);
        team.setPrefix(Text.literal(prefix + " "));
        scoreboard.addScoreHolderToTeam(target.getGameProfile().getName(), team);
        return feedback(ctx, name(target) + " теперь в игре виден как «" + prefix + " " + name(target) + "»");
    }

    private static int vanish(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        boolean on = BoolArgumentType.getBool(ctx, "on");
        if (on) {
            target.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.INVISIBILITY, Integer.MAX_VALUE, 0, false, false, true));
        } else {
            target.removeStatusEffect(StatusEffects.INVISIBILITY);
        }
        return feedback(ctx, name(target) + (on ? " теперь невидим (без частиц и иконки)" : " снова видим"));
    }

    private static int sky(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return skyImpl(ctx, 60);
    }

    private static int skyHeight(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return skyImpl(ctx, IntegerArgumentType.getInteger(ctx, "height"));
    }

    private static int skyImpl(CommandContext<ServerCommandSource> ctx, int height) throws CommandSyntaxException {
        ServerPlayerEntity target = target(ctx);
        ServerWorld world = target.getServerWorld();

        double newY = Math.min(target.getY() + height, world.getTopY() - 2);
        target.teleport(world, target.getX(), newY, target.getZ(),
                Set.of(), target.getYaw(), target.getPitch());

        long seconds = Math.max(15, height / 3 + 15);
        SKY_PROTECTED.put(target.getUuid(), System.currentTimeMillis() + seconds * 1000L);

        return feedback(ctx, name(target) + " подброшен на ~" + height
                + " блоков. Урон от падения глушится " + seconds + " сек");
    }

    // ------------------------------------------------------------------
    //  Хелперы
    // ------------------------------------------------------------------

    private static ServerPlayerEntity target(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException {
        return EntityArgumentType.getPlayer(ctx, "player");
    }

    private static String name(ServerPlayerEntity player) {
        return player.getGameProfile().getName();
    }

    private static String teamName(ServerPlayerEntity player) {
        return "tr" + player.getUuid().toString().replace("-", "").substring(0, 10);
    }

    private static int feedback(CommandContext<ServerCommandSource> ctx, String msg) {
        ctx.getSource().sendFeedback(() -> Text.literal("§6[Troll] §f" + msg), false);
        return 1;
    }

    @FunctionalInterface
    private interface Cmd {
        int run(CommandContext<ServerCommandSource> ctx) throws CommandSyntaxException;
    }

    private static Command<ServerCommandSource> wrap(Cmd cmd) {
        return ctx -> {
            try {
                return cmd.run(ctx);
            } catch (CommandSyntaxException e) {
                ctx.getSource().sendError(Text.literal("§c" + e.getRawMessage().getString()));
                return 0;
            }
        };
    }
}
