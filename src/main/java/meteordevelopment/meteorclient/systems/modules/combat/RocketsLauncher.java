/*
 * This file is part of the Meteor Client distribution (https://github.com/MeteorDevelopment/meteor-client).
 * Copyright (c) Meteor Development.
 */

package meteordevelopment.meteorclient.systems.modules.combat;

import com.google.common.util.concurrent.Uninterruptibles;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.FindItemResult;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;

import java.util.concurrent.TimeUnit;

public class RocketsLauncher extends Module {

    private boolean hasExecuted = false;

    public RocketsLauncher() {
        super(Categories.Combat, "Rockets-Launcher", "Quick using the fireworks with right-click.");
    }

    @Override
    public void onActivate() {
        hasExecuted = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.currentScreen != null || hasExecuted) return;
        PlayerEntity player = MinecraftClient.getInstance().player;
        if (player != null && player.isGliding()) {
            slotSwitch();
            hasExecuted = true;

            // Disable module after executing
            this.toggle();
        }
    }

    private void slotSwitch() {
        FindItemResult rockets = InvUtils.findInHotbar(Items.FIREWORK_ROCKET);
        if (rockets.found()) {
            int startSlot = mc.player.getInventory().getSelectedSlot();
        mc.player.getInventory().setSelectedSlot(rockets.slot());
        mc.options.useKey.setPressed(true);

        // Schedule returning to original slot and releasing key after a short delay
            new Thread(() -> {
                Uninterruptibles.sleepUninterruptibly(50, TimeUnit.MILLISECONDS);
                mc.execute(() -> {
                    mc.options.useKey.setPressed(false);
                    mc.player.getInventory().setSelectedSlot(startSlot);
                });
            }).start();
        }
    }
}

