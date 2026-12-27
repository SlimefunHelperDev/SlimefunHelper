package me.matl114.hacks.modules.interact;

import java.util.*;
import java.util.List;
import me.matl114.events.Listener;
import me.matl114.hacks.InteractionTasks;
import me.matl114.hacks.api.BaseModule;
import me.matl114.hacks.api.ModulePath;
import me.matl114.hacks.modules.inv.InvExtra;
import me.matl114.hacks.modules.move.PlayerStateManager;
import me.matl114.hacks.modules.task.DisablerManager;
import me.matl114.hacks.utils.InteractUtils;
import me.matl114.hacks.utils.config.AnimationOption;
import me.matl114.hacks.utils.config.PlaceOption;
import me.matl114.hacks.utils.enums.GhostHandMode;
import me.matl114.hacks.utils.enums.LegalInteractMode;
import me.matl114.managers.Configs;
import me.matl114.managers.config.EnumRef;
import me.matl114.managers.config.FlagRef;
import me.matl114.managers.config.IntRef;
import me.matl114.managers.config.KeyBindRef;
import me.matl114.managers.config.NBTRef;
import me.matl114.managers.input.MultiKeyBind;
import me.matl114.utils.CollisionUtil;
import me.matl114.utils.InventoryUtils;
import me.matl114.utils.collections.FlagEntry;
import me.matl114.utils.collections.IndexEntry;
import net.minecraft.block.BlockState;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.EmptyBlockView;

public class Scaffold extends BaseModule {
    public Scaffold() {
        super("Scaffold");
        bindFlag(enable);
    }

    private static final Direction[] PATH_DIRECTIONS = {
        Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST
    };

    final ModulePath scaffold = makePath(Configs.INTERACT_CONFIG, "interact-scaffold");

    public final FlagRef enable = flagBuilder(scaffold.addEnable()).build();

    public final KeyBindRef keyBind = moduleEntry(scaffold.addHotkey(), new MultiKeyBind(), scaffold.addEnable())
            .build();

    public final EnumRef<LegalInteractMode> legalMode = builder(
                    scaffold.add("legal-targeting"), LegalInteractMode.class)
            .defaultValue(LegalInteractMode.LEGACY_SLIENT_ROT)
            .build();

    public final NBTRef<PlaceOption> placeOption = builder(scaffold.add("air-place"), PlaceOption.class)
            .defaultValue(new PlaceOption(false, false))
            .build();

    public final IntRef delay = intBuilder(scaffold.add("delay"))
            .defaultValue(1)
            .validator(Configs.INT_POSITIVE)
            .build();

    public final IntRef mul = intBuilder(scaffold.add("mul"))
            .defaultValue(1)
            .validator(Configs.INT_POSITIVE)
            .build();

    public final FlagRef offhand = flagBuilder(scaffold.add("offhand-enable")).build();

    public final FlagRef keepY = flagBuilder(scaffold.add("keep-y")).build();

    public final IntRef expandYDepth = builder(scaffold.add("expand-interact-y-depth"), IntRef.TYPE)
            .defaultValue(0)
            .validator(Configs.intRange(0, 3))
            .build();

    public final IntRef expandInteractRange = builder(scaffold.add("expand-interact-range"), IntRef.TYPE)
            .defaultValue(1)
            .validator(Configs.intRange(0, 4))
            .build();

    public final EnumRef<GhostHandMode> ghostHand = builder(scaffold.add("ghost-hand-mode"), GhostHandMode.class)
            .defaultValue(GhostHandMode.INV_SWAP)
            .build();

    public final NBTRef<AnimationOption> swingHand = builder(scaffold.add("swing-hand"), AnimationOption.class)
            .defaultValue(AnimationOption.place(true))
            .build();

    @Override
    public void registerAll() {
        super.registerAll();
        registerListener(Listener.getPreHandleInputEvents(), this::onPreInput);
    }

    private int delayTick;
    private int lastOnGroundY;

