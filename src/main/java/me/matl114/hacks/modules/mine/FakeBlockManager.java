package me.matl114.hacks.modules.mine;

import com.google.common.util.concurrent.Runnables;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import me.matl114.accessors.access.PendingUpdateManagerAccess;
import me.matl114.accessors.events.ClientPlayerInteractionManagerAccess;
import me.matl114.accessors.hacks.PlayerInteractionAccess;
import me.matl114.events.Event;
import me.matl114.events.Listener;
import me.matl114.events.impl.UseItem;
import me.matl114.events.impl.UseItemOnBlock;
import me.matl114.hacks.InteractionTasks;
import me.matl114.hacks.api.BaseModule;
import me.matl114.hacks.modules.interact.Interact;
import me.matl114.hacks.modules.inv.InvExtra;
import me.matl114.hacks.modules.move.LegacySnapRotManager;
import me.matl114.hacks.modules.move.PlayerStateManager;
import me.matl114.hacks.modules.task.DisablerManager;
import me.matl114.hacks.modules.task.ServerFeature;
import me.matl114.hacks.utils.NetworkUtils;
import me.matl114.hacks.utils.enums.FakeBlockMode;
import me.matl114.hacks.utils.enums.GhostHandMode;
import me.matl114.hacks.utils.enums.LegalInteractMode;
import me.matl114.hacks.utils.interact.GhostHandInteraction;
import me.matl114.hacks.utils.interact.InteractHandler;
import me.matl114.hacks.utils.interact.UseHandler;
import me.matl114.hacks.utils.interact.UseOnBlockHandler;
import me.matl114.hacks.utils.move.Rotation;
import me.matl114.hooks.ViaFabricPlusHooks;
import me.matl114.utils.InventoryUtils;
import me.matl114.utils.collections.IndexEntry;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.network.PendingUpdateManager;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractBlockC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.s2c.play.PlayerActionResponseS2CPacket;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.apache.commons.lang3.function.Consumers;
import org.apache.commons.lang3.mutable.MutableObject;

public class FakeBlockManager extends BaseModule {
    public static FakeBlockManager INSTANCE;

    public FakeBlockManager() {
        super("FakeBlockManager");
        INSTANCE = this;
    }

    @Override
    public void registerAll() {
        super.registerAll();
        registerListener(Listener.getPlayerRespawnPoint(), this::onWorldSwitch);
        registerListener(
                Listener.getPacketPostHandlePoint().getChannel(PlayerActionResponseS2CPacket.class), this::onBlockACK);
    }

    final Int2ObjectOpenHashMap<BlockPos> fakeMiningBlocks = new Int2ObjectOpenHashMap<>(4);
    final List<IndexEntry<BlockPos>> fakePlaceOrUseBlocks = new ArrayList<>(4);
    final Set<BlockPos> permanentFakeMiningBlocks = new HashSet<>();

    public void onWorldSwitch(Event<ClientPlayerEntity> event) {
        fakeMiningBlocks.clear();
    }

    public void addFakeCompensateState(BlockPos pos) {
        addFakeCompensateState(pos, false);
    }

    public void addFakeCompensateState(BlockPos pos, boolean force) {
        if (!force && fakeMiningBlocks.containsValue(pos)) {
            return;
        }
        boolean isInstantBreak = preBreak(pos);
        if (!isInstantBreak) {
            Direction direction = Direction.getFacing(mc.player.getEyePos().subtract(pos.toCenterPos()));
            int seq = NetworkUtils.generateNextSequence();
            mc.getNetworkHandler()
                    .sendPacket(new PlayerActionC2SPacket(
                            PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, pos, direction, seq));
            BlockPos pos2 = fakeMiningBlocks.put(seq, pos);
            if (pos2 != null) {
                permanentFakeMiningBlocks.add(pos2);
            }
        }
    }

    public void addCompensateState(BlockPos pos) {
        addCompensateState(pos, false);
    }

