package meteordevelopment.meteorclient.utils.player;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.utils.PreInit;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.misc.Pool;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

import static meteordevelopment.meteorclient.MeteorClient.mc;

public class Rotations {
    private static final Pool<Rotation> rotationPool = new Pool<>(Rotation::new);
    private static final List<Rotation> rotations = new ArrayList<>();
    public static boolean rotating = false;
    public static boolean clientSideRotating = false;

    public static float serverYaw;
    public static float serverPitch;
    public static int rotationTimer;

    // 动画状态
    private static boolean animating = false;
    private static long animStartTime;
    private static long animDuration;
    private static float animStartYaw, animStartPitch;
    private static float animTargetYaw, animTargetPitch;
    private static boolean animClientSide;
    private static Runnable animCallback;

    // 持续跟踪
    private static Entity trackingEntity;
    private static float trackingSmoothFactor;
    private static boolean trackingInitialized = false;
    private static float trackingCurrentYaw, trackingCurrentPitch;

    private Rotations() {}

    @PreInit
    public static void init() {
        MeteorClient.EVENT_BUS.subscribe(Rotations.class);
    }

    // ==================== 原有接口 ====================
    public static void rotate(double yaw, double pitch, int priority, Runnable callback) {
        rotate(yaw, pitch, priority, false, 200, 0, callback);
    }

    public static void rotate(double yaw, double pitch, Runnable callback) {
        rotate(yaw, pitch, 0, false, 200, 0, callback);
    }

    public static void rotate(double yaw, double pitch, int priority) {
        rotate(yaw, pitch, priority, false, 200, 0, null);
    }

    public static void rotate(double yaw, double pitch) {
        rotate(yaw, pitch, 0, false, 200, 0, null);
    }

    // ==================== 扩展接口（支持时长） ====================
    public static void rotate(double yaw, double pitch, int priority, boolean clientSide, long durationMs, Runnable callback) {
        rotate(yaw, pitch, priority, clientSide, durationMs, 0, callback);
    }

    // ==================== 新增：支持yaw过充角度 ====================
    /**
     * @param yawOvershoot 水平方向过充角度（正数：在旋转方向继续多转若干度）
     */
    public static void rotate(double yaw, double pitch, int priority, boolean clientSide, long durationMs,
                              double yawOvershoot, Runnable callback) {
        Rotation rotation = rotationPool.get();
        rotation.set(yaw, pitch, priority, clientSide, durationMs, yawOvershoot, callback);

        int i = 0;
        for (; i < rotations.size(); i++) {
            if (priority > rotations.get(i).priority) break;
        }
        rotations.add(i, rotation);

        if (!animating) startNextAnimation();
    }

    // ==================== 持续跟踪 ====================
    public static void lookAt(Entity entity, float smoothFactor) {
        if (entity == null) return;
        trackingEntity = entity;
        trackingSmoothFactor = MathHelper.clamp(smoothFactor, 0.01f, 1.0f);
        if (!trackingInitialized) {
            trackingCurrentYaw = mc.player.getYaw();
            trackingCurrentPitch = mc.player.getPitch();
            trackingInitialized = true;
        }
    }

    public static void stopLooking() {
        trackingEntity = null;
        trackingInitialized = false;
    }

    public static boolean isTracking() {
        return trackingEntity != null;
    }

    // ==================== 每帧更新 ====================
    @EventHandler
    private static void onRender3D(Render3DEvent event) {
        if (animating) {
            processAnimation();
        } else if (trackingEntity != null) {
            processTracking();
            rotating = true;
            rotationTimer = 0;
        } else {
            rotating = false;
            clientSideRotating = false;
        }
    }

    private static void processAnimation() {
        long now = System.currentTimeMillis();
        float t = Math.min(1f, (float)(now - animStartTime) / animDuration);
        float eased = easeInOutCubic(t);

        float currentYaw = lerpAngle(animStartYaw, animTargetYaw, eased);
        float currentPitch = animStartPitch + (animTargetPitch - animStartPitch) * eased;

        mc.player.setYaw(currentYaw);
        mc.player.setPitch(currentPitch);

        if (animClientSide) {
            rotating = false;
            clientSideRotating = true;
        } else {
            serverYaw = currentYaw;
            serverPitch = currentPitch;
            rotating = true;
            clientSideRotating = false;
            rotationTimer = 0;
        }

        if (t >= 1f) {
            mc.player.setYaw(animTargetYaw);
            mc.player.setPitch(animTargetPitch);

            if (!animClientSide) {
                serverYaw = animTargetYaw;
                serverPitch = animTargetPitch;
            } else {
                rotating = false;
                clientSideRotating = false;
            }

            animating = false;
            if (animCallback != null) animCallback.run();
            startNextAnimation();
        }
    }

