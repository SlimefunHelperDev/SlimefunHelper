package me.matl114.hacks.utils.survival;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import me.matl114.accessors.interfaces.TileInventory;
import me.matl114.hacks.InteractionTasks;
import me.matl114.hacks.InvTasks;
import me.matl114.hacks.modules.interact.Interact;
import me.matl114.hacks.modules.interact.SequencedActionManager;
import me.matl114.hacks.modules.inv.KitReplenish;
import me.matl114.hacks.modules.mine.QueueMine;
import me.matl114.hacks.utils.move.AdjustmentSchedular;
import me.matl114.hacks.utils.move.PathingSchedular;
import me.matl114.hacks.utils.move.goal.GoalBlockPos;
import me.matl114.hacks.utils.move.goal.IPathGoal;
import me.matl114.hooks.BaritoneHooks;
import me.matl114.utils.InventoryUtils;
import me.matl114.utils.algorithms.StateMachine;
import net.minecraft.block.Blocks;
import net.minecraft.block.ShulkerBoxBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ContainerComponent;
import net.minecraft.component.type.FireworksComponent;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.world.World;

public class ElytraReplenishManager {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    private static final int INVENTORY_SIZE = 36;
    private static final int STACK_SIZE = 64;
    private static final int SUBMIT_DELAY_TICKS = 5;
    private static final int SAFE_DURABILITY = 20;
    private static final Predicate<ItemStack> ELYTRA_NEEDS_MENDING = stack -> stack.isOf(Items.ELYTRA)
            && stack.isDamageable()
            && stack.getMaxDamage() - stack.getDamage() < stack.getMaxDamage() * 0.8D;
    public static final int DEFAULT_TOTEM_THRESHOLD = 2;
    private static final double START_RANGE = 16.0D;
    private static final double RETURN_RANGE = 4.0D;
    private static final double BOX_PICKUP_RADIUS = 8.0D;
    private static final double FINAL_PICKUP_RADIUS = 6.0D;
    private static final int CLEANUP_TIMEOUT_TICKS = 200;
    private static final int FINAL_TIMEOUT_TICKS = 300;
    private static final int MINE_RETRY_TICKS = 200;
    private static final int CLEANUP_SETTLE_TICKS = 20;
    // Drops are picked up only by the AdjustmentSchedular, never by Baritone. Its box must cover every drop the
    // cleanup looks for: up to FINAL_PICKUP_RADIUS around the start or ender chest, with the player within
    // RETURN_RANGE of the start.
    private static final double DROP_ADJUST_RANGE = 12.0D;

    private enum Stage {
        WAIT_LANDING,
        SUPPLY_XP,
        MENDING,
        SUPPLY_ELYTRA,
        SUPPLY_TOTEM,
        SUPPLY_FIREWORKS,
        CLEANUP_BOXES,
        STORE_BOXES,
        FINAL_CLEANUP,
        COMPLETE;

        private static final Stage[] VALUES = values();

        boolean isCleanup() {
            return this == CLEANUP_BOXES || this == STORE_BOXES || this == FINAL_CLEANUP;
        }
    }

    private Task task;

    private final PathingSchedular pathingSchedular = new PathingSchedular().mine(true);
    private final AdjustmentSchedular adjustmentSchedular = new AdjustmentSchedular();
    private final MendingManager mendingManager = new MendingManager();

    {
        pathingSchedular.active(() -> task != null && task.stage().isCleanup()).processGoal(this::cleanupGoal);
        adjustmentSchedular.adjustRange(DROP_ADJUST_RANGE).center(() -> {
            UUID drop = task == null ? null : task.scope.dropTarget;
            if (drop == null || mc.world == null) {
                return null;
            }
            return mc.world.getEntity(drop) instanceof ItemEntity item ? item.getPos() : null;
        });
    }

    /** Starts a replenish task using the supplied landing condition. */
    public CompletableFuture<Void> start(BooleanSupplier landed) {
        return start(landed, DEFAULT_TOTEM_THRESHOLD);
    }

