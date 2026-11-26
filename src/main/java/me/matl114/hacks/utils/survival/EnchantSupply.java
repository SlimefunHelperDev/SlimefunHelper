package me.matl114.hacks.utils.survival;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import me.matl114.accessors.access.ChunkAccess;
import me.matl114.accessors.interfaces.TileInventory;
import me.matl114.hacks.modules.interact.Interact;
import me.matl114.hacks.modules.interact.InteractExtra;
import me.matl114.hacks.modules.interact.SequencedActionManager;
import me.matl114.hacks.modules.inv.ChestHistory;
import me.matl114.utils.InventoryUtils;
import me.matl114.utils.world.ContainerPosition;
import net.minecraft.block.AnvilBlock;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.AnvilScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.chunk.Chunk;

/** Supplies missing tools and books from nearby containers and reopens an anvil. */
public final class EnchantSupply {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    private final Supplier<List<ItemStack>> templates;
    private final Consumer<Text> logger;
    private final List<ContainerPosition> pendingContainers = new ArrayList<>();
    private State state = State.IDLE;
    private ContainerPosition currentTarget;
    private int waitCounter;
    private ItemStack tool = ItemStack.EMPTY;
    private ItemStack template = ItemStack.EMPTY;
    private boolean creative;
    private boolean wantTool;
    private int taken;
    private int reopenWait;
    private int anvilCooldown;

    /** Creates a supplier that reads templates and reports localized status messages. */
    public EnchantSupply(Supplier<List<ItemStack>> templates, Consumer<Text> logger) {
        this.templates = templates;
        this.logger = logger;
    }

    /** Returns whether a restock request is active. */
    public boolean isBusy() {
        return state != State.IDLE;
    }

    /** Clears the request, target, and interaction cooldown. */
    public void reset() {
        pendingContainers.clear();
        currentTarget = null;
        waitCounter = 0;
        tool = ItemStack.EMPTY;
        template = ItemStack.EMPTY;
        creative = false;
        wantTool = false;
        taken = 0;
        reopenWait = 0;
        anvilCooldown = 0;
        state = State.IDLE;
    }

    /** Restocks books for this tool; no-op when busy. */
    public void requestBooks(ItemStack tool, ItemStack template, boolean creative) {
        if (isBusy()) {
            return;
        }
        this.tool = tool == null ? ItemStack.EMPTY : tool.copy();
        this.template = template == null ? ItemStack.EMPTY : template.copy();
        this.creative = creative;
        this.wantTool = false;
        beginRequest();
    }

    /** Restocks one new tool that still misses template enchantments, then its books; no-op when busy. */
    public void requestNextTool(boolean creative) {
        if (isBusy()) {
            return;
        }
        this.tool = ItemStack.EMPTY;
        this.template = ItemStack.EMPTY;
        this.creative = creative;
        this.wantTool = true;
        beginRequest();
    }

    /** Drives an active restock; returns true while it owns the screen/actions this tick. */
    public boolean tick() {
        if (mc.player == null || mc.world == null) {
            reset();
            return false;
        }
        if (state == State.IDLE) {
            return false;
        }

        if (state == State.EXPLORE) {
            tickExplore();
        } else if (state == State.REOPEN) {
            tickReopen();
        }
        return true;
    }

