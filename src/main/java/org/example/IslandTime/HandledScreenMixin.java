package org.example.islandtime.mixin;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.Slot;
import org.example.islandtime.ConfigManager;
import org.example.islandtime.ExperimentsSolver;
import org.example.islandtime.IslandTimeCommand;
import org.example.islandtime.IslandTimeConfig;
import org.example.islandtime.BackpackNbtParser;
import org.example.islandtime.BackpackHoverHandler;
import org.example.islandtime.FakeSlot;
import org.example.islandtime.FavouriteGuiViewer;
import org.example.islandtime.GuiDebugLog;
import org.example.islandtime.MinionFuelTracker;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = AbstractContainerScreen.class, priority = 1100)
public class HandledScreenMixin {

    @Shadow @Nullable protected Slot hoveredSlot;
    @Shadow protected int leftPos;
    @Shadow protected int topPos;

    @Unique @Nullable private Slot islandtime$savedSlot = null;

    @Unique
    private static boolean islandtime$shouldBlockMouseInput() {
        return FavouriteGuiViewer.isActive() || BackpackHoverHandler.isFrozen();
    }

    // -------------------------------------------------------------------------
    // Overlay update — runs once per frame AFTER vanilla has written hoveredSlot.
    //
    // This used to hook the TAIL of extractRenderState, but the recipe-book
    // screens (the plain player inventory, crafting table, furnaces, ...) override
    // extractRenderState WITHOUT calling the AbstractContainerScreen version, so
    // that hook never ran for them: no backpack preview in the inventory GUI, and
    // any state left behind by another screen was never cleaned up (which kept the
    // vanilla tooltip cancelled below). extractTooltip is invoked by every
    // container screen right after the slots are drawn, so we hook that instead.
    // -------------------------------------------------------------------------

    @Unique
    private void islandtime$updateOverlays(GuiGraphicsExtractor context, int mouseX, int mouseY) {

        // ── FavouriteGuiViewer active (overlay on top of a AbstractContainerScreen) ──
        if (FavouriteGuiViewer.isActive()) {
            FavouriteGuiViewer.render(context, mouseX, mouseY);

            ItemStack viewerHovered = FavouriteGuiViewer.getHoveredItem();

            // Remap hoveredSlot so keybinding mods (e.g. Firmament) read the
            // correct item rather than whatever happens to be under the cursor
            // in the underlying AbstractContainerScreen.
            hoveredSlot = viewerHovered.isEmpty() ? null : new FakeSlot(viewerHovered);

            // Frozen backpack inside the viewer takes priority
            if (BackpackHoverHandler.isFrozen()) {
                BackpackHoverHandler.drawFrozen(context, mouseX, mouseY);
                return;
            }

            // Backpack hover for items within the viewer
            if (!viewerHovered.isEmpty() && BackpackNbtParser.hasBackpackData(viewerHovered)) {
                AbstractContainerScreen<?> self = (AbstractContainerScreen<?>) (Object) this;
                BackpackHoverHandler.onBackpackHovered(viewerHovered, context, mouseX, mouseY, self);
            } else {
                BackpackHoverHandler.clearHovered();
            }
            return;
        }

        // ── Frozen backpack (standalone, no viewer) ────────────────────────
        if (BackpackHoverHandler.isFrozen()) {
            hoveredSlot = null;
            BackpackHoverHandler.drawFrozen(context, mouseX, mouseY);
            return;
        }

        // ── Suppression: mouse hasn't moved since unfreeze ─────────────────
        if (BackpackHoverHandler.isFocusedSlotSuppressed(mouseX, mouseY)) {
            hoveredSlot = null;
            return;
        }

        // ── Normal backpack hover ──────────────────────────────────────────
        if (hoveredSlot == null) {
            BackpackHoverHandler.clearHovered();
            return;
        }

        ItemStack stack = hoveredSlot.getItem();
        if (stack.isEmpty() || !BackpackNbtParser.hasBackpackData(stack)) {
            BackpackHoverHandler.clearHovered();
            return;
        }

        AbstractContainerScreen<?> self = (AbstractContainerScreen<?>) (Object) this;
        BackpackHoverHandler.onBackpackHovered(stack, context, mouseX, mouseY, self);
    }