    /** Starts a replenish task using the supplied landing condition and totem threshold. */
    public CompletableFuture<Void> start(BooleanSupplier landed, int totemThreshold) {
        if (task != null) {
            task.abort(new CancellationException("replaced by a new replenish task"));
        }
        task = new Task(landed, totemThreshold);
        return task.future;
    }

    /** Starts a replenish task that waits until the player is grounded. */
    public CompletableFuture<Void> start() {
        return start(() -> true, DEFAULT_TOTEM_THRESHOLD);
    }

    /** Advances the active task and its cleanup schedulers. */
    public void tick() {
        if (mc.player == null || mc.world == null || task == null) {
            return;
        }
        Task current = task;
        current.tick();
        if (task == current && !current.suspended && current.stage().isCleanup()) {
            pathingSchedular.tickPathing(mc.player);
            adjustmentSchedular.tickAdjustment(mc.player);
        }
    }

    /** Returns whether a replenish task is active. */
    public boolean isReplenishing() {
        return task != null;
    }

    /** Returns the active task future, or null while idle. */
    @Nullable
    public CompletableFuture<Void> getFuture() {
        return task == null ? null : task.future;
    }

    /** Cancels the active task with the supplied reason. */
    public void cancel(Throwable reason) {
        if (task != null) {
            task.abort(reason);
        }
    }

    /** Fields that live only while one stage is active; a fresh scope is installed on every stage entry. */
    private static final class StageScope {
        int ticks;
        CompletableFuture<?> pendingOp;
        int settleTicks;
        BlockPos containerTarget;
        UUID dropTarget;
        int beforeFireworks;
        boolean mineSubmitted;
    }

    /**
     * One replenish task: owns its state machine and every field of the task. Async callbacks hold a reference to
     * the task and its current {@link StageScope}; once either is replaced the callback is stale and dropped.
     */
    private final class Task {
        final CompletableFuture<Void> future = new CompletableFuture<>();
        final BooleanSupplier landed;
        final int totemThreshold;
        final int totemsToSupply;
        final StateMachine machine;
        final Set<BlockPos> stageBoxes = new HashSet<>();
        final Set<BlockPos> minedBoxes = new HashSet<>();
        final Set<BlockPos> deployedEnderChests = new HashSet<>();
        BlockPos startPos;
        RegistryKey<World> startDimension;
        BlockPos enderChestPos;
        boolean failed;
        int fireworkDuration = 3;
        boolean navigating;
        boolean suspended;
        StageScope scope = new StageScope();
        /** Transition requested by an async callback; applied before the next step (setState throws mid-step). */
        Stage queuedStage;

        Task(BooleanSupplier landed, int totemThreshold) {
            this.landed = landed;
            this.totemThreshold = totemThreshold;
            this.totemsToSupply = Math.max(0, totemThreshold - countTotemsInInventory());
            StateMachine.StateAction[] actions = new StateMachine.StateAction[Stage.VALUES.length];
            for (Stage stage : Stage.VALUES) {
                actions[stage.ordinal()] = machine -> act(stage, machine).ordinal();
            }
            machine = new StateMachine(Stage.WAIT_LANDING.ordinal(), this::gate, actions);
            for (Stage stage : Stage.VALUES) {
                machine.registerListener(stage.ordinal(), entering -> onStageChange(stage, entering));
            }
        }

        Stage stage() {
            return Stage.VALUES[machine.getState()];
        }

        void tick() {
            if (queuedStage != null) {
                Stage next = queuedStage;
                queuedStage = null;
                machine.setState(next.ordinal());
            }
            machine.step();
        }

        private void onStageChange(Stage stage, boolean entering) {
            if (entering) {
                scope = new StageScope();
            } else if (stage.isCleanup()) {
                pathingSchedular.disable();
            }
        }

        private boolean isCurrent(StageScope captured, CompletableFuture<?> operation) {
            return task == this && scope == captured && captured.pendingOp == operation;
        }

