package me.matl114.hacks.utils.survival.replenish;

import static me.matl114.hacks.utils.survival.ReplenishManager.goalNear;
import static me.matl114.hacks.utils.survival.ReplenishManager.mc;
import static me.matl114.hacks.utils.survival.ReplenishManager.withinReach;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import me.matl114.accessors.hacks.PlayerInteractionAccess;
import me.matl114.hacks.modules.interact.SequencedActionManager;
import me.matl114.hacks.modules.mine.MineExtra;
import me.matl114.hacks.modules.mine.QueueMine;
import me.matl114.hacks.utils.WorldUtils;
import me.matl114.hacks.utils.enums.GhostHandMode;
import me.matl114.hacks.utils.enums.LegalMiningMode;
import me.matl114.hacks.utils.survival.ReplenishManager;
import net.minecraft.block.BlockState;
import net.minecraft.entity.EntityType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;

/**
 * Mines positions one by one with {@code MineExtra.tickUpdateMiningProgress} and MineExtra's default ghost hand once
 * within reach and QueueMine's queue is empty (so the two never fight over the current mining position). The mining is
 * restarted when a block is still there {@value #RETRY_TICKS} ticks after its expected break time with the held tool.
 * Subclasses may change the tool per position with {@link #prepareMining} and {@link #onPositionDone} (e.g.
 * {@link MineEnderBlockTask}). On the first tick the positions and their block states are read once (air is
 * skipped). A position is done when its state is no longer the one read at the start and SequencedActionManager has no
 * pending break on it (by then the drop entity exists). With {@code pickItem}, the item entities within 1.0 of a
 * finished position are captured right then and picked up by a {@link PickEntityTask} while the next position is
 * mined.
 */
public class MineBlockTask implements Task {
    private static final int RETRY_TICKS = 200;
    private static final int MAX_EXPECTED_TICKS = 6000;
    private static final double DROP_CAPTURE_RADIUS = 1.0D;

    private final Supplier<Collection<BlockPos>> positionSupplier;
    private final boolean pickItem;
    private final PickEntityTask pickTask = new PickEntityTask(List.of());
    private List<BlockPos> positions;
    private Map<BlockPos, BlockState> startStates;
    private int index;
    private int ticks;

    public MineBlockTask(Supplier<Collection<BlockPos>> positions) {
        this(positions, false);
    }

    public MineBlockTask(Supplier<Collection<BlockPos>> positions, boolean pickItem) {
        this.positionSupplier = Objects.requireNonNull(positions, "positions");
        this.pickItem = pickItem;
    }

    @Override
    public boolean onTick(ReplenishManager manager) {
        if (positions == null) {
            positions = new ArrayList<>();
            startStates = new HashMap<>();
            for (BlockPos pos : positionSupplier.get()) {
                if (pos == null) continue;
                BlockPos immutable = pos.toImmutable();
                BlockState state = mc.world.getBlockState(immutable);
                if (!state.isAir() && startStates.putIfAbsent(immutable, state) == null) {
                    positions.add(immutable);
                }
            }
        }
        while (index < positions.size() && isMined(positions.get(index))) {
            BlockPos done = positions.get(index++);
            onPositionDone(done);
            ticks = 0;
            if (pickItem) {
                pickTask.add(mc.world.getEntitiesByType(
                        EntityType.ITEM, new Box(done).expand(DROP_CAPTURE_RADIUS), entity -> !entity.isRemoved()));
            }
        }
        boolean picking = pickItem && !pickTask.onTick(manager);
        if (index < positions.size()) {
            mineAt(manager, positions.get(index), picking);
            return false;
        }
        return !picking;
    }

    protected void mineAt(ReplenishManager manager, BlockPos pos, boolean picking) {
        if (!withinReach(pos)) {
            if (!picking) manager.submitGoal(goalNear(pos));
            return;
        }
        // broken locally, waiting for the server to confirm: nothing to mine
        if (!mc.world.getBlockState(pos).equals(startStates.get(pos))) return;
        if (!QueueMine.INSTANCE.isEmpty()) return;
        LegalMiningMode mode =
                QueueMine.INSTANCE == null ? LegalMiningMode.NONE : QueueMine.INSTANCE.legalMiningMode.get();
        if (!MineExtra.INSTANCE.handleMineMode(pos, mode)) return;
        Optional<GhostHandMode> ghostHand = prepareMining(pos);
        if (ghostHand == null) return;
        if (++ticks >= retryTicks(pos)) {
            ticks = 0;
            PlayerInteractionAccess.of(mc.interactionManager).resetCurrentMiningPos();
        }
        MineExtra.INSTANCE.tickUpdateMiningProgress(pos, true, ghostHand);
    }

    /** Ticks before restarting: the expected break time with the held tool plus {@value #RETRY_TICKS}. */
    private static int retryTicks(BlockPos pos) {
        float delta = WorldUtils.calcBlockBreakingDelta(mc.world.getBlockState(pos), mc.world, pos);
        int expected = delta > 0.0F ? (int) Math.min(Math.ceil(1.0F / delta), MAX_EXPECTED_TICKS) : MAX_EXPECTED_TICKS;
        return RETRY_TICKS + expected;
    }

    /**
     * Called right before mining {@code pos} this tick; returns the ghost hand to mine with, or {@code null} to skip
     * this tick.
     */
    @Nullable
    protected Optional<GhostHandMode> prepareMining(BlockPos pos) {
        return MineExtra.INSTANCE.getDefaultGhostHand();
    }

    protected void onPositionDone(BlockPos pos) {}

    protected BlockState getStartState(BlockPos pos) {
        return startStates.get(pos);
    }

    private boolean isMined(BlockPos pos) {
        return !mc.world.getBlockState(pos).equals(startStates.get(pos))
                && !SequencedActionManager.INSTANCE.isWaitingBlockBreakResponse(pos);
    }

    @Override
    public void onCancel(ReplenishManager manager) {
        pickTask.onCancel(manager);
    }
}
