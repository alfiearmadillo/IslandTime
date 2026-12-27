package org.example.islandtime;

import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * {@code /it altarlog}: a passive, read-only record of Draconic Altar sacrifices, kept so the roll sequence
 * can be analysed offline (is it seeded? is it a plain {@code java.util.Random}?). It only reads chat and
 * nothing is predicted or shown in game. The one thing it sends is a single ping probe (see
 * {@link PingTracker}) per sacrifice, so each roll can be matched to the connection's real latency.
 *
 * <p>Only game chat lines that mention the altar or its rewards are written, each with a millisecond
 * timestamp, the item held when the line arrived, and the last non-empty item held before it (the
 * sacrificed item may already be used up by then). Other chat is not recorded. A {@code PING} line follows
 * each sacrifice once the server has answered the probe.
 */
public final class AltarLog {

    private static final Path LOG_DIR = Paths.get("config", "IslandTime", "altar-log");
    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final Pattern RELEVANT = Pattern.compile(
            "sacrific|draconic|dragon essence|dragon fragment|ritual residue|summoning eye|dragon horn|ender pearl",
            Pattern.CASE_INSENSITIVE);
    private static final String PREFIX = "[IslandTime] ";

    private static final Object LOCK = new Object();
    private static BufferedWriter writer;
    private static Path file;
    private static int lines;
    private static String lastHeld = "empty";

    private AltarLog() {}

    public static void register() {
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) onMessage(message.getString());
        });
    }

    static boolean isActive() {
        synchronized (LOCK) {
            return writer != null;
        }
    }

    public static void tick(Minecraft client) {
        if (!isActive() || client.player == null) return;
        ItemStack held = client.player.getMainHandItem();
        if (!held.isEmpty()) lastHeld = describe(held);
    }

    private static String describe(ItemStack stack) {
        String id = ItemIdentity.skyBlockId(stack);
        return stack.getCount() + "x " + (id == null ? "?" : id) + " \"" + stack.getHoverName().getString() + "\"";
    }

    private static void onMessage(String text) {
        if (!isActive() || text == null || text.startsWith(PREFIX) || !RELEVANT.matcher(text).find()) return;
        Minecraft client = Minecraft.getInstance();
        String now = client.player == null ? "empty" : describe(client.player.getMainHandItem());
        write("CHAT\theld=" + now + "\tlastHeld=" + lastHeld + "\t" + text.replace('\n', ' ').replace('\t', ' '));
        if (text.startsWith("SACRIFICE!")) PingTracker.probe(rtt -> write("PING\trtt=" + rtt + "ms"));
    }

    static void start(Minecraft client) {
        synchronized (LOCK) {
            if (writer != null) {
                send(client, "Already logging to " + file, ChatFormatting.YELLOW);
                return;
            }
            try {
                Files.createDirectories(LOG_DIR);
                file = LOG_DIR.resolve("altar-" + LocalDateTime.now().format(FILE_STAMP) + ".tsv").toAbsolutePath();
                writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
                lines = 0;
                lastHeld = "empty";
            } catch (IOException | RuntimeException e) {
                writer = null;
                send(client, "Could not start the altar log: " + e, ChatFormatting.RED);
                return;
            }
        }
        write("START\t" + System.currentTimeMillis() + "\tcolumns: epochMs, nanoTime, type, details");
        send(client, "Logging Draconic Altar messages to " + file, ChatFormatting.GREEN);
        send(client, "Sacrifice as usual. /it altarlog stop saves it. Only altar-related chat lines are written.",
                ChatFormatting.GRAY);
    }

    static void stop(Minecraft client) {
        Path saved;
        int count;
        synchronized (LOCK) {
            if (writer == null) {
                send(client, "The altar log is not running.", ChatFormatting.YELLOW);
                return;
            }
            try {
                writer.close();
            } catch (IOException ignored) {
            }
            writer = null;
            saved = file;
            count = lines;
        }
        send(client, "Altar log saved to " + saved + " (" + count + " lines)", ChatFormatting.GREEN);
    }

    static void status(Minecraft client) {
        synchronized (LOCK) {
            if (writer == null) {
                send(client, "Not logging. Use /it altarlog start.", ChatFormatting.GRAY);
            } else {
                send(client, "Logging to " + file + " (" + lines + " lines)", ChatFormatting.GREEN);
            }
        }
    }

    static void note(Minecraft client, String text) {
        if (!isActive()) {
            send(client, "Not logging. Use /it altarlog start first.", ChatFormatting.YELLOW);
            return;
        }
        write("NOTE\t" + text.replace('\n', ' ').replace('\t', ' '));
        send(client, "Noted.", ChatFormatting.GRAY);
    }

    private static void write(String body) {
        synchronized (LOCK) {
            if (writer == null) return;
            try {
                writer.write(System.currentTimeMillis() + "\t" + System.nanoTime() + "\t" + body);
                writer.newLine();
                writer.flush();
                lines++;
            } catch (IOException e) {
                try {
                    writer.close();
                } catch (IOException ignored) {
                }
                writer = null;
            }
        }
    }

    private static void send(Minecraft client, String message, ChatFormatting colour) {
        if (client.player == null) return;
        client.player.sendSystemMessage(Component.literal(PREFIX + message).withStyle(colour));
    }
}
