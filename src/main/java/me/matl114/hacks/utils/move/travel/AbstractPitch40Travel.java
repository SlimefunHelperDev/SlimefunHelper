package me.matl114.hacks.utils.move.travel;

import me.matl114.events.Event;
import me.matl114.hacks.MainTasks;
import me.matl114.hacks.modules.move.ElytraExtra;
import me.matl114.hacks.modules.move.FloatingUtils;
import me.matl114.hacks.modules.move.PlayerStateManager;
import me.matl114.hacks.modules.move.TravelManager;
import me.matl114.hacks.utils.EntityUtils;
import me.matl114.managers.Tasks;
import me.matl114.utils.algorithms.StateMachine;
import net.minecraft.util.math.Vec3d;

public abstract class AbstractPitch40Travel extends AbstractElytraGlideTravel {
    protected AbstractPitch40Travel() {
        super();
        this.machine = new StateMachine(
                0,
                this::onStateUpdate,
                this::onStateNone,
                this::onStatePullup,
                this::onStateGlide,
                this::onStateEmergency);
    }

    protected boolean startWork = false;
    private int counter = 0;
    protected int counter2 = 0;
    private int lastFireworkAttemptTick = Integer.MIN_VALUE;
    protected double[] last3Y = {-999, -999, -999, -999, -999};
    protected int last3YIndex = 0;
    protected static final int STATE_NONE = 0;
    protected static final int STATE_PULL_UP = 1;
    protected static final int STATE_GLIDE = 2;
    protected static final int STATE_EMERGENCY = 3;
    protected StateMachine machine;

    /** Also replenishes when out of fireworks, if the pull-up uses them. */
    @Override
    public void onPostTick(Event<Void> event) {
        TravelInfo info = getInfo();
        checkReplenish(info != null && info.getBoolean(TravelParams.PITCH_40_FIREWORK_PULLUP, true));
    }

    @Override
    protected boolean shouldCheckLowHeightExit() {
        return startWork;
    }

    public int onStateUpdate(StateMachine machine, int state) {
        counter2 += 1;
        Vec3d currentPos = mc.player.getPos();
        Vec3d towards = getInfo().getCurrentFlyingTarget().subtract(currentPos);
        // anti afk

        float yaw = EntityUtils.rotationToPitchYaw(towards.normalize()).y;
        PlayerStateManager.setPlayerYawSafe(mc.player, yaw);

        if (mc.player.getY() < getInfo().getInt(TravelParams.MIN_HEIGHT, 256) - 16) {
            return STATE_EMERGENCY;
        }
        if (mc.player.getY() < getInfo().getInt(TravelParams.MIN_HEIGHT, 256)) {
            return STATE_PULL_UP;
        }
        return state;
    }

    public int onStateNone(StateMachine machine) {
        return STATE_GLIDE;
    }

    public abstract int onStatePullup(StateMachine machine);

    public abstract int onStateGlide(StateMachine machine);

    @Override
    public void onStart(TravelInfo state) {
        super.onStart(state);
        setState(TravelState.TOO_LOW);
        startWork = false;
        counter = 0;
        counter2 = 0;
        lastFireworkAttemptTick = Integer.MIN_VALUE;
        last3Y = new double[] {-999, -999, -999, -999, -999, -999, -999, -999, -999, -999};
        last3YIndex = 0;
    }

    protected void checkNotStart() {
        if (!startWork) {
            if (mc.player.isFallFlying()) {
                if (getState() == TravelState.TOO_HIGH
                        && PlayerStateManager.INSTANCE.lastKnownRealMovementSpeed.y < 0) {
                    startWork = true;
                    TravelManager.INSTANCE.logI18NSub(
                            "Pitch40",
                            "message.module.travelling-control.start-working",
                            String.valueOf(getInfo().getInt(TravelParams.MAX_HEIGHT, 400)));
                } else {
                    handlePullUp();
                    if (getState() != TravelState.TOO_HIGH && ++counter % 60 == 0) {
                        TravelManager.INSTANCE.logI18NSub(
                                "Pitch40",
                                "message.module.travelling-control.pull-up-to-max-height",
                                String.valueOf(getInfo().getInt(TravelParams.MAX_HEIGHT, 400)));
                    }
                }
            } else {
                maintainFlight();
            }
        }
    }

    public int onStateEmergency(StateMachine machine) {
        handlePullUp();
        if (mc.player.getY() > getInfo().getInt(TravelParams.MAX_HEIGHT, 400)
                && !ElytraExtra.INSTANCE.canFireworkControlMotion()) {
            machine.markForEndState();
            return STATE_PULL_UP;
        }
        if (ElytraExtra.INSTANCE.canFireworkControlMotion()) {
            EntityUtils.setEntityPitchSafe(mc.player, -45);
        }
        machine.markForEndState();
        return STATE_EMERGENCY;
    }

    protected void handlePullUp() {
        if (!getInfo().getBoolean(TravelParams.PITCH_40_FIREWORK_PULLUP, true)) return;
        EntityUtils.setEntityPitchSafe(mc.player, -45);
        submitFireworkPullupMotion(
                getInfo().getOr(TravelParams.PITCH_40_FIREWORK_PULLUP_AL, ElytraExtra.Al.VANILLA),
                -45,
                mc.player.getYaw());
        // fire only when down wards, make full use of travel
        if (PlayerStateManager.INSTANCE.lastKnownRealMovementSpeed.y < 0) {
            if (!ElytraExtra.INSTANCE.canFireworkControlMotion()
                    && Tasks.getTick() % 5 == 0
                    && !ElytraExtra.INSTANCE.isCurrentWaitingFireworkLaunch()) {
                ElytraExtra.INSTANCE.sendCustomUseFireworkPacket();
            } else {
                FloatingUtils.INSTANCE.setGrimFloatingTick(true);
            }
        }
    }

    protected void launchFireworks(float pitch, float yaw) {
        submitFireworkPullupMotion(
                getInfo().getOr(TravelParams.PITCH_40_FIREWORK_PULLUP_AL, ElytraExtra.Al.VANILLA), pitch, yaw);
        int tick = Tasks.getTick();
        if (tick - lastFireworkAttemptTick < 10) return;
        lastFireworkAttemptTick = tick;
        ElytraExtra.INSTANCE.launchFirework(pitch, yaw);
    }

    @Override
    protected void handleFinishCheck() {
        checkFinish();
        if (mc.player != null) {
            last3Y[last3YIndex] = mc.player.getY();
            last3YIndex = (last3YIndex + 1) % last3Y.length;
        }
    }

    /** Logs out on arrival if the travel asks for it. */
    @Override
    public void onFinish() {
        super.onFinish();
        TravelInfo info = getInfo();
        if (info != null && info.isLog()) {
            TravelManager.INSTANCE.logI18NSub("Pitch40", "message.module.travelling-control.auto-log-when-arrive");
            MainTasks.scheduleDisconnect();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        startWork = false;
    }

    @Override
    public void onStop() {
        super.onStop();
        startWork = false;
    }
}
