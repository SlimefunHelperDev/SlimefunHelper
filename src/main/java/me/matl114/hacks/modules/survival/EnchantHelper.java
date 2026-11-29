package me.matl114.hacks.modules.survival;

import java.util.*;
import java.util.function.Consumer;
import me.matl114.accessors.access.ChunkAccess;
import me.matl114.accessors.access.HandledScreenAccess;
import me.matl114.accessors.gui.ScreenAccess;
import me.matl114.accessors.interfaces.TileInventory;
import me.matl114.events.Event;
import me.matl114.events.Listener;
import me.matl114.events.impl.BlockUpdate;
import me.matl114.gui.basic.ButtonAction;
import me.matl114.gui.basic.DrawableWidget;
import me.matl114.gui.basic.DynamicSubScreenWidget;
import me.matl114.gui.basic.SubScreenWidget;
import me.matl114.gui.basic.TextAlign;
import me.matl114.gui.basic.TooltipHandler;
import me.matl114.gui.complex.tree.VerticalTreeView;
import me.matl114.gui.elements.RawTextElement;
import me.matl114.gui.elements.SlotElement;
import me.matl114.gui.interfaces.ElementFactory;
import me.matl114.hacks.api.BaseModule;
import me.matl114.hacks.api.ModulePath;
import me.matl114.hacks.modules.interact.InteractExtra;
import me.matl114.hacks.modules.inv.AutoOpenScreen;
import me.matl114.hacks.utils.config.ItemStackTemplate;
import me.matl114.hacks.utils.survival.EnchantPathCalculator;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.BookPlan;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.CostMetric;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.Leaf;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.Merge;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.Node;
import me.matl114.hacks.utils.survival.EnchantPathCalculator.Result;
import me.matl114.hacks.utils.survival.StorageManager;
import me.matl114.hacks.utils.survival.ToolCategory;
import me.matl114.managers.Configs;
import me.matl114.managers.config.ConfigEnum;
import me.matl114.managers.config.EnumRef;
import me.matl114.managers.config.FlagRef;
import me.matl114.managers.config.NBTRef;
import me.matl114.utils.InventoryUtils;
import me.matl114.utils.ItemStackUtils;
import me.matl114.utils.RegistryUtils;
import me.matl114.utils.collections.TreeNode;
import me.matl114.utils.config.ValueAccessor;
import me.matl114.utils.world.ContainerPosition;
import me.matl114.versioned.api.VItem;
import net.minecraft.block.AnvilBlock;
import net.minecraft.client.gui.screen.ingame.AnvilScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.screen.AnvilScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.chunk.Chunk;
import org.jetbrains.annotations.Nullable;

public class EnchantHelper extends BaseModule {
    public enum Mode implements ConfigEnum {
        STATIC,
        DYNAMIC;

        @Override
        public String getConfigEnumType() {
            return "enchantment_helper_calculation_mode";
        }

        public CostMetric metric() {
            return this == STATIC ? CostMetric.LEVELS : CostMetric.EXPERIENCE;
        }
    }

    /** Ticks to wait for the anvil output after both inputs are placed before the step is abandoned. */
    private static final int MAX_OUTPUT_WAIT_TICKS = 40;

    private static final int TITLE_Y = 0;
    private static final int TITLE_H = 10;
    private static final int TREE_Y = 12;
    private static final int NODE_W = 22;
    private static final int NODE_H = 29;
    private static final int MIN_PANEL_WIDTH = 120;
    private static final int LOCK_W = 24;
    private static final int MODE_W = 48;
    private static final int AUTO_W = 44;
    private static final int LOCK_H = 12;
    private static final int LOCK_Y = -14;
    private static final int LINE_COLOR = 0xFFA0A0A0;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int WARNING_TITLE_COLOR = 0xFFFFFF55;
    private static final int COST_COLOR = 0xFF55FF55;
    private static final int EXPENSIVE_COLOR = 0xFFFF5555;

    private static final String VISUALIZATION_STATE_KEY = "enchant-visualization-state";
    private static final String VISUALIZATION_PANELS_KEY = "enchant-visualization-panels";

    private static final ModulePath LEGACY_ROOT = makePath(Configs.SURVIVAL_CONFIG, "survival-inv-utils.auto-enchant");

    public final ModulePath root = makePath(Configs.SURVIVAL_CONFIG, "survival-inv-utils.enchant-helper");
    public final ModulePath autoEnchantRoot = root.add("auto-enchant");
    public final ModulePath visualizationRoot = root.add("enchant-visualization");

    {
        portConfigs(LEGACY_ROOT, root, "sword-template");
        portConfigs(LEGACY_ROOT, root, "axe-template");
        portConfigs(LEGACY_ROOT, root, "mace-template");
        portConfigs(LEGACY_ROOT, root, "helmet-template");
        portConfigs(LEGACY_ROOT, root, "chestplate-template");
        portConfigs(LEGACY_ROOT, root, "leggings-template");
        portConfigs(LEGACY_ROOT, root, "boots-template");
        portConfigs(LEGACY_ROOT, root, "tool-template");
        portConfigs(LEGACY_ROOT.addEnable(), autoEnchantRoot.addEnable());
    }

    public final EnumRef<Mode> calculationMode = builder(root.add("calculation-mode"), Mode.class)
            .defaultValue(Mode.STATIC)
            .build();