    // -------------------------------------------------------------------------
    // Slots may show a remembered Superpairs card, but only while the screen is being drawn
    // -------------------------------------------------------------------------

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void islandtime$drawingStarts(GuiGraphicsExtractor context, int mouseX, int mouseY, float partialTick,
                                          CallbackInfo ci) {
        ExperimentsSolver.setDrawingScreen(true);
    }

    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void islandtime$drawingEnds(GuiGraphicsExtractor context, int mouseX, int mouseY, float partialTick,
                                        CallbackInfo ci) {
        ExperimentsSolver.setDrawingScreen(false);
    }

    // -------------------------------------------------------------------------
    // Update the overlays, then suppress the vanilla tooltip while one is active
    // -------------------------------------------------------------------------

    @Inject(method = "extractTooltip", at = @At("HEAD"), cancellable = true)
    private void islandtime$cancelTooltipForBackpack(GuiGraphicsExtractor context,
                                                     int mouseX, int mouseY,
                                                     CallbackInfo ci) {
        MinionFuelTracker.renderFuelSyncBar(context, (AbstractContainerScreen<?>) (Object) this, leftPos, topPos);
        ExperimentsSolver.render(context, (AbstractContainerScreen<?>) (Object) this, leftPos, topPos, mouseX, mouseY);
        islandtime$updateOverlays(context, mouseX, mouseY);

        if (FavouriteGuiViewer.isActive() || BackpackHoverHandler.hasBackpackHovered()
                || ExperimentsSolver.hidesTooltips((AbstractContainerScreen<?>) (Object) this, hoveredSlot)) {
            ci.cancel();
        }
    }

    // -------------------------------------------------------------------------
    // Block mouse clicks / drag / scroll while frozen or viewer active
    // -------------------------------------------------------------------------

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void islandtime$blockClickWhileFrozen(MouseButtonEvent event,
                                                  boolean doubleClick,
                                                  CallbackInfoReturnable<Boolean> cir) {
        boolean blocked = islandtime$shouldBlockMouseInput();
        if (GuiDebugLog.isActive()) {
            GuiDebugLog.onRawClick(this.hoveredSlot, event.button(), event.modifiers(), doubleClick, blocked);
        }
        if (blocked) {
            cir.setReturnValue(true);
            cir.cancel();
        }
    }

    @Inject(method = "mouseDragged", at = @At("HEAD"), cancellable = true)
    private void islandtime$blockDragWhileViewerActive(MouseButtonEvent event,
                                                       double dx, double dy,
                                                       CallbackInfoReturnable<Boolean> cir) {
        if (islandtime$shouldBlockMouseInput()) {
            cir.setReturnValue(true);
            cir.cancel();
        }
    }

    @Inject(method = "mouseScrolled", at = @At("HEAD"), cancellable = true)
    private void islandtime$blockScrollWhileViewerActive(double mouseX, double mouseY,
                                                         double horizontalAmount, double verticalAmount,
                                                         CallbackInfoReturnable<Boolean> cir) {
        if (islandtime$shouldBlockMouseInput()) {
            cir.setReturnValue(true);
            cir.cancel();
        }
    }