    /** Tries to open the nearest anvil in interact range, rate limited; returns false when no anvil is in range. */
    public boolean tickOpenAnvil() {
        if (anvilCooldown > 0) {
            anvilCooldown--;
            return true;
        }
        if (mc.player == null || mc.world == null) {
            return false;
        }

        int radius = (int) Math.ceil(InteractExtra.INSTANCE.getBlockReachDistance());
        BlockPos eyeBlock = BlockPos.ofFloored(mc.player.getEyePos());
        BlockPos min = eyeBlock.add(-radius, -radius, -radius);
        BlockPos max = eyeBlock.add(radius, radius, radius);
        BlockPos nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.iterate(min, max)) {
            if (!(mc.world.getBlockState(pos).getBlock() instanceof AnvilBlock)
                    || !InteractExtra.INSTANCE.isWithinInteractRange(mc.player.getPos(), pos)) {
                continue;
            }
            double distance = mc.player.getPos().squaredDistanceTo(pos.toCenterPos());
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = pos.toImmutable();
            }
        }
        if (nearest == null) {
            return false;
        }
        if (!SequencedActionManager.INSTANCE.isWaitingBlockResponse(nearest)) {
            Interact.INSTANCE.interactBlock(nearest);
            anvilCooldown = 10;
        }
        return true;
    }

    /** Returns the number of empty stacks in the player's main inventory slots. */
    public static int freeInventorySlots() {
        if (mc.player == null) {
            return 0;
        }
        int free = 0;
        for (int slot = 0; slot < 36; slot++) {
            if (mc.player.getInventory().getStack(slot).isEmpty()) {
                free++;
            }
        }
        return free;
    }

    private void beginRequest() {
        pendingContainers.clear();
        currentTarget = null;
        waitCounter = 0;
        taken = 0;
        reopenWait = 0;
        scanContainers();
        if (pendingContainers.isEmpty()) {
            logger.accept(Text.translatable("message.enchant-helper.no-container"));
            clearRequest();
            return;
        }
        if (mc.player != null && mc.currentScreen != null) {
            mc.player.closeHandledScreen();
        }
        state = State.EXPLORE;
    }

    private void scanContainers() {
        if (mc.player == null || mc.world == null) {
            return;
        }
        int radius = (int) Math.ceil(InteractExtra.INSTANCE.getBlockReachDistance());
        Box box = new Box(mc.player.getPos(), mc.player.getPos()).expand(radius);
        int minChunkX = MathHelper.floor(box.minX) >> 4;
        int maxChunkX = MathHelper.floor(box.maxX) >> 4;
        int minChunkZ = MathHelper.floor(box.minZ) >> 4;
        int maxChunkZ = MathHelper.floor(box.maxZ) >> 4;
        Set<ContainerPosition> unique = new HashSet<>();
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                Chunk chunk = mc.world.getChunkManager().getWorldChunk(x, z);
                if (chunk == null) {
                    continue;
                }
                for (var entry : ChunkAccess.of(chunk).blockEntityEntries()) {
                    BlockPos blockPos = entry.getKey();
                    ContainerPosition container = ContainerPosition.resolve(mc.world, blockPos);
                    if (unique.add(container)
                            && isContainerStillValid(container)
                            && InteractExtra.INSTANCE.isWithinInteractRange(
                                    mc.player.getPos(), container.getFirst().getPos())) {
                        pendingContainers.add(container);
                    }
                }
            }
        }
        pendingContainers.sort(Comparator.comparingDouble(
                container -> container.getCenterPosition().squaredDistanceTo(mc.player.getPos())));
    }

    private boolean isContainerStillValid(ContainerPosition pos) {
        BlockEntity blockEntity = mc.world.getBlockEntity(pos.getFirst().getPos());
        return blockEntity instanceof ChestBlockEntity
                || blockEntity instanceof BarrelBlockEntity
                || blockEntity instanceof ShulkerBoxBlockEntity;
    }

    private void tickExplore() {
        if (!wantTool && stillMissing().isEmpty()) {
            enterReopen();
            return;
        }
        if (freeInventorySlots() == 0) {
            enterReopen();
            return;
        }

        if (currentTarget == null && !selectNextTarget()) {
            logger.accept(Text.translatable("message.enchant-helper.replenish-incomplete"));
            enterReopen();
            return;
        }
        if (!isContainerStillValid(currentTarget)) {
            currentTarget = null;
            waitCounter = 0;
            return;
        }

        if (mc.currentScreen instanceof HandledScreen<?> screen
                && screen instanceof TileInventory tile
                && Objects.equals(tile.getContainerPosition(), currentTarget)) {
            waitCounter = 0;
            Inventory inventory = InventoryUtils.getTopInventory(tile.castHandled());
            int moved = 0;
            for (int slot = 0; slot < inventory.size() && moved < 4; slot++) {
                ItemStack stack = inventory.getStack(slot);
                ItemStack matchingTemplate = wantTool ? findMatchingToolTemplate(stack) : ItemStack.EMPTY;
                boolean useful = wantTool ? !matchingTemplate.isEmpty() : isUsefulBook(stack, stillMissing());
                if (!useful) {
                    continue;
                }
                ItemStack takenStack = stack.copy();
                int count = stack.getCount();
                mc.interactionManager.clickSlot(
                        screen.getScreenHandler().syncId, slot, 0, SlotActionType.QUICK_MOVE, mc.player);
                moved++;
                taken += count;
                if (wantTool) {
                    tool = takenStack;
                    template = matchingTemplate.copy();
                    wantTool = false;
                }
            }
            if (moved == 0) {
                closeHandledScreen();
                currentTarget = null;
            }
            return;
        }

        BlockPos pos = currentTarget.getFirst().getPos();
        if (InteractExtra.INSTANCE.isWithinInteractRange(mc.player.getPos(), pos)
                && !SequencedActionManager.INSTANCE.isWaitingBlockResponse(pos)) {
            Interact.INSTANCE.interactBlock(pos);
        }
        if (++waitCounter >= 40) {
            currentTarget = null;
            waitCounter = 0;
        }
    }

    private boolean selectNextTarget() {
        while (!pendingContainers.isEmpty()) {
            ContainerPosition next = pendingContainers.remove(0);
            ChestHistory.Entry history = ChestHistory.INSTANCE.getEntry(next);
            if (history != null && !inventoryHasUsefulStack(history.getInventory())) {
                continue;
            }
            currentTarget = next;
            waitCounter = 0;
            return true;
        }
        return false;
    }

    private boolean inventoryHasUsefulStack(Inventory inventory) {
        for (int slot = 0; slot < inventory.size(); slot++) {
            if (isUsefulStack(inventory.getStack(slot))) {
                return true;
            }
        }
        return false;
    }

    private boolean isUsefulStack(ItemStack stack) {
        if (wantTool) {
            return !findMatchingToolTemplate(stack).isEmpty();
        }
        return isUsefulBook(stack, stillMissing());
    }

    private ItemStack findMatchingToolTemplate(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getCount() != 1 || stack.isOf(Items.ENCHANTED_BOOK)) {
            return ItemStack.EMPTY;
        }
        ToolCategory category = ToolCategory.of(stack);
        if (category == null) {
            return ItemStack.EMPTY;
        }
        List<ItemStack> availableTemplates = templates.get();
        if (availableTemplates == null) {
            return ItemStack.EMPTY;
        }
        for (ItemStack candidate : availableTemplates) {
            if (candidate != null
                    && !candidate.isEmpty()
                    && ToolCategory.of(candidate) == category
                    && !EnchantPathCalculator.missingEnchantments(stack, candidate, creative)
                            .isEmpty()) {
                return candidate;
            }
        }
        return ItemStack.EMPTY;
    }

    private boolean isUsefulBook(ItemStack stack, List<RegistryEntry<Enchantment>> missing) {
        if (tool.isEmpty()
                || template.isEmpty()
                || stack == null
                || stack.isEmpty()
                || !EnchantPathCalculator.isUsableBook(stack, tool, template, creative)) {
            return false;
        }
        ItemEnchantmentsComponent enchantments =
                stack.getOrDefault(DataComponentTypes.STORED_ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT);
        for (var enchantment : enchantments.getEnchantmentEntries()) {
            if (missing.contains(enchantment.getKey())) {
                return true;
            }
        }
        return false;
    }

    private List<RegistryEntry<Enchantment>> stillMissing() {
        if (tool.isEmpty() || template.isEmpty()) {
            return List.of();
        }
        List<RegistryEntry<Enchantment>> missing =
                new ArrayList<>(EnchantPathCalculator.missingEnchantments(tool, template, creative));
        for (int slot = 0; slot < mc.player.getInventory().size(); slot++) {
            ItemStack stack = mc.player.getInventory().getStack(slot);
            if (!EnchantPathCalculator.isUsableBook(stack, tool, template, creative)) {
                continue;
            }
            ItemEnchantmentsComponent enchantments =
                    stack.getOrDefault(DataComponentTypes.STORED_ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT);
            for (var enchantment : enchantments.getEnchantmentEntries()) {
                missing.remove(enchantment.getKey());
            }
        }
        return missing;
    }

    private void tickReopen() {
        if (mc.currentScreen instanceof AnvilScreen) {
            clearRequest();
            return;
        }
        reopenWait++;
        if (!tickOpenAnvil() || reopenWait >= 60) {
            logger.accept(Text.translatable("message.enchant-helper.no-anvil"));
            clearRequest();
        }
    }

    private void enterReopen() {
        closeHandledScreen();
        currentTarget = null;
        waitCounter = 0;
        reopenWait = 0;
        state = State.REOPEN;
    }

    private void closeHandledScreen() {
        if (mc.player != null && mc.currentScreen != null) {
            mc.player.closeHandledScreen();
        }
    }

    private void clearRequest() {
        pendingContainers.clear();
        currentTarget = null;
        waitCounter = 0;
        tool = ItemStack.EMPTY;
        template = ItemStack.EMPTY;
        creative = false;
        wantTool = false;
        taken = 0;
        reopenWait = 0;
        state = State.IDLE;
    }

    private enum State {
        IDLE,
        EXPLORE,
        REOPEN
    }
}