        /** Range gate run before the stage action; ends the step early while suspended, returning or waiting. */
        private int gate(StateMachine machine, int state) {
            suspended = false;
            Stage stage = Stage.VALUES[state];
            if (stage == Stage.WAIT_LANDING || stage == Stage.COMPLETE) {
                return state;
            }

            double distanceSquared = mc.player.getPos().squaredDistanceTo(startPos.toCenterPos());
            if (!mc.world.getRegistryKey().equals(startDimension) || distanceSquared > START_RANGE * START_RANGE) {
                suspended = true;
                if (mendingManager.isRunning()) {
                    scope.pendingOp = null;
                    mendingManager.cancel();
                }
                stopNavigation();
                pathingSchedular.disable();
                machine.markForEndState();
                return state;
            }

            boolean outsideReturnRange = distanceSquared > RETURN_RANGE * RETURN_RANGE;
            if (outsideReturnRange && scope.pendingOp == null && !stage.isCleanup()) {
                startNavigation();
                machine.markForEndState();
                return state;
            }
            if (!outsideReturnRange || stage.isCleanup()) {
                stopNavigation();
            }

            scope.ticks++;
            if (stage == Stage.MENDING && mendingManager.isRunning()) {
                mendingManager.tick();
            }
            if (scope.pendingOp != null) {
                machine.markForEndState();
            }
            return state;
        }

        private Stage act(Stage stage, StateMachine machine) {
            return switch (stage) {
                case WAIT_LANDING -> waitLanding(machine);
                case SUPPLY_XP -> supplyExperienceBottles(machine);
                case MENDING -> startMending(machine);
                case SUPPLY_ELYTRA -> supplyElytra(machine);
                case SUPPLY_TOTEM -> supplyTotems(machine);
                case SUPPLY_FIREWORKS -> supplyFireworks(machine);
                case CLEANUP_BOXES -> tickCleanupBoxes(machine);
                case STORE_BOXES -> storeBoxes(machine);
                case FINAL_CLEANUP -> tickFinalCleanup(machine);
                case COMPLETE -> {
                    finish();
                    yield stay(machine);
                }
            };
        }

        private Stage stay(StateMachine machine) {
            machine.markForEndState();
            return stage();
        }

        private Stage waitLanding(StateMachine machine) {
            if (landed.getAsBoolean() && !mc.player.isFallFlying() && mc.player.isOnGround()) {
                startPos = mc.player.getBlockPos().toImmutable();
                startDimension = mc.world.getRegistryKey();
                return Stage.SUPPLY_XP;
            }
            return stay(machine);
        }

        private Stage supplyExperienceBottles(StateMachine machine) {
            if (!readyToSubmit()) return stay(machine);
            int xp = MendingManager.calculateXPCount(ELYTRA_NEEDS_MENDING);
            if (xp == 0) {
                ItemStack chest = mc.player.getEquippedStack(EquipmentSlot.CHEST);
                return !isSafeElytra(chest) && !hasSafeElytraInInventory() ? Stage.SUPPLY_ELYTRA : Stage.SUPPLY_TOTEM;
            }

            int needed = MendingManager.requiredBottlesForSupply(ELYTRA_NEEDS_MENDING)
                    - InventoryUtils.computePlayerInventory(Items.EXPERIENCE_BOTTLE);
            if (needed <= 0) {
                return Stage.MENDING;
            }
            Inventory request = createExperienceRequest(needed);
            if (!hasRequestItems(request)) {
                return Stage.MENDING;
            }
            submitSupply(request, "elytra-replenish-xp", () -> Stage.MENDING);
            return stay(machine);
        }

        private Stage startMending(StateMachine machine) {
            CompletableFuture<MendingManager.Result> operation = mendingManager.start(ELYTRA_NEEDS_MENDING);
            StageScope captured = scope;
            captured.pendingOp = operation;
            operation.whenComplete((result, error) -> mc.execute(() -> {
                if (!isCurrent(captured, operation)) {
                    return;
                }
                captured.pendingOp = null;
                // A partly repaired spare elytra is not a failure: bottle supply is an estimate.
                // Only a missing safe elytra after repair counts, via SUPPLY_ELYTRA below.
                if (error != null || result == null) {
                    failed = true;
                }
                queuedStage =
                        isSafeElytra(mc.player.getEquippedStack(EquipmentSlot.CHEST)) || hasSafeElytraInInventory()
                                ? Stage.SUPPLY_TOTEM
                                : Stage.SUPPLY_ELYTRA;
            }));
            return stay(machine);
        }

