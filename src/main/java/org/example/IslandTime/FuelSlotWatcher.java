package org.example.islandtime;

import org.example.islandtime.FuelSlotChange.Reading;
import org.example.islandtime.FuelSlotChange.Result;

/**
 * Watches one open minion GUI's fuel slot and decides when fuel was added. Kept free of Minecraft types
 * (it only sees {@link Reading}s) so its behaviour can be checked against a recorded GUI debug log.
 *
 * <p>What Hypixel actually does when fuel is placed in the slot, as recorded by the GUI debug log:
 * <ol>
 *   <li>The client predicts the click: the placed fuel (no "Time Remaining" line) appears in the slot and
 *       the display item it replaced lands on the cursor.</li>
 *   <li>The server empties the cursor and re-sends the slot with an inflated stack count (3 for a single fuel
 *       placed) but the old, unchanged time remaining. That count is not the amount placed.</li>
 *   <li>Up to a second later its once-a-second refresh sends the real slot: count 1, time remaining one
 *       day longer.</li>
 * </ol>
 * The refresh also re-issues the item with a fresh uuid every second even when nothing changed, and it is
 * never sent when the GUI is closed first. So a placement is counted in two steps: the moment the server accepts
 * it, the amount the player placed is counted, which is enough on its own; the refresh that follows, if it is
 * seen while the GUI is still open, only corrects the baseline and never adds fuel, as the readings around a
 * placement can be stale and would count the same fuel twice.
 */
final class FuelSlotWatcher {

    /** How long a changed reading must hold before it is believed, in ticks. */
    static final int SETTLING_TICKS = 3;

    /** How long a counted placement waits for the refresh that confirms it, in ticks. The refresh comes about every second. */
    static final int CONFIRM_HOLD_TICKS = 80;

    /** Where a debug log of what the watcher decides goes; the watcher stays silent without one. */
    interface Tracer {
        Tracer NONE = new Tracer() {
            public boolean enabled() { return false; }
            public void transition(String line) {}
            public void event(String line) {}
            public void endRun(String why) {}
        };

        boolean enabled();

        /** A state that may hold across many ticks; written once while it repeats. */
        void transition(String line);

        void event(String line);

        void endRun(String why);
    }

    /** A change to report: what the slot showed before, and the reading that is now the confirmed state. */
    record Outcome(Result change, Reading previous, Reading confirmed) {}

    private final Tracer tracer;
    private Reading baseline;

    // The fuel units of the placement(s) in flight: what the player clicked into the slot and the server has not
    // finished applying. 0 when none is. This is the amount placed, taken from the placed stack itself, and never
    // from the slot's own readings, which during a placement can be stale or inflated (the stack count shown is not
    // the amount placed).
    private int placedUnits = 0;

    // Whether the server has taken the placement, shown by the cursor having been emptied. A refused
    // placement hands the fuel back to the cursor instead, so it never gets here.
    private boolean placementAccepted = false;

    private Reading settling = null;
    private int settlingTicks = 0;

    // While a placement has been counted but its refresh has not been seen: the ticks left to wait for it, and what
    // the slot showed before the count. A reading at or below that is the old display arriving late. Whatever the
    // refresh shows then only corrects the baseline; the placement was already counted in full.
    private int holdTicks = 0;
    private int unitsBeforeCount = 0;

    FuelSlotWatcher(Reading baseline, Tracer tracer) {
        this.baseline = baseline;
        this.tracer = tracer == null ? Tracer.NONE : tracer;
    }

    Reading baseline() {
        return baseline;
    }

    /**
     * The client's answer to a click on the slot that is still in flight: the placed fuel sits in the slot
     * and the display item it replaced sits on the cursor.
     */
    private static boolean isPlacementPrediction(Reading slot, Reading cursor) {
        return !slot.empty() && !slot.timed() && !cursor.empty() && cursor.timed() && slot.name().equals(cursor.name());
    }