    static boolean placeBlock(
            int hand,
            BlockHitResult result,
            LegalInteractMode mode,
            GhostHandMode ghostHand,
            boolean offhand,
            boolean swingHand) {
        boolean offhandOk = offhand || hand == 40;
        if (!InteractionTasks.canHandleInteract(mode, result)) {
            return false;
        }
        Runnable callback = InvExtra.INSTANCE.swapItemToHand(hand, offhandOk, ghostHand);
        if (callback == null) {
            return false;
        }
        try {
            return InteractionTasks.handlePlaceMode(mode, result, offhandOk ? Hand.OFF_HAND : Hand.MAIN_HAND, swingHand)
                    .isFinished();
        } finally {
            InteractionTasks.finishInteractGhostHand(mode, callback);
        }
    }

    private static Set<Item> availableItemBlocks;

    static int supplyBlock(GhostHandMode ghostHand, boolean offhand) {
        if (availableItemBlocks == null) {
            availableItemBlocks = new HashSet<>();
            for (var item : Registries.ITEM) {
                if (item instanceof BlockItem blockItem
                        && !blockItem.getBlock().getDefaultState().isAir()
                        && blockItem
                                .getBlock()
                                .getDefaultState()
                                .isFullCube(EmptyBlockView.INSTANCE, BlockPos.ORIGIN)) {
                    availableItemBlocks.add(blockItem);
                }
            }
        }
        IndexEntry<ItemStack> stackEntry = InventoryUtils.findPlayerItem(
                item -> availableItemBlocks.contains(item.getItem()),
                ghostHand.getSearchSize(offhand),
                false,
                false,
                true,
                true);
        return stackEntry == null ? -1 : stackEntry.index();
    }

    public void onPreInput() {
        if (checkNull()) {
            return;
        }
        if (mc.player.isOnGround()) {
            lastOnGroundY = mc.player.getBlockY();
        }
        if (!enable.get() || !checkInteract()) {
            delayTick = 0;
            return;
        }
        if (++delayTick >= delay.get()) {
            if (tickPlace()) {
                delayTick = 0;
            }
            return;
        }
    }

    /** The position under the feet that needs a block, or {@code null} when the player is supported or it is taken. */
    static BlockPos findTarget(boolean keepY, int lastOnGroundY) {
        return findTarget(keepY, lastOnGroundY, false);
    }

    /**
     * When the feet are in the upper half of a block, there is no target unless {@code allowUpperHalf} is set: then it is
     * the position below the feet.
     */
    static BlockPos findTarget(boolean keepY, int lastOnGroundY, boolean allowUpperHalf) {
        Vec3d playerPos = mc.player.getPos();
        Box boundingBox = mc.player.getBoundingBox();
        Box checkBox = new Box(
                playerPos.x - 0.0001,
                boundingBox.minY - 0.5,
                playerPos.z - 0.0001,
                playerPos.x + 0.0001,
                boundingBox.maxY,
                playerPos.z + 0.0001);
        if (CollisionUtil.isBoxCollided(mc.world, mc.player, checkBox)) {
            return null;
        }
        BlockPos current = BlockPos.ofFloored(playerPos);
        BlockPos target = BlockPos.ofFloored(playerPos.subtract(0, 0.5F, 0));
        if (keepY && target.getY() == lastOnGroundY) {
            target = target.withY(lastOnGroundY - 1);
        }
        if (Objects.equals(current, target)) {
            if (!allowUpperHalf) {
                return null;
            }
            target = current.down();
        }
        BlockState targetState = mc.world.getBlockState(target);
        if (!targetState.isReplaceable()
                || (!targetState.isAir()
                        && !targetState.getCollisionShape(mc.world, target).isEmpty())) {
            return null;
        }
        return target;
    }

