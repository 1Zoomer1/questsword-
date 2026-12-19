package com.questsword;

import com.mojang.serialization.Codec;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.AttributeModifierSlot;
import net.minecraft.component.type.AttributeModifiersComponent;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.LightningEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.boss.ServerBossBar;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class QuestSwordMod implements ModInitializer {
    public static final String MOD_ID = "questsword";

    private static final String TAG_LEVEL = "questsword_level";
    private static final String TAG_KILLS = "questsword_kills";

    /** Уровень меча игрока (1..12). Хранится в данных игрока и сохраняется после смерти. */
    public static final AttachmentType<Integer> LEVEL = AttachmentRegistry.create(
            Identifier.of(MOD_ID, "level"),
            builder -> builder.persistent(Codec.INT).copyOnDeath());

    /** Сколько целей уже убито в текущем квесте. */
    public static final AttachmentType<Integer> KILLS = AttachmentRegistry.create(
            Identifier.of(MOD_ID, "kills"),
            builder -> builder.persistent(Codec.INT).copyOnDeath());

    /**
     * Описание одного уровня меча.
     * target == null и need > 0  -> квест "убить N любых монстров".
     * need == 0 -> квеста нет (максимальный уровень).
     */
    private record Lvl(String name, Formatting color, Item item, double bonusDamage, double attackSpeed,
                       EntityType<?> target, int need, String targetName,
                       String abilityName, String abilityDesc,
                       BossBar.Color barColor, boolean glint) {
    }

    private static final Lvl[] LEVELS = new Lvl[]{
            new Lvl("Ржавый меч новичка", Formatting.GRAY, Items.WOODEN_SWORD, 2, -2.8,
                    EntityType.ZOMBIE, 3, "зомби",
                    "Нет способностей", "Пока это просто ржавая железка.",
                    BossBar.Color.WHITE, false),
            new Lvl("Закалённый клинок", Formatting.GREEN, Items.STONE_SWORD, 4, -2.7,
                    EntityType.SKELETON, 5, "скелетов",
                    "Жажда крови", "Убийство лечит на 1 сердце и даёт Скорость на 3 сек.",
                    BossBar.Color.GREEN, false),
            new Lvl("Клинок охотника", Formatting.YELLOW, Items.IRON_SWORD, 6, -2.6,
                    EntityType.CREEPER, 4, "криперов",
                    "Огненный клинок", "35% шанс поджечь цель при полном замахе.",
                    BossBar.Color.YELLOW, false),
            new Lvl("Жадный клинок", Formatting.GOLD, Items.GOLDEN_SWORD, 7, -2.5,
                    EntityType.SPIDER, 6, "пауков",
                    "Жадность", "Каждое убийство приносит дополнительный опыт.",
                    BossBar.Color.YELLOW, false),
            new Lvl("Рассекатель бурь", Formatting.AQUA, Items.DIAMOND_SWORD, 9, -2.4,
                    EntityType.ENDERMAN, 3, "эндерменов",
                    "Рывок", "Активная: рывок вперёд, бьёт монстров на пути.",
                    BossBar.Color.BLUE, false),
            new Lvl("Ледяное жало", Formatting.BLUE, Items.DIAMOND_SWORD, 11, -2.4,
                    EntityType.WITCH, 3, "ведьм",
                    "Ледяное жало", "Удары замедляют цель, каждый 4-й замораживает её полностью на 2 сек.",
                    BossBar.Color.BLUE, false),
            new Lvl("Громовой клинок", Formatting.LIGHT_PURPLE, Items.NETHERITE_SWORD, 13, -2.3,
                    EntityType.WITHER_SKELETON, 3, "скелетов-иссушителей",
                    "Громовой удар", "Каждый 5-й удар вызывает молнию: бьёт цель и монстров рядом.",
                    BossBar.Color.PURPLE, false),
            new Lvl("Клинок Теней", Formatting.DARK_PURPLE, Items.NETHERITE_SWORD, 15, -2.2,
                    EntityType.BLAZE, 5, "ифритов",
                    "Теневой шаг и Берсерк",
                    "Активная: телепорт на 10 блоков вперёд. Пассивно: при здоровье ниже 40% вы получаете Силу II.",
                    BossBar.Color.PURPLE, false),
            new Lvl("Цепной палач", Formatting.RED, Items.NETHERITE_SWORD, 17, -2.2,
                    EntityType.GHAST, 2, "гастов",
                    "Цепная реакция",
                    "Убитый монстр взрывается и ранит соседей; если они гибнут, взрыв идёт дальше по цепочке.",
                    BossBar.Color.RED, true),
            new Lvl("Клинок Вихря", Formatting.DARK_RED, Items.NETHERITE_SWORD, 19, -2.1,
                    null, 40, "любых монстров",
                    "Вихрь клинка", "Активная: круговой удар по всем монстрам вокруг с мощным отбрасыванием.",
                    BossBar.Color.RED, true),
            new Lvl("Падший Феникс", Formatting.DARK_AQUA, Items.NETHERITE_SWORD, 22, -2.0,
                    EntityType.WITHER, 1, "Иссушителя",
                    "Метеоритный дождь и Феникс",
                    "Активная: град метеоритов в области перед вами. Пассивно: раз в 5 минут вместо смерти вы воскресаете с половиной здоровья.",
                    BossBar.Color.BLUE, true),
            new Lvl("Клинок Вечности", Formatting.WHITE, Items.NETHERITE_SWORD, 26, -1.9,
                    null, 0, "",
                    "Остановка времени",
                    "Активная: замораживает всех монстров в радиусе 16 блоков на 5 сек. Пассивно: вампиризм, аура Сопротивления, Поглощение за убийства.",
                    BossBar.Color.WHITE, true),
    };

    /** Активные способности (ПКМ — применить, Shift+ПКМ — сменить). */
    private record Active(String name, int unlockLevel, int cooldownTicks) {
    }

    private static final Active[] ACTIVES = new Active[]{
            new Active("Рывок", 5, 100),
            new Active("Теневой шаг", 8, 120),
            new Active("Вихрь клинка", 10, 160),
            new Active("Метеоритный дождь", 11, 400),
            new Active("Остановка времени", 12, 900),
    };

    private static final Map<UUID, ServerBossBar> BARS = new HashMap<>();
    private static final Map<UUID, Integer> LIGHTNING_HITS = new HashMap<>();
    private static final Map<UUID, Integer> FROST_HITS = new HashMap<>();
    private static final Map<UUID, Integer> SELECTED = new HashMap<>();
    private static final Map<UUID, int[]> COOLDOWNS = new HashMap<>();
    private static final Map<UUID, Integer> PHOENIX_READY_AT = new HashMap<>();

    private record Task(int dueTick, Runnable action) {
    }

    private static final List<Task> TASKS = new ArrayList<>();

    private static MinecraftServer SERVER = null;
    private static int NOW = 0;
    private static int CHAIN_DEPTH = 0;

    @Override
    public void onInitialize() {
        // ---- Тик сервера: выдача/обновление меча, полоска квеста, пассивки, отложенные задачи
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            SERVER = server;
            NOW = server.getTicks();

            List<Task> due = new ArrayList<>();
            TASKS.removeIf(t -> {
                if (t.dueTick() <= NOW) {
                    due.add(t);
                    return true;
                }
                return false;
            });
            for (Task t : due) {
                t.action().run();
            }

            if (NOW % 5 != 0) {
                return;
            }
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                if (!p.isAlive() || p.isSpectator()) {
                    continue;
                }
                maintainSword(p);
                updateBar(p);

                int held = swordLevel(p.getMainHandStack());
                if (held >= 8 && p.getHealth() < p.getMaxHealth() * 0.4f) {
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.STRENGTH, 40, 1, true, false));
                }
                if (held >= 12) {
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 40, 0, true, false));
                }
            }
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            UUID id = handler.player.getUuid();
            ServerBossBar bar = BARS.remove(id);
            if (bar != null) {
                bar.clearPlayers();
            }
            LIGHTNING_HITS.remove(id);
            FROST_HITS.remove(id);
        });

        // ---- Смерть игрока: Феникс (11+) и "меч не выпадает"
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayerEntity p)) {
                return true;
            }
            UUID id = p.getUuid();
            if (p.getAttachedOrElse(LEVEL, 1) >= 11) {
                Integer readyAt = PHOENIX_READY_AT.get(id);
                if (readyAt == null || NOW >= readyAt) {
                    PHOENIX_READY_AT.put(id, NOW + 6000);
                    p.setHealth(p.getMaxHealth() * 0.5f);
                    p.clearStatusEffects();
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 100, 4));
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.FIRE_RESISTANCE, 200, 0));
                    p.addStatusEffect(new StatusEffectInstance(StatusEffects.REGENERATION, 100, 1));
                    ServerWorld w = worldOf(p);
                    if (w != null) {
                        w.spawnParticles(ParticleTypes.TOTEM_OF_UNDYING, p.getX(), p.getBodyY(0.5), p.getZ(),
                                60, 0.5, 0.8, 0.5, 0.4);
                        w.spawnParticles(ParticleTypes.FLAME, p.getX(), p.getBodyY(0.5), p.getZ(),
                                40, 0.6, 0.8, 0.6, 0.1);
                    }
                    p.playSound(SoundEvents.ITEM_TOTEM_USE, 1.0f, 1.0f);
                    p.sendMessage(Text.literal("🔥 Феникс воскресил вас! Следующий раз — через 5 минут.")
                            .formatted(Formatting.GOLD, Formatting.BOLD), false);
                    return false;
                }
            }
            PlayerInventory inv = p.getInventory();
            for (int i = 0; i < inv.size(); i++) {
                if (swordLevel(inv.getStack(i)) >= 1) {
                    inv.setStack(i, ItemStack.EMPTY);
                }
            }
            return true;
        });

        // ---- Убийства: квест + пассивные способности
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (!(source.getAttacker() instanceof ServerPlayerEntity p)) {
                return;
            }
            int held = swordLevel(p.getMainHandStack());
            if (held >= 2) {
                p.heal(2.0f);
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 60, 0));
            }
            if (held >= 12) {
                p.addStatusEffect(new StatusEffectInstance(StatusEffects.ABSORPTION, 200, 1));
            }

            ServerWorld w = (held >= 4) ? worldOf(entity) : null;
            if (w != null) {
                ExperienceOrbEntity.spawn(w, new Vec3d(entity.getX(), entity.getY(), entity.getZ()), 4);

                if (held >= 9 && CHAIN_DEPTH < 4) {
                    CHAIN_DEPTH++;
                    try {
                        w.spawnParticles(ParticleTypes.EXPLOSION, entity.getX(), entity.getBodyY(0.5), entity.getZ(),
                                1, 0.0, 0.0, 0.0, 0.0);
                        w.spawnParticles(ParticleTypes.FLAME, entity.getX(), entity.getBodyY(0.5), entity.getZ(),
                                25, 0.5, 0.5, 0.5, 0.08);
                        w.playSound(null, entity.getX(), entity.getY(), entity.getZ(),
                                SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT, SoundCategory.PLAYERS, 0.6f, 1.6f);
                        DamageSource src = w.getDamageSources().playerAttack(p);
                        for (LivingEntity e : w.getEntitiesByClass(LivingEntity.class,
                                entity.getBoundingBox().expand(4.0),
                                x -> x.isAlive() && x != p && x != entity && x instanceof Monster)) {
                            e.damage(w, src, 7.0f);
                        }
                    } finally {
                        CHAIN_DEPTH--;
                    }
                }
            }
            registerKill(p, entity);
        });

        // ---- Удары: огонь, лёд, молния, вампиризм
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClient()
                    || !(player instanceof ServerPlayerEntity sp)
                    || !(entity instanceof LivingEntity target)
                    || !(world instanceof ServerWorld sw)) {
                return ActionResult.PASS;
            }
            int lvl = swordLevel(sp.getMainHandStack());
            if (lvl < 1) {
                return ActionResult.PASS;
            }
            if (sp.getAttackCooldownProgress(0.5f) < 0.9f) {
                return ActionResult.PASS;
            }
            UUID id = sp.getUuid();

            if (lvl >= 3 && sp.getRandom().nextFloat() < 0.35f) {
                target.setOnFireFor(5);
                sw.spawnParticles(ParticleTypes.FLAME, target.getX(), target.getBodyY(0.5), target.getZ(),
                        12, 0.3, 0.5, 0.3, 0.03);
            }

            if (lvl >= 6) {
                int c = FROST_HITS.merge(id, 1, Integer::sum);
                if (c >= 4) {
                    FROST_HITS.put(id, 0);
                    target.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 40, 6));
                    target.setFrozenTicks(140);
                    sw.spawnParticles(ParticleTypes.SNOWFLAKE, target.getX(), target.getBodyY(0.5), target.getZ(),
                            30, 0.4, 0.6, 0.4, 0.05);
                } else {
                    target.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 60, 1));
                    sw.spawnParticles(ParticleTypes.SNOWFLAKE, target.getX(), target.getBodyY(0.5), target.getZ(),
                            8, 0.3, 0.5, 0.3, 0.02);
                }
            }

            if (lvl >= 7) {
                int c = LIGHTNING_HITS.merge(id, 1, Integer::sum);
                sw.spawnParticles(ParticleTypes.ELECTRIC_SPARK, target.getX(), target.getBodyY(0.5), target.getZ(),
                        6, 0.3, 0.5, 0.3, 0.1);
                if (c >= 5) {
                    LIGHTNING_HITS.put(id, 0);
                    scheduleLightning(sw, sp, target);
                }
            }

            if (lvl >= 12) {
                sp.heal(1.0f);
                sw.spawnParticles(ParticleTypes.HEART, sp.getX(), sp.getBodyY(0.8), sp.getZ(),
                        2, 0.3, 0.3, 0.3, 0.0);
            }
            return ActionResult.PASS;
        });

        // ---- ПКМ: применить активную способность; Shift+ПКМ: сменить способность
        UseItemCallback.EVENT.register((player, world, hand) -> {
            ItemStack stack = player.getStackInHand(hand);
            int lvl = swordLevel(stack);
            if (lvl < 5
                    || world.isClient()
                    || !(player instanceof ServerPlayerEntity sp)
                    || !(world instanceof ServerWorld sw)) {
                return ActionResult.PASS;
            }
            UUID id = sp.getUuid();

            if (sp.isSneaking()) {
                cycleActive(sp, lvl);
                return ActionResult.SUCCESS;
            }

            int sel = currentActive(id, lvl);
            int[] cd = COOLDOWNS.computeIfAbsent(id, k -> new int[ACTIVES.length]);
            if (cd[sel] > NOW) {
                int secs = (cd[sel] - NOW + 19) / 20;
                sp.sendMessage(Text.literal(ACTIVES[sel].name() + ": перезарядка " + secs + " сек.")
                        .formatted(Formatting.RED), true);
                return ActionResult.SUCCESS;
            }

            boolean ok = switch (sel) {
                case 0 -> dash(sp, sw);
                case 1 -> blink(sp, sw);
                case 2 -> vortex(sp, sw);
                case 3 -> meteors(sp, sw);
                default -> timeStop(sp, sw);
            };
            if (ok) {
                cd[sel] = NOW + ACTIVES[sel].cooldownTicks();
            }
            return ActionResult.SUCCESS;
        });

        // ---- Команда /sword: информация о мече
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                dispatcher.register(CommandManager.literal("sword").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayer();
                    if (p == null) {
                        return 0;
                    }
                    int level = p.getAttachedOrElse(LEVEL, 1);
                    int kills = p.getAttachedOrElse(KILLS, 0);
                    Lvl l = LEVELS[level - 1];
                    p.sendMessage(Text.literal("=== " + l.name() + " (ур. " + level + "/" + LEVELS.length + ") ===")
                            .formatted(l.color()), false);
                    p.sendMessage(Text.literal("Квест: " + questText(level, kills)).formatted(Formatting.WHITE), false);
                    for (int i = 2; i <= level; i++) {
                        Lvl a = LEVELS[i - 1];
                        p.sendMessage(Text.literal("• " + a.abilityName() + ": " + a.abilityDesc())
                                .formatted(Formatting.GOLD), false);
                    }
                    if (level >= 5) {
                        p.sendMessage(Text.literal("ПКМ — применить активную способность, Shift+ПКМ — сменить.")
                                .formatted(Formatting.GRAY), false);
                    }
                    return 1;
                })));
    }

    // =====================================================================
    // Квест / уровни
    // =====================================================================

    private static String questText(int level, int kills) {
        if (level >= LEVELS.length) {
            return "максимальный уровень!";
        }
        Lvl l = LEVELS[level - 1];
        return "убей " + l.need() + " " + l.targetName() + " — " + kills + "/" + l.need();
    }

    private static void registerKill(ServerPlayerEntity p, LivingEntity dead) {
        int level = p.getAttachedOrElse(LEVEL, 1);
        if (level >= LEVELS.length) {
            return;
        }
        Lvl q = LEVELS[level - 1];
        boolean match = (q.target() == null) ? (dead instanceof Monster) : (dead.getType() == q.target());
        if (!match) {
            return;
        }
        int kills = p.getAttachedOrElse(KILLS, 0) + 1;
        if (kills >= q.need()) {
            int newLevel = level + 1;
            p.setAttached(LEVEL, newLevel);
            p.setAttached(KILLS, 0);
            Lvl n = LEVELS[newLevel - 1];
            p.sendMessage(Text.literal("★ Меч улучшен до уровня " + newLevel + ": " + n.name() + "!")
                    .formatted(Formatting.GOLD, Formatting.BOLD), false);
            p.sendMessage(Text.literal("Новая способность — " + n.abilityName() + ": " + n.abilityDesc())
                    .formatted(n.color()), false);
            if (newLevel < LEVELS.length) {
                p.sendMessage(Text.literal("Новый квест: " + questText(newLevel, 0)).formatted(Formatting.WHITE), false);
            }
            for (int i = 0; i < ACTIVES.length; i++) {
                if (ACTIVES[i].unlockLevel() == newLevel) {
                    SELECTED.put(p.getUuid(), i);
                    p.sendMessage(Text.literal("Активная способность выбрана: " + ACTIVES[i].name()
                            + " (ПКМ — применить, Shift+ПКМ — сменить)").formatted(Formatting.AQUA), false);
                }
            }
            p.sendMessage(Text.literal("Уровень " + newLevel + ": " + n.name()).formatted(n.color()), true);
            p.playSound(SoundEvents.ENTITY_PLAYER_LEVELUP, 1.0f, 1.0f);
        } else {
            p.setAttached(KILLS, kills);
            p.sendMessage(Text.literal("Квест: " + kills + "/" + q.need() + " " + q.targetName())
                    .formatted(Formatting.YELLOW), true);
        }
    }

    private static void updateBar(ServerPlayerEntity p) {
        int level = p.getAttachedOrElse(LEVEL, 1);
        int kills = p.getAttachedOrElse(KILLS, 0);
        Lvl l = LEVELS[level - 1];

        ServerBossBar bar = BARS.computeIfAbsent(p.getUuid(),
                id -> new ServerBossBar(Text.empty(), BossBar.Color.WHITE, BossBar.Style.PROGRESS));
        if (!bar.getPlayers().contains(p)) {
            bar.clearPlayers();
            bar.addPlayer(p);
        }
        bar.setColor(l.barColor());
        String title = l.name() + "  [ур. " + level + "]  Квест: " + questText(level, kills);
        if (level >= 5) {
            title += "  |  ПКМ: " + ACTIVES[currentActive(p.getUuid(), level)].name();
        }
        bar.setName(Text.literal(title).formatted(l.color()));
        if (level >= LEVELS.length) {
            bar.setPercent(1.0f);
        } else {
            bar.setPercent(Math.min(1.0f, (float) kills / (float) l.need()));
        }
    }

    // =====================================================================
    // Предмет
    // =====================================================================

    private static Text line(String s, Formatting f) {
        return Text.literal(s).formatted(f).styled(st -> st.withItalic(false));
    }

    private static ItemStack createSword(int level, int kills) {
        Lvl l = LEVELS[level - 1];
        ItemStack s = new ItemStack(l.item());

        // Индивидуальная модель/текстура для каждого уровня
        s.set(DataComponentTypes.ITEM_MODEL, Identifier.of(MOD_ID, "sword_" + level));

        s.set(DataComponentTypes.CUSTOM_NAME, line(l.name(), l.color()));

        NbtCompound tag = new NbtCompound();
        tag.putInt(TAG_LEVEL, level);
        tag.putInt(TAG_KILLS, kills);
        s.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(tag));

        AttributeModifiersComponent attrs = AttributeModifiersComponent.builder()
                .add(EntityAttributes.ATTACK_DAMAGE,
                        new EntityAttributeModifier(Identifier.of(MOD_ID, "sword_damage"), l.bonusDamage(),
                                EntityAttributeModifier.Operation.ADD_VALUE),
                        AttributeModifierSlot.MAINHAND)
                .add(EntityAttributes.ATTACK_SPEED,
                        new EntityAttributeModifier(Identifier.of(MOD_ID, "sword_speed"), l.attackSpeed(),
                                EntityAttributeModifier.Operation.ADD_VALUE),
                        AttributeModifierSlot.MAINHAND)
                .build();
        s.set(DataComponentTypes.ATTRIBUTE_MODIFIERS, attrs);

        // Меч не ломается
        s.remove(DataComponentTypes.MAX_DAMAGE);

        if (l.glint()) {
            s.set(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);
        }

        List<Text> lore = new ArrayList<>();
        lore.add(line("Уровень " + level + " / " + LEVELS.length, Formatting.GOLD));
        lore.add(line("Квест: " + questText(level, kills), Formatting.WHITE));
        lore.add(line("", Formatting.GRAY));
        if (level == 1) {
            lore.add(line("Способностей пока нет.", Formatting.DARK_GRAY));
        }
        for (int i = 2; i <= level; i++) {
            Lvl a = LEVELS[i - 1];
            lore.add(line("• " + a.abilityName(), Formatting.GOLD));
            lore.add(line("  " + a.abilityDesc(), Formatting.GRAY));
        }
        if (level >= 5) {
            lore.add(line("", Formatting.GRAY));
            lore.add(line("ПКМ — применить активную способность", Formatting.AQUA));
            lore.add(line("Shift+ПКМ — сменить способность", Formatting.AQUA));
        }
        s.set(DataComponentTypes.LORE, new LoreComponent(lore));
        return s;
    }

    private static int swordLevel(ItemStack s) {
        if (s == null || s.isEmpty()) {
            return -1;
        }
        NbtComponent c = s.get(DataComponentTypes.CUSTOM_DATA);
        if (c == null) {
            return -1;
        }
        return c.copyNbt().getInt(TAG_LEVEL, -1);
    }

    private static int swordKills(ItemStack s) {
        NbtComponent c = s.get(DataComponentTypes.CUSTOM_DATA);
        if (c == null) {
            return -1;
        }
        return c.copyNbt().getInt(TAG_KILLS, -1);
    }

    /** Выдаёт меч, если его нет, обновляет устаревший и убирает дубликаты. */
    private static void maintainSword(ServerPlayerEntity p) {
        int level = p.getAttachedOrElse(LEVEL, 1);
        int kills = p.getAttachedOrElse(KILLS, 0);
        PlayerInventory inv = p.getInventory();
        boolean found = false;
        for (int i = 0; i < inv.size(); i++) {
            ItemStack st = inv.getStack(i);
            int ql = swordLevel(st);
            if (ql < 0) {
                continue;
            }
            if (found) {
                inv.setStack(i, ItemStack.EMPTY);
                continue;
            }
            found = true;
            if (ql != level || swordKills(st) != kills) {
                inv.setStack(i, createSword(level, kills));
            }
        }
        if (!found) {
            inv.insertStack(createSword(level, kills));
        }
    }

    // =====================================================================
    // Вспомогательное
    // =====================================================================

    /** Находит ServerWorld, в котором находится сущность (без зависимости от переименований в маппингах). */
    private static ServerWorld worldOf(Entity e) {
        MinecraftServer server = SERVER;
        if (server == null) {
            return null;
        }
        for (ServerWorld w : server.getWorlds()) {
            if (w.getEntity(e.getUuid()) == e) {
                return w;
            }
        }
        return null;
    }

    private static int currentActive(UUID id, int level) {
        Integer s = SELECTED.get(id);
        if (s != null && s >= 0 && s < ACTIVES.length && ACTIVES[s].unlockLevel() <= level) {
            return s;
        }
        int best = 0;
        for (int i = 0; i < ACTIVES.length; i++) {
            if (ACTIVES[i].unlockLevel() <= level) {
                best = i;
            }
        }
        SELECTED.put(id, best);
        return best;
    }

    private static void cycleActive(ServerPlayerEntity sp, int level) {
        UUID id = sp.getUuid();
        int cur = currentActive(id, level);
        int next = cur;
        for (int k = 1; k <= ACTIVES.length; k++) {
            int idx = (cur + k) % ACTIVES.length;
            if (ACTIVES[idx].unlockLevel() <= level) {
                next = idx;
                break;
            }
        }
        SELECTED.put(id, next);
        sp.sendMessage(Text.literal("Активная способность: " + ACTIVES[next].name()).formatted(Formatting.AQUA), true);
        sp.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.4f);
    }

    // =====================================================================
    // Активные способности
    // =====================================================================

    private static boolean dash(ServerPlayerEntity sp, ServerWorld sw) {
        Vec3d look = sp.getRotationVector();
        sp.setVelocity(new Vec3d(look.x * 1.8, 0.2 + Math.max(0.0, look.y) * 1.2, look.z * 1.8));
        sp.networkHandler.sendPacket(new EntityVelocityUpdateS2CPacket(sp));
        sp.fallDistance = 0;
        sp.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOW_FALLING, 60, 0, true, false));

        Box box = sp.getBoundingBox().stretch(look.multiply(5.0)).expand(1.5);
        DamageSource src = sw.getDamageSources().playerAttack(sp);
        for (LivingEntity e : sw.getEntitiesByClass(LivingEntity.class, box, x -> x != sp && x instanceof Monster)) {
            e.damage(sw, src, 6.0f);
        }
        sw.spawnParticles(ParticleTypes.CLOUD, sp.getX(), sp.getBodyY(0.5), sp.getZ(), 25, 0.4, 0.4, 0.4, 0.1);
        sp.playSound(SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.7f);
        return true;
    }

    private static boolean blink(ServerPlayerEntity sp, ServerWorld sw) {
        Vec3d eye = sp.getEyePos();
        Vec3d look = sp.getRotationVector();
        Vec3d best = null;
        for (double d = 1.0; d <= 10.0; d += 0.5) {
            Vec3d pt = eye.add(look.multiply(d));
            BlockPos feet = BlockPos.ofFloored(pt.x, pt.y - 1.62, pt.z);
            BlockPos head = feet.up();
            boolean feetFree = sw.getBlockState(feet).getCollisionShape(sw, feet).isEmpty();
            boolean headFree = sw.getBlockState(head).getCollisionShape(sw, head).isEmpty();
            if (feetFree && headFree) {
                best = new Vec3d(pt.x, pt.y - 1.62, pt.z);
            } else {
                break;
            }
        }
        if (best == null) {
            sp.sendMessage(Text.literal("Путь заблокирован.").formatted(Formatting.RED), true);
            return false;
        }
        sw.spawnParticles(ParticleTypes.PORTAL, sp.getX(), sp.getBodyY(0.5), sp.getZ(), 40, 0.3, 0.6, 0.3, 0.5);
        sp.requestTeleport(best.x, best.y, best.z);
        sp.fallDistance = 0;
        sw.spawnParticles(ParticleTypes.PORTAL, best.x, best.y + 1.0, best.z, 40, 0.3, 0.6, 0.3, 0.5);
        sp.playSound(SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.4f);
        return true;
    }

    private static boolean vortex(ServerPlayerEntity sp, ServerWorld sw) {
        Box box = sp.getBoundingBox().expand(5.0);
        DamageSource src = sw.getDamageSources().playerAttack(sp);
        for (LivingEntity e : sw.getEntitiesByClass(LivingEntity.class, box, x -> x != sp && x instanceof Monster)) {
            e.damage(sw, src, 12.0f);
            double dx = e.getX() - sp.getX();
            double dz = e.getZ() - sp.getZ();
            double len = Math.max(0.1, Math.sqrt(dx * dx + dz * dz));
            e.addVelocity(dx / len * 1.4, 0.6, dz / len * 1.4);
        }
        for (int i = 0; i < 16; i++) {
            double a = i * Math.PI * 2 / 16.0;
            sw.spawnParticles(ParticleTypes.SWEEP_ATTACK,
                    sp.getX() + Math.cos(a) * 3.0, sp.getBodyY(0.5), sp.getZ() + Math.sin(a) * 3.0,
                    1, 0.0, 0.0, 0.0, 0.0);
        }
        sp.playSound(SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1.2f, 0.5f);
        return true;
    }

    private static boolean meteors(ServerPlayerEntity sp, ServerWorld sw) {
        Vec3d look = sp.getRotationVector();
        final double cx = sp.getX() + look.x * 10.0;
        final double cz = sp.getZ() + look.z * 10.0;
        final double cy = sp.getY();
        for (int i = 0; i < 12; i++) {
            final double x = cx + (sp.getRandom().nextDouble() - 0.5) * 10.0;
            final double z = cz + (sp.getRandom().nextDouble() - 0.5) * 10.0;
            TASKS.add(new Task(NOW + 5 + i * 4, () -> meteorImpact(sw, sp, x, cy, z)));
        }
        sp.playSound(SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.3f);
        return true;
    }

    private static void meteorImpact(ServerWorld sw, ServerPlayerEntity sp, double x, double y, double z) {
        for (int h = 10; h >= 0; h -= 2) {
            sw.spawnParticles(ParticleTypes.FLAME, x, y + h, z, 3, 0.1, 0.1, 0.1, 0.0);
        }
        sw.spawnParticles(ParticleTypes.EXPLOSION, x, y + 0.5, z, 2, 0.5, 0.2, 0.5, 0.0);
        sw.spawnParticles(ParticleTypes.LAVA, x, y + 0.5, z, 15, 1.0, 0.3, 1.0, 0.0);
        sw.playSound(null, x, y, z, SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT, SoundCategory.PLAYERS, 0.8f, 0.8f);
        DamageSource src = sw.getDamageSources().playerAttack(sp);
        Box box = new Box(x - 3, y - 2, z - 3, x + 3, y + 4, z + 3);
        for (LivingEntity e : sw.getEntitiesByClass(LivingEntity.class, box, v -> v != sp && v instanceof Monster)) {
            e.damage(sw, src, 10.0f);
            e.setOnFireFor(4);
        }
    }

    private static boolean timeStop(ServerPlayerEntity sp, ServerWorld sw) {
        Box box = sp.getBoundingBox().expand(16.0);
        for (LivingEntity e : sw.getEntitiesByClass(LivingEntity.class, box, x -> x != sp && x instanceof Monster)) {
            e.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, 100, 6));
            e.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 100, 4));
            e.addStatusEffect(new StatusEffectInstance(StatusEffects.GLOWING, 100, 0));
            e.setFrozenTicks(160);
            sw.spawnParticles(ParticleTypes.SNOWFLAKE, e.getX(), e.getBodyY(0.5), e.getZ(), 15, 0.4, 0.6, 0.4, 0.02);
        }
        sp.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 100, 1));
        sp.sendMessage(Text.literal("Время остановлено!").formatted(Formatting.WHITE, Formatting.BOLD), true);
        sp.playSound(SoundEvents.BLOCK_BEACON_ACTIVATE, 1.0f, 0.6f);
        return true;
    }

    private static void scheduleLightning(ServerWorld sw, ServerPlayerEntity sp, LivingEntity target) {
        TASKS.add(new Task(NOW + 12, () -> {
            LightningEntity bolt = new LightningEntity(EntityType.LIGHTNING_BOLT, sw);
            bolt.setPosition(target.getX(), target.getY(), target.getZ());
            bolt.setCosmetic(true);
            sw.spawnEntity(bolt);

            DamageSource src = sw.getDamageSources().playerAttack(sp);
            Box box = target.getBoundingBox().expand(3.0);
            for (LivingEntity e : sw.getEntitiesByClass(LivingEntity.class, box,
                    x -> x.isAlive() && (x == target || (x != sp && x instanceof Monster)))) {
                e.damage(sw, src, 8.0f);
                e.setOnFireFor(3);
            }
        }));
    }
}