    private void notePlacement(Reading slot, Reading cursor) {
        // The same unanswered click is seen on every tick it stays in flight.
        if (placedUnits > 0 && !placementAccepted) return;

        // A click made while the previous one is accepted but not yet counted adds to it.
        placedUnits += slot.units();
        placementAccepted = false;
        if (tracer.enabled()) {
            tracer.event("placement in flight: slot=" + slot + " cursor=" + cursor
                    + " -> " + placedUnits + " unit(s) placed (baseline " + baseline + ")");
        }
    }

    private void dropPlacement(String why) {
        if (placedUnits <= 0) return;
        if (tracer.enabled()) tracer.event("placement no longer in flight: " + why);
        placedUnits = 0;
        placementAccepted = false;
    }

    /** Follows what the cursor does to a placement that is not (or is no longer) shown as a prediction. */
    private void followPlacement(Reading slot, Reading cursor, boolean cursorHeld) {
        if (placedUnits <= 0) return;
        if (!cursorHeld) {
            placementAccepted = true;
        } else if (!placementAccepted) {
            dropPlacement("the cursor holds " + cursor + " with slot=" + slot);
        }
    }

    /**
     * One client tick with the GUI open.
     *
     * @param cursorHeld   whether anything at all is on the cursor
     * @param unitsExpired whole fuel units that ran out since the baseline was confirmed
     * @return the counted change, or null when there is nothing to report yet
     */
    Outcome tick(Reading slot, Reading cursor, boolean cursorHeld, int unitsExpired) {
        if (holdTicks > 0) holdTicks--;

        if (isPlacementPrediction(slot, cursor)) {
            notePlacement(slot, cursor);
            settling = null;
            settlingTicks = 0;
            if (tracer.enabled()) {
                tracer.transition("cursor guard: the client is predicting a placement, slot=" + slot + " cursor=" + cursor
                        + "; waiting for the server's answer");
            }
            return null;
        }
        followPlacement(slot, cursor, cursorHeld);

        Outcome counted = countFirstStep(slot, cursorHeld);
        if (counted != null) return counted;

        if (slot.sameAs(baseline)) {
            settling = null;
            settlingTicks = 0;
            if (holdTicks > 0 && slot.timed() && slot.stack() <= 1) {
                holdTicks = 0;
                if (tracer.enabled()) tracer.event("refresh seen: slot=" + slot + " confirms the placement counted earlier");
            }
            if (tracer.enabled()) tracer.endRun("slot equals the baseline again " + slot);
            return null;
        }

        // While the cursor still holds something the click is unanswered and the slot is the client's guess.
        if (cursorHeld) {
            settling = null;
            settlingTicks = 0;
            if (tracer.enabled()) {
                tracer.transition("cursor guard: slot=" + slot + " differs from baseline " + baseline
                        + " but the cursor holds " + cursor + "; waiting for it to clear");
            }
            return null;
        }

        // The slot showing what it did before a counted placement is the old display, not fuel being taken out.
        if (holdTicks > 0 && !slot.empty() && slot.name().equals(baseline.name()) && slot.units() <= unitsBeforeCount) {
            settling = null;
            settlingTicks = 0;
            if (tracer.enabled()) {
                tracer.transition("slot=" + slot + " is the display from before the counted placement (baseline "
                        + baseline + "); waiting for the refresh");
            }
            return null;
        }

        if (!slot.sameAs(settling)) {
            settling = slot;
            settlingTicks = 1;
            if (tracer.enabled()) {
                tracer.transition("settling 1/" + SETTLING_TICKS + " slot=" + slot + " baseline=" + baseline);
            }
            return null;
        }
        settlingTicks++;
        if (settlingTicks < SETTLING_TICKS) {
            if (tracer.enabled()) tracer.transition("settling " + settlingTicks + "/" + SETTLING_TICKS + " slot=" + slot);
            return null;
        }
        settling = null;
        settlingTicks = 0;
        if (tracer.enabled()) tracer.transition("settled slot=" + slot + " baseline=" + baseline);

        Result change = FuelSlotChange.evaluate(baseline, slot, unitsExpired);
        if (holdTicks > 0 && change.sameFuelType()) {
            // This is the refresh after a placement that was already counted in full: it corrects the baseline
            // but adds nothing, or the same fuel would be counted twice.
            if (tracer.enabled()) {
                tracer.event("refresh after a counted placement: slot=" + slot + " replaces baseline " + baseline
                        + " without counting (" + change.newFuelUnits() + " would have been added)");
            }
            change = new Result(0, true, change.fuelRemoved());
        }
        holdTicks = 0;
        return confirm(slot, change);
    }