        private Stage supplyElytra(StateMachine machine) {
            if (!readyToSubmit()) return stay(machine);
            int emptySlot = -1;
            for (int i = 0; i < INVENTORY_SIZE; i++) {
                if (mc.player.getInventory().getStack(i).isEmpty()) {
                    emptySlot = i;
                    break;
                }
            }
            // Keep one slot free for a shulker box or a mined container drop.
            if (emptySlot < 0 || countEmptyInventorySlots() < 2) {
                failed = true;
                return Stage.SUPPLY_TOTEM;
            }

            ItemStack[] request = emptyRequest();
            request[emptySlot] = new ItemStack(Items.ELYTRA);
            submitSupply(InventoryUtils.createInventory(request), "elytra-replenish-elytra", () -> Stage.SUPPLY_TOTEM);
            return stay(machine);
        }

        private Stage supplyTotems(StateMachine machine) {
            if (!readyToSubmit()) return stay(machine);
            int currentTotems = countTotemsInInventory();
            if (totemsToSupply <= 0 || currentTotems >= totemThreshold) {
                return Stage.SUPPLY_FIREWORKS;
            }

            ItemStack[] request = emptyRequest();
            PlayerInventory inventory = mc.player.getInventory();
            int emptySlotsToUse = Math.min(
                    Math.min(totemsToSupply, totemThreshold - currentTotems),
                    Math.max(0, countEmptyInventorySlots() - 1));
            for (int i = 0; i < INVENTORY_SIZE && emptySlotsToUse > 0; i++) {
                if (!inventory.getStack(i).isEmpty()) {
                    continue;
                }
                request[i] = new ItemStack(Items.TOTEM_OF_UNDYING);
                emptySlotsToUse--;
            }

            Inventory totemRequest = InventoryUtils.createInventory(request);
            if (!hasRequestItems(totemRequest)) {
                return Stage.SUPPLY_FIREWORKS;
            }
            submitSupply(totemRequest, "elytra-replenish-totems", () -> Stage.SUPPLY_FIREWORKS);
            return stay(machine);
        }

        private Stage supplyFireworks(StateMachine machine) {
            if (!readyToSubmit()) return stay(machine);
            Inventory request = createFireworksRequest(fireworkDuration);
            if (!hasRequestItems(request)) {
                return Stage.CLEANUP_BOXES;
            }
            StageScope captured = scope;
            captured.beforeFireworks = countFireworks(fireworkDuration);
            submitSupply(request, "elytra-replenish-fireworks", () -> {
                if (countFireworks(fireworkDuration) > captured.beforeFireworks || fireworkDuration == 1) {
                    if (countFireworks() == 0) {
                        failed = true;
                    }
                    return Stage.CLEANUP_BOXES;
                }
                fireworkDuration--;
                return Stage.SUPPLY_FIREWORKS;
            });
            return stay(machine);
        }

        private boolean readyToSubmit() {
            return InvTasks.getCurrentServerScreenHandler(mc.player) == mc.player.playerScreenHandler
                    && !KitReplenish.INSTANCE.hasReplenishTask()
                    && scope.ticks >= SUBMIT_DELAY_TICKS;
        }