    public void addCompensateState(BlockPos pos, boolean force) {
        if (!force && fakeMiningBlocks.containsValue(pos)) {
            return;
        }
        boolean isInstantBreak = preBreak(pos);
        if (!isInstantBreak) {
            Direction direction = Direction.getFacing(mc.player.getEyePos().subtract(pos.toCenterPos()));
            mc.interactionManager.sendSequencedPacket(mc.world, (seq) -> {
                mc.world.setBlockState(pos, Blocks.AIR.getDefaultState(), 11);
                BlockPos pos2 = fakeMiningBlocks.put(seq, pos);
                if (pos2 != null) {
                    permanentFakeMiningBlocks.add(pos2);
                }
                return new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, pos, direction, seq);
            });
        }
    }

    private boolean preBreak(BlockPos pos) {
        Direction direction = Direction.getFacing(mc.player.getEyePos().subtract(pos.toCenterPos()));
        boolean isInstantBreak = false;
        if (DisablerManager.INSTANCE.needBreakStart.get()
                || Objects.equals(
                        PlayerInteractionAccess.of(mc.interactionManager).getCurrentMiningPos(),
                        new BlockPos(-1, -1, -1))) {
            BlockState state = mc.world.getBlockState(pos);
            if (!state.isAir()) {
                isInstantBreak = PlayerInteractionAccess.of(mc.interactionManager)
                        .sendStartBreakPacket(pos, direction, Optional.empty());
            }
        }
        return isInstantBreak;
    }

    public static final FakeBlockMode DEFAULT_FAKE_BLOCK_MODE = FakeBlockMode.INV_SWAP;

    private static LegalInteractMode defaultInteractMode() {
        return Interact.INSTANCE.blockMode.get();
    }

    private static boolean defaultAirPlace() {
        return Interact.INSTANCE.blockPlaceOption.get().airPlace();
    }

    public ActionResult placeCompensateState(
            BlockHitResult hitResult,
            Hand hand,
            IndexEntry<ItemStack> entry,
            GhostHandMode ghostHandMode,
            FakeBlockMode mode) {
        return placeNow(createCompensateStatePlacement(hand, entry, ghostHandMode, mode), hand, hitResult);
    }

    public GhostHandInteraction createCompensateStatePlacement(
            Hand hand, IndexEntry<ItemStack> entry, GhostHandMode handMode, FakeBlockMode mode) {
        return executeFakePlaceMode(hand, entry, handMode, mode, this::placeHandler);
    }

    public ActionResult placeFakeCompensateState(
            BlockHitResult hitResult,
            Hand hand,
            IndexEntry<ItemStack> entry,
            GhostHandMode ghostHandMode,
            FakeBlockMode mode) {
        return placeNow(createFakeCompensateStatePlacement(hand, entry, ghostHandMode, mode), hand, hitResult);
    }

    public GhostHandInteraction createFakeCompensateStatePlacement(
            Hand hand, IndexEntry<ItemStack> entry, GhostHandMode handMode, FakeBlockMode mode) {
        return executeFakePlaceMode(
                hand, entry, handMode, mode, sandwich -> placeHandler(sandwich.withoutSimulation()));
    }

    public ActionResult useCompensateState(
            Hand hand,
            Rotation rotation,
            IndexEntry<ItemStack> entry,
            GhostHandMode ghostHandMode,
            FakeBlockMode mode) {
        return useNow(createCompensateStateUse(hand, entry, ghostHandMode, mode), hand, rotation);
    }

    public GhostHandInteraction createCompensateStateUse(
            Hand hand, IndexEntry<ItemStack> entry, GhostHandMode handMode, FakeBlockMode mode) {
        return executeFakePlaceMode(hand, entry, handMode, mode, this::useHandler);
    }

    public ActionResult useFakeCompensateState(
            Hand hand,
            Rotation rotation,
            IndexEntry<ItemStack> entry,
            GhostHandMode ghostHandMode,
            FakeBlockMode mode) {
        return useNow(createFakeCompensateStateUse(hand, entry, ghostHandMode, mode), hand, rotation);
    }

    public GhostHandInteraction createFakeCompensateStateUse(
            Hand hand, IndexEntry<ItemStack> entry, GhostHandMode handMode, FakeBlockMode mode) {
        return executeFakePlaceMode(hand, entry, handMode, mode, sandwich -> useHandler(sandwich.withoutSimulation()));
    }

    private UseOnBlockHandler placeHandler(SendPacketSandwich sandwich) {
        return (hand, hitResult) -> placeInternal(sandwich, hitResult, hand);
    }

    private UseHandler useHandler(SendPacketSandwich sandwich) {
        return (hand, rotation) -> useInternal(sandwich, hand, rotation);
    }

    private static ActionResult placeNow(GhostHandInteraction interaction, Hand hand, BlockHitResult hitResult) {
        interaction.swap().run();
        ActionResult result = interaction.useOnBlockHandler().interact(hand, hitResult);
        interaction.restore().run();
        return result;
    }

    private static ActionResult useNow(GhostHandInteraction interaction, Hand hand, Rotation rotation) {
        interaction.swap().run();
        ActionResult result = interaction.useHandler().interact(hand, rotation);
        interaction.restore().run();
        return result;
    }

    /** 切换失败时不做任何事；能否切换由调用方提前检查。 */
    private static Runnable swapItemToHand(int index, boolean offhand, GhostHandMode mode) {
        return Objects.requireNonNullElse(
                InvExtra.INSTANCE.swapItemToHand(index, offhand, mode), Runnables.doNothing());
    }

    private GhostHandInteraction executeFakePlaceMode(
            Hand hand,
            IndexEntry<ItemStack> entry,
            GhostHandMode ghostHandMode,
            FakeBlockMode mode,
            Function<SendPacketSandwich, InteractHandler> handlerFactory) {
        boolean offhand = hand == Hand.OFF_HAND;
        // 切换后才有还原回调；没有切换过时还原不做任何事
        MutableObject<Runnable> callback = new MutableObject<>(Runnables.doNothing());
        Runnable swap = () -> callback.setValue(swapItemToHand(entry.index(), offhand, ghostHandMode));
        SendPacketSandwich sandwich =
                switch (mode) {
                    case INV_SWAP -> {
                        // 切换发生在发包之后，属于交互的一部分
                        swap = Runnables.doNothing();
                        boolean inHand = entry.index() == (offhand ? 40 : InventoryUtils.getSelectedSlot());
                        yield new SendPacketSandwich(false, Consumers.nop(), simulate -> {
                            if (inHand) simulate.run();
                            // force invclick，已经在手上时换到另一只手
                            Runnable swapBack =
                                    swapItemToHand(entry.index(), offhand != inHand, GhostHandMode.INV_CLICK);
                            if (!inHand) simulate.run();
                            callback.setValue(() -> {
                                DisablerManager.INSTANCE.flushACPlaceQueue();
                                swapBack.run();
                            });
                        });
                    }
                    case OFFHAND_SWAP -> new SendPacketSandwich(
                            true, simulate -> sendSwapOffhand(), simulate -> sendSwapOffhand());
                    case OVER_INTERACT -> new SendPacketSandwich(
                            true,
                            simulate -> sendOverInteract(offhand ? Hand.MAIN_HAND : Hand.OFF_HAND),
                            Consumers.nop());
                };
        return new GhostHandInteraction(
                swap, handlerFactory.apply(sandwich), () -> callback.getValue().run());
    }

    private void sendSwapOffhand() {
        mc.getNetworkHandler()
                .sendPacket(new PlayerActionC2SPacket(
                        PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
    }

    /** 用 {@code hand} 交互，直到达到服务端的交互包上限。 */
    private void sendOverInteract(Hand hand) {
        for (var i = PlayerStateManager.INSTANCE.getInteractPacketCount();
                i < ServerFeature.INSTANCE.interactPacketLimit.get();
                ++i) {
            InteractionTasks.interactItem(
                    hand, PlayerStateManager.INSTANCE.lastPitch, PlayerStateManager.INSTANCE.lastYaw);
        }
    }

    private ActionResult placeInternal(SendPacketSandwich handler, BlockHitResult hitResult, Hand hand) {
        if (handler.simple()) {
            return placeSimpleInternal(handler, hitResult, hand);
        } else {
            return placeCustomizedInternal(handler, hitResult, hand);
        }
    }

    private ActionResult placeSimpleInternal(SendPacketSandwich handler, BlockHitResult hitResult, Hand hand) {
        handler.simulationBeforePacket().accept(Runnables.doNothing());
        ActionResult result = InteractionTasks.interactBlock(hand, hitResult);
        handler.simulationAfterPacket().accept(Runnables.doNothing());
        return result;
    }

    private ActionResult placeCustomizedInternal(SendPacketSandwich handler, BlockHitResult hitResult, Hand hand) {
        MutableObject<ActionResult> result = new MutableObject<>(ActionResult.PASS);
        ItemStack currentStack = mc.player.getStackInHand(hand);
        Event<UseItemOnBlock> blockHitResultEvent = new Event<>(
                new UseItemOnBlock(hitResult, ActionResult.SUCCESS, Optional.empty(), hand, currentStack), true, false);
        Listener.getPrePlayerUseItemAtBlock().handleValue(blockHitResultEvent);
        if (blockHitResultEvent.isCancelled()) {
            return blockHitResultEvent.context.actionResult();
        } else {
            hitResult = blockHitResultEvent.context.hitResult();
        }
        BlockHitResult finalHitResult = hitResult;

        int pendingSequence;
        MutableObject<ItemStack> stackCopy =
                new MutableObject<>(mc.player.getStackInHand(hand).copy());
        try (PendingUpdateManager pendingUpdateManager =
                mc.world.getPendingUpdateManager().incrementSequence()) {
            pendingSequence = pendingUpdateManager.getSequence();
            Runnable simulate = () -> {
                stackCopy.setValue(mc.player.getStackInHand(hand).copy());
                ActionResult result2 = ClientPlayerInteractionManagerAccess.of(mc.interactionManager)
                        .simulateInteractBlock(hand, finalHitResult);
                result.setValue(result2);
            };
            handler.simulationBeforePacket().accept(simulate);
            PlayerInteractionAccess.of(mc.interactionManager).syncSelectedHotbar(InventoryUtils.getSelectedSlot());
            mc.getNetworkHandler().sendPacket(new PlayerInteractBlockC2SPacket(hand, finalHitResult, pendingSequence));
            handler.simulationAfterPacket().accept(simulate);
        }
        Event<UseItemOnBlock> eventResult = new Event<>(
                new UseItemOnBlock(finalHitResult, result.getValue(), Optional.empty(), hand, stackCopy.getValue()),
                false,
                false);
        Listener.getPostPlayerUseItemOnBlock().handleValue(eventResult);
        result.setValue(eventResult.context.actionResult());
        for (var re : PendingUpdateManagerAccess.of(mc.world.getPendingUpdateManager())
                .getPendingBlockStates(pendingSequence)
                .keySet()) {
            fakePlaceOrUseBlocks.add(new IndexEntry<>(pendingSequence, re));
        }
        return result.getValue();
    }

    private ActionResult useInternal(SendPacketSandwich handler, Hand hand, Rotation rotation) {
        if (handler.simple()) {
            return useSimpleInternal(handler, hand, rotation);
        } else {
            return useCustomizedInternal(handler, hand, rotation);
        }
    }

    private ActionResult useSimpleInternal(SendPacketSandwich handler, Hand hand, Rotation rotation) {
        handler.simulationBeforePacket().accept(Runnables.doNothing());
        ActionResult result = InteractionTasks.interactItem(hand, rotation);
        handler.simulationAfterPacket().accept(Runnables.doNothing());
        return result;
    }

    private ActionResult useCustomizedInternal(SendPacketSandwich handler, Hand hand, Rotation rotation) {
        // 与 InteractionTasks.interactItem(Hand, Rotation) 一致：空的角度沿用服务端当前的角度
        float pitch = rotation.getPitch(PlayerStateManager.INSTANCE.lastServerSidePitch);
        float yaw = rotation.getYaw(PlayerStateManager.INSTANCE.lastServerSideYaw);
        MutableObject<ActionResult> result = new MutableObject<>(ActionResult.PASS);
        ItemStack currentStack = mc.player.getStackInHand(hand);
        Event<UseItem> blockHitResultEvent =
                new Event<>(new UseItem(ActionResult.SUCCESS, hand, currentStack), true, false);
        Listener.getPrePlayerUseItem().handleValue(blockHitResultEvent);
        if (blockHitResultEvent.isCancelled()) {
            return blockHitResultEvent.context.actionResult();
        }

        int pendingSequence;
        MutableObject<ItemStack> stackCopy =
                new MutableObject<>(mc.player.getStackInHand(hand).copy());
        try (PendingUpdateManager pendingUpdateManager =
                mc.world.getPendingUpdateManager().incrementSequence()) {
            pendingSequence = pendingUpdateManager.getSequence();

            Runnable simulate = () -> {
                stackCopy.setValue(mc.player.getStackInHand(hand).copy());
                ActionResult result2 = ClientPlayerInteractionManagerAccess.of(mc.interactionManager)
                        .simulateInteractItem(hand);
                result.setValue(result2);
            };
            handler.simulationBeforePacket().accept(simulate);
            PlayerInteractionAccess.of(mc.interactionManager).syncSelectedHotbar(InventoryUtils.getSelectedSlot());
            if (ViaFabricPlusHooks.isSupportDupRot()) {
                LegacySnapRotManager.INSTANCE.snapAt(pitch, yaw, true);
            }
            mc.getNetworkHandler().sendPacket(new PlayerInteractItemC2SPacket(hand, pendingSequence, yaw, pitch));
            handler.simulationAfterPacket().accept(simulate);
        }
        Event<UseItem> eventResult =
                new Event<>(new UseItem(result.getValue(), hand, stackCopy.getValue()), false, false);
        Listener.getPostPlayerUseItem().handleValue(eventResult);
        result.setValue(eventResult.context.actionResult());
        for (var re : PendingUpdateManagerAccess.of(mc.world.getPendingUpdateManager())
                .getPendingBlockStates(pendingSequence)
                .keySet()) {
            fakePlaceOrUseBlocks.add(new IndexEntry<>(pendingSequence, re));
        }
        return result.getValue();
    }

    public boolean isCurrentlyFakeState(BlockPos pos) {
        return fakeMiningBlocks.containsValue(pos);
    }

    public void addPermanentFakeCompensateState(BlockPos pos) {
        // todo
        // howto: send two packet with same sequence, the first one will be permanent fake state
    }
    // 交互不能产生假方块， see ACK
    // 交互可以产生假方块? 但是不能产生BlockUpdate

    public void onBlockACK(Event<PlayerActionResponseS2CPacket> event) {
        if (!fakeMiningBlocks.isEmpty()) {
            int prediction = event.context.sequence();
            for (Iterator<Int2ObjectMap.Entry<BlockPos>> it =
                            fakeMiningBlocks.int2ObjectEntrySet().iterator();
                    it.hasNext(); ) {
                var iter = it.next();
                if (iter.getIntKey() <= prediction) {
                    it.remove();
                }
            }
        }
        // if (!fakePlacingBlocks.isEmpty()) {}
    }

    /**
     * 交互包前后要执行的操作，参数为客户端模拟交互。{@code simple} 为 true 时使用原版交互（自带模拟），传入的模拟为空。
     */
    private record SendPacketSandwich(
            boolean simple, Consumer<Runnable> simulationBeforePacket, Consumer<Runnable> simulationAfterPacket) {
        SendPacketSandwich withoutSimulation() {
            return new SendPacketSandwich(
                    simple,
                    simulate -> simulationBeforePacket.accept(Runnables.doNothing()),
                    simulate -> simulationAfterPacket.accept(Runnables.doNothing()));
        }
    }
}