    /**
     * Counts a placement as soon as the server has accepted it, without waiting for the refresh that follows
     * about a second later (which never comes if the GUI is closed first). It counts exactly the amount placed.
     * The refresh then only corrects the baseline (see {@link #holdTicks}), so a placement is never counted twice.
     */
    private Outcome countFirstStep(Reading slot, boolean cursorHeld) {
        if (cursorHeld || placedUnits <= 0 || !placementAccepted) return null;
        if (baseline.empty() || slot.empty() || !slot.name().equals(baseline.name())) return null;

        int placed = placedUnits;
        Reading counted = new Reading(false, baseline.name(), baseline.units() + placed, true, 1);
        unitsBeforeCount = baseline.units();
        holdTicks = CONFIRM_HOLD_TICKS;
        settling = null;
        settlingTicks = 0;
        if (tracer.enabled()) {
            tracer.event("counting " + placed + " unit(s) at once, the server accepted the placement: slot=" + slot
                    + " baseline " + baseline + " -> " + counted + "; the refresh will only correct the baseline");
        }
        return confirm(counted, new Result(placed, true, false));
    }

    /**
     * The GUI is being left (or another minion selected). Counts a placement that never got to show up in
     * the slot reading, from the menu's last state, which can include a click made in the very tick the GUI
     * closed. Only additions are counted; anything else is left for the next time the minion is opened,
     * which compares its slot with the last confirmed one.
     */
    Outcome flush(Reading slot, Reading cursor, boolean cursorHeld, int unitsExpired) {
        if (isPlacementPrediction(slot, cursor)) {
            notePlacement(slot, cursor);
        } else {
            followPlacement(slot, cursor, cursorHeld);
        }

        // A placement was already counted and nothing new was placed since: the slot can only correct the baseline.
        if (holdTicks > 0 && placedUnits <= 0) {
            boolean refreshed = !slot.empty() && slot.timed() && slot.stack() <= 1
                    && slot.name().equals(baseline.name()) && slot.units() > unitsBeforeCount;
            if (!refreshed) return null;
            holdTicks = 0;
            if (tracer.enabled()) tracer.event("flush: refresh " + slot + " replaces baseline " + baseline + " without counting");
            return confirm(slot, new Result(0, true, false));
        }

        // The slot may not show the placement yet (a stale display, or the client's guess), so a placement in
        // flight counts as the amount placed on top of the baseline.
        Reading effective = slot;
        if (placedUnits > 0 && !baseline.empty() && !slot.empty() && slot.name().equals(baseline.name())
                && slot.units() < baseline.units() + placedUnits) {
            effective = new Reading(false, slot.name(), baseline.units() + placedUnits, true, 1);
            if (tracer.enabled()) {
                tracer.event("flush: slot=" + slot + " is behind the placement in flight; using " + effective);
            }
        }

        if (effective.sameAs(baseline)) {
            if (tracer.enabled()) tracer.event("flush: slot equals the baseline, nothing to count");
            return null;
        }

        Result change = FuelSlotChange.evaluate(baseline, effective, unitsExpired);
        if (change.newFuelUnits() <= 0) {
            if (tracer.enabled()) {
                tracer.event("flush: slot=" + effective + " is not an addition to " + baseline + "; nothing counted");
            }
            return null;
        }
        if (tracer.enabled()) {
            tracer.event("flush: counting a placement seen on close, slot=" + slot + " cursor=" + cursor
                    + " counted as " + effective);
        }
        return confirm(effective, change);
    }

    private Outcome confirm(Reading reading, Result change) {
        Reading previous = baseline;
        baseline = reading;
        placedUnits = 0;
        placementAccepted = false;
        return new Outcome(change, previous, reading);
    }
}