        private void submitSupply(Inventory inventory, String name, Supplier<Stage> next) {
            KitReplenish.Rule rule = new KitReplenish.Rule(
                    KitReplenish.Type.GREEDY, 0, INVENTORY_SIZE, false, true, true, false, false, false);
            Stage supplyStage = stage();
            submit(KitReplenish.INSTANCE.submitReplenish(inventory, name, rule, true), transaction -> {
                if (transaction != null) {
                    if (transaction.getUsedEnderChestPos() != null) {
                        enderChestPos = transaction.getUsedEnderChestPos().toImmutable();
                    }
                    if (transaction.getPlacedEnderChestPos() != null) {
                        deployedEnderChests.add(
                                transaction.getPlacedEnderChestPos().toImmutable());
                    }
                    if (transaction.getCurrentShulkerPos() != null) {
                        stageBoxes.add(transaction.getCurrentShulkerPos().toImmutable());
                    }
                }
                boolean supplied = transaction != null && transaction.isSuccessful();
                if (supplyStage == Stage.SUPPLY_ELYTRA && !supplied) {
                    failed = true;
                }
                return next.get();
            });
        }

        /** Tracks a KitReplenish operation in the current scope; its handler picks the next stage. */
        private void submit(
                CompletableFuture<KitReplenish.Transaction> operation,
                Function<KitReplenish.Transaction, Stage> handler) {
            StageScope captured = scope;
            captured.pendingOp = operation;
            operation.whenComplete((transaction, error) -> mc.execute(() -> {
                if (!isCurrent(captured, operation)) {
                    return;
                }
                captured.pendingOp = null;
                if (mc.player != null && mc.player.currentScreenHandler != mc.player.playerScreenHandler) {
                    mc.player.closeHandledScreen();
                }
                queuedStage = handler.apply(error == null ? transaction : null);
            }));
        }

        private Stage tickCleanupBoxes(StateMachine machine) {
            stageBoxes.removeIf(pos -> {
                if (shouldMineContainer(pos)) return false;
                minedBoxes.add(pos);
                return true;
            });

            if (!stageBoxes.isEmpty()) {
                retryMineRequests(stageBoxes);
                scope.dropTarget = null;
                scope.containerTarget = stageBoxes.stream()
                        .min(Comparator.comparingDouble(
                                pos -> mc.player.getEyePos().squaredDistanceTo(pos.toCenterPos())))
                        .orElse(null);
                if (scope.containerTarget != null) {
                    mineOrApproach(scope.containerTarget);
                }
                return stay(machine);
            }

            scope.containerTarget = null;
            List<ItemEntity> drops =
                    findDrops(new ArrayList<>(minedBoxes), BOX_PICKUP_RADIUS, ElytraReplenishManager::isShulkerBoxItem);
            if (!drops.isEmpty() && scope.ticks <= CLEANUP_TIMEOUT_TICKS) {
                scope.settleTicks = 0;
                scope.dropTarget = nearestDrop(drops);
                return stay(machine);
            }

            scope.dropTarget = null;
            scope.settleTicks++;
            if (scope.settleTicks < CLEANUP_SETTLE_TICKS && scope.ticks <= CLEANUP_TIMEOUT_TICKS) {
                return stay(machine);
            }
            return Stage.STORE_BOXES;
        }

