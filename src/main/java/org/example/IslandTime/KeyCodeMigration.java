package org.example.islandtime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Minecraft 26.3 swapped GLFW for SDL, so a key code means something else. Keybinds saved by earlier versions hold
 * GLFW codes; they are converted to SDL scancodes (what the game and MoulConfig use now) once, before the config is
 * loaded. {@link #MARKER} records that it has been done, so it only ever runs once per file.
 */
final class KeyCodeMigration {
    static final String MARKER = "keyCodeScheme";
    /** The value of {@link #MARKER} once key codes are SDL scancodes. */
    static final int SDL = 1;

    /** Category and field name of every keybind setting. */
    private static final String[][] KEYBINDS = {
            {"misc", "copySkinKeybind"},
            {"playerList", "copyChatKeybind"},
            {"accounts", "setSkinKeybind"},
            {"waila", "keybind"}
    };

    private KeyCodeMigration() {
    }

    /**
     * Converts the saved keybinds in {@code root}. Only keys that were saved are touched, since the ones that
     * weren't take the defaults, which are already SDL.
     *
     * @return whether the config was migrated
     */
    static boolean apply(JsonObject root) {
        if (root == null || root.has(MARKER)) return false;

        for (String[] keybind : KEYBINDS) {
            JsonElement category = root.get(keybind[0]);
            if (category == null || !category.isJsonObject()) continue;
            JsonObject settings = category.getAsJsonObject();
            JsonElement value = settings.get(keybind[1]);
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                settings.addProperty(keybind[1], fromGlfw(value.getAsInt()));
            }
        }
        root.addProperty(MARKER, SDL);
        return true;
    }

    /** The SDL scancode of a GLFW key code, or -1 (unbound) for a key with no counterpart. 0 and -1 stay unbound. */
    static int fromGlfw(int key) {
        if (key <= 0) return key;
        if (key >= 65 && key <= 90) return key - 65 + 4; // A-Z
        if (key >= 49 && key <= 57) return key - 49 + 30; // 1-9
        if (key == 48) return 39; // 0
        if (key >= 290 && key <= 301) return key - 290 + 58; // F1-F12
        if (key >= 302 && key <= 313) return key - 302 + 104; // F13-F24
        if (key == 320) return 98; // keypad 0
        if (key >= 321 && key <= 329) return key - 321 + 89; // keypad 1-9
        return switch (key) {
            case 32 -> 44; // space
            case 39 -> 52; // '
            case 44 -> 54; // ,
            case 45 -> 45; // -
            case 46 -> 55; // .
            case 47 -> 56; // /
            case 59 -> 51; // ;
            case 61 -> 46; // =
            case 91 -> 47; // [
            case 92 -> 49; // backslash
            case 93 -> 48; // ]
            case 96 -> 53; // `
            case 256 -> 41; // escape
            case 257 -> 40; // enter
            case 258 -> 43; // tab
            case 259 -> 42; // backspace
            case 260 -> 73; // insert
            case 261 -> 76; // delete
            case 262 -> 79; // right
            case 263 -> 80; // left
            case 264 -> 81; // down
            case 265 -> 82; // up
            case 266 -> 75; // page up
            case 267 -> 78; // page down
            case 268 -> 74; // home
            case 269 -> 77; // end
            case 280 -> 57; // caps lock
            case 281 -> 71; // scroll lock
            case 282 -> 83; // num lock
            case 283 -> 70; // print screen
            case 284 -> 72; // pause
            case 330 -> 99; // keypad .
            case 331 -> 84; // keypad /
            case 332 -> 85; // keypad *
            case 333 -> 86; // keypad -
            case 334 -> 87; // keypad +
            case 335 -> 88; // keypad enter
            case 336 -> 103; // keypad =
            case 340 -> 225; // left shift
            case 341 -> 224; // left control
            case 342 -> 226; // left alt
            case 343 -> 227; // left super
            case 344 -> 229; // right shift
            case 345 -> 228; // right control
            case 346 -> 230; // right alt
            case 347 -> 231; // right super
            default -> -1;
        };
    }
}
