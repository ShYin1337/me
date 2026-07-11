/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.movement;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.mixininterface.IPlayerInteractEntityC2SPacket;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.MathHelper;

public class Sprint extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public enum Mode {
       Rotation,
        Vanilla
    }

    public final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("sprint-mode")
        .description("What mode of sprinting.")
        .defaultValue(Mode.Vanilla)
        .build()
    );

    public Sprint() {
        super(Categories.Movement, "sprint", "Automatically sprints.");
    }

    //Vanilla Mode
    @EventHandler
    private void onTick(TickEvent.Pre event) {
        //Vanilla Mode
        if (mc.player == null || mc.currentScreen != null) {
            mc.options.sprintKey.setPressed(false);
            return;
        }
        mc.options.sprintKey.setPressed(shouldSprint());
        //Rotation Mode
        if (mc.player != null && mc.currentScreen == null && mode.get() == Mode.Rotation) {
            sendMovementDirectionLook();
        }
    }
    //Vanilla
    public boolean shouldSprint() {
        // Strict 模式：仅当按下前进键且背包未打开时才疾跑
        return mode.get() == Mode.Vanilla && mc.options.forwardKey.isPressed();
    }

    // 放在类成员位置
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    private void sendMovementDirectionLook() {
        // 获取玩家输入
        float forward = 0;
        if (mc.options.forwardKey.isPressed()) forward += 1;
        if (mc.options.backKey.isPressed()) forward -= 1;

        float sideways = 0;
        if (mc.options.leftKey.isPressed()) sideways += 1;
        if (mc.options.rightKey.isPressed()) sideways -= 1;

        // 无移动输入时不发送，避免不必要的包
        if (forward == 0 && sideways == 0) return;

        // 计算相对于玩家视角的方向角
        // atan2 参数：x = forward, y = -sideways（注意正负号）
        double relativeAngle = Math.toDegrees(Math.atan2(-sideways, forward));

        // 世界方向的 yaw = 玩家当前 yaw + 相对角
        float targetYaw = (float) (mc.player.getYaw() + relativeAngle);

        // 规范化到 -180~180
        targetYaw = MathHelper.wrapDegrees(targetYaw);

        // pitch 保持不变（也可根据需要修改）
        float targetPitch = mc.player.getPitch();

        // 发送 Look 包让服务器更新视角，不影响客户端渲染
        mc.getNetworkHandler().sendPacket(
            new PlayerMoveC2SPacket.LookAndOnGround(
                targetYaw, targetPitch,
                mc.player.isOnGround(),
                mc.player.horizontalCollision
            )
        );
    }
}