    public final FlagRef autoEnchantEnable =
            flagBuilder(autoEnchantRoot.addEnable()).build();
    public final FlagRef autoReplenish =
            flagBuilder(autoEnchantRoot.add("auto-replenish")).build();
    public final FlagRef ignoreRenamed =
            flagBuilder(autoEnchantRoot.add("ignore-renamed")).build();
    public final FlagRef autoReplenishAnvil =
            flagBuilder(autoEnchantRoot.add("auto-replenish-anvil")).build();
    public final FlagRef autoOpen =
            flagBuilder(autoEnchantRoot.add("auto-open")).build();
    public final FlagRef visualizationEnable =
            flagBuilder(visualizationRoot.addEnable()).build();

    public final NBTRef<ItemStackTemplate> swordTemplate = builder(root.add("sword-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_SWORD))
            .build();

    public final NBTRef<ItemStackTemplate> bowTemplate = builder(root.add("bow-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.BOW))
            .build();

    public final NBTRef<ItemStackTemplate> axeTemplate = builder(root.add("axe-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_AXE))
            .build();

    public final NBTRef<ItemStackTemplate> maceTemplate = builder(root.add("mace-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.MACE))
            .build();

    public final NBTRef<ItemStackTemplate> helmetTemplate = builder(
                    root.add("helmet-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_HELMET))
            .build();

    public final NBTRef<ItemStackTemplate> chestplateTemplate = builder(
                    root.add("chestplate-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_CHESTPLATE))
            .build();

    public final NBTRef<ItemStackTemplate> elytraTemplate = builder(
                    root.add("elytra-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.ELYTRA))
            .build();

    public final NBTRef<ItemStackTemplate> leggingsTemplate = builder(
                    root.add("leggings-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_LEGGINGS))
            .build();

    public final NBTRef<ItemStackTemplate> bootsTemplate = builder(root.add("boots-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_BOOTS))
            .build();

    public final NBTRef<ItemStackTemplate> toolTemplate = builder(root.add("tool-template"), ItemStackTemplate.class)
            .defaultValue(new ItemStackTemplate(Items.NETHERITE_PICKAXE))
            .build();

    private ItemStack pendingFirst = ItemStack.EMPTY;
    private ItemStack pendingSecond = ItemStack.EMPTY;
    private boolean visualizationLocked;
    private ItemStack lockedVisualizationTemplate = ItemStack.EMPTY;
    private int pendingOutputWaitTicks;
    private final StorageManager storageManager = new StorageManager();
    private final List<ItemStack> neededBooks = new ArrayList<>();
    private boolean anvilRequested;
    private int anvilToken;
    private boolean anvilSession;
    private @Nullable Need lastNeed;
    private @Nullable Need lastLoggedNeed;
    /** Need already sent to the supply once; a second miss for the same need stops instead of looping. */
    private @Nullable Need lastRequestedNeed;

    private List<ItemStack> lastPlanInventory = List.of();
    private boolean lastPlanCreative;
    private boolean lastPlanIgnoreRenamed;
    private @Nullable Mode lastPlanMode;
    private @Nullable EnchantPathCalculator.Merge lastPlanStep;
    private @Nullable Need lastPlanNeed;

    public EnchantHelper() {
        super("EnchantHelper");
    }

    @Override
    public void addCustomWidgets(
            Consumer<DrawableWidget> acceptor, int dx, int dy, int dblank, ElementFactory factory) {
        super.addCustomWidgets(acceptor, dx, dy, dblank, factory);
        acceptor.accept(factory.createExecuteButton(
                () -> Text.translatableWithFallback("widget.enchant-helper.set-best-enchantments", "一键设置最佳附魔"),
                List::of,
                ButtonAction.run(this::setBestEnchantments),
                () -> mc.getNetworkHandler() != null,
                0,
                dblank,
                dx,
                dy));
    }

    private void setBestEnchantments() {
        if (mc.getNetworkHandler() == null) {
            return;
        }
        setTemplate(
                swordTemplate,
                Items.NETHERITE_SWORD,
                enchantment(Enchantments.SHARPNESS, 5),
                enchantment(Enchantments.LOOTING, 3),
                enchantment(Enchantments.FIRE_ASPECT, 2),
                enchantment(Enchantments.SWEEPING_EDGE, 3),
                enchantment(Enchantments.KNOCKBACK, 2),
                enchantment(Enchantments.UNBREAKING, 3),
                enchantment(Enchantments.MENDING, 1));
        setTemplate(
                bowTemplate,
                Items.BOW,
                enchantment(Enchantments.POWER, 5),
                enchantment(Enchantments.PUNCH, 2),
                enchantment(Enchantments.FLAME, 1),
                enchantment(Enchantments.INFINITY, 1),
                enchantment(Enchantments.UNBREAKING, 3));
        setTemplate(
                axeTemplate,
                Items.NETHERITE_AXE,
                enchantment(Enchantments.SHARPNESS, 5),
                enchantment(Enchantments.EFFICIENCY, 5),
                enchantment(Enchantments.UNBREAKING, 3),
                enchantment(Enchantments.MENDING, 1));
        setTemplate(
                maceTemplate,
                Items.MACE,
                enchantment(Enchantments.DENSITY, 5),
                enchantment(Enchantments.FIRE_ASPECT, 2),
                enchantment(Enchantments.UNBREAKING, 3),
                enchantment(Enchantments.MENDING, 1));
        setTemplate(
                helmetTemplate,
                Items.NETHERITE_HELMET,
                armorEnchantments(
                        enchantment(Enchantments.RESPIRATION, 3), enchantment(Enchantments.AQUA_AFFINITY, 1)));
        setTemplate(chestplateTemplate, Items.NETHERITE_CHESTPLATE, armorEnchantments());
        setTemplate(
                elytraTemplate,
                Items.ELYTRA,
                enchantment(Enchantments.UNBREAKING, 3),
                enchantment(Enchantments.MENDING, 1));
        setTemplate(leggingsTemplate, Items.NETHERITE_LEGGINGS, armorEnchantments());
        setTemplate(
                bootsTemplate,
                Items.NETHERITE_BOOTS,
                armorEnchantments(
                        enchantment(Enchantments.FEATHER_FALLING, 4), enchantment(Enchantments.DEPTH_STRIDER, 3)));
        setTemplate(
                toolTemplate,
                Items.NETHERITE_PICKAXE,
                enchantment(Enchantments.EFFICIENCY, 5),
                enchantment(Enchantments.SILK_TOUCH, 1),
                enchantment(Enchantments.UNBREAKING, 3),
                enchantment(Enchantments.MENDING, 1));
    }

    private static EnchantmentLevel[] armorEnchantments(EnchantmentLevel... additional) {
        EnchantmentLevel[] result = new EnchantmentLevel[additional.length + 3];
        result[0] = enchantment(Enchantments.PROTECTION, 4);
        result[1] = enchantment(Enchantments.UNBREAKING, 3);
        result[2] = enchantment(Enchantments.MENDING, 1);
        System.arraycopy(additional, 0, result, 3, additional.length);
        return result;
    }

    private static EnchantmentLevel enchantment(RegistryKey<Enchantment> enchantment, int level) {
        return new EnchantmentLevel(enchantment, level);
    }

    private static void setTemplate(NBTRef<ItemStackTemplate> ref, Item item, EnchantmentLevel... enchantments) {
        ItemStack stack = new ItemStack(item);
        ItemEnchantmentsComponent.Builder builder =
                new ItemEnchantmentsComponent.Builder(ItemEnchantmentsComponent.DEFAULT);
        for (EnchantmentLevel enchantment : enchantments) {
            RegistryEntry<Enchantment> entry =
                    RegistryUtils.getRegistryEntry(ItemStackUtils.registry(), enchantment.key());
            if (entry != null) {
                builder.add(entry, enchantment.level());
            }
        }
        ItemStackUtils.applyItemEnchant(stack, builder.build());
        ref.set(new ItemStackTemplate(VItem.getInstance().toNbt(stack, ItemStackUtils.registry())));
    }

    @Override
    public void registerAll() {
        super.registerAll();
        registerListener(
                Listener.getPostInitializeScreen().getChannel(HandledScreen.class), this::onHandledScreenInitialized);
        registerListener(Listener.getPostTick(), this::onTick);
        registerListener(Listener.getBlockUpdateListener(), this::onBlockUpdate);
        registerListener(Listener.getWorldSwitchPoint(), event -> {
            storageManager.clear();
            neededBooks.clear();
            anvilToken++;
            anvilRequested = false;
            anvilSession = false;
        });
    }

    private void onBlockUpdate(Event<BlockUpdate> event) {
        BlockUpdate update = event.context();
        if (!checkNull()
                && update.world() == mc.world
                && autoEnchantEnable.get()
                && autoReplenishAnvil.get()
                && !autoOpen.get()
                && update.oldState().getBlock() instanceof AnvilBlock
                && update.newState().isAir()
                && AutoOpenScreen.INSTANCE != null) {
            var manager = AutoOpenScreen.INSTANCE.getAnvilManager();
            if (!anvilRequested && manager.hasPlaceItem(null)) {
                anvilToken++;
                anvilRequested = true;
                int token = anvilToken;
                manager.requestPlace(null, false, null, null, handler -> {
                    if (token != anvilToken) return;
                    anvilRequested = false;
                });
            }
        }
    }

    private void onHandledScreenInitialized(Event<HandledScreen<?>> event) {
        if (event.context instanceof AnvilScreen anvil) {
            var metadata = ScreenAccess.of(anvil).getMetadata();
            VisualizationPanels panels = new VisualizationPanels(anvil);
            metadata.put(this, VISUALIZATION_PANELS_KEY, panels);
            VisualizationState state = metadata.getOrPut(this, VISUALIZATION_STATE_KEY, VisualizationState::new);
            updateVisualization(anvil);
            panels.apply(state);
        }
    }

    private void onTick() {
        if (!(mc.currentScreen instanceof AnvilScreen)) {
            clearPlanCache();
        }
        if (checkNull()) {
            resetPending();
            return;
        }
        if (mc.currentScreen instanceof AnvilScreen anvil) {
            var metadata = ScreenAccess.of(anvil).getMetadata();
            VisualizationPanels panels = metadata.get(this, VISUALIZATION_PANELS_KEY);
            if (panels != null) {
                VisualizationState state = metadata.getOrPut(this, VISUALIZATION_STATE_KEY, VisualizationState::new);
                if (updateVisualization(anvil)) {
                    panels.apply(state);
                }
            }
        }
        if (!autoEnchantEnable.get()) {
            storageManager.clear();
            anvilSession = false;
            neededBooks.clear();
            anvilToken++;
            anvilRequested = false;
            resetPending();
            lastRequestedNeed = null;
            return;
        }
        syncStorages();
        if (!neededBooks.isEmpty()) {
            tickBookSupply();
            resetPending();
            return;
        }
        if (!(mc.currentScreen instanceof AnvilScreen)) {
            resetPending();
            if (anvilSession && autoOpen.get() && mc.currentScreen == null) {
                if (!tickOpenAnvil()) {
                    log(Text.translatable("message.enchant-helper.no-anvil"));
                    anvilSession = false;
                }
            }
            return;
        }
        anvilSession = true;
        if (!(mc.player.currentScreenHandler instanceof AnvilScreenHandler handler)) {
            resetPending();
            return;
        }
        List<Integer> inventorySlots = inventorySlotIndexes(handler);
        if (!pendingFirst.isEmpty() && !pendingSecond.isEmpty()) {
            handlePending(handler, inventorySlots);
            return;
        }
        if (!handler.getCursorStack().isEmpty()) {
            return;
        }
        // leftover inputs (aborted step, manual placement): shift-click one back per tick, then plan again
        for (int input = 0; input <= 1; input++) {
            if (!handler.getSlot(input).getStack().isEmpty()) {
                mc.interactionManager.clickSlot(handler.syncId, input, 0, SlotActionType.QUICK_MOVE, mc.player);
                return;
            }
        }
        List<ItemStack> books = new ArrayList<>();
        for (int slotIndex : inventorySlots) {
            ItemStack stack = handler.getSlot(slotIndex).getStack();
            if (stack.isOf(Items.ENCHANTED_BOOK) && stack.getCount() == 1) {
                books.add(stack.copy());
            }
        }
        List<ItemStack> inventorySnapshot = inventorySnapshot(inventorySlots, handler);
        boolean creative = mc.interactionManager.getCurrentGameMode().isCreative();
        EnchantPathCalculator.Merge step;
        Mode mode = calculationMode.get();
        if (sameInventory(lastPlanInventory, inventorySnapshot)
                && lastPlanCreative == creative
                && lastPlanIgnoreRenamed == ignoreRenamed.get()
                && lastPlanMode == mode) {
            step = lastPlanStep;
            lastNeed = lastPlanNeed;
        } else {
            step = findNextStep(inventorySlots, handler, books);
            lastPlanInventory = inventorySnapshot;
            lastPlanCreative = creative;
            lastPlanIgnoreRenamed = ignoreRenamed.get();
            lastPlanMode = mode;
            lastPlanStep = step;
            lastPlanNeed = lastNeed;
        }
        if (step == null) {
            if (lastNeed != null) {
                if (autoReplenish.get() && !sameNeed(lastRequestedNeed, lastNeed)) {
                    lastRequestedNeed = lastNeed;
                    requestBooks(lastNeed.tool(), lastNeed.template(), creative);
                } else {
                    if (!sameNeed(lastLoggedNeed, lastNeed)) {
                        String names = lastNeed.uncovered().stream()
                                .map(entry -> entry.value().description().getString())
                                .reduce((first, second) -> first + ", " + second)
                                .orElse("");
                        log(Text.translatable("message.enchant-helper.missing-books", names));
                        lastLoggedNeed = lastNeed;
                    }
                    anvilSession = false;
                }
            } else {
                anvilSession = false;
            }
            return;
        }
        lastRequestedNeed = null;
        if (step.left().stack().getCount() != 1 || step.right().stack().getCount() != 1) {
            return;
        }
        pendingFirst = step.left().stack().copy();
        pendingSecond = step.right().stack().copy();
        pendingOutputWaitTicks = 0;
        handlePending(handler, inventorySlots);
    }

    private boolean updateVisualization(AnvilScreen anvil) {
        VisualizationState state =
                ScreenAccess.of(anvil).getMetadata().getOrPut(this, VISUALIZATION_STATE_KEY, VisualizationState::new);
        boolean enabled = visualizationEnable.get();
        ItemStack slot = anvil.getScreenHandler().getSlot(0).getStack().copy();
        ItemStack matchedTemplate = findTemplateFor(slot);
        ItemStack template = matchedTemplate == null ? ItemStack.EMPTY : matchedTemplate.copy();
        boolean creative = mc.interactionManager.getCurrentGameMode().isCreative();
        Mode mode = calculationMode.get();
        boolean matched = enabled && !template.isEmpty() && !slot.isEmpty();

        View right = state.right;
        boolean changed = false;
        if (!right.hasKey
                || !ItemStack.areEqual(right.lastItemStack, slot)
                || !ItemStack.areEqual(right.lastTemplate, template)
                || right.lastCreative != creative
                || right.lastMode != mode
                || right.lastEnabled != enabled) {
            right.hasKey = true;
            right.lastItemStack = slot.copy();
            right.lastTemplate = template.copy();
            right.lastCreative = creative;
            right.lastMode = mode;
            right.lastEnabled = enabled;
            right.result = matched ? EnchantPathCalculator.fromCurrent(slot, template, creative, mode.metric()) : null;
            right.root = right.result == null ? null : toTreeNode(right.result.root());
            changed = true;
        }

        View left = state.left;
        ItemStack leftTemplate = visualizationLocked ? lockedVisualizationTemplate : template;
        if (!left.hasKey
                || !ItemStack.areEqual(left.lastTemplate, leftTemplate)
                || left.lastCreative != creative
                || left.lastMode != mode
                || left.lastEnabled != enabled) {
            left.hasKey = true;
            left.lastTemplate = leftTemplate.copy();
            left.lastItemStack = slot.copy();
            left.lastCreative = creative;
            left.lastMode = mode;
            left.lastEnabled = enabled;
            left.result = enabled && !leftTemplate.isEmpty() && (visualizationLocked || !slot.isEmpty())
                    ? EnchantPathCalculator.fromBlank(leftTemplate, creative, mode.metric())
                    : null;
            left.root = left.result == null ? null : toTreeNode(left.result.root());
            changed = true;
        }
        return changed;
    }

    private static TreeNode<Node> toTreeNode(Node node) {
        if (node instanceof Merge merge) {
            return new TreeNode<>(merge, List.of(toTreeNode(merge.left()), toTreeNode(merge.right())));
        }
        return new TreeNode<>(node);
    }

    private static Text blankTitle(@Nullable Result result) {
        if (result == null) {
            return Text.translatable("widget.enchant-helper.visualization.impossible");
        }
        if (result.root() instanceof Leaf) {
            return Text.translatable("widget.enchant-helper.visualization.complete");
        }
        return Text.translatable("widget.enchant-helper.visualization.blank-title", result.totalCost());
    }

    private static Text currentTitle(@Nullable Result result) {
        if (result == null) {
            return Text.translatable("widget.enchant-helper.visualization.impossible");
        }
        if (result.root() instanceof Leaf) {
            return Text.translatable("widget.enchant-helper.visualization.complete");
        }
        return Text.translatable("widget.enchant-helper.visualization.current-title", result.totalCost());
    }

    private static float clamp(float scale) {
        return Math.max(0.3f, Math.min(1.0f, scale));
    }

    private static final class View {
        private @Nullable TreeNode<Node> root;
        private @Nullable Result result;
        private ItemStack lastItemStack = ItemStack.EMPTY;
        private ItemStack lastTemplate = ItemStack.EMPTY;
        private boolean lastCreative;
        private @Nullable Mode lastMode;
        private boolean lastEnabled;
        private boolean hasKey;
    }

    private static final class VisualizationState {
        private final View left = new View();
        private final View right = new View();
    }

    private final class VisualizationPanels {
        private final AnvilScreen screen;
        private final HandledScreenAccess access;
        private final DynamicSubScreenWidget left;
        private final DynamicSubScreenWidget right;
        private int leftWidth = MIN_PANEL_WIDTH;
        private int rightWidth = MIN_PANEL_WIDTH;

        private VisualizationPanels(AnvilScreen screen) {
            this.screen = screen;
            access = HandledScreenAccess.of(screen);
            left = new DynamicSubScreenWidget(
                    ValueAccessor.ofIgnore(this::leftX),
                    ValueAccessor.ofIgnore(access::getScreenY),
                    ValueAccessor.of(this::leftScale));
            right = new DynamicSubScreenWidget(
                    ValueAccessor.ofIgnore(this::rightX),
                    ValueAccessor.ofIgnore(access::getScreenY),
                    ValueAccessor.of(this::rightScale));
            left.addTo(screen);
            right.addTo(screen);
        }

        private void apply(VisualizationState state) {
            left.clearChildren();
            right.clearChildren();
            leftWidth = MIN_PANEL_WIDTH;
            rightWidth = MIN_PANEL_WIDTH;
            if (isShown(state.left, false)) {
                leftWidth = rebuildPanel(left, state.left, true);
            }
            if (isShown(state.right, true)) {
                rightWidth = rebuildPanel(right, state.right, false);
            }
            left.refreshScreenSize();
            right.refreshScreenSize();
        }

        private boolean isShown(View view, boolean rightSide) {
            return view.lastEnabled && !view.lastTemplate.isEmpty() && (!rightSide || !view.lastItemStack.isEmpty());
        }

        private int rebuildPanel(DynamicSubScreenWidget panel, View view, boolean leftSide) {
            VerticalTreeView<Node> tree = new VerticalTreeView<>(0, TREE_Y, this::createNodeWidget, NODE_W, NODE_H);
            tree.setSiblingGap(0);
            tree.setLevelGap(3);
            tree.setLineColor(LINE_COLOR);
            tree.setRoot(view.root);

            int panelWidth = Math.max(tree.contentWidth(), MIN_PANEL_WIDTH);
            if (leftSide) {
                ELEMENT_FACTORY
                        .createToggleButton(
                                () -> Text.translatable("widget.enchant-helper.visualization.lock-button"),
                                List::of,
                                ValueAccessor.of(() -> visualizationLocked, value -> {
                                    visualizationLocked = value;
                                    lockedVisualizationTemplate = value ? view.lastTemplate.copy() : ItemStack.EMPTY;
                                    if (!value) {
                                        view.hasKey = false;
                                    }
                                }),
                                0,
                                LOCK_Y,
                                LOCK_W,
                                LOCK_H)
                        .addToSub(panel);
                ELEMENT_FACTORY
                        .createExecuteButton(
                                () -> calculationMode.get().getDisplay(),
                                List::of,
                                ButtonAction.run(() -> calculationMode.next()),
                                LOCK_W + 2,
                                LOCK_Y,
                                MODE_W,
                                LOCK_H)
                        .addToSub(panel);
                ELEMENT_FACTORY
                        .createToggleButton(
                                () -> Text.translatable("widget.enchant-helper.visualization.auto-button"),
                                List::of,
                                ValueAccessor.of(autoEnchantEnable::get, autoEnchantEnable::set),
                                LOCK_W + 2 + MODE_W + 2,
                                LOCK_Y,
                                AUTO_W,
                                LOCK_H)
                        .addToSub(panel);
            }

            boolean unreachable =
                    view.result != null && !view.result.unreachable().isEmpty();
            List<Text> titleTooltips = unreachable
                    ? List.of(Text.translatable(
                            "widget.enchant-helper.visualization.unreachable",
                            view.result.unreachable().stream()
                                    .map(entry -> entry.value().description().getString())
                                    .reduce((first, second) -> first + ", " + second)
                                    .orElse("")))
                    : List.of();
            Text title = leftSide ? blankTitle(view.result) : currentTitle(view.result);
            ELEMENT_FACTORY
                    .createElement(
                            new RawTextElement(title, unreachable ? WARNING_TITLE_COLOR : TITLE_COLOR, TextAlign.LEFT),
                            unreachable ? TooltipHandler.of(titleTooltips) : null,
                            null,
                            0,
                            TITLE_Y,
                            panelWidth,
                            TITLE_H)
                    .addToSub(panel);
            if (view.root != null) {
                tree.addToSub(panel);
            }
            return panelWidth;
        }

        private DrawableWidget createNodeWidget(Node node) {
            SubScreenWidget sub = SubScreenWidget.instance(0, 0, NODE_W, NODE_H);
            ELEMENT_FACTORY
                    .createElement(new SlotElement(node.stack()), null, null, 2, 0, 18, 18)
                    .addToSub(sub);
            if (node instanceof Merge merge) {
                int cost = merge.cost();
                int repairCost = merge.stack().getOrDefault(DataComponentTypes.REPAIR_COST, 0);
                List<Text> tooltips = List.of(
                        Text.translatable("widget.enchant-helper.visualization.step-cost", cost),
                        Text.translatable("widget.enchant-helper.visualization.repair-cost", repairCost));
                ELEMENT_FACTORY
                        .createElement(
                                new RawTextElement(
                                        Text.literal(String.valueOf(cost)),
                                        cost < EnchantPathCalculator.TOO_EXPENSIVE ? COST_COLOR : EXPENSIVE_COLOR,
                                        TextAlign.MIDDLE),
                                TooltipHandler.of(tooltips),
                                null,
                                0,
                                19,
                                NODE_W,
                                9)
                        .addToSub(sub);
            }
            return sub;
        }

        private int leftX() {
            return access.getScreenX() - 4 - Math.round(leftWidth * leftScale());
        }

        private float leftScale() {
            return clamp((access.getScreenX() - 8) / (float) leftWidth);
        }

        private int rightX() {
            return access.getScreenX() + access.getScreenBackgroundX() + 4;
        }

        private float rightScale() {
            int screenX = access.getScreenX();
            int backgroundWidth = access.getScreenBackgroundX();
            return clamp((screen.width - (screenX + backgroundWidth) - 8) / (float) rightWidth);
        }
    }

    /**
     * Executes the pending step with at most one click per tick and no revision checks: shift-click the first
     * input, then the second (vanilla fills slot 0 before slot 1), then shift-click the output once it appears.
     */
    private void handlePending(AnvilScreenHandler handler, List<Integer> inventorySlots) {
        if (!handler.getCursorStack().isEmpty()) {
            return;
        }
        ItemStack first = handler.getSlot(0).getStack();
        ItemStack second = handler.getSlot(1).getStack();
        if ((!first.isEmpty() && !sameStack(first, pendingFirst))
                || (!second.isEmpty() && !sameStack(second, pendingSecond))) {
            // unexpected inputs: drop the step, the idle branch clears the inputs and replans
            resetPending();
            return;
        }
        if (first.isEmpty()) {
            if (!quickMoveFromInventory(handler, pendingFirst, inventorySlots)) {
                resetPending();
            }
            return;
        }
        if (second.isEmpty()) {
            if (!quickMoveFromInventory(handler, pendingSecond, inventorySlots)) {
                resetPending();
            }
            return;
        }
        ItemStack output = handler.getSlot(2).getStack();
        if (output.isEmpty()) {
            if (++pendingOutputWaitTicks >= MAX_OUTPUT_WAIT_TICKS) {
                resetPending();
            }
            return;
        }
        int cost = handler.getLevelCost();
        boolean creative = mc.interactionManager.getCurrentGameMode().isCreative();
        if (cost <= 0 || (!creative && cost >= EnchantPathCalculator.TOO_EXPENSIVE)) {
            resetPending();
            return;
        }
        if (!creative && mc.player.experienceLevel < cost) {
            // wait for enough levels
            return;
        }
        mc.interactionManager.clickSlot(handler.syncId, 2, 0, SlotActionType.QUICK_MOVE, mc.player);
        resetPending();
    }

    private void resetPending() {
        pendingFirst = ItemStack.EMPTY;
        pendingSecond = ItemStack.EMPTY;
        pendingOutputWaitTicks = 0;
    }

    private static boolean sameStack(ItemStack first, ItemStack second) {
        return ItemStack.areItemsAndComponentsEqual(first, second) && first.getCount() == second.getCount();
    }

    private @Nullable EnchantPathCalculator.Merge findNextStep(
            List<Integer> inventorySlots, ScreenHandler handler, List<ItemStack> books) {
        boolean creative = mc.interactionManager.getCurrentGameMode().isCreative();
        Need firstNeed = null;
        lastNeed = null;
        for (NBTRef<ItemStackTemplate> ref : templates()) {
            ItemStack desired = ref.get().itemStack();
            if (desired.isEmpty()
                    || desired.isOf(Items.ENCHANTED_BOOK)
                    || desired.isOf(Items.AIR)
                    || desired.getOrDefault(DataComponentTypes.ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT)
                            .isEmpty()) {
                continue;
            }
            ToolCategory desiredCategory = ToolCategory.of(desired);
            if (desiredCategory == null) {
                continue;
            }
            for (int slotIndex : inventorySlots) {
                ItemStack target = handler.getSlot(slotIndex).getStack();
                if (!target.isEmpty()
                        && target.getCount() == 1
                        && !target.isOf(Items.ENCHANTED_BOOK)
                        && ToolCategory.of(target) == desiredCategory
                        && (!ignoreRenamed.get() || !target.contains(DataComponentTypes.CUSTOM_NAME))
                        && !hasConflictingEnchantments(target, desired)) {
                    BookPlan plan = EnchantPathCalculator.planWithBooks(
                            target,
                            books,
                            desired,
                            creative,
                            calculationMode.get().metric());
                    if (plan.result() != null) {
                        EnchantPathCalculator.Merge step =
                                EnchantPathCalculator.nextStep(plan.result().root());
                        if (step != null) {
                            return step;
                        }
                    }
                    if (!plan.complete() && firstNeed == null) {
                        firstNeed = new Need(target.copy(), desired.copy(), List.copyOf(plan.uncovered()));
                    }
                }
            }
        }
        lastNeed = firstNeed;
        return null;
    }

    private static boolean hasConflictingEnchantments(ItemStack target, ItemStack desired) {
        ItemEnchantmentsComponent current = EnchantmentHelper.getEnchantments(target);
        ItemEnchantmentsComponent template =
                desired.getOrDefault(DataComponentTypes.ENCHANTMENTS, ItemEnchantmentsComponent.DEFAULT);
        for (var entry : template.getEnchantmentEntries()) {
            RegistryEntry<Enchantment> missing = entry.getKey();
            if (current.getLevel(missing) >= entry.getIntValue()) {
                continue;
            }
            for (RegistryEntry<Enchantment> existing : current.getEnchantments()) {
                if (!existing.equals(missing) && !Enchantment.canBeCombined(missing, existing)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<ItemStack> inventorySnapshot(List<Integer> inventorySlots, ScreenHandler handler) {
        List<ItemStack> snapshot = new ArrayList<>(inventorySlots.size());
        for (int slotIndex : inventorySlots) {
            snapshot.add(handler.getSlot(slotIndex).getStack().copy());
        }
        return List.copyOf(snapshot);
    }

    private static boolean sameInventory(List<ItemStack> first, List<ItemStack> second) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            if (!ItemStack.areEqual(first.get(index), second.get(index))) {
                return false;
            }
        }
        return true;
    }

    private void clearPlanCache() {
        lastPlanInventory = List.of();
        lastPlanCreative = false;
        lastPlanMode = null;
        lastPlanStep = null;
        lastPlanNeed = null;
    }

    private static boolean sameNeed(@Nullable Need first, @Nullable Need second) {
        return first != null
                && second != null
                && ItemStack.areEqual(first.tool(), second.tool())
                && ItemStack.areEqual(first.template(), second.template())
                && first.uncovered().equals(second.uncovered());
    }

    public List<NBTRef<ItemStackTemplate>> templates() {
        return List.of(
                swordTemplate,
                bowTemplate,
                axeTemplate,
                maceTemplate,
                helmetTemplate,
                chestplateTemplate,
                elytraTemplate,
                leggingsTemplate,
                bootsTemplate,
                toolTemplate);
    }

    public @Nullable ItemStack findTemplateFor(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        ToolCategory category = ToolCategory.of(stack);
        if (category == null) {
            return null;
        }
        for (NBTRef<ItemStackTemplate> ref : templates()) {
            ItemStack desired = ref.get().itemStack();
            if (desired.isEmpty() || desired.isOf(Items.ENCHANTED_BOOK) || desired.isOf(Items.AIR)) {
                continue;
            }
            if (ToolCategory.of(desired) == category) {
                return desired;
            }
        }
        return null;
    }

    private List<Integer> inventorySlotIndexes(ScreenHandler handler) {
        List<Integer> result = new ArrayList<>();
        for (int inventoryIndex = 0; inventoryIndex < mc.player.getInventory().size(); inventoryIndex++) {
            handler.getSlotIndex(mc.player.getInventory(), inventoryIndex).ifPresent(result::add);
        }
        return result;
    }

    private boolean quickMoveFromInventory(ScreenHandler handler, ItemStack expected, List<Integer> inventorySlots) {
        for (int source : inventorySlots) {
            if (sameStack(handler.getSlot(source).getStack(), expected)) {
                mc.interactionManager.clickSlot(handler.syncId, source, 0, SlotActionType.QUICK_MOVE, mc.player);
                return true;
            }
        }
        return false;
    }

    private record Need(ItemStack tool, ItemStack template, List<RegistryEntry<Enchantment>> uncovered) {}

    private record EnchantmentLevel(RegistryKey<Enchantment> key, int level) {}

    private void syncStorages() {
        if (mc.player == null || mc.world == null) {
            return;
        }
        Set<ContainerPosition> knownBefore = new HashSet<>(storageManager.getStorages());
        for (ContainerPosition pos : List.copyOf(storageManager.getStorages())) {
            if (!InteractExtra.INSTANCE.isWithinInteractRange(
                    mc.player.getPos(), pos.getFirst().getPos())) {
                storageManager.removeStorage(pos);
            }
        }
        int radius = (int) Math.ceil(InteractExtra.INSTANCE.getBlockReachDistance());
        Box box = new Box(mc.player.getPos(), mc.player.getPos()).expand(radius);
        int minChunkX = MathHelper.floor(box.minX) >> 4;
        int maxChunkX = MathHelper.floor(box.maxX) >> 4;
        int minChunkZ = MathHelper.floor(box.minZ) >> 4;
        int maxChunkZ = MathHelper.floor(box.maxZ) >> 4;
        for (int x = minChunkX; x <= maxChunkX; x++) {
            for (int z = minChunkZ; z <= maxChunkZ; z++) {
                Chunk chunk = mc.world.getChunkManager().getWorldChunk(x, z);
                if (chunk == null) {
                    continue;
                }
                for (var entry : ChunkAccess.of(chunk).blockEntityEntries()) {
                    BlockPos blockPos = entry.getKey();
                    ContainerPosition container = ContainerPosition.resolve(mc.world, blockPos);
                    if (container != null
                            && InteractExtra.INSTANCE.isWithinInteractRange(
                                    mc.player.getPos(), container.getFirst().getPos())) {
                        storageManager.addStorage(container);
                    }
                }
            }
        }
        storageManager.tick();
        for (ContainerPosition pos : storageManager.getStorages()) {
            if (!knownBefore.contains(pos)) {
                storageManager.invalidate(pos);
            }
        }
    }

    private void requestBooks(ItemStack tool, ItemStack template, boolean creative) {
        Result plan = EnchantPathCalculator.fromCurrent(
                tool, template, creative, calculationMode.get().metric());
        if (plan == null) return;
        neededBooks.clear();
        collectBookLeaves(plan.root());
        for (int slot = 0; slot < mc.player.getInventory().size(); slot++) {
            ItemStack available = mc.player.getInventory().getStack(slot);
            for (int count = 0; count < available.getCount(); count++) {
                if (!removeNeededBook(available)) break;
            }
        }
        if (!neededBooks.isEmpty() && mc.currentScreen != null) mc.player.closeHandledScreen();
    }

    private void collectBookLeaves(Node node) {
        if (node instanceof Merge merge) {
            collectBookLeaves(merge.left());
            collectBookLeaves(merge.right());
        } else if (node.stack().isOf(Items.ENCHANTED_BOOK)) {
            ItemStack book = node.stack().copy();
            book.setCount(1);
            neededBooks.add(book);
        }
    }

    private boolean removeNeededBook(ItemStack stack) {
        for (int index = 0; index < neededBooks.size(); index++) {
            if (ItemStack.areItemsAndComponentsEqual(neededBooks.get(index), stack)) {
                neededBooks.remove(index);
                return true;
            }
        }
        return false;
    }

    private boolean isNeededBook(ItemStack stack) {
        return stack != null
                && !stack.isEmpty()
                && stack.getCount() == 1
                && neededBooks.stream().anyMatch(book -> ItemStack.areItemsAndComponentsEqual(book, stack));
    }

    private void tickBookSupply() {
        if (freeInventorySlots() == 0) {
            finishBookSupply();
            return;
        }
        if (mc.currentScreen instanceof HandledScreen<?> screen
                && screen instanceof TileInventory tile
                && storageManager.contains(tile.getContainerPosition())) {
            Inventory inventory = InventoryUtils.getTopInventory(screen);
            // at most one click per tick
            for (int slot = 0; slot < inventory.size(); slot++) {
                ItemStack stack = inventory.getStack(slot);
                if (!isNeededBook(stack)) continue;
                // quick move empties the slot's stack instance, so match against a copy taken before the click
                ItemStack taken = stack.copy();
                mc.interactionManager.clickSlot(
                        screen.getScreenHandler().syncId, slot, 0, SlotActionType.QUICK_MOVE, mc.player);
                removeNeededBook(taken);
                if (neededBooks.isEmpty()) {
                    finishBookSupply();
                }
                return;
            }
            // nothing needed left in this container
            screen.close();
            return;
        }

        ContainerPosition target = storageManager.nearest(storageManager.queryContainers(this::isNeededBook));
        if (target == null) {
            target = storageManager.nearest(storageManager.exploreStream());
            if (target == null) {
                if (!storageManager.isExploring()) {
                    log(Text.translatable("message.enchant-helper.replenish-incomplete"));
                    finishBookSupply();
                }
                return;
            }
        }
        if (InteractExtra.INSTANCE.isWithinInteractRange(
                mc.player.getPos(), target.getFirst().getPos())) {
            storageManager.explore(target);
        }
    }

    private void finishBookSupply() {
        neededBooks.clear();
        if (mc.currentScreen instanceof HandledScreen<?> screen && screen instanceof TileInventory) {
            screen.close();
        }
    }

    private int freeInventorySlots() {
        int free = 0;
        for (int slot = 0; slot < 36; slot++) {
            if (mc.player.getInventory().getStack(slot).isEmpty()) free++;
        }
        return free;
    }

    private boolean tickOpenAnvil() {
        var manager = AutoOpenScreen.INSTANCE.getAnvilManager();
        // only dedupe this module's own request; other modules' requests simply queue ahead in the manager
        if (anvilRequested) return true;
        boolean existing = manager.searchBlocks().findAny().isPresent();
        if (!existing
                && !(autoReplenishAnvil.get()
                        && manager.hasPlaceItem(null)
                        && manager.searchPlaces().findAny().isPresent())) return false;
        anvilRequested = true;
        int token = anvilToken;
        Consumer<ScreenHandler> done = handler -> {
            if (token != anvilToken) return;
            anvilRequested = false;
            if (handler == null) {
                log(Text.translatable("message.enchant-helper.no-anvil"));
                anvilSession = false;
            }
        };
        if (existing) manager.requestOpen(manager.searchBlocks().findFirst().get(), null, done);
        else manager.placeOrOpen(false, null, null, done);
        return true;
    }
}
