/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.entity.player.AttackEntityEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.*;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public class AutoFireworksMace extends Module {
    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgAttack    = settings.createGroup("Attack");

    // 目标设置
    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Entities to attack.")
        .onlyAttackable()
        .defaultValue(EntityType.PLAYER)
        .build()
    );

    private final Setting<Double> targetRange = sgTargeting.add(new DoubleSetting.Builder()
        .name("target-range")
        .description("Maximum distance to search for targets.")
        .defaultValue(64)
        .min(1)
        .sliderMax(128)
        .build()
    );

    // 攻击参数
    private final Setting<Integer> liftHeight = sgAttack.add(new IntSetting.Builder()
        .name("lift-height")
        .description("How many blocks above the target to rise before diving.")
        .defaultValue(10)
        .min(3)
        .sliderMax(30)
        .build()
    );

    private final Setting<Double> diveThreshold = sgAttack.add(new DoubleSetting.Builder()
        .name("dive-threshold")
        .description("Horizontal distance to start dive.")
        .defaultValue(5.0)
        .min(0.5)
        .sliderMax(15)
        .build()
    );

    private final Setting<Double> armorHorizDist = sgAttack.add(new DoubleSetting.Builder()
        .name("armor-horiz-dist")
        .description("Horizontal distance to switch to chestplate.")
        .defaultValue(3.0)
        .min(0.5)
        .sliderMax(10)
        .build()
    );

    private final Setting<Double> armorVertDist = sgAttack.add(new DoubleSetting.Builder()
        .name("armor-vert-dist")
        .description("Vertical distance to switch to chestplate.")
        .defaultValue(4.0)
        .min(1.0)
        .sliderMax(10)
        .build()
    );

    private final Setting<Double> yOffset = sgAttack.add(new DoubleSetting.Builder()
        .name("y-offset")
        .description("Y offset when aiming at the target.")
        .defaultValue(1.0)
        .sliderMax(3.0)
        .build()
    );

    private final Setting<Integer> fireworkDelay = sgAttack.add(new IntSetting.Builder()
        .name("firework-delay")
        .description("How long to hold right-click for each firework (ms).")
        .defaultValue(300)
        .min(50)
        .sliderMax(500)
        .build()
    );

    private final Setting<Integer> fireworkCooldown = sgAttack.add(new IntSetting.Builder()
        .name("firework-cooldown")
        .description("Minimum ticks between each firework usage.")
        .defaultValue(5)
        .min(2)
        .sliderMax(10)
        .build()
    );

    // 状态机
    private enum State {
        WAIT_FLIGHT,
        LIFTING,
        AIMING,
        DIVING,
        EQUIP_CHESTPLATE,
        ACTIVATE_KA,
        WAIT_KA_HIT,
        POST_ATTACK
    }

    private State state = State.WAIT_FLIGHT;
    private Entity target;
    private int stateTimer;
    private int fireworkTimer;
    private boolean waitingForHit;
    private int kaHitTimeout;

    public AutoFireworksMace() {
        super(Categories.Combat, "auto-fireworks-mace", "Automated elytra mace combat.");
    }

    @Override
    public void onDeactivate() {
        KillAura ka = Modules.get().get(KillAura.class);
        if (ka.isActive()) ka.toggle();
        Rotations.stopLooking();
        state = State.WAIT_FLIGHT;
        target = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || PlayerUtils.getGameMode() == GameMode.SPECTATOR) return;

        if (stateTimer > 0) {
            stateTimer--;
            return;
        }

        // 目标有效性检查
        if (target != null && (!target.isAlive() || mc.player.distanceTo(target) > targetRange.get())) {
            target = null;
            resetToIdle();
        }

        if (fireworkTimer > 0) fireworkTimer--;

        switch (state) {
            case WAIT_FLIGHT -> {
                Rotations.stopLooking();
                target = findTarget();
                if (target == null) return;

                boolean wearingElytra = mc.player.getEquippedStack(EquipmentSlot.CHEST).getItem() == Items.ELYTRA;
                if (mc.player.isGliding() && wearingElytra) {
                    state = State.LIFTING;
                    stateTimer = 0;
                }
            }
            case LIFTING -> {
                if (target == null || !mc.player.isGliding()) {
                    state = State.WAIT_FLIGHT;
                    return;
                }
                double dx = target.getX() - mc.player.getX();
                double dz = target.getZ() - mc.player.getZ();
                double horizDist = Math.sqrt(dx * dx + dz * dz);
                double pitch = (horizDist > liftHeight.get()) ? -45.0 : -90.0;

                Rotations.rotate(
                    Rotations.getYaw(target),
                    pitch,
                    100, true, 100, null
                );

                if (fireworkTimer <= 0) {
                    useFirework();
                    fireworkTimer = fireworkCooldown.get();
                }

                double targetHeight = target.getY() + liftHeight.get();
                if (mc.player.getY() >= targetHeight) {
                    state = State.AIMING;
                    stateTimer = 0;
                } else {
                    stateTimer = 2;
                }
            }
            case AIMING -> {
                // 实时瞄准，每 tick 更新
                Vec3d aimPos = new Vec3d(target.getX(), target.getY() + yOffset.get(), target.getZ());
                Rotations.rotate(Rotations.getYaw(aimPos), Rotations.getPitch(aimPos), 100, true, 1, null);

                double horizDist = Math.sqrt(mc.player.squaredDistanceTo(target.getX(), mc.player.getY(), target.getZ()));
                if (horizDist <= diveThreshold.get()) {
                    state = State.DIVING;
                    stateTimer = 0;
                } else {
                    if (fireworkTimer <= 0) {
                        useFirework();
                        fireworkTimer = fireworkCooldown.get();
                    }
                    stateTimer = 2;
                }
            }
            case DIVING -> {
                if (!mc.player.isGliding()) {
                    state = State.WAIT_FLIGHT;
                    return;
                }
                // 实时瞄准
                Vec3d aimPos = new Vec3d(target.getX(), target.getY() + yOffset.get(), target.getZ());
                Rotations.rotate(Rotations.getYaw(aimPos), Rotations.getPitch(aimPos), 100, true, 1, null);

                double horizDist = Math.sqrt(mc.player.squaredDistanceTo(target.getX(), mc.player.getY(), target.getZ()));
                double vertDist = Math.abs(mc.player.getY() - target.getY());
                double vy = mc.player.getVelocity().y;
                double predictedVertDist = vertDist + vy;

                if (horizDist <= armorHorizDist.get() && predictedVertDist <= armorVertDist.get()) {
                    state = State.EQUIP_CHESTPLATE;
                    stateTimer = 2;
                } else {
                    if (fireworkTimer <= 0) {
                        useFirework();
                        fireworkTimer = fireworkCooldown.get();
                    }
                }
            }
            case EQUIP_CHESTPLATE -> {
                Rotations.stopLooking();
                equipArmor(Items.DIAMOND_CHESTPLATE, Items.NETHERITE_CHESTPLATE);
                stateTimer = 3;
                state = State.ACTIVATE_KA;
            }
            case ACTIVATE_KA -> {
                KillAura ka = Modules.get().get(KillAura.class);
                if (!ka.isActive()) {
                    ka.toggle();
                }
                waitingForHit = true;
                kaHitTimeout = 20;
                state = State.WAIT_KA_HIT;
            }
            case WAIT_KA_HIT -> {
                if (!waitingForHit) {
                    KillAura ka = Modules.get().get(KillAura.class);
                    if (ka.isActive()) ka.toggle();
                    state = State.POST_ATTACK;
                    stateTimer = 0;
                } else if (kaHitTimeout <= 0) {
                    KillAura ka = Modules.get().get(KillAura.class);
                    if (ka.isActive()) ka.toggle();
                    state = State.POST_ATTACK;
                    stateTimer = 0;
                } else {
                    kaHitTimeout--;
                }
            }
            case POST_ATTACK -> {
                Rotations.stopLooking();
                if (mc.player.getVelocity().y >= 0) {
                    state = State.WAIT_FLIGHT;
                } else {
                    stateTimer = 1;
                }
                if (target == null) {
                    state = State.WAIT_FLIGHT;
                }
            }
        }
    }

    @EventHandler
    private void onAttackEntity(AttackEntityEvent event) {
        if (waitingForHit && event.entity == target) {
            waitingForHit = false;
        }
    }

    private void resetToIdle() {
        KillAura ka = Modules.get().get(KillAura.class);
        if (ka.isActive()) ka.toggle();
        Rotations.stopLooking();
        state = State.WAIT_FLIGHT;
        waitingForHit = false;
    }

    private Entity findTarget() {
        List<Entity> targets = new ArrayList<>();
        TargetUtils.getList(targets, this::isValidTarget, SortPriority.LowestDistance, 1);
        return targets.isEmpty() ? null : targets.getFirst();
    }

    private boolean isValidTarget(Entity entity) {
        if (entity == mc.player || entity == mc.getCameraEntity()) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if (!(entity instanceof LivingEntity) || !entity.isAlive()) return false;
        if (entity instanceof PlayerEntity player && !Friends.get().shouldAttack(player)) return false;
        return mc.player.distanceTo(entity) <= targetRange.get();
    }

    private void useFirework() {
        FindItemResult rockets = InvUtils.findInHotbar(Items.FIREWORK_ROCKET);
        if (!rockets.found()) return;

        int startSlot = mc.player.getInventory().getSelectedSlot();
        mc.player.getInventory().setSelectedSlot(rockets.slot());
        mc.options.useKey.setPressed(true);

        int delay = fireworkDelay.get();
        new Thread(() -> {
            Uninterruptibles.sleepUninterruptibly(delay, TimeUnit.MILLISECONDS);
            mc.execute(() -> {
                mc.options.useKey.setPressed(false);
                mc.player.getInventory().setSelectedSlot(startSlot);
            });
        }).start();
    }

    private boolean equipArmor(net.minecraft.item.Item... items) {
        for (net.minecraft.item.Item item : items) {
            FindItemResult result = InvUtils.findInHotbar(item);
            if (result.found()) {
                int startSlot = mc.player.getInventory().getSelectedSlot();
                mc.player.getInventory().setSelectedSlot(result.slot());
                mc.options.useKey.setPressed(true);
                new Thread(() -> {
                    Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
                    mc.execute(() -> {
                        mc.options.useKey.setPressed(false);
                    });
                }).start();
                return true;
            }
        }
        return false;
    }
}
