package com.terantic.mnapfixes.mixin;

import java.util.List;
import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.gui.block.GuiLodestarV2;
import com.mna.gui.widgets.lodestar.LodestarGroup;
import com.mna.gui.widgets.lodestar.LodestarNode;
import com.mojang.blaze3d.platform.Window;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;

@Mixin(value = GuiLodestarV2.class, remap = false)
public abstract class GuiLodestarV2Mixin {
    
    @Shadow 
    private List<LodestarNode> nodes;

    @Shadow 
    private List<LodestarGroup> nodeGroups;

    @Shadow 
    abstract Optional<GuiEventListener> getNodeAt(double mouseX, double mouseY);

    private static double mnapfixes$toNodeSpace(double screenCoord) {
        return (int) (screenCoord / GuiLodestarV2.Zoom);
    }

    @Inject(method = "recenterView", at = @At("HEAD"), cancellable = true)
    private void mnapfixes$recenterOnStage(CallbackInfo ci) {
        
        if (nodes.isEmpty() && nodeGroups.isEmpty())
            return;

        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;

        for (LodestarNode node : nodes) {
            minX = Math.min(minX, node.getX());
            minY = Math.min(minY, node.getY());
            maxX = Math.max(maxX, node.getX() + node.getWidth());
            maxY = Math.max(maxY, node.getY() + node.getHeight());
        }
        for (LodestarGroup group : nodeGroups) {
            minX = Math.min(minX, group.getX());
            minY = Math.min(minY, group.getY());
            maxX = Math.max(maxX, group.getX() + group.getWidth());
            maxY = Math.max(maxY, group.getY() + group.getHeight());
        }
        
        int boxCenterX = (minX + maxX) / 2;
        int boxCenterY = (minY + maxY) / 2;

        AbstractContainerScreen<?> screen = (AbstractContainerScreen<?>) (Object) this;
        float zoom = GuiLodestarV2.Zoom;
        int targetX = (int) ((screen.getGuiLeft() + GuiLodestarV2.MAIN_WIDTH / 2) / zoom);
        int targetY = (int) ((screen.getGuiTop() + GuiLodestarV2.MAIN_HEIGHT / 2) / zoom);

        int shiftX = targetX - boxCenterX;
        int shiftY = targetY - boxCenterY;

        MNapBase.LOGGER.debug("recenterView: zoom={} box=({},{})..({},{}) target=({},{}) shift=({},{})",
            zoom, minX, minY, maxX, maxY, targetX, targetY, shiftX, shiftY);    
        
        for (LodestarNode node : nodes) {
            node.setX(node.getX() + shiftX);
            node.setY(node.getY() + shiftY);
        }
        for (LodestarGroup group : nodeGroups) {
            group.setX(group.getX() + shiftX);
            group.setY(group.getY() + shiftY);
        }

        ci.cancel();
    }
    @WrapOperation(
    method = "renderNodes",
    at = @At(value = "INVOKE",
            target = "Lcom/mna/gui/block/GuiLodestarV2;getChildAt(DD)Ljava/util/Optional;",
            remap = true))
    private Optional<GuiEventListener> mnapfixes$previewNodeAt(GuiLodestarV2 screen, double mouseX, double mouseY,
            Operation<Optional<GuiEventListener>> original ) {
                return getNodeAt(mnapfixes$toNodeSpace(mnapfixes$exactMouseX()), mnapfixes$toNodeSpace(mnapfixes$exactMouseY()));
    }
    @WrapOperation(
        method = "renderNodes",
        at = @At(value = "INVOKE",
                 target = "Lcom/mna/gui/widgets/lodestar/LodestarNode;getSubWidgetAt(DD)I"))
    private int mnapfixes$previewPinAt(LodestarNode node, double mouseX, double mouseY,
            Operation<Integer> original) {
                return original.call(node, mnapfixes$toNodeSpace(mnapfixes$exactMouseX()), mnapfixes$toNodeSpace(mnapfixes$exactMouseY()));
    }

    private static double mnapfixes$exactMouseX() {
        Minecraft mc = Minecraft.getInstance();
        Window window = mc.getWindow();
        return mc.mouseHandler.xpos() * (double) window.getGuiScaledWidth() / (double) window.getScreenWidth();
    }

    private static double mnapfixes$exactMouseY() {
        Minecraft mc = Minecraft.getInstance();
        Window window = mc.getWindow();
        return mc.mouseHandler.ypos() * (double) window.getGuiScaledHeight() / (double) window.getScreenHeight();
    }
}
