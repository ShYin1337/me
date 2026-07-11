/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.friends.Friends;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.entity.fakeplayer.FakePlayerEntity;
import meteordevelopment.meteorclient.utils.player.*;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.*;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.GameMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class KillAura extends Module {
    private final SettingGroup sgGeneral   = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgTiming    = settings.createGroup("Timing");

    private int range = 3;
    private int wallsRange = 3;
    private int maxTargets = 1;

    // 设置项
    private final Setting<AttackItems> attackWhenHolding = sgGeneral.add(new EnumSetting.Builder<AttackItems>()
        .name("attack-when-holding")
        .description("Only attacks when a specified item is in your hand.")
        .defaultValue(AttackItems.All)
        .build()
    );

    private final Setting<List<Item>> weapons = sgGeneral.add(new ItemListSetting.Builder()
        .name("selected-weapon-types")
        .description("Which weapon types to use.")
        .defaultValue(Items.DIAMOND_SWORD, Items.DIAMOND_AXE)
        .filter(FILTER::contains)
        .visible(() -> attackWhenHolding.get() == AttackItems.Weapons)
        .build()
    );

    private final Setting<RotationMode> rotation = sgGeneral.add(new EnumSetting.Builder<RotationMode>()
        .name("rotate")
        .description("How to rotate towards the target.")
        .defaultValue(RotationMode.None)
        .build()
    );

    private final Setting<Integer> rotationSpeed = sgGeneral.add(new IntSetting.Builder()
        .name("rotation-speed")
        .description("Rotation speed for OnHit mode (higher = faster).")
        .defaultValue(3)
        .min(1)
        .sliderMax(10)
        .visible(() -> rotation.get() != RotationMode.None)
        .build()
    );

    private final Setting<Integer> overShoot = sgGeneral.add(new IntSetting.Builder()
        .name("rotation-over-shoot")
        .description("More rotation fov.")
        .defaultValue(0)
        .min(0)
        .sliderMax(30)
        .visible(() -> rotation.get() == RotationMode.OnHit)
        .build()
    );

    private final Setting<Boolean> autoSwitch = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-switch")
        .description("Switches to a suitable weapon when attacking.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
        .name("swap-back")
        .description("Switches back to previous slot after attacking.")
        .defaultValue(false)
        .visible(autoSwitch::get)
        .build()
    );

    private final Setting<Boolean> onlyOnLook = sgGeneral.add(new BoolSetting.Builder()
        .name("only-on-look")
        .description("Only attacks when looking directly at the entity (attack only, rotation still occurs in OnHit mode).")
        .defaultValue(true)
        .build()
    );

    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
        .name("entities")
        .description("Entities to attack.")
        .onlyAttackable()
        .defaultValue(EntityType.PLAYER)
        .build()
    );

    private final Setting<Boolean> pauseOnUse = sgTiming.add(new BoolSetting.Builder()
        .name("pause-on-use")
        .description("Does not attack while using an item or breaking a block.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> tpsSync = sgTiming.add(new BoolSetting.Builder()
        .name("TPS-sync")
        .description("Syncs attack delay with server TPS.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> customDelay = sgTiming.add(new BoolSetting.Builder()
        .name("custom-delay")
        .description("Use a custom attack delay instead of the vanilla cooldown.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> hitDelay = sgTiming.add(new IntSetting.Builder()
        .name("hit-delay")
        .description("Custom delay in ticks.")
        .defaultValue(1)
        .min(0)
        .sliderMax(10)
        .visible(customDelay::get)
        .build()
    );

    private final Setting<Boolean> preferCriticals = sgTiming.add(new BoolSetting.Builder()
        .name("prefer-criticals")
        .description("Should we delay this attack when the Y coordinate rises?")
        .defaultValue(false)
        .build()
    );

    private static final ArrayList<Item> FILTER = new ArrayList<>(List.of(
        Items.DIAMOND_SWORD, Items.DIAMOND_AXE, Items.DIAMOND_PICKAXE,
        Items.DIAMOND_SHOVEL, Items.DIAMOND_HOE, Items.MACE,
        Items.DIAMOND_SPEAR, Items.TRIDENT
    ));

    private final List<Entity> targets = new ArrayList<>();
    private int switchTimer, hitTimer;
    private boolean wasPathing = false;
    public boolean attacking, swapped;
    public static int previousSlot;

    private boolean onHitBusy = false;  // OnHit 旋转序列忙碌标志

    public KillAura() {
        super(Categories.Combat, "kill-aura", "Attacks specified entities around you.");
    }

    @Override
    public void onActivate() {
        previousSlot = -1;
        swapped = false;
        onHitBusy = false;
    }

    @Override
    public void onDeactivate() {
        Rotations.stopLooking();
        stopAttacking();
        targets.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (!isValidGameState()) {
            stopAttacking();
            return;
        }

        targets.clear();
        TargetUtils.getList(targets, this::entityCheck, SortPriority.ClosestAngle, maxTargets);
        if (targets.isEmpty()) {
            stopAttacking();
            return;
        }

        Entity primary = targets.getFirst();
        performAutoSwitch();

        if (!acceptableWeapon(mc.player.getMainHandStack())) {
            stopAttacking();
            return;
        }

        attacking = true;
        handleRotations(primary);

        if (delayCheck()) {
            performAttacks();
        }
    }

    private boolean isValidGameState() {
        return mc.player.isAlive()
            && PlayerUtils.getGameMode() != GameMode.SPECTATOR
            && !(pauseOnUse.get() && (mc.interactionManager.isBreakingBlock() || mc.player.isUsingItem()));
    }

    private void performAutoSwitch() {
        if (!autoSwitch.get()) return;

        FindItemResult weaponResult = new FindItemResult(mc.player.getInventory().getSelectedSlot(), -1);
        if (attackWhenHolding.get() == AttackItems.Weapons) {
            weaponResult = InvUtils.find(this::acceptableWeapon, 0, 8);
        }
        if (!swapped) {
            previousSlot = mc.player.getInventory().getSelectedSlot();
            swapped = true;
        }
        InvUtils.swap(weaponResult.slot(), false);
    }

    private boolean acceptableWeapon(ItemStack stack) {
        if (attackWhenHolding.get() == AttackItems.All) return true;
        if (weapons.get().contains(Items.DIAMOND_SWORD) && stack.isIn(ItemTags.SWORDS)) return true;
        if (weapons.get().contains(Items.DIAMOND_AXE) && stack.isIn(ItemTags.AXES)) return true;
        if (weapons.get().contains(Items.DIAMOND_PICKAXE) && stack.isIn(ItemTags.PICKAXES)) return true;
        if (weapons.get().contains(Items.DIAMOND_SHOVEL) && stack.isIn(ItemTags.SHOVELS)) return true;
        if (weapons.get().contains(Items.DIAMOND_HOE) && stack.isIn(ItemTags.HOES)) return true;
        if (weapons.get().contains(Items.MACE) && stack.getItem() instanceof MaceItem) return true;
        if (weapons.get().contains(Items.DIAMOND_SPEAR) && stack.isIn(ItemTags.SPEARS)) return true;
        return weapons.get().contains(Items.TRIDENT) && stack.getItem() instanceof TridentItem;
    }

    private void handleRotations(Entity target) {
        switch (rotation.get()) {
            case Vanilla -> {
                float smooth = MathHelper.clamp(rotationSpeed.get() / 10f, 0.1f, 1.0f);
                Rotations.lookAt(target, smooth);
            }
            case OnHit -> Rotations.stopLooking(); // 不持续跟踪，手动控制
            case None -> Rotations.stopLooking();
        }
    }

    private boolean delayCheck() {
        if (mc.player.fallDistance > 1.5f) return true;

        if (switchTimer > 0) {
            switchTimer--;
            return false;
        }

        float delay = customDelay.get() ? hitDelay.get() : 0.5f;
        if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);

        if (customDelay.get()) {
            if (hitTimer < delay) {
                hitTimer++;
                return false;
            }
            return true;
        }
        return mc.player.getAttackCooldownProgress(delay) >= 1;
    }

    private void performAttacks() {
        if (rotation.get() == RotationMode.OnHit) {
            // OnHit 模式：总是启动转头序列（不受 onlyOnLook 限制）
            if (!targets.isEmpty() && !onHitBusy) {
                attack(targets.getFirst());
            }
        } else {
            // Vanilla / None 模式
            if (onlyOnLook.get()) {
                Entity looked = mc.targetedEntity;
                if (looked != null && entityCheck(looked)) {
                    attack(looked);
                }
            } else {
                for (Entity target : targets) {
                    attack(target);
                }
            }
        }
    }

    private void attack(Entity target) {
        if (preferCriticals.get() && !canCrit()) return;

        if (rotation.get() == RotationMode.OnHit) {
            // 防止旋转序列重入
            if (onHitBusy) return;
            onHitBusy = true;

            // 记录原始视角
            float prevYaw   = mc.player.getYaw();
            float prevPitch = mc.player.getPitch();

            // 计算目标角度
            double targetYaw   = Rotations.getYaw(target);
            double targetPitch = Rotations.getPitch(target);

            // 映射旋转速度到时长 (speed 1→10 对应 200ms→20ms)
            long duration = Math.max(1, (11 - rotationSpeed.get()) * 20L);

            // 平滑转向目标
            Rotations.rotate(targetYaw, targetPitch, 100, true, duration, overShoot.get(), () -> {
                // 转向完成后，根据 onlyOnLook 决定是否攻击


                mc.interactionManager.attackEntity(mc.player, target);
                mc.player.swingHand(Hand.MAIN_HAND);
                hitTimer = 0;


                // 平滑转回原始视角（无论是否攻击）
                Rotations.rotate(prevYaw, prevPitch, 100, true, duration, () -> {
                    onHitBusy = false;
                });
            });
        } else {
            // Vanilla / None 模式：直接攻击
            mc.interactionManager.attackEntity(mc.player, target);
            mc.player.swingHand(Hand.MAIN_HAND);
            hitTimer = 0;
        }
    }

    private boolean canCrit() {
        return mc.player.isOnGround() || mc.player.getVelocity().y < 0;
    }

    private boolean entityCheck(Entity entity) {
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;
        if ((entity instanceof LivingEntity livingEntity && livingEntity.isDead()) || !entity.isAlive()) return false;

        Box hitbox = entity.getBoundingBox();
        if (!PlayerUtils.isWithin(
            MathHelper.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
            MathHelper.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
            MathHelper.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
            range
        )) return false;

        if (!entities.get().contains(entity.getType())) return false;
        if (!PlayerUtils.canSeeEntity(entity) && !PlayerUtils.isWithin(entity, wallsRange)) return false;
        if (entity instanceof PlayerEntity player) {
            if (player.isCreative()) return false;
            if (!Friends.get().shouldAttack(player)) return false;
            if (player instanceof FakePlayerEntity fakePlayer && fakePlayer.noHit) return false;
        }
        return true;
    }

    private void stopAttacking() {
        if (!attacking) return;
        attacking = false;
        Rotations.stopLooking();
        onHitBusy = false;
        if (wasPathing) {
            PathManagers.get().resume();
            wasPathing = false;
        }
        if (swapBack.get() && swapped) {
            InvUtils.swap(previousSlot, false);
            swapped = false;
        }
    }

    public Entity getTarget() {
        return targets.isEmpty() ? null : targets.getFirst();
    }

    public enum AttackItems {
        Weapons,
        All
    }

    public enum RotationMode {
        Vanilla,
        OnHit,
        None
    }
}
