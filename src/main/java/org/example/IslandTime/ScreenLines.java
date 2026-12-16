package org.example.islandtime;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import org.joml.Matrix3x2fStack;

/** Straight lines in a GUI, which the game has no call for: a thin rectangle, turned and moved into place. */
final class ScreenLines {

    private ScreenLines() {}

    static void draw(GuiGraphicsExtractor context, float x1, float y1, float x2, float y2, int argb, int thickness) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        int length = Math.round((float) Math.hypot(dx, dy));
        if (length < 1) return;

        Matrix3x2fStack pose = context.pose();
        pose.pushMatrix();
        pose.translate(x1, y1);
        pose.rotate((float) Math.atan2(dy, dx));
        int above = thickness / 2;
        context.fill(0, -above, length, thickness - above, argb);
        pose.popMatrix();
    }
}
