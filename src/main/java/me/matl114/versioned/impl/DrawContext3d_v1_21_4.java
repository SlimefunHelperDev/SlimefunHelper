package me.matl114.versioned.impl;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.VertexSorter;
import me.matl114.versioned.api.VDrawContext3d;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.DiffuseLighting;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.item.ItemStack;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

/**
 * Draws GUI elements directly on the supplied world-facing plane.
 *
 * <p>The plane is part of the projection matrix, the matrix stack of this context stays in GUI space. So the GUI
 * lighting is independent of the view, and the GUI z only orders the layers instead of moving them in the world.
 *
 * <p>Flat elements cover each other in draw order, only the faces of an item are compared by depth. Elements with the
 * same z would flicker on a tilted plane otherwise, because their interpolated depth differs by rounding.
 *
 * <p>The render state is changed from the constructor until {@link #render()}, only one context can be active.
 */
public final class DrawContext3d_v1_21_4 extends DrawContext implements VDrawContext3d {
    /** Clip space depth of one GUI z unit. */
    private static final float DEPTH_PER_Z = 0.0005F;

    @Nullable
    private static DrawContext3d_v1_21_4 active;

    private final Matrix4f projection;
    private final VertexSorter vertexSorting;
    private final boolean depthMask;

    public DrawContext3d_v1_21_4(MatrixStack matrices) {
        super(
                MinecraftClient.getInstance(),
                MinecraftClient.getInstance().getBufferBuilders().getEntityVertexConsumers());
        // before reading the state below, or a leaked state would be saved
        restoreLeaked();
        // submit pending world draws before the state changes
        getVertexConsumers().draw();
        this.projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        this.vertexSorting = RenderSystem.getVertexSorting();
        this.depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

        Matrix4f plane = new Matrix4f(this.projection)
                .mul(RenderSystem.getModelViewMatrix())
                .mul(matrices.peek().getPositionMatrix());
        // GUI z does not contribute to x, y and w, it only changes the depth
        plane.m20(0.0F).m21(0.0F).m22(-DEPTH_PER_Z).m23(0.0F);

        active = this;
        RenderSystem.getModelViewStack().pushMatrix().identity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(plane, VertexSorter.BY_Z);
        DiffuseLighting.enableGuiDepthLighting();
        // RenderUtils.startDrawVirtual bypasses the RenderSystem cache, so set both the cache and the real state
        RenderSystem.enableDepthTest();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        RenderSystem.depthMask(true);
        GL11.glDepthMask(true);
        // textures are drawn immediately with the current blend state instead of the one of a layer
        RenderSystem.enableBlend();
        GL11.glEnable(GL11.GL_BLEND);
        RenderSystem.defaultBlendFunc();
        // visible through walls, but block items still need the depth test for their own faces
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, MinecraftClient.IS_SYSTEM_MAC);
        ignoreDepth();
    }

    /**
     * Textures use the current state. The GUI layers request LEQUAL, which is what the RenderSystem cache already contains, so they do not override the
     * real state set here.
     */
    private static void ignoreDepth() {
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        GL11.glDepthFunc(GL11.GL_ALWAYS);
    }

    private static void compareDepth() {
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
    }

    private void drawWithDepth(Runnable drawItem) {
        // submit the flat elements below the item first
        draw();
        compareDepth();
        try {
            // vanilla submits the item before it returns
            drawItem.run();
        } finally {
            ignoreDepth();
        }
    }

    @Override
    public void drawItem(ItemStack stack, int x, int y) {
        drawWithDepth(() -> super.drawItem(stack, x, y));
    }

    @Override
    public void drawItem(ItemStack stack, int x, int y, int seed) {
        drawWithDepth(() -> super.drawItem(stack, x, y, seed));
    }

    @Override
    public void drawItem(ItemStack stack, int x, int y, int seed, int z) {
        drawWithDepth(() -> super.drawItem(stack, x, y, seed, z));
    }

    @Override
    public void drawItem(LivingEntity entity, ItemStack stack, int x, int y, int seed) {
        drawWithDepth(() -> super.drawItem(entity, stack, x, y, seed));
    }

    // drawItemWithoutEntity(stack, x, y) delegates to this one
    @Override
    public void drawItemWithoutEntity(ItemStack stack, int x, int y, int seed) {
        drawWithDepth(() -> super.drawItemWithoutEntity(stack, x, y, seed));
    }

    @Override
    public void render() {
        try {
            draw();
        } finally {
            restoreLeaked();
            // back to the state of RenderUtils.startDrawVirtual, which does not touch the cache either
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(depthMask);
            GL11.glEnable(GL11.GL_BLEND);
        }
    }

    /** Restores the state of a context which is still active. Does nothing if there is none. */
    public static void restoreLeaked() {
        DrawContext3d_v1_21_4 context = active;
        if (context == null) return;
        active = null;
        RenderSystem.setProjectionMatrix(context.projection, context.vertexSorting);
        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.applyModelViewMatrix();
        compareDepth();
        RenderSystem.depthMask(true);
        GL11.glDepthMask(true);
        RenderSystem.disableBlend();
        GL11.glDisable(GL11.GL_BLEND);
        // same choice as WorldRenderer; the names are misleading, both set level lights
        if (MinecraftClient.getInstance().world.getDimensionEffects().isDarkened()) {
            DiffuseLighting.enableForLevel();
        } else {
            DiffuseLighting.disableForLevel();
        }
    }

    @Override
    public DrawContext cast() {
        return this;
    }
}