        private Stage storeBoxes(StateMachine machine) {
            if (enderChestPos == null
                    || !mc.world.getBlockState(enderChestPos).isOf(Blocks.ENDER_CHEST)
                    || !hasEmptyShulkerBoxInInventory()) {
                if (mc.currentScreen != null) mc.currentScreen.close();
                return Stage.FINAL_CLEANUP;
            }
            scope.containerTarget = enderChestPos;
            if (scope.ticks > CLEANUP_TIMEOUT_TICKS) {
                failed = true;
                if (mc.currentScreen != null) mc.currentScreen.close();
                return Stage.FINAL_CLEANUP;
            }
            if (mc.player.getEyePos().squaredDistanceTo(enderChestPos.toCenterPos()) > 4.5D * 4.5D) {
                pathingSchedular.enable(true);
                return stay(machine);
            }
            pathingSchedular.disable();
            if (!(mc.currentScreen instanceof TileInventory tile)
                    || tile.getContainerPosition() == null
                    || !tile.getContainerPosition().contains(enderChestPos)) {
                if (mc.currentScreen != null) {
                    mc.currentScreen.close();
                } else if (!SequencedActionManager.INSTANCE.isWaitingBlockResponse(enderChestPos)) {
                    Interact.INSTANCE.interactBlock(
                            InteractionTasks.createHitResult(enderChestPos, mc.player.getPos()));
                }
                return stay(machine);
            }
            ScreenHandler handler = mc.player.currentScreenHandler;
            Inventory container = InventoryUtils.getTopInventory(handler);
            PlayerInventory playerInventory = mc.player.getInventory();
            boolean moved = false;
            for (int i = 0; i < InventoryUtils.getPlayerBackpackSize(); i++) {
                ItemStack stack = playerInventory.getStack(i);
                if (!isEmptyShulkerBoxItem(stack) || !canStore(container, stack)) continue;
                int slotIndex = handler.getSlotIndex(playerInventory, i).orElse(-1);
                if (slotIndex >= 0) {
                    mc.interactionManager.clickSlot(handler.syncId, slotIndex, 0, SlotActionType.QUICK_MOVE, mc.player);
                    moved = true;
                }
            }
            if (!moved) {
                failed = true;
                mc.currentScreen.close();
                return Stage.FINAL_CLEANUP;
            }
            return stay(machine);
        }

        private Stage tickFinalCleanup(StateMachine machine) {
            retryMineRequests(deployedEnderChests);
            scope.containerTarget = deployedEnderChests.stream()
                    .filter(ElytraReplenishManager::shouldMineContainer)
                    .min(Comparator.comparingDouble(pos -> mc.player.getEyePos().squaredDistanceTo(pos.toCenterPos())))
                    .orElse(null);
            if (scope.containerTarget != null) {
                scope.dropTarget = null;
                mineOrApproach(scope.containerTarget);
                return stay(machine);
            }

            List<BlockPos> centers = new ArrayList<>();
            if (startPos != null) {
                centers.add(startPos);
            }
            centers.addAll(deployedEnderChests);
            List<ItemEntity> drops =
                    findDrops(centers, FINAL_PICKUP_RADIUS, ElytraReplenishManager::isFinalCleanupItem);
            if (!drops.isEmpty() && scope.ticks <= FINAL_TIMEOUT_TICKS) {
                scope.settleTicks = 0;
                scope.dropTarget = nearestDrop(drops);
                return stay(machine);
            }

            scope.dropTarget = null;
            scope.settleTicks++;
            if (scope.settleTicks < CLEANUP_SETTLE_TICKS && scope.ticks <= FINAL_TIMEOUT_TICKS) {
                return stay(machine);
            }
            return Stage.COMPLETE;
        }

        private void mineOrApproach(BlockPos target) {
            if (mc.player.getEyePos().squaredDistanceTo(target.toCenterPos()) > 4.5D * 4.5D) {
                pathingSchedular.enable(true);
            }
        }

        private void retryMineRequests(Set<BlockPos> positions) {
            if (scope.mineSubmitted && scope.ticks % MINE_RETRY_TICKS != 0) return;
            scope.mineSubmitted = true;
            for (BlockPos pos : positions) {
                if (shouldMineContainer(pos)) QueueMine.INSTANCE.sumitMine(pos);
            }
        }

        private void startNavigation() {
            if (!navigating) {
                BaritoneHooks.getInstance().setBaritoneCurrentGoal(new GoalBlockPos(startPos));
                navigating = true;
            }
        }

        private void stopNavigation() {
            if (navigating) {
                BaritoneHooks.getInstance().setBaritoneCurrentGoal(null);
                navigating = false;
            }
        }

        private void release() {
            if (task == this) {
                task = null;
            }
            scope.pendingOp = null;
            if (mendingManager.isRunning()) {
                mendingManager.cancel();
            }
            stopNavigation();
            pathingSchedular.disable();
        }

        void abort(Throwable reason) {
            release();
            future.completeExceptionally(reason);
        }

        private void finish() {
            release();
            if (failed) {
                future.completeExceptionally(new ReplenishFailedException("Elytra replenish finished with failures"));
            } else {
                future.complete(null);
            }
        }
    }

