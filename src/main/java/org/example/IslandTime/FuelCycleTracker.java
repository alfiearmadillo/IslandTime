package org.example.islandtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tracks minion fuel usage per real 24h fuel-day for profit-per-day tracking.
 *
 * Each minion (keyed by the block position + full equipment of the armor stand entity
 * you right-clicked to open its GUI, falling back to the GUI title if that couldn't be
 * captured — see {@link MinionFuelTracker}) tracks its own fuel expiry independently —
 * fueling one minion never affects another's timer. A unit of fuel extends that
 * specific minion's own expiry by 24h, so placing a full stack of, say, 10 fuel
 * queues up 10 consecutive 24h burn periods for that minion. This per-minion state
 * is purely internal bookkeeping though: nothing about it is ever surfaced per
 * minion — day-level data (minionsRefueledAuto, AFK%, etc.) stays one aggregate
 * number per day-record, same as before.
 *
 * Crucially, a multi-fuel placement is NOT one aggregate record spanning the whole
 * batch — it's split into one {@link DayRecord} per real 24h fuel-day it queues up,
 * created immediately when the fuel is placed (even for days that won't become
 * "active" until hours/days later). Placing a stack of 4 fuel across a batch of
 * minions therefore creates 4 day-records right away: one currently ticking down,
 * three future/queued ones already carrying their share of the auto-detected minion
 * count and estimated bazaar fuel cost. Topping the same batch up with 2 more fuel
 * later creates 2 more day-records on top of whatever's already queued. Each day's
 * own "fuel day up" alert (see FuelExpiredAlertTracker) fires the moment THAT day's
 * fuel actually runs out — not just once, when the entire (possibly multi-day)
 * queued batch finally finishes — so the next queued day is already ticking by the
 * time you get pinged about the one that just ended. This is the entire point of
 * per-day tracking: it lets profit (mainly Crude Gabagool caught via sacks) be
 * attributed to the specific day it was earned on, not smeared across however many
 * days happened to be queued up front.
 *
 * A batch of minions is considered one "cohort" internally ({@code cohortStartMs}):
 * the span from when every tracked minion's fuel last fully ran dry until the next
 * fueling event starts a new cohort from scratch. Real 24h fuel-days are bucketed
 * within that cohort purely by elapsed wall-clock time since {@code cohortStartMs}
 * (not per-minion, and not by live calendar date), so a late-fueled or desynced
 * minion's units still land in whichever day-slot is actually current, and a day
 * that happens to straddle a calendar midnight is never split across two records.
 * Each {@link DayRecord}'s lookup key is still a calendar-date string (the date its
 * particular 24h slot started on) purely for backwards compatibility with the GUI
 * and existing saved data — it does not need to match the live calendar date when
 * the record was created or updated.
 */
public class FuelCycleTracker {

    // Legacy per-cycle save file, kept only so existing data can be migrated once into the
    // "main" data set. No other data set ever touches or migrates it — it's real historical data.
    private static final Path LEGACY_SAVE_FILE = Paths.get("config/IslandTime/fuel_cycles.txt");

    // Every data set (see FuelDataSets) has its own file, so experimenting in one never touches
    // another's real minion data. The tracker only ever records into the active one.
    private static Path saveFile()    { return FuelDataSets.dataFile(FuelDataSets.activeId()); }
    private static Path saveFileTmp() { return FuelDataSets.tmpFile(FuelDataSets.activeId()); }

    // Held while the active data set changes and while a save or backup snapshots the in-memory
    // state together with the file it belongs to, so the two can never come from different sets.
    private static final Object dataSetLock = new Object();

    // Bumped on every switch, so background work started for one data set can tell it has gone stale.
    private static volatile int dataSetGeneration = 0;

    /** The id of the data set being recorded into, see {@link FuelDataSets}. */
    public static String getActiveDataSetId() { return FuelDataSets.activeId(); }

    /**
     * Makes {@code id} the data set the tracker records into and reloads all in-memory state (day
     * records, per-minion expiries, etc.) from its file. The set being left is saved first, and any
     * active fuel-cycle state it had is discarded from memory (it's still safely in its file). A set
     * with no file yet starts empty, but keeps the current mob-kill baseline.
     *
     * @return null when switched (or already active), otherwise why it could not be
     */
    public static String switchDataSet(String id) {
        synchronized (dataSetLock) {
            if (FuelDataSets.get(id) == null) return "That data set no longer exists.";
            if (FuelDataSets.isActive(id)) return null;

            save();
            flushPendingSaves();
            if (!FuelDataSets.setActive(id)) return "That data set no longer exists.";
            dataSetGeneration++;

            double carriedBaseline = mobKillCoinsAt100Baseline;
            // Reset before loading, so switching mid-session never bleeds one set's data into another's file.
            resetInMemoryState();
            boolean hadFile = Files.exists(saveFile()) || Files.exists(saveFileTmp());
            loadActiveSet();
            if (!hadFile) mobKillCoinsAt100Baseline = carriedBaseline;
            return null;
        }
    }

    private static void resetInMemoryState() {
        dayRecords.clear();
        minionExpiries.clear();
        cohortStartMs = 0;
        activeDaySlotIndex = 0;
        minionsCountedByDaySlot.clear();
        minionFuelUnitsQueued.clear();
        timeWarps.clear();
        mobKillCoinsAt100Baseline = 0.0;
        lastBackupTime = 0;
        cachedFuelUnitCostCohortStart = -1;
        java.util.Arrays.fill(cachedFuelUnitCosts, -1);
        wasOnIslandLastTick = false;
    }

