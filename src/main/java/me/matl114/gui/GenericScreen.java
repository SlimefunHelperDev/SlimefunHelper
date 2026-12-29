package me.matl114.gui;

import java.util.Iterator;
import me.matl114.accessors.gui.ScreenAccess;
import me.matl114.gui.basic.Draggable;
import me.matl114.gui.basic.DrawableWidget;
import me.matl114.hooks.IMBlockerHooks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.Selectable;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.narration.NarrationMessageBuilder;
import net.minecraft.text.Text;
import org.jetbrains.annotations.MustBeInvokedByOverriders;

public class GenericScreen extends Screen implements Selectable, Draggable {
    protected int backgroundWidth;
    protected int backgroundDefaultHeight;
    protected int backgroundHeight;
    protected int x;
    protected int y;
    protected Text titleLabel;
    /**
     * Scale applied to the whole screen when the window is smaller than the size declared by setMinScreenSize.
     * While it is below 1, width/height and all widget and mouse coordinates are in the enlarged virtual space.
     */
    protected float currentShrink = 1.0F;

    private int minScreenWidth = 0;
    private int minScreenHeight = 0;
    public static final MinecraftClient mc = MinecraftClient.getInstance();

    public GenericScreen setTitleLabel(Text text) {
        this.titleLabel = text;
        return this;
    }

    public Text getTitleLabel(DrawableWidget widget) {
        return titleLabel;
    }

    public GenericScreen(Text title, int backgroundWidth, int backgroundDefaultHeight) {
        super(title);
        setTitleLabel(title);
        this.backgroundDefaultHeight = backgroundDefaultHeight;
        this.backgroundWidth = backgroundWidth;
        this.backgroundHeight = backgroundDefaultHeight;
    }

    /** Declares the smallest scaled window size the fixed layout fits in; smaller windows shrink the whole screen. */
    protected final void setMinScreenSize(int minScreenWidth, int minScreenHeight) {
        this.minScreenWidth = minScreenWidth;
        this.minScreenHeight = minScreenHeight;
    }

    private void applyShrink() {
        this.currentShrink = 1.0F;
        if (this.minScreenWidth <= 0 && this.minScreenHeight <= 0) {
            return;
        }
        // width/height may still hold the virtual size of the last init (clearAndInit without resize)
        this.width = mc.getWindow().getScaledWidth();
        this.height = mc.getWindow().getScaledHeight();
        if (this.width < this.minScreenWidth) {
            this.currentShrink = this.width / (float) this.minScreenWidth;
        }
        if (this.height < this.minScreenHeight) {
            this.currentShrink = Math.min(this.currentShrink, this.height / (float) this.minScreenHeight);
        }
        if (this.currentShrink != 1.0F) {
            this.width = Math.round(this.width / this.currentShrink);
            this.height = Math.round(this.height / this.currentShrink);
        }
    }

    @MustBeInvokedByOverriders
    protected void init0() {
        applyShrink();
        this.x = (this.width - this.backgroundWidth) / 2;
        if (this.height > this.backgroundDefaultHeight + 24) {
            this.backgroundHeight = this.backgroundDefaultHeight;
            this.y = (this.height - this.backgroundHeight) / 2;
        } else {
            this.y = 12;
            this.backgroundHeight = this.height - 24;
        }
    }

    protected void init() {
        super.init();
        init0();
        refreshWidgets();
    }

    public int getWidth() {
        return this.width;
    }

    public int getHeight() {
        return this.height;
    }

    @MustBeInvokedByOverriders
    protected void refreshWidgets() {}

    @Override
    public final void render(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
        if (this.currentShrink == 1.0F) {
            super.render(context, mouseX, mouseY, deltaTicks);
            return;
        }
        context.getMatrices().push();
        context.getMatrices().scale(this.currentShrink, this.currentShrink, 1.0F);
        try {
            super.render(context, (int) (mouseX / this.currentShrink), (int) (mouseY / this.currentShrink), deltaTicks);
        } finally {
            context.getMatrices().pop();
        }
    }