    // -------------------------------------------------------------------------
    // Key handling
    // -------------------------------------------------------------------------

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void islandtime$beforeKeyPressed(KeyEvent event,
                                             CallbackInfoReturnable<Boolean> cir) {
        if (GuiDebugLog.isActive()) GuiDebugLog.onKey(event.key(), this.hoveredSlot);

        // ── Copy Skin from hovered item keybind ──────────────────────────────
        IslandTimeConfig cfg = ConfigManager.getConfig();
        if (cfg != null && cfg.accounts.setSkinKeybind > 0 && event.key() == cfg.accounts.setSkinKeybind) {
            Slot slot = this.hoveredSlot;
            if (slot != null && !slot.getItem().isEmpty()) {
                IslandTimeCommand.setSkinFromItem(Minecraft.getInstance(), slot.getItem());
                cir.setReturnValue(true);
                cir.cancel();
                return;
            }
        }
        if (cfg != null && cfg.misc.copySkinKeybindEnabled) {
            int copySkinKey = cfg.misc.copySkinKeybind;
            if (copySkinKey != 0 && event.key() == copySkinKey) {
                Slot slot = this.hoveredSlot;
                if (slot != null && !slot.getItem().isEmpty()) {
                    IslandTimeCommand.copySkinFromItem(Minecraft.getInstance(), slot.getItem());
                    cir.setReturnValue(true);
                    cir.cancel();
                    return;
                }
            }
        }

        // ── FavouriteGuiViewer active ──────────────────────────────────────
        if (FavouriteGuiViewer.isActive()) {
            boolean ePressed = InputConstants.isKeyDown(InputConstants.KEY_E);

            // Frozen backpack on top of the viewer — E/ESC unfreezes
            if (BackpackHoverHandler.isFrozen()) {
                if (ePressed || event.key() == InputConstants.KEY_ESCAPE) {
                    BackpackHoverHandler.requestUnfreeze();
                    cir.setReturnValue(true);
                    cir.cancel();
                    return;
                }
                // Remap hoveredSlot so Firmament sees the backpack-overlay hovered item
                ItemStack overlayItem = BackpackHoverHandler.getOverlayHoveredItem();
                if (!overlayItem.isEmpty()) {
                    islandtime$savedSlot = hoveredSlot;
                    hoveredSlot = new FakeSlot(overlayItem);
                }
                // ── Do NOT cancel ──────────────────────────────────────────
                // Letting the event fall through means mods like Firmament
                // (which inject into keyPressed at their own priority) can see
                // the key with hoveredSlot already remapped to the right item.
                // The TAIL inject below restores hoveredSlot afterwards.
                return;
            }

            // Close the viewer on E or ESC
            if (ePressed || event.key() == InputConstants.KEY_ESCAPE) {
                FavouriteGuiViewer.close();
                cir.setReturnValue(true);
                cir.cancel();
                return;
            }

            // SHIFT → freeze/inspect a backpack that is currently being previewed
            boolean shiftPressed = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT)
                                || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
            if (shiftPressed && BackpackHoverHandler.isShowingOverlay()) {
                BackpackHoverHandler.freeze();
                cir.setReturnValue(true);
                cir.cancel();
                return;
            }

            // For all other keys (e.g. Firmament Ctrl+C copy):
            // hoveredSlot was already remapped to the viewer-hovered item in the
            // render TAIL, so Firmament will read the correct item.
            // We deliberately do NOT cancel here — the event falls through to
            // any other mods that inject into keyPressed.
            // Vanilla AbstractContainerScreen slot operations are safe because the FakeSlot
            // blocks all mutations (canInsert/canTakeItems return false).
            return;
        }

        // ── Standalone frozen backpack (no viewer) ─────────────────────────
        if (BackpackHoverHandler.isFrozen()) {
            boolean ePressed = InputConstants.isKeyDown(InputConstants.KEY_E);
            if (ePressed || event.key() == InputConstants.KEY_ESCAPE) {
                BackpackHoverHandler.requestUnfreeze();
                cir.setReturnValue(true);
                cir.cancel();
                return;
            }

            ItemStack overlayItem = BackpackHoverHandler.getOverlayHoveredItem();
            if (!overlayItem.isEmpty()) {
                islandtime$savedSlot = hoveredSlot;
                hoveredSlot = new FakeSlot(overlayItem);
            }
            return;
        }

        // ── Normal backpack overlay — SHIFT freezes it ─────────────────────
        boolean shiftPressed = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT)
                            || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
        if (shiftPressed && BackpackHoverHandler.isShowingOverlay()) {
            BackpackHoverHandler.freeze();
            cir.setReturnValue(true);
            cir.cancel();
            return;
        }

        ItemStack overlayItem = BackpackHoverHandler.getOverlayHoveredItem();
        if (!overlayItem.isEmpty()) {
            islandtime$savedSlot = hoveredSlot;
            hoveredSlot = new FakeSlot(overlayItem);
        }
    }

    @Inject(method = "keyPressed", at = @At("TAIL"))
    private void islandtime$afterKeyPressed(KeyEvent event,
                                            CallbackInfoReturnable<Boolean> cir) {
        if (islandtime$savedSlot != null) {
            hoveredSlot = islandtime$savedSlot;
            islandtime$savedSlot = null;
        }
    }

}
