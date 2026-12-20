package org.example.islandtime;

import com.google.gson.JsonObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages Discord webhook notifications for island alerts.
 *
 * THREAD SAFETY: Uses thread pool to prevent memory leak from unbounded thread creation.
 * Maximum 2 concurrent webhook requests to prevent resource exhaustion.
 */
public class DiscordWebhookManager {

    private static final Path CONFIG_FILE = Paths.get("config/IslandTime/webhooks.txt");
    private static final Path CONFIG_TMP  = Paths.get("config/IslandTime/webhooks.tmp");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("h:mm a");
    private static final DateTimeFormatter MILLIS_TIME_FORMATTER = DateTimeFormatter.ofPattern("h:mm:ss.SSS a");

    private static volatile String webhookUrl    = null;
    private static volatile String discordUserId = null;

    private static final ExecutorService webhookExecutor = Executors.newFixedThreadPool(2, new WebhookThreadFactory());

    private static final ConcurrentLinkedQueue<String> failedMessages = new ConcurrentLinkedQueue<>();

    private static final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.setName("IslandTime-Webhook-Retry");
        return t;
    });

    static {
        retryScheduler.scheduleWithFixedDelay(DiscordWebhookManager::retryFailedMessages, 30, 30, TimeUnit.SECONDS);
    }

    private static class WebhookThreadFactory implements java.util.concurrent.ThreadFactory {
        private final AtomicInteger threadNumber = new AtomicInteger(1);
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r);
            t.setDaemon(true);
            t.setName("IslandTime-Webhook-" + threadNumber.getAndIncrement());
            t.setUncaughtExceptionHandler((thread, throwable) -> {
                System.err.println("Uncaught exception in webhook thread " + thread.getName() + ": " + throwable.getMessage());
                throwable.printStackTrace();
            });
            return t;
        }
    }

    // -------------------------------------------------------------------------
    // Config getters / setters
    // -------------------------------------------------------------------------

    public static void setWebhook(String url)      { webhookUrl = url;    save(); }
    public static String getWebhook()              { return webhookUrl; }
    public static void clearWebhook()              { webhookUrl = null;   save(); }

    public static void setDiscordUserId(String id) { discordUserId = id;  save(); }
    public static String getDiscordUserId()        { return discordUserId; }
    public static void clearDiscordUserId()        { discordUserId = null; save(); }

    // -------------------------------------------------------------------------
    // Send helpers
    // -------------------------------------------------------------------------

    public static void sendIslandAlert(long offIslandMs) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.GOLD, "Off island " + DiscordAnsi.shortDuration(offIslandMs), "⚠️ Island Alert",
                "You've been off your island for " + DiscordAnsi.value(formatDuration(offIslandMs)),
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /** A duration to the nearest minute, e.g. "1 hour 5 minutes", "3 days" or "45 seconds" when under a minute. */
    static String formatDuration(long ms) {
        long totalSeconds = Math.max(0, ms) / 1000;
        if (totalSeconds < 60) return totalSeconds + " second" + (totalSeconds == 1 ? "" : "s");

        long totalMinutes = (totalSeconds + 30) / 60;
        long days = totalMinutes / (24 * 60);
        long hours = (totalMinutes / 60) % 24;
        long minutes = totalMinutes % 60;

        StringBuilder out = new StringBuilder();
        appendUnit(out, days, "day");
        appendUnit(out, hours, "hour");
        appendUnit(out, minutes, "minute");
        return out.toString();
    }

    private static void appendUnit(StringBuilder out, long value, String unit) {
        if (value <= 0) return;
        if (out.length() > 0) out.append(' ');
        out.append(value).append(' ').append(unit).append(value == 1 ? "" : "s");
    }

    /**
     * Sent once all of a minion's queued fuel has run out. Repeats at the configured interval
     * until stopped (see FuelExpiredAlertTracker), primarily because sack storage caps mean
     * an idle AFK setup stops gaining anything once sacks fill up.
     */
    public static void sendFuelExpiredAlert(int minionCount) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.RED, "Fuel empty, " + minionCount + " minion" + (minionCount == 1 ? "" : "s"), "⛽ Fuel Alert",
                "Your minion fuel has run out (" + DiscordAnsi.value(minionCount + " minion" + (minionCount == 1 ? "" : "s")) + ")",
                "Time to refuel and/or empty sacks before selling.",
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /** Sent once when a fuel-day ends but fuel is still left, as a reminder to collect what has been made. */
    public static void sendFuelReminder(int minionCount, long fuelRemainingMs) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.GOLD, "Fuel day up, " + DiscordAnsi.shortDuration(fuelRemainingMs) + " left", "⛽ Fuel Reminder",
                "A day of fuel is up (" + DiscordAnsi.value(minionCount + " minion" + (minionCount == 1 ? "" : "s"))
                        + "), with " + DiscordAnsi.value(formatDuration(fuelRemainingMs)) + " of fuel left",
                "Time to collect it.",
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /**
     * Sent a configurable number of minutes before the Garden composter is estimated to run out
     * of organic matter or fuel (see ComposterTracker).
     */
    public static void sendComposterWarning(int minutes, String limitingResource) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.GOLD, "Composter " + minutes + "m", "🌱 Composter Warning",
                "Your composter will run out of " + DiscordAnsi.value(limitingResource) + " in about "
                        + DiscordAnsi.value(minutes + " minute" + (minutes == 1 ? "" : "s")),
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /** Sent once when the Garden composter has run out of organic matter or fuel. */
    public static void sendComposterEmptyAlert(String limitingResource) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.RED, "Composter empty", "🌱 Composter Empty",
                "Your composter has run out of " + DiscordAnsi.value(limitingResource),
                "Refill it to keep composting",
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /**
     * Sent once for each "EVOLUTION! Your &lt;item&gt; has evolved!" chat message (see EvolutionAlertTracker).
     * {@code rarityColor} is the item name's color in that message (its rarity color), or null if it had none.
     */
    public static void sendEvolutionAlert(String itemName, Integer rarityColor) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        String time = LocalDateTime.now().format(TIME_FORMATTER);
        int itemColor = rarityColor != null ? DiscordAnsi.readable(rarityColor) : DiscordAnsi.AQUA;
        int titleColor = rarityColor != null ? itemColor : DiscordAnsi.GREEN;
        String message = DiscordAnsi.message(discordUserId, titleColor, "Evolved: " + itemName, "✨ Evolution!",
                "Your " + DiscordAnsi.bold(itemColor, itemName) + " has evolved!",
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    /**
     * Sent when the server announces a restart (see ServerRestartAlertTracker). Either value may be unknown:
     * {@code type} is null or empty and {@code warpOutSeconds} negative when the server did not give it.
     */
    public static void sendRestartAlert(String type, long warpOutSeconds, long seenAtMillis, int pingMillis) {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;

        // The time is when the chat message was seen, to the millisecond; the ping (a round trip) halved gives
        // roughly when Hypixel sent it
        String time = formatMillis(seenAtMillis);
        String ping = pingMillis < 0 ? "Unknown" : pingMillis + "ms";
        String estimatedSent = pingMillis < 0 ? "Unknown" : formatMillis(seenAtMillis - pingMillis / 2);
        String restartType = (type == null || type.isEmpty()) ? "Unknown" : type;
        String warpOut = warpOutSeconds < 0 ? "Unknown" : formatWarpOutTime(warpOutSeconds);
        String message = DiscordAnsi.message(discordUserId, DiscordAnsi.RED, warpOutSeconds < 0 ? "Server restart" : "Restart " + (warpOutSeconds < 120 ? warpOutSeconds + "s" : DiscordAnsi.shortDuration(warpOutSeconds * 1000)), "🔄 Server Restart",
                "The server is about to restart",
                "Restart type: " + DiscordAnsi.value(restartType),
                "Time to warp out: " + DiscordAnsi.bold(DiscordAnsi.GOLD, warpOut),
                "Ping to Hypixel: " + DiscordAnsi.value(ping),
                "Est. sent by Hypixel: " + DiscordAnsi.value(estimatedSent),
                DiscordAnsi.timeLine(time));
        sendWebhook(url, message);
    }

    private static String formatMillis(long epochMillis) {
        return java.time.Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneId.systemDefault())
                .format(MILLIS_TIME_FORMATTER);
    }

    /** Short times as the server gives them ("60 seconds", not "1 minute"); longer ones to the nearest minute. */
    private static String formatWarpOutTime(long seconds) {
        if (seconds < 120) return seconds + " second" + (seconds == 1 ? "" : "s");
        return formatDuration(seconds * 1000);
    }

    public static void sendCustomMessage(String message) {
        String url = webhookUrl;
        sendCustomMessage(url, message);
    }

    public static void sendCustomMessage(String url, String message) {
        if (url == null || url.isEmpty()) return;
        sendWebhook(url, message);
    }

    private static void sendWebhook(String webhookUrl, String message) {
        sendWebhook(webhookUrl, message, true);
    }

    private static void sendWebhook(String webhookUrl, String message, boolean queueOnFailure) {
        webhookExecutor.submit(() -> {
            HttpURLConnection connection = null;
            boolean success = false;
            try {
                URL url = new URL(webhookUrl);
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json");
                connection.setRequestProperty("User-Agent", "IslandTimeMod/1.0");
                connection.setDoOutput(true);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);

                JsonObject json = new JsonObject();
                json.addProperty("content", message);

                try (OutputStream os = connection.getOutputStream()) {
                    byte[] input = json.toString().getBytes(StandardCharsets.UTF_8);
                    os.write(input, 0, input.length);
                }

                int responseCode = connection.getResponseCode();
                if (responseCode != 200 && responseCode != 204) {
                    System.err.println("Discord webhook failed with code: " + responseCode);
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(connection.getErrorStream(), StandardCharsets.UTF_8))) {
                        StringBuilder response = new StringBuilder();
                        String responseLine;
                        while ((responseLine = br.readLine()) != null) response.append(responseLine.trim());
                        System.err.println("Discord error response: " + response);
                    } catch (Exception ignored) {}
                } else {
                    success = true;
                }
            } catch (java.net.UnknownHostException | java.net.SocketException e) {
                System.err.println("Discord webhook network error (no internet?): " + e.getMessage());
            } catch (Exception e) {
                System.err.println("Failed to send Discord webhook: " + e.getMessage());
                e.printStackTrace();
            } finally {
                if (connection != null) connection.disconnect();
                if (!success && queueOnFailure) {
                    failedMessages.offer(message);
                    System.out.println("Queued failed message for retry (" + failedMessages.size() + " in queue)");
                }
            }
        });
    }

    private static void retryFailedMessages() {
        String url = webhookUrl;
        if (url == null || url.isEmpty()) return;
        int retried = 0;
        while (retried < 5 && !failedMessages.isEmpty()) {
            String message = failedMessages.poll();
            if (message != null) { sendWebhook(url, message, true); retried++; }
        }
        if (!failedMessages.isEmpty())
            System.out.println(failedMessages.size() + " messages still in retry queue");
    }

    // -------------------------------------------------------------------------
    // Persistence — atomic write via tmp → rename
    // -------------------------------------------------------------------------

    public static void save() {
        try {
            Files.createDirectories(CONFIG_FILE.getParent());
            try (BufferedWriter writer = Files.newBufferedWriter(CONFIG_TMP)) {
                writer.write("WEBHOOK\n");
                writer.write((webhookUrl != null ? webhookUrl : "") + "\n");
                writer.write("DISCORD_ID\n");
                writer.write((discordUserId != null ? discordUserId : "") + "\n");
            }
            Files.move(CONFIG_TMP, CONFIG_FILE,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            System.err.println("[DiscordWebhookManager] Save failed: " + e.getMessage());
            e.printStackTrace();
            try { Files.deleteIfExists(CONFIG_TMP); } catch (IOException ignored) {}
        }
    }

    public static void load() {
        // Promote .tmp if the real file is missing (crash-recovery)
        if (!Files.exists(CONFIG_FILE) && Files.exists(CONFIG_TMP)) {
            try {
                Files.move(CONFIG_TMP, CONFIG_FILE, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("[DiscordWebhookManager] Recovered from .tmp after crash.");
            } catch (IOException e) {
                System.err.println("[DiscordWebhookManager] Could not promote .tmp: " + e.getMessage());
            }
        }

        if (!Files.exists(CONFIG_FILE)) return;

        try (BufferedReader reader = Files.newBufferedReader(CONFIG_FILE)) {
            String line;
            String section = "";
            while ((line = reader.readLine()) != null) {
                if      (line.equals("WEBHOOK"))    { section = "WEBHOOK";    continue; }
                else if (line.equals("DISCORD_ID")) { section = "DISCORD_ID"; continue; }

                if (section.equals("WEBHOOK") && !line.isEmpty()) {
                    webhookUrl = line; section = "";
                } else if (section.equals("DISCORD_ID") && !line.isEmpty()) {
                    discordUserId = line; section = "";
                }
            }
        } catch (IOException e) {
            System.err.println("[DiscordWebhookManager] Load failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    // -------------------------------------------------------------------------
    // Shutdown
    // -------------------------------------------------------------------------

    public static void shutdown() {
        retryScheduler.shutdown();
        webhookExecutor.shutdown();
        try {
            if (!webhookExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                System.err.println("[DiscordWebhookManager] Thread pool timed out, forcing shutdown");
                webhookExecutor.shutdownNow();
                if (!webhookExecutor.awaitTermination(5, TimeUnit.SECONDS))
                    System.err.println("[DiscordWebhookManager] Thread pool did not terminate after forced shutdown");
            }
            if (!retryScheduler.awaitTermination(5, TimeUnit.SECONDS))
                retryScheduler.shutdownNow();
        } catch (InterruptedException e) {
            webhookExecutor.shutdownNow();
            retryScheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
