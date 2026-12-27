package org.example.islandtime;

import net.minecraft.network.chat.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends a Discord alert (main webhook and ping ID, the same as the off island and off server alerts) when the
 * server announces that it is about to restart, with the restart's type and how long there is to warp out.
 *
 * <p>Hypixel announces it in two chat lines, sent together:
 * <pre>
 * [Important] This server will restart soon: Scheduled Reboot
 * You have 60 seconds to warp out! CLICK to warp now!
 * </pre>
 * The first line carries the type (anything after the colon, so "Game Update" and other reasons are passed
 * on as they are) and the second the time to warp out (in seconds, minutes or hours). The two are put in one
 * alert. If only one of them turns up, the alert is sent a moment later with the other left as unknown.
 *
 * <p>Lines are handed in from the network handler (see {@code SackChatPacketMixin}), not from Fabric's message
 * events, because another mod hiding a message stops those from firing, and a warning that gives 30 seconds
 * must not be missed. That runs on the network thread, so everything here is synchronized.
 */
public final class ServerRestartAlertTracker {

    private static final Pattern FORMAT_CODES = Pattern.compile("§[0-9a-fk-orA-FK-OR]");

    // Anchored at the start, so a player's chat line that quotes it (it would always carry a "[RANK] Name:"
    // prefix) can never trigger an alert.
    private static final Pattern NOTICE = Pattern.compile(
            "^(?:\\[Important]\\s*)?This server will restart soon\\b[:\\s]*(.*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WARP_OUT = Pattern.compile(
            "^You have (\\d{1,6}) (second|minute|hour)s? to warp out\\b", Pattern.CASE_INSENSITIVE);

    /** How long to wait for the other line before sending the alert with what there is. */
    private static final long WAIT_FOR_PAIR_MS = 2_000;
    /** How long a complete alert waits for the ping probe's answer before it goes out with the ping unknown. */
    private static final long WAIT_FOR_PING_MS = 1_000;
    /** A countdown that comes without its own notice takes the type of one from this recent. */
    private static final long REUSE_TYPE_MS = 5 * 60_000;
    private static final int MAX_TYPE_LENGTH = 80;

    private static String pendingType;
    private static long pendingWarpSeconds = -1;
    private static volatile long pendingSince;
    /** When the first line of the pending alert was seen, and the ping measured then (-1 if unknown). */
    private static long pendingSeenAt;
    private static int pendingPing = -1;
    /** Whether the ping probe sent for the pending alert is still unanswered, and which alert it belongs to. */
    private static boolean pingOutstanding;
    private static int pendingId;

    private static String lastType;
    private static long lastTypeAt;

    private ServerRestartAlertTracker() {}

    /** Called for every chat message the server sends. */
    public static void onChatMessage(Component message) {
        if (message == null) return;
        IslandTimeConfig config = ConfigManager.getConfig();
        if (config == null || !config.chatAlerts.restartEnabled) return;

        // Wall clock time of the sighting, kept as the alert's time however long the pairing then waits
        long now = System.currentTimeMillis();
        // One message can hold both lines
        for (String line : message.getString().split("\\R")) {
            onLine(line, now);
        }
    }

    /** Called every client tick, to send an alert whose other line never came. */
    public static void tick() {
        if (pendingSince == 0) return;
        tick(System.currentTimeMillis());
    }

    static synchronized void tick(long now) {
        if (pendingSince == 0) return;
        long waited = now - pendingSince;
        if (waited >= WAIT_FOR_PAIR_MS || (isComplete() && waited >= WAIT_FOR_PING_MS)) flush(now);
    }

    static synchronized void onLine(String line, long now) {
        String plain = FORMAT_CODES.matcher(line).replaceAll("").trim();

        String type = parseType(plain);
        if (type != null) {
            // A second notice before any countdown: the first one stands alone
            if (pendingType != null) flush(now);
            pendingType = type;
            startWaiting(now);
            if (pendingWarpSeconds >= 0) flushWhenReady(now);
            return;
        }

        long seconds = parseWarpOutSeconds(plain);
        if (seconds >= 0) {
            if (pendingWarpSeconds >= 0) flush(now);
            pendingWarpSeconds = seconds;
            startWaiting(now);
            if (pendingType != null) flushWhenReady(now);
        }
    }

    private static boolean isComplete() {
        return pendingType != null && pendingWarpSeconds >= 0;
    }

    /** Sends a complete alert once its ping probe has been answered; {@link #tick(long)} stops it waiting for long. */
    private static void flushWhenReady(long now) {
        if (!pingOutstanding || now - pendingSince >= WAIT_FOR_PING_MS) flush(now);
    }

    private static void startWaiting(long now) {
        if (pendingSince != 0) return;
        pendingSince = now;
        pendingSeenAt = now;
        pendingPing = -1;
        int id = ++pendingId;
        pingOutstanding = PingTracker.probe(rtt -> onPing(id, rtt));
    }

    /** The answer to the ping probe, from the network thread; it sends the alert if that was all it waited for. */
    private static synchronized void onPing(int id, int rtt) {
        if (id != pendingId || pendingSince == 0 || !pingOutstanding) return;
        pendingPing = rtt;
        pingOutstanding = false;
        if (isComplete()) flush(System.currentTimeMillis());
    }

    private static void flush(long now) {
        String type = pendingType;
        long seconds = pendingWarpSeconds;
        long seenAt = pendingSeenAt;
        int ping = pendingPing;
        pendingType = null;
        pendingWarpSeconds = -1;
        pendingSince = 0;
        pendingPing = -1;
        pingOutstanding = false;

        if (type == null && seconds < 0) return;
        if (type == null && lastType != null && now - lastTypeAt <= REUSE_TYPE_MS) type = lastType;
        if (type != null && !type.isEmpty()) {
            lastType = type;
            lastTypeAt = now;
        }

        DiscordWebhookManager.sendRestartAlert(type, seconds, seenAt, ping);
    }

    /**
     * The restart type from a "This server will restart soon: ..." line: "" if it gives none, null if the
     * line is not such a notice.
     */
    static String parseType(String plainLine) {
        Matcher matcher = NOTICE.matcher(plainLine);
        if (!matcher.matches()) return null;
        String type = matcher.group(1).trim();
        return type.length() > MAX_TYPE_LENGTH ? type.substring(0, MAX_TYPE_LENGTH) : type;
    }

    /** The seconds from a "You have 30 seconds to warp out!" line, or -1 if the line is not one. */
    static long parseWarpOutSeconds(String plainLine) {
        Matcher matcher = WARP_OUT.matcher(plainLine);
        if (!matcher.find()) return -1;
        long amount = Long.parseLong(matcher.group(1));
        return switch (matcher.group(2).toLowerCase(java.util.Locale.ROOT)) {
            case "minute" -> amount * 60;
            case "hour" -> amount * 3600;
            default -> amount;
        };
    }
}