    private boolean tickPlace() {
        int hand = supplyBlock(ghostHand.get(), offhand.get());
        if (hand < 0) {
            return false;
        }
        BlockPos target = findTarget(keepY.get(), lastOnGroundY);
        if (target == null) {
            return false;
        }
        Vec3d playerPos = mc.player.getPos();
        List<BlockPos> path =
                findPlacementPath(playerPos, target, placeOption.get(), expandInteractRange.get(), expandYDepth.get());
        if (path == null || path.isEmpty()) {
            return false;
        }
        int cnt = DisablerManager.INSTANCE.isMultiRotPlaceCheckDisabled(
                        legalMode.get().canMultiRotPlace())
                ? mul.get()
                : 1;
        cnt = Math.min(cnt, path.size());
        int ccc = 0;
        for (var i = 0; i < cnt; ++i) {
            if (!PlayerStateManager.INSTANCE.canSendInteractPacket()) {
                break;
            }
            BlockPos next = path.get(i);
            FlagEntry<BlockHitResult> hitResult = getPlacementResult(playerPos, next, placeOption.get());
            if (!InteractUtils.canInteractAndPlace(mc.player, hitResult)) {
                return false;
            }
            BlockHitResult hit = hitResult.val();
            if (hit != null) {
                boolean completed = placeBlock(
                        hand,
                        hit,
                        legalMode.get(),
                        ghostHand.get(),
                        offhand.get(),
                        swingHand.get().swingHand());
                ccc++;
                if (!completed) break;
            }
        }
        return ccc > 0;
    }

    /**
     * Breadth-first search from {@code target} for the nearest position that can be placed now. The path starts at that
     * position and ends at {@code target}, so its size is the number of placements needed.
     */
    static List<BlockPos> findPlacementPath(
            Vec3d playerPos, BlockPos target, PlaceOption placeOption, int expandRange, int expandYDepth) {
        Queue<BlockPos> queue = new ArrayDeque<>();
        Map<BlockPos, BlockPos> previous = new HashMap<>();
        Set<BlockPos> visited = new HashSet<>();
        BlockPos start = target.toImmutable();
        queue.add(start);
        visited.add(start);
        // air place needs no supporting block: only the target itself is tried
        boolean expandSearch = !placeOption.airPlace();
        boolean positionPlaceCheck = !placeOption.positionPlace();
        while (!queue.isEmpty()) {
            BlockPos current = queue.remove();
            FlagEntry<BlockHitResult> hitResult = getPlacementResult(playerPos, current, placeOption);
            if (InteractUtils.canInteractAndPlace(mc.player, hitResult)) {
                List<BlockPos> path = new ArrayList<>();
                for (BlockPos step = current; step != null; step = previous.get(step)) {
                    path.add(step.toImmutable());
                }
                return path;
            }
            if (!expandSearch) {
                return null;
            }

            for (Direction direction : PATH_DIRECTIONS) {
                BlockPos next = current.offset(direction);
                if (!isWithinSearchBounds(next, start, expandRange, expandYDepth)
                        || visited.contains(next)
                        || !isPlaceableTarget(next)) {
                    continue;
                }
                if (positionPlaceCheck) {
                    // we tend to interact nextBlock with face direction.opposite
                    Direction interactDirection = direction.getOpposite();
                    if (!InteractionTasks.checkInHead(next, mc.player.getPos())
                            && !InteractionTasks.checkPositionPlace(next, interactDirection, mc.player.getPos())) {
                        continue;
                    }
                }
                visited.add(next);
                previous.put(next, current);
                queue.add(next);
            }
        }
        return null;
    }

    static FlagEntry<BlockHitResult> getPlacementResult(Vec3d playerPos, BlockPos target, PlaceOption placeOption) {
        if (!isPlaceableTarget(target)) {
            return null;
        }
        return InteractionTasks.getPlaceSupportingResult(playerPos, target, mc.player.getFacing(), placeOption);
    }

    private static boolean isPlaceableTarget(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        return (state.isAir() || state.isLiquid() || state.isReplaceable())
                && InteractUtils.canCubePlace(mc.player, pos);
    }

    private static boolean isWithinSearchBounds(BlockPos pos, BlockPos target, int expandRange, int expandYDepth) {
        int offsetX = pos.getX() - target.getX();
        int offsetY = pos.getY() - target.getY();
        int offsetZ = pos.getZ() - target.getZ();
        int range = expandRange + 1;
        return Math.abs(offsetX) + Math.abs(offsetZ) <= range && offsetY <= 0 && offsetY >= -expandYDepth;
    }
}