    private static void processTracking() {
        float targetYaw = (float) getYaw(trackingEntity);
        float targetPitch = (float) getPitch(trackingEntity, Target.Body);
        trackingCurrentYaw += MathHelper.wrapDegrees(targetYaw - trackingCurrentYaw) * trackingSmoothFactor;
        trackingCurrentPitch += (targetPitch - trackingCurrentPitch) * trackingSmoothFactor;
        applyRotation(trackingCurrentYaw, trackingCurrentPitch);
    }

    private static void applyRotation(float yaw, float pitch) {
        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
    }

    private static void startNextAnimation() {
        if (rotations.isEmpty()) return;

        Rotation next = rotations.remove(0);
        animStartYaw = mc.player.getYaw();
        animStartPitch = mc.player.getPitch();

        // 计算目标角度，并应用过充
        float rawTargetYaw = (float) next.yaw;
        float rawTargetPitch = (float) next.pitch;
        if (next.yawOvershoot != 0) {
            float diff = MathHelper.wrapDegrees(rawTargetYaw - animStartYaw);
            rawTargetYaw = animStartYaw + diff + (float)Math.copySign(next.yawOvershoot, diff);
        }

        animTargetYaw = rawTargetYaw;
        animTargetPitch = rawTargetPitch;
        animDuration = next.duration;
        animClientSide = next.clientSide;
        animCallback = next.callback;
        animStartTime = System.currentTimeMillis();
        animating = true;
        rotationPool.free(next);
    }

    @EventHandler
    private static void onTick(TickEvent.Pre event) {
        rotationTimer++;
    }

    // ==================== 数学工具 ====================
    private static float easeInOutCubic(float t) {
        return t < 0.5f ? 4f * t * t * t : 1f - (float) Math.pow(-2f * t + 2f, 3f) / 2f;
    }

    private static float lerpAngle(float from, float to, float t) {
        float diff = MathHelper.wrapDegrees(to - from);
        return from + diff * t;
    }

    // ==================== 角度计算 ====================
    public static double getYaw(Entity entity) {
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(entity.getZ() - mc.player.getZ(), entity.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getYaw(Vec3d pos) {
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() - mc.player.getZ(), pos.getX() - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(Vec3d pos) {
        double diffX = pos.getX() - mc.player.getX();
        double diffY = pos.getY() - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = pos.getZ() - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    public static double getPitch(Entity entity, Target target) {
        double y;
        if (target == Target.Head) y = entity.getEyeY();
        else if (target == Target.Body) y = entity.getY() + entity.getHeight() / 2;
        else y = entity.getY();

        double diffX = entity.getX() - mc.player.getX();
        double diffY = y - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = entity.getZ() - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    public static double getPitch(Entity entity) {
        return getPitch(entity, Target.Body);
    }

    public static double getYaw(BlockPos pos) {
        return mc.player.getYaw() + MathHelper.wrapDegrees((float) Math.toDegrees(Math.atan2(pos.getZ() + 0.5 - mc.player.getZ(), pos.getX() + 0.5 - mc.player.getX())) - 90f - mc.player.getYaw());
    }

    public static double getPitch(BlockPos pos) {
        double diffX = pos.getX() + 0.5 - mc.player.getX();
        double diffY = pos.getY() + 0.5 - (mc.player.getY() + mc.player.getEyeHeight(mc.player.getPose()));
        double diffZ = pos.getZ() + 0.5 - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return mc.player.getPitch() + MathHelper.wrapDegrees((float) -Math.toDegrees(Math.atan2(diffY, diffXZ)) - mc.player.getPitch());
    }

    // ==================== 内部类 ====================
    private static class Rotation {
        public double yaw, pitch;
        public int priority;
        public boolean clientSide;
        public long duration;
        public double yawOvershoot;
        public Runnable callback;

        public void set(double yaw, double pitch, int priority, boolean clientSide, long duration,
                        double yawOvershoot, Runnable callback) {
            this.yaw = yaw;
            this.pitch = pitch;
            this.priority = priority;
            this.clientSide = clientSide;
            this.duration = duration;
            this.yawOvershoot = yawOvershoot;
            this.callback = callback;
        }
    }
}
