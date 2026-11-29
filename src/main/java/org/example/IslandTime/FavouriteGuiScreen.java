package org.example.islandtime;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.chat.Component;

/**
 * Standalone screen that renders the FavouriteGuiViewer overlay.
 * Used when the viewer is opened outside of a AbstractContainerScreen context
 * (e.g., from chat or the world).
 *
 * Mouse click and scroll blocking is handled globally by MouseMixin,
 * so we only need to override the methods that exist on Screen.
 */
public class FavouriteGuiScreen extends Screen {

    public FavouriteGuiScreen() {
        super(Component.empty());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta) {
        FavouriteGuiViewer.render(context, mouseX, mouseY);

        if (BackpackHoverHandler.isFrozen()) {
            BackpackHoverHandler.drawFrozen(context, mouseX, mouseY);
        } else {
            ItemStack hoveredItem = FavouriteGuiViewer.getHoveredItem();
            if (!hoveredItem.isEmpty() && BackpackNbtParser.hasBackpackData(hoveredItem)) {
                BackpackHoverHandler.onBackpackHovered(hoveredItem, context, mouseX, mouseY);
            } else {
                BackpackHoverHandler.clearHovered();
            }
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (BackpackHoverHandler.isFrozen()) {
            boolean ePressed = InputConstants.isKeyDown(InputConstants.KEY_E);
            if (ePressed || event.key() == InputConstants.KEY_ESCAPE) {
                BackpackHoverHandler.requestUnfreeze();
            }
            return true;
        }

        boolean ePressed = InputConstants.isKeyDown(InputConstants.KEY_E);
        if (ePressed || event.key() == InputConstants.KEY_ESCAPE) {
            this.onClose();
            return true;
        }

        boolean shiftPressed = InputConstants.isKeyDown(InputConstants.KEY_LSHIFT)
                            || InputConstants.isKeyDown(InputConstants.KEY_RSHIFT);
        if (shiftPressed && BackpackHoverHandler.isShowingOverlay()) {
            BackpackHoverHandler.freeze();
            return true;
        }

        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        return true;
    }

    @Override
    public void removed() {
        FavouriteGuiViewer.close();
        BackpackHoverHandler.clearHovered();
    }
}