    /** Waits for the writes already queued, so a set's file is complete before one is loaded from it. */
    private static void flushPendingSaves() {
        try {
            saveExecutor.submit(() -> { }).get(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            System.err.println("[FuelCycleTracker] Could not wait for pending saves: " + e.getMessage());
        }
    }

    /**
     * The day records of a data set, most recent first, for browsing a set that isn't the active one: they are
     * read straight from its file and nothing in memory is touched. For the active set this is the live data.
     */
    public static List<DayRecord> readDayRecordsDescending(String id) {
        if (FuelDataSets.isActive(id)) return getDayRecordsDescending();

        List<DayRecord> records = new ArrayList<>();
        Path file = FuelDataSets.dataFile(id);
        if (!Files.exists(file)) file = FuelDataSets.tmpFile(id);
        if (!Files.exists(file)) return records;
        try {
            SaveData data = GSON.fromJson(Files.readString(file), SaveData.class);
            if (data != null && data.days != null) {
                for (DayRecord record : data.days.values()) {
                    if (record != null && record.date != null) records.add(record);
                }
            }
        } catch (Exception e) {
            System.err.println("[FuelCycleTracker] Could not read data set " + id + ": " + e.getMessage());
        }
        records.sort(Comparator.comparingLong(FuelCycleTracker::recordStartForSorting).reversed());
        return records;
    }

    static final long DAY_MS = 24 * 60 * 60 * 1000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final long SAVE_INTERVAL_MS = 30_000L;
    private static long lastSaveTime = 0;

    // Rolling backups of the day-record data, taken whenever new fuel data is added
    // (not on every save) provided at least BACKUP_INTERVAL_MS has passed since the
    // last one. Only the most recent MAX_BACKUPS are kept per data set.
    private static final long BACKUP_INTERVAL_MS = 24 * 60 * 60 * 1000L;
    private static final int MAX_BACKUPS = 7;
    private static long lastBackupTime = 0;

    // Active per-minion fuel state: minion key (a permanent minion-upgrade uuid where the
    // minion has one — see MinionIdentityRegistry — otherwise the older armor stand
    // position+equipment key, or the GUI title as a last-resort fallback; the same key
    // MinionFuelTracker uses to distinguish minions)
    // -> that minion's own fuel expiry time. Each minion tracks its own remaining fuel
    // independently, so fueling 32 minions doesn't serialize their fuel-days onto one
    // shared timeline. An empty map means no minion currently has active fuel (no
    // cohort in progress).
    private static final ConcurrentHashMap<String, Long> minionExpiries = new ConcurrentHashMap<>();

    // Wall-clock time the current cohort started (0 = no cohort in progress). Real
    // 24h fuel-days are bucketed purely by elapsed time since this timestamp — see
    // the class javadoc and daySlotKey().
    private static volatile long cohortStartMs = 0;

    // The day-slot index (0 = the cohort's first 24h day, 1 = its second, etc.) that
    // is currently active/ticking — i.e. the next one that still needs to be closed
    // out once its 24h elapses. Reset to 0 whenever a fresh cohort starts.
    private static volatile int activeDaySlotIndex = 0;

    // Distinct minion keys already counted toward each day-slot's minionsRefueledAuto
    // total, keyed by that day-slot's DayRecord key, so topping up the same minion
    // again within the same 24h fuel-day doesn't double-count it. A minion topped up
    // far enough to reach a LATER day-slot still gets counted again for that new slot
    // (it genuinely has fuel queued for that day too). Cleared per-slot once that
    // slot closes, and entirely whenever a fresh cohort starts.
    private static final ConcurrentHashMap<String, Set<String>> minionsCountedByDaySlot = new ConcurrentHashMap<>();

    // The day-slot index each minion's next fuel unit will land in within the current
    // cohort (i.e. how many day-slots, counted from the cohort's first, its queued fuel
    // reaches). This keeps a minion's cycle number independent of the exact moment its GUI
    // was opened, so refueling a full set cannot split one cycle across several day records
    // merely because the minions were clicked in sequence.
    private static final ConcurrentHashMap<String, Integer> minionFuelUnitsQueued = new ConcurrentHashMap<>();
    /** The grade of fuel last placed in each minion, only so removing the minion can take its grade back off the
     *  days it was counted on. Not saved: after a restart the day's most used grade is taken off instead. */
    private static final ConcurrentHashMap<String, Integer> minionFuelGrades = new ConcurrentHashMap<>();

    // Every Enchanted Clock "time warp" (see onTimeWarp()), oldest first. The cohort's
    // day-slots are nominal 24h steps from cohortStartMs; these say how far each slot
    // boundary has since been pulled sooner. Warps from before the current cohort started
    // are ignored by the slot maths, so nothing needs clearing when a cohort ends.
    private static final List<MinionTimeWarp.Warp> timeWarps = new CopyOnWriteArrayList<>();
    private static final int MAX_REMEMBERED_WARPS = 256;

    private static long    lastTickTime        = 0;
    private static boolean wasOnIslandLastTick  = false;

    // Throttles the wall-clock day-boundary sweep (checkDueDayRecords()) below to at
    // most once per second when driven from the regular per-tick call — it only cares
    // about second-level precision (matching what /it fueltime displays), so there's
    // no need to re-scan the whole dayRecords map on every single client tick (~20/sec).
    // Does NOT gate the direct call from IslandTimeMod's login handler, which always
    // wants an immediate catch-up check.
    private static volatile long lastDueRecordsCheckMs = 0;
    private static final long DUE_RECORDS_CHECK_INTERVAL_MS = 1_000L;

    // The buy-order unit price snapshotted the FIRST time it was needed for the currently
    // active cohort (whichever cohortStartMs it was captured for), so every fuel unit
    // placed anywhere within the same cohort — even in separate onMinionFueled() calls
    // minutes or hours apart — is costed at the same price, instead of drifting with
    // the live bazaar between fuelings. Naturally invalidates itself once a new cohort
    // starts (cohortStartMs changes), since the guard below compares against it.
    private static volatile long   cachedFuelUnitCostCohortStart = -1;
    /** The snapshotted unit price of each grade of fuel (Rare, Epic, Legendary), -1 where not captured yet. */
    private static final double[] cachedFuelUnitCosts = {-1, -1, -1};
    private static final int FUEL_GRADES = 3;

    /** Default mob-kill coins/day at 100% AFK, used as the snapshot baseline for newly created days. */
    private static double mobKillCoinsAt100Baseline = 0.0;

    /** Comment shown on a day using the live VCG price. */
    public static final String AUTO_PRICE_NOTE = "auto price";

    private static final ConcurrentSkipListMap<String, DayRecord> dayRecords = new ConcurrentSkipListMap<>();

    private static final ExecutorService saveExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.setName("FuelCycle-Saver");
        return t;
    });

    // A separate thread for the Bazaar fetch behind the end-of-day prices, so a slow or hung request
    // can never hold up the saves on saveExecutor.
    private static final ExecutorService priceSnapshotExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r);
        t.setDaemon(true);
        t.setName("FuelCycle-PriceSnapshot");
        return t;
    });

    // Days closed together (or a snapshot fetched a moment ago) share one Bazaar request.
    private static final long END_PRICE_MAX_AGE_MS = 15_000L;
    // How often the days still waiting for their end-of-day prices try the Bazaar again.
    private static final long END_PRICE_RETRY_INTERVAL_MS = 30_000L;
    private static volatile long lastEndPriceRetryMs = 0;
    private static final java.util.concurrent.atomic.AtomicBoolean endPriceSnapshotRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * Records the Bazaar sell offers of the loot (see {@link InfernoReturnCalculator#priceIds()}) on days
     * that have just closed, so their estimated return uses what the loot was worth when the day ended
     * rather than a price from some other day. A day that closed while the game was off simply gets the
     * prices of the moment the game is next open: it stays marked as waiting for them until the Bazaar
     * answers, also across restarts. The Bazaar is fetched on a background thread.
     */
    private static void captureEndOfDayPrices(List<DayRecord> closed) {
        boolean any = false;
        for (DayRecord record : closed) {
            if (record.endPricesMs > 0) continue;
            record.endPricesPending = true;
            any = true;
        }
        if (any) submitEndOfDayPriceSnapshot();
    }

    /** Tries again for the days that are still waiting for their end-of-day prices. Called every second. */
    private static void retryPendingEndOfDayPrices(long now) {
        if (now - lastEndPriceRetryMs < END_PRICE_RETRY_INTERVAL_MS) return;
        lastEndPriceRetryMs = now;
        for (DayRecord record : dayRecords.values()) {
            if (record.endPricesPending) {
                submitEndOfDayPriceSnapshot();
                return;
            }
        }
    }

    /**
     * Locks in the prices of the closed days that don't have all of them saved, so a day's profit stops
     * following the live Bazaar: a day from before the prices were tracked (or one whose price was never
     * captured) gets the current ones once, and one that has some but not all gets the missing ones.
     * Each day is only backfilled once; a day that was captured in full when it closed is left alone.
     */
    private static void queueEndOfDayPriceBackfill() {
        boolean any = false;
        for (DayRecord record : dayRecords.values()) {
            if (record.endPricesPending || record.endPricesBackfilled || !isClosed(record)) continue;
            if (record.endPricesMs <= 0 || !missingEndPrices(record).isEmpty()) {
                record.endPricesPending = true;
                record.endPricesBackfilled = true;
                any = true;
            }
        }
        if (any) submitEndOfDayPriceSnapshot();
    }

    /** The loot and eyedrop ingredients that a day has no saved price for. */
    private static List<String> missingEndPrices(DayRecord record) {
        List<String> missing = new ArrayList<>();
        for (String id : InfernoReturnCalculator.priceIds()) {
            boolean has;
            if (InfernoReturnCalculator.CRUDE_GABAGOOL_ID.equals(id)) has = record.endCrudeSellOffer != null;
            else if (InfernoReturnCalculator.VERY_CRUDE_GABAGOOL_ID.equals(id)) has = record.endVeryCrudeSellOffer != null;
            else has = record.endRarePrices != null && record.endRarePrices.get(id) != null;
            if (!has) missing.add(id);
        }
        return missing;
    }

    private static void submitEndOfDayPriceSnapshot() {
        if (!endPriceSnapshotRunning.compareAndSet(false, true)) return;
        int generation = dataSetGeneration;
        try {
            priceSnapshotExecutor.submit(() -> snapshotPendingEndOfDayPrices(generation));
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            endPriceSnapshotRunning.set(false); // shutting down
        }
    }

    private static void snapshotPendingEndOfDayPrices(int generation) {
        try {
            JsonObject products = PriceCache.getBazaarNoOlderThan(END_PRICE_MAX_AGE_MS);
            if (products == null) return;
            Map<String, Double> prices = new HashMap<>();
            for (String id : InfernoReturnCalculator.priceIds()) {
                double price = PriceCache.getSellOfferPrice(products, id);
                if (price > 0 && Double.isFinite(price)) prices.put(id, price);
            }
            Double crude = prices.remove(InfernoReturnCalculator.CRUDE_GABAGOOL_ID);
            Double veryCrude = prices.remove(InfernoReturnCalculator.VERY_CRUDE_GABAGOOL_ID);
            if (crude == null && veryCrude == null) return;
            long fetchedAt = PriceCache.peekBazaarTimeMs();
            if (fetchedAt <= 0) fetchedAt = System.currentTimeMillis();

            boolean changed = false;
            synchronized (dataSetLock) {
                // The data set was switched while the Bazaar was being fetched: these records are no longer loaded.
                if (generation != dataSetGeneration) return;
                for (DayRecord record : dayRecords.values()) {
                    if (!record.endPricesPending) continue;
                    if (record.endPricesMs <= 0) {
                        record.endCrudeSellOffer = crude;
                        record.endVeryCrudeSellOffer = veryCrude;
                        record.endRarePrices = new HashMap<>(prices);
                        record.endPricesMs = fetchedAt;
                    } else {
                        // Already has prices from when the day ended: keep those, and only add the ones it lacks.
                        if (record.endCrudeSellOffer == null) record.endCrudeSellOffer = crude;
                        if (record.endVeryCrudeSellOffer == null) record.endVeryCrudeSellOffer = veryCrude;
                        if (record.endRarePrices == null) record.endRarePrices = new HashMap<>();
                        prices.forEach(record.endRarePrices::putIfAbsent);
                    }
                    record.endPricesPending = false;
                    changed = true;
                }
            }
            if (changed) save();
        } catch (Exception e) {
            System.err.println("[FuelCycleTracker] Could not capture end-of-day prices: " + e.getMessage());
        } finally {
            endPriceSnapshotRunning.set(false);
        }
    }

    // -------------------------------------------------------------------------
    // Tracking toggle
    // -------------------------------------------------------------------------

    /**
     * When false:
     *   - onMinionFueled() will not start a new cycle (fueling is a no-op for tracking).
     *   - Any in-progress cycle continues to run and will complete naturally at its
     *     expiry — we never abandon data mid-cycle.
     * The value is persisted via TrackingToggleConfig.
     */
    private static volatile boolean trackingEnabled = true;

    public static boolean isTrackingEnabled() { return trackingEnabled; }

    /**
     * Called by TrackingToggleConfig after loading, and by the toggle command.
     * Does NOT call TrackingToggleConfig.save() itself — the caller owns that.
     */
    public static void setTrackingEnabled(boolean enabled) {
        trackingEnabled = enabled;
        // No state reset needed: an active cycle keeps running regardless.
        // onMinionFueled() is the only entry point for new cycles, and it
        // checks the flag before doing anything.
    }

    // -------------------------------------------------------------------------
    // Data class
    // -------------------------------------------------------------------------

    /**
     * Per-fuel-day profit tracking record — one real, exactly-24h "fuel day" within a
     * (possibly multi-day) queued batch, see the class javadoc. All monetary/coin
     * fields can be tweaked directly (e.g. from the fuel tracker GUI) without
     * affecting any other day's record.
     */
    public static class DayRecord {
        public String date; // yyyy-MM-dd of the calendar date this fuel-day's 24h span started on (used as the lookup key)

        /** Wall-clock time this fuel-day's 24h span started (i.e. when the previous
         *  day in its batch ended, or when the fueling event that queued it happened,
         *  whichever "started" the cohort). 0 for legacy/migrated records that predate
         *  this field (see {@link #formatCycleRange(DayRecord)} for the display fallback). */
        public long cycleStartMs = 0;

        /** Wall-clock time this specific fuel-day's own "fuel day up" alert fired (see
         *  {@link #tick(boolean)}), i.e. when this day's 24h span elapsed. 0 while this
         *  day is still in progress, still queued/in the future, or unknown
         *  (legacy/manual records) — see {@link #formatCycleRange(DayRecord)} for the
         *  display fallback. */
        public long cycleEndMs = 0;
        /** True when this day's start/end are set explicitly rather than being start + 24h:
         *  either corrected by hand, or moved by an Enchanted Clock time warp. */
        public boolean manualCycleTimes = false;
        /** How much of this day's 24 hours an Enchanted Clock warp took off its start-to-end span. The
         *  minions still ran for the full day, so this is added back for production (see
         *  {@link #getProductionMs()}). 0 for a day that was never warped. */
        public long timeWarpedMs = 0;
        /** Internal marker distinguishing a manually-entered end from a completed day. */
        public boolean cycleClosed = false;

        /** Minions refueled today, auto-detected from fuel placements. */
        public int minionsRefueledAuto = 0;

        /** Fuel units placed this day by grade, indexed {@code 0} Rare, {@code 1} Epic, {@code 2} Legendary,
         *  taken from the colour of the fuel in the fueling message. Null when no grade was seen. */
        public int[] fuelGradeCounts = null;

        /** Manual override for minions refueled — null means "use the auto-detected value".
         *  Useful when lag desyncs the automatic fuel-placement detection. */
        public Integer manualMinionCount = null;

        /** Milliseconds during which fuel was active and the tracked item's stats were increasing. */
        public long activeMs = 0;

        /** Legacy persisted total buy-order cost of the fuel placed this day. */
        public double fuelCost = 0.0;

        /** Buy-order recipe cost per minion, snapshotted when this cohort was first priced.
         *  Null for records saved before per-minion pricing was introduced. */
        public Double lockedFuelCostPerMinion = null;

        /** Manual override for this day's total fuel cost — null means "use the auto-estimated
         *  cost from {@link #lockedFuelCostPerMinion} and {@link #getEffectiveMinionCount()}". Useful when the live bazaar price at fueling time
         *  wasn't representative (e.g. you already had distillates stockpiled, or bought
         *  them at a different price than the bazaar snapshot used). */
        public Double manualFuelCost = null;

        /** Snapshot of the 100%-AFK mob-kill coins/day baseline at the time this day was recorded.
         *  Stored per-day so changing the live config baseline later doesn't alter past days. */
        public double mobKillCoinsAt100 = 0.0;

        /** Manually entered sell price for a single Crude Gabagool (or whatever sack item is tracked). */
        public double gabagoolPrice = 0.0;
        /** True when this record's price was explicitly overridden instead of inherited from MoulConfig. */
        public boolean manualGabagoolPrice = false;
        /** Amount of Crude Gabagool auto-tracked today from Hypixel's periodic "[Sacks]" chat
         *  messages (see SackIncomeTracker) — sum of all positive sack-gain deltas seen today. */
        public double gabagoolAmountAuto = 0.0;

        /** Manual override for gabagool amount collected today — null means "use the
         *  auto-tracked {@link #gabagoolAmountAuto} value". Useful as a fallback when sack
         *  messages are disabled, or to correct the auto-tracked value. */
        public Double manualGabagoolAmount = null;

        public String notes = "";

        /** Bazaar sell offer of Crude Gabagool when this day closed, or null if it wasn't captured
         *  (see {@link FuelCycleTracker#captureEndOfDayPrices}). Used by the estimated return. */
        public Double endCrudeSellOffer = null;

        /** Same as {@link #endCrudeSellOffer}, for Very Crude Gabagool. */
        public Double endVeryCrudeSellOffer = null;

        /** The same again for the rare drops of Hypergolic fuel, by Bazaar product id. Null if not captured. */
        public Map<String, Double> endRarePrices = null;

        /** When the prices above were fetched, or 0 if they weren't captured. */
        public long endPricesMs = 0;

        /** True from when the day closed (or, for a day that is missing prices, from the backfill) until its
         *  prices have been captured. */
        public boolean endPricesPending = false;

        /** True when some or all of the saved prices were taken after the day ended, because they hadn't been saved
         *  when it closed (a day from before they were tracked, or one the game missed). They are still saved once and
         *  then kept, so the day stops following the live price. */
        public boolean endPricesBackfilled = false;

        public DayRecord() {}

        public DayRecord(String date) {
            this.date = date;
        }

        public int getEffectiveMinionCount() {
            return manualMinionCount != null ? manualMinionCount : minionsRefueledAuto;
        }

        /** True when this day uses the automatic VCG market price rather than a manual override. */
        public boolean hasAutoGabagoolPrice() {
            return !manualGabagoolPrice;
        }

        /** Notes to display: manual notes win, otherwise identify the live automatic price. */
        public String getDisplayNotes() {
            if (notes != null && !notes.isBlank()) return notes;
            return hasAutoGabagoolPrice() ? AUTO_PRICE_NOTE : "";
        }

        /** Whether this day's "fuel day up" alert has already fired / the day was closed out. */
        boolean isClosed() {
            return manualCycleTimes ? cycleClosed : cycleEndMs > 0;
        }

        /** Automatic total fuel cost, recalculated from the effective minion count. */
        public double getAutoFuelCost() {
            if (lockedFuelCostPerMinion != null && lockedFuelCostPerMinion >= 0.0) {
                return lockedFuelCostPerMinion * getEffectiveMinionCount();
            }

            // Older records only persisted a total. Scale that total when possible so
            // manual minion-count corrections still update their displayed cost.
            if (minionsRefueledAuto > 0) {
                return fuelCost * (getEffectiveMinionCount() / (double) minionsRefueledAuto);
            }
            return fuelCost;
        }

        /** Effective total fuel cost used for profit calc: manual override if set, else auto-estimated. */
        public double getEffectiveFuelCost() {
            return manualFuelCost != null ? manualFuelCost : getAutoFuelCost();
        }

        public double getAfkPercent() {
            return getAfkPercent(System.currentTimeMillis());
        }

        /**
         * AFK percentage using {@code now} as the current time, letting callers (e.g. a GUI
         * that wants to throttle live updates) freeze "now" for a batch of calculations
         * instead of it silently drifting between calls within the same render pass.
         *
         * While a fuel-day is still actively ticking (including a manually corrected
         * record whose edited end is still in the future), the percentage is of time
         * elapsed since its start. Once it has ended, active time is measured against
         * the complete cycle duration.
         */
        public double getAfkPercent(long now) {
            if (activeMs <= 0) return 0.0;
            boolean manuallyTimed = manualCycleTimes && cycleEndMs > cycleStartMs;
            long duration = manuallyTimed ? cycleEndMs - cycleStartMs : DAY_MS;
            if (manuallyTimed && now < cycleEndMs) {
                long sinceStart = now - cycleStartMs;
                if (sinceStart <= 0) return 0.0;
                // Do not cap this branch: shifting a start time forward can legitimately
                // make already-recorded active time exceed the newly elapsed wall-clock time.
                return (activeMs * 100.0) / sinceStart;
            }

            long elapsed = duration;
            if (!manuallyTimed && cycleEndMs <= 0 && cycleStartMs > 0) {
                long sinceStart = now - cycleStartMs;
                if (sinceStart <= 0) return 0.0; // future/queued day — hasn't started yet
                elapsed = Math.min(sinceStart, duration);
            }
            double percent = (activeMs * 100.0) / elapsed;
            return Math.min(100.0, percent);
        }

        /** How long this fuel-day lasts: its edited start-to-end span, otherwise 24h. */
        public long getCycleDurationMs() {
            boolean manuallyTimed = manualCycleTimes && cycleEndMs > cycleStartMs;
            return manuallyTimed ? cycleEndMs - cycleStartMs : DAY_MS;
        }

        /**
         * How long the minions produced on this day: the span plus any time a warp took off it, and a day typed
         * in by hand that crossed a clock change counts as its whole days (see {@link FuelDayTime#productionMs}).
         */
        public long getProductionMs() {
            if (!(manualCycleTimes && cycleEndMs > cycleStartMs)) return DAY_MS;
            return FuelDayTime.productionMs(cycleStartMs, cycleEndMs, timeWarpedMs, ZoneId.systemDefault());
        }

        /** Whether {@code now} falls inside this fuel-day: it has started and not yet ended. */
        public boolean isInProgress(long now) {
            if (cycleStartMs <= 0 || now < cycleStartMs) return false;
            long end = cycleEndMs > cycleStartMs ? cycleEndMs : cycleStartMs + DAY_MS;
            return now < end;
        }

        /** Whether an Enchanted Clock warp shortened this day. */
        public boolean isTimeWarped() {
            return timeWarpedMs > 0;
        }

        /** The grade of fuel used for most of this day's minions ({@code 0} Rare to {@code 2} Legendary), or -1. */
        public int getFuelGrade() {
            return FuelDayTime.majorityGrade(fuelGradeCounts);
        }

        /** Whether the minions of this day were fueled with more than one grade. */
        public boolean hasMixedFuelGrades() {
            return FuelDayTime.mixedGrades(fuelGradeCounts);
        }

        void addFuelGrade(int grade, int delta) {
            if (grade < 0 || grade > 2) return;
            if (fuelGradeCounts == null || fuelGradeCounts.length < 3) {
                fuelGradeCounts = java.util.Arrays.copyOf(fuelGradeCounts == null ? new int[0] : fuelGradeCounts, 3);
            }
            fuelGradeCounts[grade] = Math.max(0, fuelGradeCounts[grade] + delta);
            if (fuelGradeCounts[0] + fuelGradeCounts[1] + fuelGradeCounts[2] == 0) fuelGradeCounts = null;
        }

        /**
         * AFK percentage of the full cycle duration, regardless of whether the day is still
         * in progress. Manually corrected cycle durations are used here too, so mob-kill
         * coins remain consistent with an edited timeframe instead of silently reverting to
         * a 24h denominator.
         */
        private double getFullDayAfkPercent() {
            if (activeMs <= 0) return 0.0;
            boolean manuallyTimed = manualCycleTimes && cycleEndMs > cycleStartMs;
            long duration = manuallyTimed ? cycleEndMs - cycleStartMs : DAY_MS;
            double percent = (activeMs * 100.0) / duration;
            return manuallyTimed ? percent : Math.min(100.0, percent);
        }

        public double getMobKillCoins() {
            return getMobKillCoins(System.currentTimeMillis());
        }

        public double getMobKillCoins(long now) {
            return mobKillCoinsAt100 * (getFullDayAfkPercent() / 100.0);
        }

        /** Effective gabagool amount used for profit calc: manual override if set, else auto-tracked. */
        public double getEffectiveGabagoolAmount() {
            return manualGabagoolAmount != null ? manualGabagoolAmount : gabagoolAmountAuto;
        }

        /** Manual unit price if overridden; otherwise VCG's saved end price or its live sell offer, divided by 192. */
        public double getGabagoolUnitPrice() {
            if (manualGabagoolPrice) return gabagoolPrice;
            return getAutoGabagoolUnitPrice();
        }

        /** Automatic unit price from the saved end-of-day VCG price or its live sell offer. */
        public double getAutoGabagoolUnitPrice() {
            double veryCrudePrice = endVeryCrudeSellOffer != null
                    ? endVeryCrudeSellOffer
                    : liveVeryCrudeGabagoolPrice();
            return veryCrudePrice > 0.0 && Double.isFinite(veryCrudePrice)
                    ? veryCrudePrice / PriceCache.CRUDE_GABAGOOL_PER_VERY_CRUDE
                    : Double.NaN;
        }

        private double liveVeryCrudeGabagoolPrice() {
            com.google.gson.JsonObject bazaar = PriceCache.peekBazaar();
            return bazaar == null ? Double.NaN
                    : PriceCache.getSellOfferPrice(bazaar, InfernoReturnCalculator.VERY_CRUDE_GABAGOOL_ID);
        }

        public double getGabagoolRevenue() {
            double amount = getEffectiveGabagoolAmount();
            if (amount <= 0.0) return 0.0;
            double unitPrice = getGabagoolUnitPrice();
            return Double.isFinite(unitPrice) ? unitPrice * amount : Double.NaN;
        }

        public double getProfit() {
            return getProfit(System.currentTimeMillis());
        }

        public double getProfit(long now) {
            return getMobKillCoins(now) + getGabagoolRevenue() - getEffectiveFuelCost();
        }
    }

    // -------------------------------------------------------------------------
    // Public API — mob-kill baseline
    // -------------------------------------------------------------------------

    public static double getMobKillCoinsAt100Baseline() { return mobKillCoinsAt100Baseline; }

    public static void setMobKillCoinsAt100Baseline(double value) {
        mobKillCoinsAt100Baseline = Math.max(0.0, value);
        save();
    }

    // -------------------------------------------------------------------------
    // Public API — day records
    // -------------------------------------------------------------------------

    /** Returns all tracked day records, most recent first. */
    public static List<DayRecord> getDayRecordsDescending() {
        List<DayRecord> list = new ArrayList<>(dayRecords.values());
        list.sort(Comparator.comparingLong(FuelCycleTracker::recordStartForSorting).reversed());
        return list;
    }

    private static long recordStartForSorting(DayRecord record) {
        if (record.cycleStartMs > 0) return record.cycleStartMs;
        try {
            return LocalDate.parse(record.date.substring(0, 10)).atStartOfDay(ZoneId.systemDefault())
                    .toInstant().toEpochMilli();
        } catch (RuntimeException ignored) {
            return Long.MIN_VALUE;
        }
    }

    public static DayRecord getDayRecord(String date) {
        return dayRecords.get(date);
    }

    private static final DateTimeFormatter CYCLE_LABEL_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yy HH:mm");

    /**
     * Formats a day record's title as "{@code start - end}" (dd/MM/yy HH:mm each), spanning
     * from when this record's fuel cycle started to when it ended (or "now" if still in
     * progress). Legacy/manually-added records without real timestamps fall back to treating
     * {@link DayRecord#date} as a full calendar-day span, so old data still displays sensibly.
     */
    public static String formatCycleRange(DayRecord record) {
        long start = record.cycleStartMs;
        long end = record.cycleEndMs;
        if (start <= 0) {
            start = LocalDate.parse(record.date.substring(0, 10)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        }
        if (end <= 0) {
            end = start + DAY_MS;
        }
        return formatEpochMs(start) + " - " + formatEpochMs(end);
    }

    private static String formatEpochMs(long epochMs) {
        return CYCLE_LABEL_FORMAT.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneId.systemDefault()));
    }

    private static DayRecord getOrCreateDayRecord(String date) {
        return dayRecords.computeIfAbsent(date, d -> {
            DayRecord record = new DayRecord(d);
            record.mobKillCoinsAt100 = mobKillCoinsAt100Baseline;
            record.cycleStartMs = System.currentTimeMillis();
            return record;
        });
    }

    private static DayRecord getOrCreateCycleDayRecord(long cohortStart, int dayIndex, boolean freshCohort) {
        long slotStart = cohortStart + (long) dayIndex * DAY_MS;
        String date = daySlotKey(cohortStart, dayIndex);
        DayRecord existing = dayRecords.get(date);
        if (freshCohort && existing != null && existing.cycleStartMs > 0 && existing.cycleStartMs != slotStart) {
            String archivedKey = date + "~" + existing.cycleStartMs;
            while (dayRecords.containsKey(archivedKey)) {
                archivedKey += "~";
            }
            dayRecords.remove(date);
            existing.date = archivedKey;
            dayRecords.put(archivedKey, existing);
            Set<String> counted = minionsCountedByDaySlot.remove(date);
            if (counted != null) minionsCountedByDaySlot.put(archivedKey, counted);
        }
        return getOrCreateDayRecord(date);
    }

    /**
     * Computes the DayRecord key for the given day-slot index within a cohort that
     * started at {@code cohortStart} — the calendar date that particular 24h span
     * started on. Slots are exactly 24h apart, but the key advances by exactly one calendar day
     * per index even when the clocks change in between (where 24h steps would repeat or skip a
     * date and two days would share a record).
     */
    private static String daySlotKey(long cohortStart, int dayIndex) {
        return FuelDayTime.slotDate(cohortStart, dayIndex, ZoneId.systemDefault());
    }

    /** Matches a modern armor-stand key from {@code MinionFuelTracker.buildArmorStandKey()}: a
     *  block position followed by '|'-separated equipment slots, e.g. "-39,213,10|...". */
    private static final java.util.regex.Pattern ARMOR_STAND_KEY_PATTERN =
            java.util.regex.Pattern.compile("^-?\\d+,-?\\d+,-?\\d+\\|.*");

    /** True when {@code key} is a position+equipment armor-stand key (see the pattern above). */
    static boolean isArmorStandFormatKey(String key) {
        return key != null && ARMOR_STAND_KEY_PATTERN.matcher(key).matches();
    }

    /**
     * True for any key that identifies one specific physical minion: either a permanent
     * upgrade-uuid key (the preferred modern form, see {@link MinionIdentityRegistry}) or
     * the older position+equipment armor-stand key. A bare GUI title is neither.
     */
    private static boolean isPerMinionKey(String key) {
        return MinionIdentityRegistry.isUuidKey(key) || isArmorStandFormatKey(key);
    }

    /**
     * Returns every stored armor-stand key recorded at the given block position, other than
     * {@code exceptKey}.
     *
     * <p>An armor-stand key is "{@code x,y,z}" followed by the stand's equipment, and keys
     * saved before the hand slots were excluded also contain whatever the minion was
     * holding — an item Hypixel re-randomizes every time the minion loads in. Those keys
     * therefore changed on almost every rejoin, stranding the minion's saved fuel-days
     * under keys that will never be matched again. The block position, by contrast, is
     * stable and holds exactly one minion, so it is the reliable half of the key and the
     * right thing to re-attach stranded state by.
     *
     * @param position the "{@code x,y,z}" prefix of an armor-stand key.
     */
    public static List<String> findMinionKeysAtPosition(String position, String exceptKey) {
        if (position == null || position.isEmpty()) return List.of();
        String prefix = position + "|";

        Set<String> candidates = new HashSet<>(minionExpiries.keySet());
        candidates.addAll(minionFuelUnitsQueued.keySet());
        for (Set<String> counted : minionsCountedByDaySlot.values()) candidates.addAll(counted);

        return candidates.stream()
                .filter(key -> key.startsWith(prefix))
                .filter(key -> !key.equals(exceptKey))
                .sorted()
                .toList();
    }

    /**
     * Moves all saved per-minion fuel state from {@code oldKey} onto {@code newKey}, used
     * when a minion previously tracked by its armor stand's position+equipment is
     * re-identified by a permanent minion-upgrade uuid (see {@link MinionIdentityRegistry}).
     * Purely a rename: expiries, queued fuel-unit counts and per-day-slot attribution all
     * carry over untouched, so an in-progress or queued fuel-day keeps running exactly as
     * it was.
     *
     * <p>If {@code newKey} somehow already has state of its own (e.g. two upgrades that
     * were previously registered separately ending up in the same minion), the two are
     * merged conservatively — the longer expiry and larger queued count win, and any
     * day-slot that had counted both keys as separate minions is decremented back to one
     * so the day's minion count stays accurate.
     *
     * @return true when anything was actually migrated.
     */
    public static boolean renameMinionKey(String oldKey, String newKey) {
        if (oldKey == null || newKey == null) return false;
        if (oldKey.isEmpty() || newKey.isEmpty() || oldKey.equals(newKey)) return false;

        boolean changed = false;

        Long expiry = minionExpiries.remove(oldKey);
        if (expiry != null) {
            Long existing = minionExpiries.get(newKey);
            if (existing != null) {
                System.out.println("[FuelCycleTracker] Minion key '" + newKey + "' already had fuel state "
                        + "while migrating '" + oldKey + "' onto it; merging conservatively.");
            }
            minionExpiries.put(newKey, existing == null ? expiry : Math.max(existing, expiry));
            changed = true;
        }

        Integer queued = minionFuelUnitsQueued.remove(oldKey);
        if (queued != null) {
            Integer existing = minionFuelUnitsQueued.get(newKey);
            minionFuelUnitsQueued.put(newKey, existing == null ? queued : Math.max(existing, queued));
            changed = true;
        }

        Integer migratedGrade = minionFuelGrades.remove(oldKey);
        if (migratedGrade != null) minionFuelGrades.putIfAbsent(newKey, migratedGrade);

        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            if (!entry.getValue().remove(oldKey)) continue;
            changed = true;
            if (!entry.getValue().add(newKey)) {
                // Both keys were counted toward this day slot, but they are the same
                // physical minion — drop the now-duplicated count.
                DayRecord record = dayRecords.get(entry.getKey());
                if (record != null && record.minionsRefueledAuto > 0) {
                    record.minionsRefueledAuto--;
                    removeFuelGrade(record, migratedGrade);
                }
            }
        }

        if (changed) {
            System.out.println("[FuelCycleTracker] Migrated minion key '" + oldKey + "' -> '" + newKey + "'.");
            save();
        }
        return changed;
    }

    /**
     * Removes any saved per-minion entry whose key identifies no specific physical
     * minion — i.e. a bare GUI-title fallback key like {@code "Inferno Minion XI"}, rather
     * than a permanent upgrade-uuid key or a position+armor armor-stand key (see
     * {@link #isPerMinionKey(String)}) — but only when at least one per-minion key also
     * exists at the same time.
     *
     * <p>A title-only key can't reliably represent one specific physical minion (every minion
     * of the same type/tier shares the same GUI title), so it's only ever meant to be a
     * last-resort fallback for the rare case a minion GUI opens without a captured armor-stand
     * right-click (e.g. via the favourite-GUI shortcut). If a title-only key is found alongside
     * real per-minion keys, it's almost certainly stale data left over from before
     * per-minion tracking existed, not a currently legitimate parallel mechanism — left
     * alone, such an entry can sit with an expiry far in the future indefinitely, which both
     * permanently blocks the cohort from ever being treated as "fully run dry" (since
     * {@code minionExpiries} never becomes empty) and keeps re-queuing a phantom single-minion
     * count onto every future day-slot up to its expiry. Purging it also decrements
     * {@code minionsRefueledAuto} on every not-yet-closed day-slot it had been counted toward,
     * so the bogus count doesn't linger in already-queued day records either.
     *
     * <p>{@code minionFuelUnitsQueued} is swept as well, and separately, because a stale
     * title-only key does not always appear in both maps — a fallback key that picked up
     * the name of the fuel item rather than a minion (e.g. {@code "Inferno Minion Fuel"})
     * can be left behind in the queued map alone, where it would otherwise never be
     * reachable by any real minion and never be cleaned up.
     */
    private static void purgeStaleLegacyMinionKeys() {
        if (minionExpiries.isEmpty()) return;
        boolean hasModernKey = minionExpiries.keySet().stream()
                .anyMatch(FuelCycleTracker::isPerMinionKey);
        if (!hasModernKey) return;

        boolean changed = false;

        List<String> legacyKeys = minionExpiries.keySet().stream()
                .filter(k -> !isPerMinionKey(k))
                .collect(java.util.stream.Collectors.toList());

        for (String legacyKey : legacyKeys) {
            minionExpiries.remove(legacyKey);
            minionFuelUnitsQueued.remove(legacyKey);
            Integer legacyGrade = minionFuelGrades.remove(legacyKey);
            changed = true;
            for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
                if (entry.getValue().remove(legacyKey)) {
                    DayRecord record = dayRecords.get(entry.getKey());
                    if (record != null && record.minionsRefueledAuto > 0) {
                        record.minionsRefueledAuto -= 1;
                        removeFuelGrade(record, legacyGrade);
                    }
                }
            }
            System.out.println("[FuelCycleTracker] Purged stale legacy (pre-armor-stand-tracking) "
                    + "minion key '" + legacyKey + "' from saved data.");
        }

        // Sweep queued-only leftovers: a stale fallback key with no expiry of its own is
        // invisible to the loop above, but still inflates this minion's queued fuel count
        // if it is ever matched again.
        List<String> queuedOnlyKeys = minionFuelUnitsQueued.keySet().stream()
                .filter(k -> !isPerMinionKey(k))
                .collect(java.util.stream.Collectors.toList());

        for (String queuedKey : queuedOnlyKeys) {
            minionFuelUnitsQueued.remove(queuedKey);
            Integer queuedGrade = minionFuelGrades.remove(queuedKey);
            changed = true;
            for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
                if (entry.getValue().remove(queuedKey)) {
                    DayRecord record = dayRecords.get(entry.getKey());
                    if (record != null && record.minionsRefueledAuto > 0) {
                        record.minionsRefueledAuto -= 1;
                        removeFuelGrade(record, queuedGrade);
                    }
                }
            }
            System.out.println("[FuelCycleTracker] Purged stale queued-fuel entry for non-minion key '"
                    + queuedKey + "' from saved data.");
        }

        if (changed) save();
    }

    /**
     * Returns the key of the record for the currently active fuel-day (see the class
     * javadoc), or today's calendar date if no cohort is currently in progress. This is
     * what "current"/"today's" fields (e.g. the moulconfig gabagool price/amount
     * overrides, and SackIncomeTracker's auto-tracked gabagool amount) should read/write
     * against, instead of the live calendar date directly — otherwise editing "today's"
     * values while an existing fuel-day is still running past midnight would silently
     * create a disconnected, mostly-empty record for the new calendar date rather than
     * updating the fuel-day that's actually in progress.
     */
    public static String getCurrentCycleDateKey() {
        return cohortStartMs > 0 ? daySlotKey(cohortStartMs, activeDaySlotIndex) : LocalDate.now().toString();
    }

    /** Returns the currently active fuel-day, without creating one when no fuel was placed. */
    public static DayRecord getToday() {
        return dayRecords.get(getCurrentCycleDateKey());
    }

    /** A display-only snapshot of one minion's active fuel expiry. */
    public static class MinionExpiry {
        public final String key;
        public final String name;
        public final String position;
        public final long expiresAt;

        private MinionExpiry(String key, String name, String position, long expiresAt) {
            this.key = key;
            this.name = name;
            this.position = position;
            this.expiresAt = expiresAt;
        }
    }

    /** Returns active minions ordered by the time remaining on their fuel. */
    public static List<MinionExpiry> getActiveMinionExpiries(long now) {
        List<MinionExpiry> result = new ArrayList<>();
        for (Map.Entry<String, Long> entry : minionExpiries.entrySet()) {
            long expiry = entry.getValue();
            if (expiry <= now) continue;
            String name = MinionIdentityRegistry.displayNameFor(entry.getKey());
            String position = MinionIdentityRegistry.positionFor(entry.getKey());
            result.add(new MinionExpiry(
                    entry.getKey(),
                    name != null && !name.isBlank() ? name : "Minion",
                    position != null && !position.isBlank() ? position : entry.getKey(),
                    expiry));
        }
        result.sort(Comparator.comparingLong(expiry -> expiry.expiresAt));
        return result;
    }

    /** How far a minion's fuel may differ from the average of the highest-day minions' before it counts as out of sync. */
    static final long OUT_OF_SYNC_MS = 8L * 60 * 60 * 1000;

    /**
     * The average fuel expiry of the minions with the most whole days of fuel left (everyone showing, say,
     * 4d 0s to 4d 23h 59m 59s when 4 is the highest), or -1 when no minion has fuel. Minions with less fuel
     * left than that don't pull the average down, since they are the ones that are behind.
     */
    public static long highestDayAverageExpiry(long now) {
        return highestDayAverageExpiry(getActiveMinionExpiries(now), now);
    }

    private static long highestDayAverageExpiry(List<MinionExpiry> active, long now) {
        long highestDay = -1;
        for (MinionExpiry minion : active) highestDay = Math.max(highestDay, (minion.expiresAt - now) / DAY_MS);
        if (highestDay < 0) return -1;

        long total = 0;
        int count = 0;
        for (MinionExpiry minion : active) {
            if ((minion.expiresAt - now) / DAY_MS != highestDay) continue;
            total += minion.expiresAt;
            count++;
        }
        return total / count;
    }

    /**
     * The active minions whose fuel expires more than {@link #OUT_OF_SYNC_MS} away from
     * {@link #highestDayAverageExpiry the average of the highest-day minions}, each with how far from it:
     * positive when it has more time left, negative when it has less. Needs at least two minions, as one
     * has nothing to be out of sync with.
     */
    public static Map<String, Long> getOutOfSyncMinions(long now) {
        List<MinionExpiry> active = getActiveMinionExpiries(now);
        Map<String, Long> result = new LinkedHashMap<>();
        if (active.size() < 2) return result;

        long reference = highestDayAverageExpiry(active, now);
        for (MinionExpiry minion : active) {
            long difference = minion.expiresAt - reference;
            if (Math.abs(difference) > OUT_OF_SYNC_MS) result.put(minion.key, difference);
        }
        return result;
    }

    /**
     * Sets when one minion's fuel runs out, for correcting a minion that has drifted from the rest (time added
     * or taken off it by hand). That minion's expiry changes, and it is added to or taken off the fuel-days
     * that are still open to match; days that already ended are left as they are.
     *
     * @return false if the minion isn't in the active cohort or {@code expiresAt} isn't in the future
     */
    public static boolean setMinionExpiry(String key, long expiresAt) {
        if (key == null || !minionExpiries.containsKey(key) || expiresAt <= System.currentTimeMillis()) return false;
        minionExpiries.put(key, expiresAt);
        alignDayCountsWithExpiry(key, expiresAt);
        save();
        return true;
    }

    /**
     * Brings the open fuel-days in line with a minion whose expiry was changed: it is counted on every day up
     * to the one its fuel now reaches, and taken
     * off any later open day it was counted on. Days that already ended keep their counts.
     */
    private static boolean alignDayCountsWithExpiry(String key, long expiresAt) {
        if (cohortStartMs <= 0) return false;

        // The day the fuel ends in is the one after its last full day, as when it was placed
        int newUnits = Math.max(activeDaySlotIndex + 1, dayIndexAt(cohortStartMs, expiresAt));
        int oldUnits = minionFuelUnitsQueued.getOrDefault(key, inferQueuedFuelUnits(key, cohortStartMs));
        int grade = minionFuelGrades.getOrDefault(key, -1);

        List<Integer> addedDays = new ArrayList<>();
        boolean changed = false;
        for (int dayIndex = activeDaySlotIndex; dayIndex < Math.max(newUnits, oldUnits); dayIndex++) {
            String daySlot = daySlotKey(cohortStartMs, dayIndex);
            Set<String> counted = minionsCountedByDaySlot.get(daySlot);
            boolean isCounted = counted != null && counted.contains(key);

            if (dayIndex < newUnits && !isCounted) {
                DayRecord record = getOrCreateCycleDayRecord(cohortStartMs, dayIndex, false);
                applySlotTimes(record, cohortStartMs, dayIndex);
                minionsCountedByDaySlot.computeIfAbsent(daySlot, k -> ConcurrentHashMap.newKeySet()).add(key);
                record.minionsRefueledAuto += 1;
                record.addFuelGrade(grade, 1);
                addedDays.add(dayIndex);
                changed = true;
            } else if (dayIndex >= newUnits && isCounted) {
                counted.remove(key);
                changed = true;
                DayRecord record = dayRecords.get(daySlot);
                if (record != null && !isClosed(record) && record.minionsRefueledAuto > 0) {
                    record.minionsRefueledAuto--;
                    removeFuelGrade(record, grade >= 0 ? grade : null);
                }
            }
        }
        minionFuelUnitsQueued.put(key, newUnits);
        removeEmptyFutureDayRecords();
        if (!addedDays.isEmpty()) priceDaysInBackground(cohortStartMs, addedDays);
        return changed;
    }

    /**
     * Brings the open fuel-days' minion counts in line with every tracked minion's current expiry, which
     * repairs days left behind by expiry changes made before that kept them in step.
     */
    public static void realignDayCounts() {
        if (cohortStartMs <= 0) return;

        boolean changed = false;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : minionExpiries.entrySet()) {
            if (entry.getValue() > now) changed |= alignDayCountsWithExpiry(entry.getKey(), entry.getValue());
        }
        if (changed) save();
    }

    /** How close under a whole day a tracked time may be to the inventory's day count and still agree with it. */
    private static final long DAY_COUNT_TOLERANCE_MS = 5 * 60 * 1000L;

    /** Differences smaller than this between the tracked and shown time are clock noise, not drift. */
    private static final long EXACT_TIME_TOLERANCE_MS = 2_000L;

    /**
     * Works out how much fuel a minion really has from the fuel item in its inventory, given how much the
     * tracker believed it had. Under a day the item is exact to the second and wins outright. From a day up
     * it may show only whole days ("5 Days"), which then replace the tracked day count while the tracked
     * hours, minutes and seconds are kept; an item that states more than whole days is exact too.
     *
     * @return the corrected time remaining, or {@code trackedMs} when they already agree
     */
    static long reconcileRemainingMs(long trackedMs, long shownMs) {
        if (shownMs < 0) return trackedMs;
        if (shownMs < DAY_MS || shownMs % DAY_MS != 0) {
            return Math.abs(shownMs - trackedMs) <= EXACT_TIME_TOLERANCE_MS ? trackedMs : shownMs;
        }

        long shownDays = shownMs / DAY_MS;
        long trackedDays = Math.max(0, trackedMs) / DAY_MS;
        if (trackedDays == shownDays) return trackedMs;
        // The item's own timer can run slightly behind ours, so a tracked time just short of the shown day count agrees
        if (trackedMs < shownMs && shownMs - trackedMs <= DAY_COUNT_TOLERANCE_MS) return trackedMs;
        return shownDays * DAY_MS + trackedMs % DAY_MS;
    }

    /**
     * Corrects a tracked minion's fuel expiry from the fuel timer shown in its open inventory
     * (see {@link #reconcileRemainingMs}).
     *
     * @return true if the expiry changed
     */
    public static boolean syncMinionWithInventory(String key, long shownRemainingMs) {
        return syncMinionWithInventory(key, shownRemainingMs, System.currentTimeMillis());
    }

    static boolean syncMinionWithInventory(String key, long shownRemainingMs, long now) {
        Long expiry = key == null ? null : minionExpiries.get(key);
        if (expiry == null || expiry <= now) return false;

        long trackedMs = expiry - now;
        long correctedMs = reconcileRemainingMs(trackedMs, shownRemainingMs);
        return correctedMs != trackedMs && correctedMs > 0 && setMinionExpiry(key, now + correctedMs);
    }

    public static boolean hasActiveCohort() {
        return cohortStartMs > 0 && !minionExpiries.isEmpty();
    }

    /**
     * Ends the active cohort immediately, discarding all queued fuel-days after the
     * currently active one. The current day is closed at the moment of the action.
     */
    public static void forceEndCohort() {
        long now = System.currentTimeMillis();
        if (!hasActiveCohort()) return;

        String activeSlot = daySlotKey(cohortStartMs, activeDaySlotIndex);
        DayRecord activeRecord = dayRecords.get(activeSlot);
        boolean closedActiveDay = false;
        if (activeRecord != null && !activeRecord.cycleClosed) {
            activeRecord.cycleEndMs = Math.max(activeRecord.cycleStartMs + 1, now);
            activeRecord.manualCycleTimes = true;
            activeRecord.cycleClosed = true;
            minionsCountedByDaySlot.remove(activeSlot);
            closedActiveDay = true;
        }

        long firstFutureSlotStart = slotEndMs(cohortStartMs, activeDaySlotIndex);
        dayRecords.entrySet().removeIf(entry -> {
            DayRecord record = entry.getValue();
            return record.cycleStartMs >= firstFutureSlotStart
                    && record.cycleStartMs <= maxExpiryForCurrentCohort();
        });

        minionsCountedByDaySlot.clear();
        minionExpiries.clear();
        minionFuelUnitsQueued.clear();
        cohortStartMs = 0;
        activeDaySlotIndex = 0;
        lastTickTime = now;
        wasOnIslandLastTick = false;

        // Sent once the queued fuel is discarded, so "only when all fuel expires" counts this as the end
        if (closedActiveDay) {
            FuelExpiredAlertTracker.onFuelDayUp(activeRecord.minionsRefueledAuto,
                    fuelRemainingAfter(activeRecord, now));
        }
        if (closedActiveDay) captureEndOfDayPrices(List.of(activeRecord));
        save();
    }

    private static long maxExpiryForCurrentCohort() {
        long maxExpiry = 0;
        for (long expiry : minionExpiries.values()) {
            maxExpiry = Math.max(maxExpiry, expiry);
        }
        return maxExpiry;
    }

    public static void setManualMinionCount(String date, Integer value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.manualMinionCount = value;
        save();
    }

    public static void setGabagoolPrice(String date, double value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.gabagoolPrice = Math.max(0.0, value);
        record.manualGabagoolPrice = true;
        save();
    }

    /** Clears a manual price override, reverting the day to the automatic VCG price. */
    public static void clearManualGabagoolPrice(String date) {
        DayRecord record = dayRecords.get(date);
        if (record == null || !record.manualGabagoolPrice) return;
        record.manualGabagoolPrice = false;
        save();
    }

    /** Sets a manual override for gabagool amount, taking precedence over the auto-tracked value. */
    public static void setGabagoolAmount(String date, double value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.manualGabagoolAmount = Math.max(0.0, value);
        save();
    }

    /** Clears the manual override, reverting the day back to using the auto-tracked gabagool amount. */
    public static void clearManualGabagoolAmount(String date) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.manualGabagoolAmount = null;
        save();
    }

    /**
     * Adds to today's auto-tracked gabagool amount. Called by {@link SackIncomeTracker} whenever a
     * positive Crude Gabagool sack-gain is detected in Hypixel's periodic "[Sacks]" chat message.
     * No-ops for non-positive deltas (sack losses/removals aren't "collected" amounts).
     */
    public static void addAutoGabagoolAmount(String date, double delta) {
        if (delta <= 0) return;
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.gabagoolAmountAuto += delta;
        save();
    }

    /** Sets a manual override for this day's fuel cost, taking precedence over the auto-estimated value. */
    public static void setFuelCost(String date, double value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.manualFuelCost = Math.max(0.0, value);
        save();
    }

    /** Clears the manual fuel cost override, reverting the day back to the auto-estimated bazaar cost. */
    public static void clearManualFuelCost(String date) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.manualFuelCost = null;
        save();
    }

    public static void setMobKillCoinsAt100(String date, double value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.mobKillCoinsAt100 = Math.max(0.0, value);
        save();
    }

    public static void setNotes(String date, String value) {
        DayRecord record = dayRecords.get(date);
        if (record == null) return;
        record.notes = value != null ? value : "";
        save();
    }

    public static String formatEditableTimestamp(long epochMs) {
        return CYCLE_LABEL_FORMAT.format(LocalDateTime.ofInstant(
                Instant.ofEpochMilli(epochMs), ZoneId.systemDefault()));
    }

    public static long parseEditableTimestamp(String value) {
        LocalDateTime parsed;
        try {
            parsed = LocalDateTime.parse(value.trim(), CYCLE_LABEL_FORMAT);
        } catch (RuntimeException ignored) {
            parsed = LocalDateTime.parse(value.trim(),
                    DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
        }
        return parsed.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    /**
     * Updates a record's cycle timestamps. For an active or queued record, later records
     * are moved with it so the queue remains contiguous; completed historical records are
     * left untouched unless they are the record explicitly edited.
     */
    public static boolean setCycleTimes(String date, long startMs, long endMs) {
        DayRecord selected = dayRecords.get(date);
        if (selected == null || startMs <= 0 || endMs <= startMs) return false;

        long oldStart = selected.cycleStartMs;
        if (oldStart <= 0) oldStart = startMs;
        long oldEnd = selected.cycleEndMs;
        long oldEffectiveEnd = oldEnd > oldStart ? oldEnd : oldStart + DAY_MS;
        boolean wasActiveRecord = cohortStartMs > 0
                && date.equals(daySlotKey(cohortStartMs, activeDaySlotIndex));
        long now = System.currentTimeMillis();
        boolean wasClosed = selected.isClosed();
        selected.cycleStartMs = startMs;
        selected.cycleEndMs = endMs;
        selected.manualCycleTimes = true;
        // The span is now what was typed in, so a warp's credit no longer applies to it
        selected.timeWarpedMs = 0;
        // Only a day whose alert already fired stays closed, and only while its new end is
        // still in the past. A manually-timed record always has an end set, so using that
        // as the "closed" marker would silently swallow the alert of an active/queued day.
        selected.cycleClosed = wasClosed && endMs <= now;

        if (wasActiveRecord) {
            long shift = endMs - oldEffectiveEnd;
            long newCohortStart = cohortStartMs + (startMs - slotStartMs(cohortStartMs, activeDaySlotIndex));
            String newKey = daySlotKey(newCohortStart, activeDaySlotIndex);
            if (!date.equals(newKey)) {
                DayRecord collision = dayRecords.get(newKey);
                if (collision != null && collision != selected) {
                    String archivedKey = newKey + "~" + collision.cycleStartMs;
                    while (dayRecords.containsKey(archivedKey)) archivedKey += "~";
                    dayRecords.remove(newKey);
                    collision.date = archivedKey;
                    dayRecords.put(archivedKey, collision);
                    Set<String> collisionCounted = minionsCountedByDaySlot.remove(newKey);
                    if (collisionCounted != null) {
                        minionsCountedByDaySlot.put(archivedKey, collisionCounted);
                    }
                }
                dayRecords.remove(date);
                selected.date = newKey;
                dayRecords.put(newKey, selected);
                Set<String> counted = minionsCountedByDaySlot.remove(date);
                if (counted != null) minionsCountedByDaySlot.put(newKey, counted);
            }
            cohortStartMs = newCohortStart;
            if (shift != 0) {
                for (Map.Entry<String, Long> entry : minionExpiries.entrySet()) {
                    entry.setValue(entry.getValue() + shift);
                }
            }
        }

        boolean activeOrQueued = oldEnd <= 0 || oldStart >= now || oldEnd > now;
        if (activeOrQueued) {
            final long oldStartForSort = oldStart;
            List<DayRecord> ordered = new ArrayList<>(dayRecords.values());
            ordered.sort(Comparator.comparingLong(record -> {
                if (record == selected) return oldStartForSort;
                if (record.cycleStartMs > 0) return record.cycleStartMs;
                try {
                    return LocalDate.parse(record.date.substring(0, 10)).atStartOfDay(ZoneId.systemDefault())
                            .toInstant().toEpochMilli();
                } catch (RuntimeException ignored) {
                    return Long.MAX_VALUE;
                }
            }));
            int selectedIndex = ordered.indexOf(selected);
            if (selectedIndex >= 0) {
                long previousEnd = endMs;
                for (int i = selectedIndex + 1; i < ordered.size(); i++) {
                    DayRecord next = ordered.get(i);
                    if (next.date != null && next.date.contains("~")) continue;
                    long duration = next.cycleEndMs > next.cycleStartMs
                            ? next.cycleEndMs - next.cycleStartMs : DAY_MS;
                    boolean nextWasClosed = next.isClosed();
                    next.cycleStartMs = previousEnd;
                    next.cycleEndMs = previousEnd + duration;
                    next.manualCycleTimes = true;
                    next.cycleClosed = nextWasClosed && next.cycleEndMs <= now;
                    previousEnd = next.cycleEndMs;
                }
            }
        }
        save();
        return true;
    }

    public static void removeDayRecord(String date) {
        if (dayRecords.remove(date) != null) {
            minionsCountedByDaySlot.remove(date);
            save();
        }
    }

    /**
     * Appends a brand new queued day directly after whichever existing day-record is
     * latest (by {@link DayRecord#cycleStartMs}), carrying over that day's effective
     * minion count and fuel cost as manual overrides — so the new day is immediately
     * useful without requiring any input, matching what queuing extra fuel-days from an
     * actual fuel placement would look like. Everything else (AFK/mob-kill coins,
     * gabagool, notes) starts fresh like any other new day. If no day-records exist yet,
     * starts a brand new queue from today with zero minions/cost.
     */
    public static DayRecord appendQueuedDay() {
        List<DayRecord> existing = getDayRecordsDescending();

        long nextCycleStart;
        int minionCount;
        double fuelCost;
        if (!existing.isEmpty()) {
            DayRecord last = existing.get(0);
            long lastStart = last.cycleStartMs > 0
                    ? last.cycleStartMs
                    : recordStartForSorting(last);
            // Directly after the last day ends: its real end, which for a day that was
            // edited by hand or shortened by a time warp is not necessarily start + 24h.
            nextCycleStart = last.cycleStartMs > 0 ? effectiveEndMs(last) : lastStart + DAY_MS;
            minionCount = last.getEffectiveMinionCount();
            fuelCost = last.getEffectiveFuelCost();
        } else {
            nextCycleStart = System.currentTimeMillis();
            minionCount = 0;
            fuelCost = 0.0;
        }

        // Guard against colliding with an already-existing record at that calendar date
        // (e.g. a rare DST edge case) by advancing a further day at a time until free.
        String date;
        do {
            date = LocalDate.ofInstant(Instant.ofEpochMilli(nextCycleStart), ZoneId.systemDefault()).toString();
            if (!dayRecords.containsKey(date)) break;
            nextCycleStart += DAY_MS;
        } while (true);

        DayRecord record = getOrCreateDayRecord(date);
        record.cycleStartMs = nextCycleStart;
        record.manualMinionCount = minionCount;
        record.manualFuelCost = fuelCost;
        if (!existing.isEmpty() && existing.get(0).fuelGradeCounts != null) {
            record.fuelGradeCounts = existing.get(0).fuelGradeCounts.clone();
        }
        save();
        return record;
    }

    // -------------------------------------------------------------------------
    // Enchanted Clock time warps
    // -------------------------------------------------------------------------

    /** Wall-clock start of day-slot {@code dayIndex} of the cohort that began at {@code cohortStart}. */
    private static long slotStartMs(long cohortStart, int dayIndex) {
        return MinionTimeWarp.slotStart(cohortStart, DAY_MS, dayIndex, timeWarps);
    }

    /** Wall-clock end of day-slot {@code dayIndex} of the cohort that began at {@code cohortStart}. */
    private static long slotEndMs(long cohortStart, int dayIndex) {
        return MinionTimeWarp.slotEnd(cohortStart, DAY_MS, dayIndex, timeWarps);
    }

    /** The day-slot of the cohort that began at {@code cohortStart} that {@code time} falls in. */
    private static int dayIndexAt(long cohortStart, long time) {
        return MinionTimeWarp.dayIndexAt(cohortStart, DAY_MS, time, timeWarps);
    }

    /**
     * Total time minions were warped forward after {@code sinceMs}. Fuel units run out this
     * much sooner than the wall clock alone says.
     */
    static long warpedMsSince(long sinceMs) {
        return MinionTimeWarp.warpedSince(timeWarps, sinceMs);
    }

    /**
     * Gives a day-slot's record its real start (and end, if the slot is not a plain 24h).
     * Records that were set explicitly (by hand or by an earlier warp) and ones that
     * already ended keep the times they have.
     */
    private static void applySlotTimes(DayRecord record, long cohortStart, int dayIndex) {
        if (record.manualCycleTimes || isClosed(record)) return;

        long start = slotStartMs(cohortStart, dayIndex);
        long end = slotEndMs(cohortStart, dayIndex);
        record.cycleStartMs = start;
        if (end - start != DAY_MS) {
            record.cycleEndMs = Math.max(end, start + 1);
            record.manualCycleTimes = true;
            // A slot cut short by a warp that happened before it was queued still gets its full 24 hours
            if (end - start < DAY_MS) record.timeWarpedMs = DAY_MS - (end - start);
        }
    }

    /**
     * An Enchanted Clock was used: every minion's timeline just moved {@code amountMs}
     * closer. The end of the current fuel-day and of every later day (and every minion's
     * fuel expiry) happens that much sooner. A boundary that was less than
     * {@code amountMs} away can only move up to "now" — that day ends right now, and the
     * rest of the warp comes off the next day instead (see {@link MinionTimeWarp}).
     * Days that already ended are left as they were.
     *
     * @return how many tracked minions had their fuel expiry moved.
     */
    public static int onTimeWarp(long amountMs) {
        return onTimeWarp(amountMs, System.currentTimeMillis());
    }

    static int onTimeWarp(long amountMs, long now) {
        if (amountMs <= 0) return 0;

        // A day that had already run out by now must keep its real end time, not be
        // pulled back, so close those out before anything moves.
        checkDueDayRecords(now);

        int minionsMoved = 0;
        for (Map.Entry<String, Long> entry : minionExpiries.entrySet()) {
            long expiry = entry.getValue();
            long shifted = MinionTimeWarp.shiftBoundary(expiry, now, amountMs);
            if (shifted == expiry) continue;
            entry.setValue(shifted);
            minionsMoved++;
        }

        // Every day that hasn't ended yet — the active one and any queued after it, whether
        // they came from fueling or were appended by hand — gets explicit times. They are no
        // longer a plain start + 24h, which is also why they are marked as set explicitly.
        for (DayRecord record : dayRecords.values()) {
            if (record.cycleStartMs <= 0 || isClosed(record)) continue;

            long oldSpan = effectiveEndMs(record) - record.cycleStartMs;
            long newStart = MinionTimeWarp.shiftBoundary(record.cycleStartMs, now, amountMs);
            long newEnd = MinionTimeWarp.shiftBoundary(effectiveEndMs(record), now, amountMs);
            record.cycleStartMs = newStart;
            record.cycleEndMs = Math.max(newEnd, newStart + 1);
            record.manualCycleTimes = true;
            record.cycleClosed = false;
            // The day got shorter, but the minions still run for all of it
            long lost = oldSpan - (record.cycleEndMs - record.cycleStartMs);
            if (lost > 0) record.timeWarpedMs += lost;
        }

        timeWarps.add(new MinionTimeWarp.Warp(now, amountMs));
        while (timeWarps.size() > MAX_REMEMBERED_WARPS) timeWarps.remove(0);

        // The days that this warp ended right now (a boundary less than amountMs away) are
        // closed on the next tick like any other day whose end has passed.
        save();
        return minionsMoved;
    }

    // -------------------------------------------------------------------------
    // Public API — fueling
    // -------------------------------------------------------------------------

    /** Kept for backwards compatibility — treats it as a single unit of fuel for an unspecified minion. */
    public static void onMinionFueled() {
        onMinionFueled("unknown", 1);
    }

    /** Kept for backwards compatibility — attributes the fuel to an unspecified minion key. */
    public static void onMinionFueled(int fuelCount) {
        onMinionFueled("unknown", fuelCount);
    }

    /**
     * Removes a minion from the active fuel cohort when its fuel slot is observed empty.
     * Without this, manually emptied minions remain in {@code minionExpiries} until their
     * old tracked expiry, causing later fueling to be split across stale future day-slots.
     */
    public static void onMinionFuelRemoved(String minionKey) {
        if (minionKey == null || minionKey.isEmpty()) return;
        if (!removeMinionFuelState(minionKey)) return;

        removeEmptyFutureDayRecords();

        resetCohortIfEmpty();
        save();
    }

    /** Removes one minion's expiry and its contribution to any still-open day slots. */
    private static boolean removeMinionFuelState(String minionKey) {
        if (minionExpiries.remove(minionKey) == null) return false;
        minionFuelUnitsQueued.remove(minionKey);
        Integer minionGrade = minionFuelGrades.remove(minionKey);

        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            if (!entry.getValue().remove(minionKey)) continue;
            DayRecord record = dayRecords.get(entry.getKey());
            if (record != null && !isClosed(record) && record.minionsRefueledAuto > 0) {
                record.minionsRefueledAuto--;
                removeFuelGrade(record, minionGrade);
            }
        }
        return true;
    }

    /** Takes one minion's fuel grade off a day: its own when known, otherwise the one the day used most. */
    private static void removeFuelGrade(DayRecord record, Integer minionGrade) {
        int grade = minionGrade != null ? minionGrade : record.getFuelGrade();
        record.addFuelGrade(grade, -1);
    }

    /** Removes expired state left behind when a minion was not opened as its fuel ran out. */
    private static void removeExpiredMinionFuel(long now) {
        List<String> expiredKeys = minionExpiries.entrySet().stream()
                .filter(entry -> entry.getValue() <= now)
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toList());
        for (String expiredKey : expiredKeys) {
            removeExpiredMinionState(expiredKey, now);
        }
        if (!expiredKeys.isEmpty()) {
            removeEmptyFutureDayRecords();
            resetCohortIfEmpty();
        }
    }

    /** Reconstructs a legacy minion's queued cycle count from the saved day-slot sets. */
    private static int inferQueuedFuelUnits(String minionKey, long cohortStart) {
        int highestDayIndex = -1;
        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            if (!entry.getValue().contains(minionKey)) continue;
            DayRecord record = dayRecords.get(entry.getKey());
            if (record == null || record.cycleStartMs <= 0) continue;
            // Half a day in, so a start that is a little off its slot boundary still
            // rounds to that slot (the slots aren't all exactly 24h once time is warped).
            int dayIndex = dayIndexAt(cohortStart, record.cycleStartMs + DAY_MS / 2);
            highestDayIndex = Math.max(highestDayIndex, dayIndex);
        }
        if (highestDayIndex >= 0) return highestDayIndex + 1;

        Long expiry = minionExpiries.get(minionKey);
        if (expiry == null || expiry <= cohortStart) return 0;
        return Math.max(1, dayIndexAt(cohortStart, expiry + DAY_MS / 2));
    }

    /** Removes expired state without changing counts for day-slots that already started. */
    private static boolean removeExpiredMinionState(String minionKey, long now) {
        if (minionExpiries.remove(minionKey) == null) return false;
        Integer minionGrade = minionFuelGrades.remove(minionKey);

        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            if (!entry.getValue().remove(minionKey)) continue;
            DayRecord record = dayRecords.get(entry.getKey());
            if (record != null && record.cycleStartMs > now && !isClosed(record)
                    && record.minionsRefueledAuto > 0) {
                record.minionsRefueledAuto--;
                removeFuelGrade(record, minionGrade);
            }
        }
        return true;
    }

    /** Starts the next fuel cohort from the next actual fueling event once none remain active. */
    private static void resetCohortIfEmpty() {
        if (!minionExpiries.isEmpty()) return;
        cohortStartMs = 0;
        activeDaySlotIndex = 0;
        minionsCountedByDaySlot.clear();
        minionFuelUnitsQueued.clear();
        minionFuelGrades.clear();
        wasOnIslandLastTick = false;
    }

    /** Drops queued records that no longer have any tracked minions after stale fuel is removed. */
    private static void removeEmptyFutureDayRecords() {
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            if (!entry.getValue().isEmpty()) continue;
            DayRecord record = dayRecords.get(entry.getKey());
            if (record == null || record.cycleStartMs <= now
                    || record.minionsRefueledAuto > 0 || record.manualMinionCount != null) {
                continue;
            }
            dayRecords.remove(entry.getKey(), record);
            minionsCountedByDaySlot.remove(entry.getKey(), entry.getValue());
        }
    }

    /**
     * Called when the minion identified by {@code minionKey} (its permanent
     * minion-upgrade uuid where it has one, else the block position + equipment of the
     * armor stand entity right-clicked to open its GUI, or its GUI title as a final
     * fallback — the same string {@link MinionFuelTracker} uses to tell
     * minions apart) is fueled with
     * {@code fuelCount} units of fuel (e.g. placing a stack of 10 at once). While fuel is
     * still active, each unit extends that specific minion's own fuel expiry by 24h,
     * queued back-to-back — other minions' timers are untouched, so fueling a batch of
     * minions never serializes their fuel-days onto one shared timeline. If its previous
     * fuel has already run out, the new units start at this fueling event instead of being
     * appended to the old expiry. Because the key is per-physical-minion rather than
     * per-title, fueling several minions of the same type/tier is correctly tracked as
     * separate minions instead of being merged into one.
     *
     * Per-minion data is only ever used internally for this expiry and cycle-number
     * bookkeeping — the day-level aggregate (minionsRefueledAuto, etc.) stays a single
     * number per day-record, not a breakdown per minion. Each of the {@code fuelCount}
     * units gets attributed to its own cycle record; a full set refueled one unit each
     * therefore contributes all minions to the same next cycle even when the GUIs are
     * opened at slightly different times.
     *
     * If tracking is disabled, fueling is ignored for tracking purposes when this
     * minion has no fuel currently active. A minion whose fuel is already active keeps
     * running/extending regardless of the toggle — we never abandon data mid-cohort.
     */
    public static void onMinionFueled(String minionKey, int fuelCount) {
        onMinionFueled(minionKey, fuelCount, -1);
    }

    /**
     * As {@link #onMinionFueled(String, int)}, also recording which grade of fuel was placed
     * ({@code 0} Rare, {@code 1} Epic, {@code 2} Legendary, or -1 when it isn't known) on each
     * day it covers, so the estimated return can use the grade that was really used.
     */
    public static void onMinionFueled(String minionKey, int fuelCount, int fuelGrade) {
        if (fuelCount <= 0) return;
        if (minionKey == null || minionKey.isEmpty()) minionKey = "unknown";
        long now = System.currentTimeMillis();

        // Discard expired entries that were not observed through a minion GUI while
        // they ran dry. This is important after downtime: the next refuel must start
        // at the actual fueling time rather than being appended to the old expiry.
        removeExpiredMinionFuel(now);

        // True only when NO minion currently has active fuel, i.e. this fueling event
        // is starting a brand new cohort from scratch.
        boolean freshCycleStart = minionExpiries.isEmpty();

        Long existingExpiry = minionExpiries.get(minionKey);
        boolean hasActiveFuel = existingExpiry != null && now < existingExpiry;

        if (!hasActiveFuel && !trackingEnabled) {
            // Fresh start for this minion (no fuel currently tracked for it, or its
            // previous fuel already ran out) with tracking disabled — ignore it.
            minionExpiries.remove(minionKey);
            minionFuelUnitsQueued.remove(minionKey);
            return;
        }

        if (freshCycleStart) {
            cohortStartMs = now;
            activeDaySlotIndex = 0;
            minionsCountedByDaySlot.clear();
            minionFuelUnitsQueued.clear();
            minionFuelGrades.clear();
        }

        // The wall-clock moment the FIRST of these newly-added units starts burning:
        // right where this minion's existing fuel leaves off if it has any active,
        // otherwise right now.
        long unitsStart = hasActiveFuel ? existingExpiry : now;
        minionExpiries.put(minionKey, unitsStart + (long) fuelCount * DAY_MS);

        int queuedBefore = hasActiveFuel
                ? minionFuelUnitsQueued.getOrDefault(minionKey, inferQueuedFuelUnits(minionKey, cohortStartMs))
                : 0;
        int currentDayIndex = dayIndexAt(cohortStartMs, now);
        int firstDayIndex;
        if (!hasActiveFuel) {
            firstDayIndex = currentDayIndex;
        } else if (queuedBefore >= currentDayIndex) {
            firstDayIndex = queuedBefore;
        } else {
            // A minion with fuel still burning always has its next unit queued at or after
            // the current day-slot, so a smaller count is stale (e.g. saved by an older
            // version that counted units from the minion's last fresh fueling rather than
            // from the cohort's first day). Using it would pile the new fuel onto old,
            // already-closed days instead of queuing (and alerting on) new ones, so derive
            // the slot from where this minion's existing fuel actually runs out instead.
            int expiryDayIndex = dayIndexAt(cohortStartMs, existingExpiry);
            firstDayIndex = Math.max(currentDayIndex, expiryDayIndex);
        }
        // Stored as the day-slot index this minion's NEXT unit lands in (the same value
        // inferQueuedFuelUnits() reconstructs), so it stays correct for a minion that was
        // freshly fueled partway through a long-running cohort.
        minionFuelUnitsQueued.put(minionKey, firstDayIndex + fuelCount);

        if (lastTickTime == 0) lastTickTime = now;

        // Attribute each newly added unit to the minion's next cycle number. This is
        // deliberately not derived from the exact timestamp: opening 32 minion GUIs
        // sequentially must still put their second fuel into one shared second cycle.
        for (int u = 0; u < fuelCount; u++) {
            int dayIndex = firstDayIndex + u;
            String daySlot = daySlotKey(cohortStartMs, dayIndex);
            DayRecord record = getOrCreateCycleDayRecord(cohortStartMs, dayIndex, freshCycleStart);
            applySlotTimes(record, cohortStartMs, dayIndex);

            Set<String> counted = minionsCountedByDaySlot.computeIfAbsent(daySlot, k -> ConcurrentHashMap.newKeySet());
            if (counted.add(minionKey)) {
                record.minionsRefueledAuto += 1;
                record.addFuelGrade(fuelGrade, 1);
            }
        }
        if (fuelGrade >= 0) minionFuelGrades.put(minionKey, fuelGrade);

        // Estimate the per-minion recipe price from the bazaar in the background so we
        // never block the client thread while a container screen is open. Each day gets
        // the same locked price for the cohort, while its total is derived from the
        // minion count attributed above. The unit price itself is snapshotted once per
        // cohort (see getCohortFuelUnitCost()) so re-fueling the same cohort later
        // doesn't cost different days at different live prices.
        List<Integer> placedDayIndexes = new ArrayList<>();
        for (int u = 0; u < fuelCount; u++) placedDayIndexes.add(firstDayIndex + u);
        priceDaysInBackground(cohortStartMs, placedDayIndexes);

        maybeBackupData();
        save();
    }

    private static void priceDaysInBackground(long cohortStart, List<Integer> dayIndexes) {
        saveExecutor.submit(() -> {
            try {
                boolean priced = false;
                for (int dayIndex : dayIndexes) {
                    DayRecord r = dayRecords.get(daySlotKey(cohortStart, dayIndex));
                    if (r == null) continue;
                    double unitCost = getDayFuelUnitCost(r, cohortStart);
                    if (unitCost > 0) {
                        r.lockedFuelCostPerMinion = unitCost;
                        r.fuelCost = unitCost * r.minionsRefueledAuto;
                        priced = true;
                    }
                }
                if (priced) save();
            } catch (Exception e) {
                System.err.println("[FuelCycleTracker] Fuel cost estimate failed: " + e.getMessage());
            }
        });
    }

    /**
     * The recipe cost of one minion's fuel on a day: each grade placed is costed at its own recipe, averaged over
     * the grades the day used. A day with no grade seen is costed as Epic fuel, which is what every day used to be.
     */
    private static double getDayFuelUnitCost(DayRecord record, long cohortStart) {
        double sum = 0;
        int units = 0;
        int[] counts = record.fuelGradeCounts;
        for (int grade = 0; counts != null && grade < counts.length && grade < FUEL_GRADES; grade++) {
            if (counts[grade] <= 0) continue;
            double cost = getCohortFuelUnitCost(cohortStart, grade);
            if (cost <= 0) return -1;
            sum += cost * counts[grade];
            units += counts[grade];
        }
        return units > 0 ? sum / units : getCohortFuelUnitCost(cohortStart, InfernoReturnCalculator.GRADE_HEAVY);
    }

    /**
     * Returns the buy-order unit price of one fuel of {@code grade} to use for every fuel-cost calculation within
     * the cohort that started at {@code cohortStart}, fetching and caching it from the live
     * bazaar the first time it's needed for that cohort and simply returning the cached
     * value for every later call (from the same or a different fueling event) within
     * that same cohort — so a day's recorded fuel cost is never affected by however the
     * live bazaar price happens to move later in the cohort's lifetime. A new cohort
     * (different {@code cohortStart}) always re-fetches a fresh price. If the live fetch
     * fails (returns <= 0, e.g. no network), nothing is cached, so the next call retries.
     */
    private static synchronized double getCohortFuelUnitCost(long cohortStart, int grade) {
        if (cachedFuelUnitCostCohortStart != cohortStart) {
            cachedFuelUnitCostCohortStart = cohortStart;
            java.util.Arrays.fill(cachedFuelUnitCosts, -1);
        }
        if (cachedFuelUnitCosts[grade] > 0) {
            return cachedFuelUnitCosts[grade];
        }
        IslandTimeConfig config = ConfigManager.getConfig();
        boolean gabagoolOnly = config != null && config.fuelCycles.gabagoolDistillateOnly;
        double unitCost = PriceCache.getInfernoFuelUnitCost(PriceCache.getBazaar(), gabagoolOnly, grade);
        if (unitCost > 0) {
            cachedFuelUnitCosts[grade] = unitCost;
        }
        return unitCost;
    }

    /**
     * Called every tick.
     * @param isStatsIncreasing whether the tracked item's stats are currently increasing
     */
    public static void tick(boolean isStatsIncreasing) {
        long now = System.currentTimeMillis();

        // Fire the "fuel day up" alert purely off wall-clock time, independent of the
        // minion-fuel cohort tracking below — this is what keeps the alert in lockstep
        // with whatever /it fueltime displays as a day's end (see formatCycleRange()),
        // instead of only firing while a minion cohort happens to still be tracked.
        // Throttled to once per second (see lastDueRecordsCheckMs) since day boundaries
        // only need second-level precision, unlike the sub-second cohort logic below.
        if (now - lastDueRecordsCheckMs >= DUE_RECORDS_CHECK_INTERVAL_MS) {
            lastDueRecordsCheckMs = now;
            checkDueDayRecords(now);
            checkHeldBackFuelAlert(now);
            retryPendingEndOfDayPrices(now);
        }

        if (minionExpiries.isEmpty()) {
            wasOnIslandLastTick = false;
            return;
        }

        // The whole cohort (every currently-tracked minion) is only truly over once the
        // LAST (latest-expiring) minion's own fuel runs out.
        long maxExpiry = 0;
        for (long expiry : minionExpiries.values()) {
            if (expiry > maxExpiry) maxExpiry = expiry;
        }

        boolean cohortEnding = now >= maxExpiry;
        long clampedNow = cohortEnding ? maxExpiry : now;
        int currentDayIndex = dayIndexAt(cohortStartMs, clampedNow);

        // Close out (set cycleEndMs + fire that day's own "fuel day up" alert) every
        // day-slot that has fully elapsed since we last ticked. Each real 24h fuel-day
        // gets its own alert the moment IT runs out — not just once, when the entire
        // (possibly multi-day) queued batch finally finishes — so by the time you're
        // pinged about one day, the next queued day is already ticking.
        while (activeDaySlotIndex < currentDayIndex) {
            closeDaySlot(activeDaySlotIndex);
            activeDaySlotIndex++;
        }

        if (cohortEnding) {
            closeDaySlot(currentDayIndex);
            minionExpiries.clear();
            // The cohort is over — reset so the next fueling event starts a fresh one.
            cohortStartMs = 0;
            activeDaySlotIndex = 0;
            minionsCountedByDaySlot.clear();
            minionFuelUnitsQueued.clear();
            wasOnIslandLastTick = false;
            save();
            return;
        }

        // Individual minions whose own fuel already ran out (but weren't the last to)
        // silently drop out here — no separate alert for them, only the per-day one above.
        removeExpiredMinionFuel(now);

        // Accumulate active time against the currently active day-slot's record — still
        // runs while any minion has active fuel, even if tracking was disabled after
        // this cohort started
        if (wasOnIslandLastTick && isStatsIncreasing && lastTickTime > 0) {
            long delta = now - lastTickTime;
            if (delta < 5000) {
                String daySlot = daySlotKey(cohortStartMs, currentDayIndex);
                DayRecord record = dayRecords.get(daySlot);
                if (record != null) {
                    if (!record.manualCycleTimes) {
                        record.cycleStartMs = slotStartMs(cohortStartMs, currentDayIndex);
                    }
                    record.activeMs += delta;
                }
            }
        }

        lastTickTime        = now;
        wasOnIslandLastTick = isStatsIncreasing;

        if (now - lastSaveTime >= SAVE_INTERVAL_MS) {
            lastSaveTime = now;
            save();
        }
    }

    /**
     * Closes out the record for the given day-slot index (if not already closed),
     * setting its {@code cycleEndMs} to that slot's real end time and firing the
     * shared "fuel day up" alert for it — using THAT day's own auto-detected minion
     * count, not the whole (possibly multi-day) batch's count.
     */
    private static void closeDaySlot(int dayIndex) {
        String daySlot = daySlotKey(cohortStartMs, dayIndex);
        DayRecord record = dayRecords.get(daySlot);
        if (record == null || (!record.manualCycleTimes && record.cycleEndMs > 0)
                || (record.manualCycleTimes && record.cycleClosed)) return;
        if (!record.manualCycleTimes) {
            record.cycleEndMs = slotEndMs(cohortStartMs, dayIndex);
        }
        record.cycleClosed = true;
        minionsCountedByDaySlot.remove(daySlot);
        FuelExpiredAlertTracker.onFuelDayUp(record.minionsRefueledAuto,
                fuelRemainingAfter(record, System.currentTimeMillis()));
        captureEndOfDayPrices(List.of(record));
    }

    private static boolean isClosed(DayRecord record) {
        return record.manualCycleTimes ? record.cycleClosed : record.cycleEndMs > 0;
    }

    /** When a fuel-day ends: its set end time, or 24h after it started. */
    private static long effectiveEndMs(DayRecord record) {
        return record.cycleEndMs > record.cycleStartMs ? record.cycleEndMs : record.cycleStartMs + DAY_MS;
    }

    /**
     * How much fuel is still queued once the fuel-day {@code ending} is over, or -1 when none is. This
     * is what decides between the "fuel has run out" alert and a reminder: fuel added later queues
     * another day, which also postpones the alert when "only alert when all fuel expires" is on.
     * See {@link #fuelRemainingMs(DayRecord, long, long)}.
     */
    private static long fuelRemainingAfter(DayRecord ending, long now) {
        return fuelRemainingMs(ending, effectiveEndMs(ending), now);
    }

    /**
     * How long the fuel left at {@code now} lasts, or -1 when there is none: a minion whose own fuel is
     * still burning (a minion fueled after the others lands in the same days but burns on past their
     * end), or a fuel-day, other than {@code ignore}, that hasn't been closed and ends at or after
     * {@code minEnd}. Of several days with the same end, the one closed last is the one that counts as
     * the end.
     */
    private static long fuelRemainingMs(DayRecord ignore, long minEnd, long now) {
        long remaining = -1;
        for (long expiry : minionExpiries.values()) {
            if (expiry > now) remaining = Math.max(remaining, expiry - now);
        }
        for (DayRecord other : dayRecords.values()) {
            if (other == ignore || other.cycleStartMs <= 0 || isClosed(other)) continue;
            long end = effectiveEndMs(other);
            if (end >= minEnd) remaining = Math.max(remaining, Math.max(0, end - now));
        }
        return remaining;
    }

    private static boolean fuelQueued(DayRecord ignore, long minEnd, long now) {
        return fuelRemainingMs(ignore, minEnd, now) >= 0;
    }

    /**
     * Sends the fuel alert that "only when all fuel expires" held back while fuel was still burning,
     * once none is left. Called every second by {@link #tick(boolean)}.
     */
    static void checkHeldBackFuelAlert(long now) {
        if (FuelExpiredAlertTracker.hasHeldBackAlert() && !fuelQueued(null, now, now)) {
            FuelExpiredAlertTracker.onAllFuelExpired();
        }
    }

    /**
     * Fires the "fuel day up" alert for — and closes out — every day-record whose own
     * 24h fuel-day span has elapsed, purely from wall-clock time. This is exactly the
     * same end point {@link #formatCycleRange(DayRecord)} shows for that row in
     * {@code /it fueltime}: a manually-corrected record's explicit end time, or
     * {@code cycleStartMs + 24h} otherwise.
     *
     * Unlike {@link #closeDaySlot(int)} (which is only reached via the live
     * minion-fuel cohort loop in {@link #tick(boolean)}), this runs every tick
     * regardless of whether any minion currently has active fuel — so it also covers
     * manually queued/edited days (see {@link #appendQueuedDay()},
     * {@link #setCycleTimes(String, long, long)}) that the cohort loop never revisits,
     * and any day left dangling once its cohort finishes and {@link #minionExpiries}
     * is cleared. Records already closed (by this or by {@link #closeDaySlot(int)})
     * are skipped, so nothing is ever double-alerted.
     *
     * Also called directly on server login (see IslandTimeMod's
     * {@code ClientPlayConnectionEvents.JOIN} handler) so a day that finished while the
     * client was disconnected or entirely closed (kicked, crashed, game closed
     * overnight, etc.) is alerted on straight away rather than waiting for the regular
     * tick loop to notice — which it otherwise would too, just not until the next
     * client tick after the game/mod is running again.
     */
    public static void checkDueDayRecords(long now) {
        List<DayRecord> due = new ArrayList<>();
        for (DayRecord record : dayRecords.values()) {
            if (record.cycleStartMs <= 0) continue; // hasn't started / unknown legacy record
            if (isClosed(record)) continue;

            boolean manuallyTimed = record.manualCycleTimes && record.cycleEndMs > record.cycleStartMs;
            long effectiveEnd = manuallyTimed ? record.cycleEndMs : record.cycleStartMs + DAY_MS;
            if (now < effectiveEnd) continue;
            due.add(record);
        }

        // Oldest first, so when several days are due at once (e.g. after being offline) it is
        // only the last of them that counts as the end of the queued fuel
        due.sort(Comparator.comparingLong(FuelCycleTracker::effectiveEndMs));

        boolean anyClosed = false;
        for (DayRecord record : due) {
            if (!record.manualCycleTimes) {
                record.cycleEndMs = effectiveEndMs(record);
            }
            record.cycleClosed = true;
            minionsCountedByDaySlot.remove(record.date);
            FuelExpiredAlertTracker.onFuelDayUp(record.minionsRefueledAuto, fuelRemainingAfter(record, now));
            anyClosed = true;
        }

        // Persist immediately (rather than waiting for the periodic tick-based save)
        // so the closed/alerted state survives a crash or shutdown moments later —
        // otherwise re-launching before the next autosave would replay the same alert.
        if (anyClosed) {
            captureEndOfDayPrices(due);
            save();
        }
    }

    // -------------------------------------------------------------------------
    // Debug
    // -------------------------------------------------------------------------

    public static boolean debugSimulateDay() {
        String fakeDate = LocalDate.now().minusDays(1).toString();
        DayRecord record = getOrCreateDayRecord(fakeDate);
        record.minionsRefueledAuto = 32;
        record.activeMs = 20 * 60 * 60 * 1000L;
        record.mobKillCoinsAt100 = mobKillCoinsAt100Baseline;
        record.gabagoolPrice = 15.0;
        record.gabagoolAmountAuto = 500;

        System.out.println("[FuelCycleTracker] DEBUG: Injecting fake day record — " + fakeDate);

        save();

        return Files.exists(saveFile());
    }

    // -------------------------------------------------------------------------
    // Display (chat fallback — the GUI is the primary interface now)
    // -------------------------------------------------------------------------

    public static void displayStats(Minecraft client, String date) {
        if (client.player == null) return;

        if (dayRecords.isEmpty() && minionExpiries.isEmpty()) {
            client.player.sendSystemMessage(
                    Component.literal("No fuel tracking data yet. Fuel a minion to start tracking!")
                            .withStyle(ChatFormatting.YELLOW));
            return;
        }

        if (date != null) {
            DayRecord record = dayRecords.get(date);
            if (record == null) {
                client.player.sendSystemMessage(
                        Component.literal("No data recorded for " + date + ".").withStyle(ChatFormatting.RED));
                return;
            }
            displaySingleDay(client, record);
            return;
        }

        client.player.sendSystemMessage(
                Component.literal("Use /it fueldays (or click 'Open Fuel Tracker' in the config) to view and edit day-by-day fuel/profit stats.")
                        .withStyle(ChatFormatting.GOLD));

        List<DayRecord> recent = getDayRecordsDescending();
        int shown = Math.min(4, recent.size());
        for (int i = 0; i < shown; i++) {
            displaySingleDay(client, recent.get(i));
        }
    }

    private static void displaySingleDay(Minecraft client, DayRecord record) {
        client.player.sendSystemMessage(
                Component.literal("» " + formatCycleRange(record)).withStyle(ChatFormatting.GOLD));
        client.player.sendSystemMessage(
                Component.literal("  Minions: ").withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(String.valueOf(record.getEffectiveMinionCount())).withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" | AFK: ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(String.format("%.1f%%", record.getAfkPercent())).withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" | Fuel Cost: ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(PriceCache.formatCoins(record.getEffectiveFuelCost())).withStyle(ChatFormatting.WHITE)));
        if (FuelDataSets.isEstimated(FuelDataSets.active().id())) {
            IslandTimeConfig config = ConfigManager.getConfig();
            FuelDayEstimates.DayEstimate day = FuelDayEstimates.estimate(record,
                    InfernoProfitsCommand.settingsFrom(config != null ? config.profitCalculators : null), PriceCache.peekBazaar());
            double profit = day.profit();
            client.player.sendSystemMessage(
                    Component.literal("  Est. return: ").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal(day.estimate().priced()
                                    ? PriceCache.formatCoins(day.estimate().value()) : "n/a").withStyle(ChatFormatting.WHITE))
                            .append(Component.literal(" | Est. Profit: ").withStyle(ChatFormatting.GRAY))
                            .append(Component.literal(Double.isNaN(profit) ? "n/a" : PriceCache.formatCoins(profit))
                                    .withStyle(Double.isNaN(profit) ? ChatFormatting.GRAY
                                            : profit >= 0 ? ChatFormatting.GREEN : ChatFormatting.RED)));
            return;
        }
        double gabagoolRevenue = record.getGabagoolRevenue();
        double profit = record.getProfit();
        client.player.sendSystemMessage(
                Component.literal("  Coins: ").withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(PriceCache.formatCoins(record.getMobKillCoins())).withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" | Gabagool Revenue: ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(Double.isFinite(gabagoolRevenue)
                                ? PriceCache.formatCoins(gabagoolRevenue) : "n/a").withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" | Profit: ").withStyle(ChatFormatting.GRAY))
                        .append(Component.literal(Double.isFinite(profit)
                                ? PriceCache.formatCoins(profit) : "n/a").withStyle(ChatFormatting.WHITE)));
    }

    // -------------------------------------------------------------------------
    // Persistence — atomic write via tmp → rename
    // -------------------------------------------------------------------------

    /**
     * The saved shape of {@code fuel_days.json}.
     *
     * <p>Field order here is the order Gson writes them, so the small scalars come first
     * and the two bulk sections ({@link #minions}, {@link #days}) last.
     *
     * <p>Per-minion state used to be three separate maps keyed by the full minion key
     * ({@code minionExpiries}, {@code minionFuelUnitsQueued} and {@code minionsCountedByDaySlot}),
     * which meant every minion's key — up to ~210 characters for a legacy armor-stand key —
     * was repeated once per map and again for every day slot it appeared in. On a real save
     * that was ~390 repetitions of those keys opening the file. They are now gathered into
     * one {@link MinionState} record per minion, each given a short {@code ref} that the
     * day slots cite instead of restating the key.
     *
     * <p>The three legacy fields are still declared so files written by older versions (and
     * older backups, which are restored by hand) load unchanged. Gson omits null fields, so
     * leaving them unset means they simply stop being written once a save is rewritten.
     */
    private static class SaveData {
        long cohortStartMs;
        int activeDaySlotIndex;
        double mobKillCoinsAt100Baseline;
        long lastBackupTime;

        /** One record per minion: its key, its fuel state, and a short ref for day slots. */
        List<MinionState> minions;
        /** Day slot -> the refs of the minions counted toward it. */
        Map<String, List<String>> daySlotMinions;

        Map<String, DayRecord> days;

        /** Enchanted Clock uses, oldest first. Null in files written before time warps existed. */
        List<MinionTimeWarp.Warp> timeWarps;

        // --- pre-record format, read on load and never written again ---
        Map<String, Long> minionExpiries;
        Map<String, Integer> minionFuelUnitsQueued;
        Map<String, Set<String>> minionsCountedByDaySlot;
    }

    /** One physical minion's saved fuel state. */
    private static class MinionState {
        /** Short handle ({@code m1}, {@code m2}, ...) used by {@link SaveData#daySlotMinions}. */
        String ref;
        /** Display name, purely so the file can be read at a glance. Never loaded. */
        String name;
        /** Block position, purely for readability. Never loaded. */
        String at;
        /** The real minion key this state is stored under — the only identifying field. */
        String key;
        /** When this minion's fuel runs out, or null if it has none queued. */
        Long fuelExpiresAt;
        /** Fuel units still queued for this minion, or null if none. */
        Integer queuedUnits;
    }

    private static SaveData buildSaveData() {
        SaveData data = new SaveData();
        data.cohortStartMs              = cohortStartMs;
        data.activeDaySlotIndex         = activeDaySlotIndex;
        data.mobKillCoinsAt100Baseline  = mobKillCoinsAt100Baseline;
        data.lastBackupTime             = lastBackupTime;

        // Every minion mentioned anywhere, including ones that only survive in a historical
        // day slot after their fuel state was cleared.
        Set<String> allKeys = new TreeSet<>(minionExpiries.keySet());
        allKeys.addAll(minionFuelUnitsQueued.keySet());
        for (Set<String> counted : minionsCountedByDaySlot.values()) allKeys.addAll(counted);

        Map<String, String> refsByKey = new HashMap<>();
        data.minions = new ArrayList<>();
        for (String key : allKeys) {
            MinionState state = new MinionState();
            state.ref = "m" + (data.minions.size() + 1);
            state.name = MinionIdentityRegistry.displayNameFor(key);
            state.at = MinionIdentityRegistry.positionFor(key);
            state.key = key;
            state.fuelExpiresAt = minionExpiries.get(key);
            state.queuedUnits = minionFuelUnitsQueued.get(key);
            refsByKey.put(key, state.ref);
            data.minions.add(state);
        }

        data.daySlotMinions = new TreeMap<>();
        for (Map.Entry<String, Set<String>> entry : minionsCountedByDaySlot.entrySet()) {
            List<String> refs = new ArrayList<>();
            for (String key : new TreeSet<>(entry.getValue())) {
                String ref = refsByKey.get(key);
                if (ref != null) refs.add(ref);
            }
            data.daySlotMinions.put(entry.getKey(), refs);
        }

        data.days                       = new TreeMap<>(dayRecords);
        data.timeWarps                  = new ArrayList<>(timeWarps);
        return data;
    }

    /** The counted-minion set for a day slot, creating it if absent. */
    private static Set<String> countedSetFor(String daySlot) {
        return minionsCountedByDaySlot.computeIfAbsent(daySlot, k -> ConcurrentHashMap.newKeySet());
    }

    /**
     * Restores the per-minion fuel state from the record format written by
     * {@link #buildSaveData()}, resolving each day slot's short refs back to minion keys.
     * Does nothing for a pre-record file, which has no {@code minions} list.
     */
    private static void readMinionRecords(SaveData data) {
        if (data.minions == null) return;

        Map<String, String> keysByRef = new HashMap<>();
        for (MinionState state : data.minions) {
            if (state == null || state.key == null || state.key.isEmpty()) continue;
            if (state.ref != null && !state.ref.isEmpty()) keysByRef.put(state.ref, state.key);
            if (state.fuelExpiresAt != null) minionExpiries.put(state.key, state.fuelExpiresAt);
            if (state.queuedUnits != null) minionFuelUnitsQueued.put(state.key, state.queuedUnits);
        }

        if (data.daySlotMinions == null) return;
        for (Map.Entry<String, List<String>> entry : data.daySlotMinions.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            Set<String> counted = countedSetFor(entry.getKey());
            for (String ref : entry.getValue()) {
                // An unknown ref means the record it pointed at is gone (hand-edited file).
                // Skipping it just loses that one minion's place in the slot, which is the
                // same outcome as it never having been counted.
                String key = keysByRef.get(ref);
                if (key != null) counted.add(key);
            }
        }
    }

    public static void save() {
        SaveData data;
        Path file;
        Path tmp;
        // Snapshot the data and the target file together, at submit-time (not inside the async
        // lambda), so a save queued just before a data set switch still writes to the file it was
        // meant for, instead of racing the switch and writing one set's data into another's file.
        synchronized (dataSetLock) {
            data = buildSaveData();
            file = saveFile();
            tmp  = saveFileTmp();
        }

        saveExecutor.submit(() -> {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(tmp, GSON.toJson(data));
                Files.move(tmp, file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                System.err.println("[FuelCycleTracker] Save failed: " + e.getMessage());
                System.err.println("[FuelCycleTracker] Attempted path: " + file.toAbsolutePath());
                e.printStackTrace();
                try { Files.deleteIfExists(tmp); } catch (IOException ignored) {}
            }
        });
    }

    /**
     * Takes a rolling backup of the current day-record data, but only if at least
     * BACKUP_INTERVAL_MS has passed since the last backup. Called whenever new fuel
     * data is added (rather than on every save), so a busy session doesn't spam
     * backups. Keeps only the most recent MAX_BACKUPS files.
     */
    private static void maybeBackupData() {
        long now = System.currentTimeMillis();
        if (lastBackupTime != 0 && now - lastBackupTime < BACKUP_INTERVAL_MS) return;
        lastBackupTime = now;

        SaveData data;
        String prefix;
        synchronized (dataSetLock) {
            data = buildSaveData();
            prefix = FuelDataSets.backupPrefix(FuelDataSets.activeId());
        }
        Path backupDir = FuelDataSets.backupDir();
        Path backupFile = backupDir.resolve(prefix + now + ".json");

        saveExecutor.submit(() -> {
            try {
                Files.createDirectories(backupDir);
                Files.writeString(backupFile, GSON.toJson(data));
                pruneOldBackups(backupDir, prefix);
            } catch (IOException e) {
                System.err.println("[FuelCycleTracker] Backup failed: " + e.getMessage());
                e.printStackTrace();
            }
        });
    }

    /** Deletes the oldest backups beyond MAX_BACKUPS for the given file-name prefix. */
    private static void pruneOldBackups(Path backupDir, String prefix) {
        try {
            if (!Files.isDirectory(backupDir)) return;
            List<Path> backups;
            try (var stream = Files.list(backupDir)) {
                backups = stream
                        .filter(p -> p.getFileName().toString().startsWith(prefix)
                                  && p.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .collect(java.util.stream.Collectors.toList());
            }
            while (backups.size() > MAX_BACKUPS) {
                Path oldest = backups.remove(0);
                Files.deleteIfExists(oldest);
            }
        } catch (IOException e) {
            System.err.println("[FuelCycleTracker] Failed to prune old backups: " + e.getMessage());
        }
    }

    /** Loads the data set registry, then the data set it says is active. Called once at startup. */
    public static void load() {
        FuelDataSets.load();
        loadActiveSet();
    }

    private static void loadActiveSet() {
        Path file = saveFile();
        Path tmp  = saveFileTmp();

        if (!Files.exists(file) && Files.exists(tmp)) {
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("[FuelCycleTracker] Recovered from .tmp after crash.");
            } catch (IOException e) {
                System.err.println("[FuelCycleTracker] Could not promote .tmp: " + e.getMessage());
            }
        }

        if (Files.exists(file)) {
            try {
                String json = Files.readString(file);
                SaveData data = GSON.fromJson(json, SaveData.class);
                if (data != null) {
                    mobKillCoinsAt100Baseline = data.mobKillCoinsAt100Baseline;
                    minionExpiries.clear();
                    minionFuelUnitsQueued.clear();
                    minionsCountedByDaySlot.clear();
                    timeWarps.clear();
                    if (data.timeWarps != null) {
                        for (MinionTimeWarp.Warp warp : data.timeWarps) {
                            if (warp != null && warp.amountMs > 0) timeWarps.add(warp);
                        }
                    }

                    // Pre-record format (or a backup taken before this change): three
                    // separate maps keyed by the full minion key. Read first so a file
                    // containing both shapes still ends up with everything.
                    if (data.minionExpiries != null) minionExpiries.putAll(data.minionExpiries);
                    if (data.minionFuelUnitsQueued != null) {
                        minionFuelUnitsQueued.putAll(data.minionFuelUnitsQueued);
                    }
                    if (data.minionsCountedByDaySlot != null) {
                        for (Map.Entry<String, Set<String>> e : data.minionsCountedByDaySlot.entrySet()) {
                            countedSetFor(e.getKey()).addAll(e.getValue());
                        }
                    }

                    readMinionRecords(data);

                    cohortStartMs = data.cohortStartMs;
                    activeDaySlotIndex = data.activeDaySlotIndex;
                    if (data.days != null) {
                        dayRecords.clear();
                        dayRecords.putAll(data.days);
                    }
                    lastBackupTime = data.lastBackupTime;
                    lastTickTime = System.currentTimeMillis();

                    // Drop any per-minion fuel that already ran out while the game was closed —
                    // each survivor is re-checked individually rather than as one shared cycle.
                    long now = System.currentTimeMillis();
                    removeExpiredMinionFuel(now);

                    reopenWronglyClosedDays(now);
                    realignDayCounts();
                    purgeStaleLegacyMinionKeys();
                    queueEndOfDayPriceBackfill();
                }
            } catch (Exception e) {
                System.err.println("[FuelCycleTracker] Load failed: " + e.getMessage());
                e.printStackTrace();
            }
            return;
        }

        // No new-format file yet for the active data set. Legacy migration only ever applies
        // to the main (real) data — every other set simply starts empty instead of pulling in
        // the legacy history.
        if (FuelDataSets.MAIN_ID.equals(FuelDataSets.activeId())) {
            migrateLegacyFile();
        }
    }

    private static void migrateLegacyFile() {
        if (!Files.exists(LEGACY_SAVE_FILE)) return;

        // Back up the legacy file before touching it at all, so if anything goes wrong
        // during migration (corrupt data, a bug, etc.) the original is never lost. Uses
        // a timestamped name so repeated runs (or a prior failed migration) don't clobber
        // an earlier backup.
        Path backupFile = Paths.get("config/IslandTime/fuel_cycles.backup-"
                + java.time.Instant.now().toEpochMilli() + ".txt");
        try {
            Files.copy(LEGACY_SAVE_FILE, backupFile, StandardCopyOption.COPY_ATTRIBUTES);
            System.out.println("[FuelCycleTracker] Backed up legacy fuel_cycles.txt to " + backupFile.getFileName());
        } catch (IOException e) {
            System.err.println("[FuelCycleTracker] Failed to back up legacy fuel_cycles.txt before migration: " + e.getMessage());
            System.err.println("[FuelCycleTracker] Aborting migration to avoid risking data loss without a backup.");
            return;
        }

        try (BufferedReader reader = Files.newBufferedReader(LEGACY_SAVE_FILE)) {
            String line;
            String section = "";
            long[] currentSnapshot = new long[4];
            boolean hasCurrentSection = false;

            while ((line = reader.readLine()) != null) {
                if      (line.equals("CURRENT"))   { section = "CURRENT";   continue; }
                else if (line.equals("COMPLETED")) { section = "COMPLETED"; continue; }

                if (section.equals("CURRENT")) {
                    try {
                        currentSnapshot[0] = Long.parseLong(line);
                        currentSnapshot[1] = Long.parseLong(readLineOrThrow(reader));
                        currentSnapshot[2] = Integer.parseInt(readLineOrThrow(reader));
                        currentSnapshot[3] = Long.parseLong(readLineOrThrow(reader));
                        hasCurrentSection  = true;
                    } catch (NumberFormatException | IOException e) {
                        System.err.println("[FuelCycleTracker] Corrupt legacy CURRENT section, skipping: " + e.getMessage());
                    }
                    section = "";
                } else if (section.equals("COMPLETED") && !line.isBlank()) {
                    String[] parts = line.split(",");
                    if (parts.length == 4) {
                        try {
                            long startTime       = Long.parseLong(parts[0]);
                            int  minionsRefueled = Integer.parseInt(parts[2]);
                            long islandTime      = Long.parseLong(parts[3]);
                            String date = java.time.Instant.ofEpochMilli(startTime)
                                    .atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString();
                            DayRecord record = getOrCreateDayRecord(date);
                            record.minionsRefueledAuto += minionsRefueled;
                            record.activeMs += islandTime;
                        } catch (NumberFormatException e) {
                            System.err.println("[FuelCycleTracker] Skipping corrupt legacy COMPLETED line: " + line);
                        }
                    }
                }
            }

            // Note: the legacy CURRENT section (an in-progress single shared cycle,
            // with no per-minion breakdown) is intentionally not restored — it isn't
            // meaningfully portable to the new per-minion expiry model, so any
            // in-progress fuel simply starts fresh from the next fueling event.
            if (hasCurrentSection) {
                System.out.println("[FuelCycleTracker] Skipping legacy in-progress cycle (not portable to per-minion tracking); historical day records were still migrated.");
            }

            System.out.println("[FuelCycleTracker] Migrated legacy fuel_cycles.txt into per-day records.");
            save();
        } catch (IOException e) {
            System.err.println("[FuelCycleTracker] Legacy migration failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Older versions marked any edited day as already closed whenever it had an end time —
     * which every manually-timed day does — so an active or queued day edited in the fuel
     * tracker GUI never fired its "fuel day up" alert. A day can only genuinely have been
     * closed once its end has passed, so reopen any whose end is still in the future.
     */
    private static void reopenWronglyClosedDays(long now) {
        boolean changed = false;
        for (DayRecord record : dayRecords.values()) {
            if (record.manualCycleTimes && record.cycleClosed && record.cycleEndMs > now) {
                record.cycleClosed = false;
                changed = true;
            }
        }
        if (changed) save();
    }

    private static String readLineOrThrow(BufferedReader reader) throws IOException {
        String line = reader.readLine();
        if (line == null) throw new IOException("Unexpected end of file");
        return line;
    }

    public static void shutdown() {
        save();
        priceSnapshotExecutor.shutdownNow();
        saveExecutor.shutdown();
        try {
            if (!saveExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                System.err.println("[FuelCycleTracker] Save executor timed out, forcing shutdown");
                saveExecutor.shutdownNow();
                if (!saveExecutor.awaitTermination(2, TimeUnit.SECONDS))
                    System.err.println("[FuelCycleTracker] Save executor did not terminate after forced shutdown");
            }
        } catch (InterruptedException e) {
            System.err.println("[FuelCycleTracker] Save shutdown interrupted");
            saveExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
