package org.example.islandtime;

import net.minecraft.client.gui.Font;

import java.util.regex.Pattern;

/** Measures how wide a sign line will look once the server has turned its {@code &} codes into formatting. */
public final class SignTextWidth {

    private static final Pattern AMPERSAND_CODE = Pattern.compile("&([0-9a-fA-Fk-oK-OrR])");

    private SignTextWidth() {
    }

    /**
     * Width in pixels of {@code text}. With {@code ampersandCodes}, {@code &a}-style codes become section-sign
     * codes, which the font measures as zero width and which switch bold on and off.
     */
    public static int width(Font font, String text, boolean ampersandCodes) {
        String shown = ampersandCodes ? AMPERSAND_CODE.matcher(text).replaceAll("\u00a7$1") : text;
        return font.width(shown);
    }
}
