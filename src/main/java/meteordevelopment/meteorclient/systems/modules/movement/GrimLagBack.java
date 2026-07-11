/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.movement;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;

public class GrimLagBack extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public GrimLagBack() {
        super (Categories.Movement, "GrimLagBack", "Set jump cooldown fast.");
    }

    private final Setting<Boolean> onElytra = sgGeneral.add(new BoolSetting.Builder()
        .name("On-elytra")
        .description("Fast gliding on wearing elytra")
        .defaultValue(false)
        .build()
    );

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (!onElytra.get()) {
            sendMovementDirectionLook();
        }
        if (mc.player.isGliding() && onElytra.get()) {
            sendMovementDirectionLook();
        }

    }

    private void sendMovementDirectionLook() {
        mc.getNetworkHandler().sendPacket(
            new PlayerMoveC2SPacket.LookAndOnGround(
                mc.player.getYaw(),mc.player.getPitch(),
                mc.player.isOnGround(),
                mc.player.horizontalCollision
            )
        );
    }
}