    public static class ReplenishFailedException extends RuntimeException {
        public ReplenishFailedException(String message) {
            super(message);
        }
    }

    public static boolean isSafeElytra(ItemStack stack) {
        if (stack.isEmpty() || !stack.isOf(Items.ELYTRA)) {
            return false;
        }
        if (stack.get(DataComponentTypes.UNBREAKABLE) != null || !stack.isDamageable()) {
            return true;
        }
        return stack.getMaxDamage() - stack.getDamage() > SAFE_DURABILITY;
    }

    public static int countEmptyInventorySlots() {
        int count = 0;
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            if (mc.player.getInventory().getStack(i).isEmpty()) {
                count++;
            }
        }
        return count;
    }

    private static int countTotemsInInventory() {
        if (mc.player == null) {
            return 0;
        }
        PlayerInventory inventory = mc.player.getInventory();
        int count = 0;
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            ItemStack stack = inventory.getStack(i);
            if (stack.isOf(Items.TOTEM_OF_UNDYING)) {
                count += stack.getCount();
            }
        }
        ItemStack offhand = inventory.getStack(PlayerInventory.OFF_HAND_SLOT);
        if (offhand.isOf(Items.TOTEM_OF_UNDYING)) {
            count += offhand.getCount();
        }
        return count;
    }

    private Inventory createExperienceRequest(int needed) {
        ItemStack[] request = emptyRequest();
        PlayerInventory inventory = mc.player.getInventory();
        int remaining = needed;

        for (int i = 0; i < INVENTORY_SIZE && remaining > 0; i++) {
            ItemStack stack = inventory.getStack(i);
            if (!stack.isOf(Items.EXPERIENCE_BOTTLE) || stack.getCount() >= stack.getMaxCount()) {
                continue;
            }
            int requested = Math.min(remaining, stack.getMaxCount() - stack.getCount());
            request[i] = stack.copyWithCount(stack.getCount() + requested);
            remaining -= requested;
        }

        int emptySlotsToUse = Math.max(0, countEmptyInventorySlots() - 1);
        for (int i = 0; i < INVENTORY_SIZE && remaining > 0 && emptySlotsToUse > 0; i++) {
            if (!inventory.getStack(i).isEmpty()) {
                continue;
            }
            int requested = Math.min(remaining, STACK_SIZE);
            request[i] = new ItemStack(Items.EXPERIENCE_BOTTLE, requested);
            remaining -= requested;
            emptySlotsToUse--;
        }
        return InventoryUtils.createInventory(request);
    }

    private Inventory createFireworksRequest(int duration) {
        ItemStack[] request = emptyRequest();
        PlayerInventory inventory = mc.player.getInventory();
        int emptySlotsToUse = Math.max(0, countEmptyInventorySlots() - 1);

        for (int i = 0; i < INVENTORY_SIZE; i++) {
            ItemStack stack = inventory.getStack(i);
            if (isFireworkDuration(stack, duration) && stack.getCount() < stack.getMaxCount()) {
                request[i] = stack.copyWithCount(stack.getMaxCount());
            }
        }
        for (int i = 0; i < INVENTORY_SIZE && emptySlotsToUse > 0; i++) {
            if (!inventory.getStack(i).isEmpty()) {
                continue;
            }
            request[i] = fireworks(duration);
            emptySlotsToUse--;
        }
        return InventoryUtils.createInventory(request);
    }

    private ItemStack fireworks(int duration) {
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (isFireworkDuration(stack, duration)) {
                return stack.copyWithCount(STACK_SIZE);
            }
        }
        ItemStack stack = new ItemStack(Items.FIREWORK_ROCKET, STACK_SIZE);
        stack.set(DataComponentTypes.FIREWORKS, new FireworksComponent(duration, List.of()));
        return stack;
    }

    private static boolean isFireworkDuration(ItemStack stack, int duration) {
        return stack.isOf(Items.FIREWORK_ROCKET) && fireworkDuration(stack) == duration;
    }

    private static int fireworkDuration(ItemStack stack) {
        FireworksComponent component = stack.get(DataComponentTypes.FIREWORKS);
        return component == null ? -1 : component.flightDuration();
    }

    private int countFireworks(int duration) {
        int count = 0;
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            ItemStack stack = mc.player.getInventory().getStack(i);
            if (isFireworkDuration(stack, duration)) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private int countFireworks() {
        return InventoryUtils.computePlayerInventory(Items.FIREWORK_ROCKET);
    }

    private boolean hasSafeElytraInInventory() {
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            if (isSafeElytra(mc.player.getInventory().getStack(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRequestItems(Inventory request) {
        for (int i = 0; i < request.size(); i++) {
            if (!request.getStack(i).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static ItemStack[] emptyRequest() {
        ItemStack[] request = new ItemStack[INVENTORY_SIZE];
        Arrays.fill(request, ItemStack.EMPTY);
        return request;
    }

    private List<ItemEntity> findDrops(List<BlockPos> centers, double radius, Predicate<ItemStack> itemPredicate) {
        List<ItemEntity> drops = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        double radiusSquared = radius * radius;
        for (BlockPos center : centers) {
            Box searchBox = new Box(center).expand(radius);
            for (ItemEntity item : mc.world.getEntitiesByType(
                    EntityType.ITEM,
                    searchBox,
                    entity -> !entity.isRemoved()
                            && !entity.getStack().isEmpty()
                            && itemPredicate.test(entity.getStack())
                            && entity.getPos().squaredDistanceTo(center.toCenterPos()) <= radiusSquared)) {
                if (seen.add(item.getUuid())) {
                    drops.add(item);
                }
            }
        }
        return drops;
    }

    private UUID nearestDrop(List<ItemEntity> drops) {
        return drops.stream()
                .min(Comparator.comparingDouble(item -> item.getPos().squaredDistanceTo(mc.player.getPos())))
                .map(ItemEntity::getUuid)
                .orElse(null);
    }

    private boolean hasEmptyShulkerBoxInInventory() {
        for (int i = 0; i < INVENTORY_SIZE; i++) {
            if (isEmptyShulkerBoxItem(mc.player.getInventory().getStack(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEmptyShulkerBoxItem(ItemStack stack) {
        if (!isShulkerBoxItem(stack)) return false;
        ContainerComponent contents = stack.get(DataComponentTypes.CONTAINER);
        return contents == null || contents.stream().noneMatch(item -> !item.isEmpty());
    }

    private static boolean canStore(Inventory inventory, ItemStack stack) {
        for (ItemStack item : InventoryUtils.iterable(inventory)) {
            if (item.isEmpty()
                    || item.getCount() < item.getMaxCount() && ItemStack.areItemsAndComponentsEqual(item, stack)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFinalCleanupItem(ItemStack stack) {
        return isShulkerBoxItem(stack) || stack.isOf(Items.ENDER_CHEST) || stack.isOf(Items.OBSIDIAN);
    }

    private static boolean shouldMineContainer(BlockPos pos) {
        var state = mc.world.getBlockState(pos);
        return mc.world.getBlockEntity(pos) != null
                || state.isOf(Blocks.ENDER_CHEST)
                || state.getBlock() instanceof ShulkerBoxBlock;
    }

    private IPathGoal cleanupGoal() {
        if (mc.player == null || mc.world == null || task == null) {
            return null;
        }
        StageScope scope = task.scope;
        if (scope.containerTarget != null) {
            if (mc.player.getEyePos().squaredDistanceTo(scope.containerTarget.toCenterPos()) <= 4.5D * 4.5D) {
                return null;
            }
            return PathingSchedular.pathToOrNearStopGoal(scope.containerTarget, 1.5D);
        }
        return null;
    }

    public static boolean isShulkerBoxItem(ItemStack stack) {
        return stack != null
                && !stack.isEmpty()
                && stack.getItem() instanceof BlockItem blockItem
                && blockItem.getBlock() instanceof ShulkerBoxBlock;
    }
}
