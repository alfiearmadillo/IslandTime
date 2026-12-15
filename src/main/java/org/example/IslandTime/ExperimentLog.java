package org.example.islandtime;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

/**
 * {@code /it experimentlog}: records the next Experimentation Table game that is played, so a solver that
 * misbehaves can be looked at afterwards. It is {@link GuiDebugLog} (every slot change, server packet and
 * click, with full item data) started when a game screen opens and stopped when the experiment screens
 * are left, plus what the solver itself made of the board and of each click, so the two can be compared
 * line by line: "the log shows the pad lit at +4210 ms, but the solver's sequence never got it".
 */
public final class ExperimentLog {

    private enum State { OFF, ARMED, RECORDING }

    private static final String PREFIX = "[IslandTime] ";

    private static State state = State.OFF;
    // Whether this class started the underlying log, and so is the one to stop it
    private static boolean startedLog;
    private static String lastSolverLine = "";

    private ExperimentLog() {}

    public static boolean isRecording() {
        return state == State.RECORDING;
    }

    /** Waits for the next game screen to open, then records until the experiment screens are left. */
    static void arm(Minecraft client) {
        if (state == State.RECORDING) {
            send(client, "Already recording this game to " + GuiDebugLog.currentFile(), ChatFormatting.YELLOW);
            return;
        }
        state = State.ARMED;
        send(client, "Armed: the next Chronomatron, Ultrasequencer or Superpairs game you open will be recorded, "
                + "and the log is saved when you leave the experiment screens.", ChatFormatting.GREEN);
        send(client, "Play it as usual, and note the round you went wrong on. /it experimentlog stop saves it early.",
                ChatFormatting.GRAY);
    }

    static void stop(Minecraft client) {
        if (state == State.OFF) {
            send(client, "The experiment log is not armed or recording.", ChatFormatting.YELLOW);
            return;
        }
        if (state == State.ARMED) {
            state = State.OFF;
            send(client, "Disarmed. Nothing was recorded.", ChatFormatting.YELLOW);
            return;
        }
        finish(client, "stopped by command");
    }

    static void status(Minecraft client) {
        switch (state) {
            case OFF -> send(client, "Not armed. Use /it experimentlog, then open a game.", ChatFormatting.GRAY);
            case ARMED -> send(client, "Armed, waiting for a Chronomatron, Ultrasequencer or Superpairs game to open.",
                    ChatFormatting.GREEN);
            case RECORDING -> send(client, GuiDebugLog.status(), ChatFormatting.GREEN);
        }
    }

    static void note(Minecraft client, String text) {
        if (state != State.RECORDING) {
            send(client, "Nothing is being recorded. Arm it with /it experimentlog and open a game first.",
                    ChatFormatting.YELLOW);
            return;
        }
        GuiDebugLog.note(text);
        send(client, "Noted.", ChatFormatting.GRAY);
    }

    /**
     * Called every time the solver looks at the screen.
     *
     * @param title the title of the open container screen, or null when no container screen is open
     */
    static void update(Minecraft client, String title) {
        if (state == State.OFF) return;
        String lower = title == null ? "" : title.toLowerCase(Locale.ROOT);
        boolean isGame = lower.startsWith("chronomatron (") || lower.startsWith("ultrasequencer (")
                || lower.startsWith("superpairs (");

        if (state == State.ARMED) {
            if (isGame) begin(client, title);
            return;
        }

        if (!GuiDebugLog.isActive()) {
            state = State.OFF;
            send(client, "The recording was stopped by something else; the experiment log has ended.", ChatFormatting.YELLOW);
            return;
        }
        // The stakes, the game, "Experiment Over" and the table itself all have "experiment" or a game name in
        // their title, so the recording runs from the game to the end of the whole experiment
        boolean stillInExperiment = lower.contains("experiment") || lower.startsWith("chronomatron")
                || lower.startsWith("ultrasequencer") || lower.startsWith("superpairs");
        if (!stillInExperiment) finish(client, title == null ? "screen closed" : "left the experiment screens");
    }

    private static void begin(Minecraft client, String title) {
        startedLog = false;
        if (!GuiDebugLog.isActive()) {
            try {
                GuiDebugLog.start();
                startedLog = true;
            } catch (IOException | RuntimeException e) {
                state = State.OFF;
                send(client, "Could not start the experiment log: " + e, ChatFormatting.RED);
                return;
            }
        }
        state = State.RECORDING;
        lastSolverLine = "";
        IslandTimeConfig config = ConfigManager.getConfig();
        GuiDebugLog.note("experiment log: game screen \"" + title + "\" opened"
                + (config == null ? "" : " settings{enabled=" + config.experiments.enabled
                + " middleClick=" + config.experiments.useMiddleClick
                + " preventMisclicks=" + config.experiments.preventMisclicks + "}"));
        send(client, "Recording this game to " + GuiDebugLog.currentFile(), ChatFormatting.GREEN);
    }

    private static void finish(Minecraft client, String reason) {
        state = State.OFF;
        Path file = GuiDebugLog.currentFile();
        if (startedLog) GuiDebugLog.stop("experiment log: " + reason);
        startedLog = false;
        send(client, "Experiment log saved to " + file + " (" + reason + ")", ChatFormatting.GREEN);
    }

    /** One line about what the solver made of the board. Repeats of the previous line are not written again. */
    static void solver(String line) {
        if (state != State.RECORDING || line.equals(lastSolverLine)) return;
        lastSolverLine = line;
        GuiDebugLog.tracker("SOLVER " + line);
    }

    /** One line about a click or a decision, always written. */
    public static void event(String line) {
        if (state == State.RECORDING) GuiDebugLog.tracker("SOLVER " + line);
    }

    private static void send(Minecraft client, String message, ChatFormatting colour) {
        if (client.player == null) return;
        client.player.sendSystemMessage(Component.literal(PREFIX + message).withStyle(colour));
    }
}