    @Override
    public final boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        mouseX /= this.currentShrink;
        mouseY /= this.currentShrink;
        // call for all children
        Iterator var5 = this.children().iterator();
        Element element;
        do {
            if (!var5.hasNext()) {
                return false;
            }

            element = (Element) var5.next();
            if (element.isMouseOver(mouseX, mouseY)
                    && element.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) {
                return true;
            }
        } while (true);
    }

    protected Draggable draggingElement = null;
    protected int draggingButton = -1;

    @Override
    public final boolean mouseReleased(double mouseX, double mouseY, int button) {
        mouseX = mouseX / this.currentShrink;
        mouseY = mouseY / this.currentShrink;
        if (button == this.draggingButton) {
            // stop dragging here
            releaseDrag(this, mouseX, mouseY);
            this.draggingButton = -1;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    boolean lastFocusedOnChatIMBlocker = false;

    @Override
    public final boolean mouseClicked(double mouseX, double mouseY, int button) {
        mouseX = mouseX / this.currentShrink;
        mouseY = mouseY / this.currentShrink;
        boolean val = false;
        for (Element element : this.children()) {
            if (element.mouseClicked(mouseX, mouseY, button)) {
                this.setFocused(element);
                if (button == 0) {
                    this.setDragging(true);
                }

                val = true;
                break;
            }
        }
        if (button == 0 || button == 1) {
            if (startDrag(this, mouseX, mouseY)) {
                this.draggingButton = button;
            }
        }
        IMBlockerHooks imBlockerHooks = IMBlockerHooks.getInstance();
        if (imBlockerHooks.isEnabled()) {
            if (shouldNotExecuteInInput()) {
                if (!lastFocusedOnChatIMBlocker) {
                    imBlockerHooks.setPreferredState(shouldNotExecuteInInput());
                    lastFocusedOnChatIMBlocker = true;
                    imBlockerHooks.setEnglishState(true);
                }
            } else {
                lastFocusedOnChatIMBlocker = false;
                imBlockerHooks.setPreferredState(false);
            }
        }
        return val;
    }

    public boolean shouldNotExecuteInInput() {
        var focused = this.getFocused();
        return WidgetUtils.isInputing(focused);
    }

    @Override
    public final boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        mouseX = mouseX / this.currentShrink;
        mouseY = mouseY / this.currentShrink;
        return this.draggingElement != null
                && button == this.draggingButton
                && this.draggingElement.mouseDragged(
                        mouseX, mouseY, button, deltaX / this.currentShrink, deltaY / this.currentShrink);
    }

    @Override
    public final boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (super.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
            // we mixin the input field of these
            // it will return tru at keyPressed
        } else if (this.client.options.inventoryKey.matchesKey(keyCode, scanCode)) {
            this.close();
            return true;
        }
        return true;
    }

    public final void renderBackground(DrawContext context, int mouseX, int mouseY, float deltaTicks) {
        if (client.world == null) {
            super.renderBackground(context, mouseX, mouseY, deltaTicks);
        }
    }

    protected final void clearAndInit() {
        super.clearAndInit();
    }

    public final void resetScreen() {
        // schedule refresh
        this.clearAndInit();
        // mc.executeSync(()->this.init(mc,mc.getWindow().getScaledWidth(), mc.getWindow().getScaledHeight()));
    }

    public final void resizeScreen(int width, int height) {
        this.init(MinecraftClient.getInstance(), width, height);
    }

    @Override
    public void appendNarrations(NarrationMessageBuilder builder) {}

    @Override
    public SelectionType getType() {
        return this.isFocused() ? Selectable.SelectionType.FOCUSED : Selectable.SelectionType.NONE;
    }
    // implement our shit interface for dragging
    @Override
    public void releaseDrag(Screen screen, double mouseX, double mouseY) {
        if (draggingElement != null) {
            // stop dragging here
            draggingElement.releaseDrag(this, mouseX, mouseY);
            draggingElement = null;
        }
    }

    @Override
    public boolean startDrag(Screen screen, double mouseX, double mouseY) {
        for (var iter : this.children()) {
            if (iter instanceof Draggable drag && drag.startDrag(this, mouseX, mouseY)) {
                // start drag this element
                draggingElement = drag;
                return true;
            }
        }
        return false;
    }

    public ScreenAccess access() {
        return ScreenAccess.of(this);
    }
}
