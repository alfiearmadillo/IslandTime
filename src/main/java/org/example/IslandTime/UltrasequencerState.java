package org.example.islandtime;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Follows one Ultrasequencer round. The numbers on the board are only shown while the sequence is
 * being read; while replicating, each slot shows its number again once it has been clicked correctly.
 *
 * <p>How far the player has got is worked out from two independent sources that are merged: the clicks
 * the game sent, and the numbers that reappear on the board. A click that happens right as the timer
 * starts, before this solver has seen the board settle, is still counted once its number shows up.
 * Holds no game types so it can be checked on its own.
 */
public final class UltrasequencerState {

    private static final int UNKNOWN = -1;

    /** Sequence number to slot, as seen on the board during the read phase. */
    private final TreeMap<Integer, Integer> reading = new TreeMap<>();
    /** Slot of each step, in order; {@link #UNKNOWN} for a step that wasn't seen. */
    private int[] order = new int[0];
    private final Set<Integer> done = new HashSet<>();
    private final Set<Integer> seenHidden = new HashSet<>();
    private AddonPhase phase = AddonPhase.NONE;
    private int round = -1;

    public void reset() {
        reading.clear();
        order = new int[0];
        done.clear();
        seenHidden.clear();
        phase = AddonPhase.NONE;
        round = -1;
    }

    /**
     * Feeds one look at the board.
     *
     * @param round    the round the game says it is on, or -1 when it can't be read
     * @param numbered every slot that currently shows a sequence number, slot to number
     */
    public void observe(AddonPhase newPhase, int round, Map<Integer, Integer> numbered) {
        if (round > 0) this.round = round;
        if (newPhase == AddonPhase.NONE) return;

        if (newPhase != phase) {
            if (newPhase == AddonPhase.READ) {
                reading.clear();
            } else {
                commitReading();
                done.clear();
                seenHidden.clear();
            }
            phase = newPhase;
        }

        if (phase == AddonPhase.READ) {
            for (Map.Entry<Integer, Integer> entry : numbered.entrySet()) {
                int number = entry.getValue();
                // The previous round's numbers can still be on the board when the phase flips
                if (number >= 1 && (this.round <= 0 || number <= this.round)) reading.put(number, entry.getKey());
            }
        } else {
            for (int i = 0; i < order.length; i++) {
                int slot = order[i];
                if (slot == UNKNOWN) continue;
                Integer number = numbered.get(slot);
                if (number == null) seenHidden.add(slot);
                else if (number == i + 1 && seenHidden.contains(slot)) done.add(slot);
            }
        }
    }

    private void commitReading() {
        int length = round > 0 ? round : (reading.isEmpty() ? 0 : reading.lastKey());
        order = new int[length];
        Arrays.fill(order, UNKNOWN);
        for (Map.Entry<Integer, Integer> entry : reading.entrySet()) {
            int index = entry.getKey() - 1;
            if (index >= 0 && index < length) order[index] = entry.getValue();
        }
    }

    /**
     * A slot was clicked. Returns false if it is not the step the sequence asks for next, true otherwise
     * (including when the solver has nothing to say about the click).
     */
    public boolean onSlotClicked(int slot) {
        int step = nextStep();
        if (phase != AddonPhase.REPLICATE || step < 0) return true;
        if (order[step] == UNKNOWN) {
            order[step] = slot;
            done.add(slot);
            return true;
        }
        if (order[step] == slot) {
            done.add(slot);
            return true;
        }
        return false;
    }

    /** Index of the first step not done yet, or -1 when all of them are. */
    private int nextStep() {
        for (int i = 0; i < order.length; i++) {
            if (order[i] == UNKNOWN || !done.contains(order[i])) return i;
        }
        return -1;
    }

    public boolean isSolving() {
        return phase == AddonPhase.REPLICATE && nextStep() >= 0;
    }

    public AddonPhase phase() {
        return phase;
    }

    /** One line describing everything this state holds, for the experiment log. -1 is a step not seen. */
    public String debug() {
        return "phase=" + phase + " round=" + round + " reading=" + reading + " order=" + Arrays.toString(order)
                + " done=" + new TreeSet<>(done) + " seenHidden=" + new TreeSet<>(seenHidden);
    }

    public int round() {
        return round;
    }

    public int size() {
        return order.length;
    }

    /**
     * Rounds the player has finished: the current one counts once every step of it has been clicked. The round
     * is the one the game states, or else how long the sequence is.
     */
    public int completedRounds() {
        boolean finished = order.length > 0 && nextStep() < 0;
        if (phase == AddonPhase.READ) {
            // `order` still holds the previous round here, so the round being shown is counted from what is on
            // the board. Before the numbers appear, the previous round is what counts.
            if (round > 0) return round - 1;
            if (!reading.isEmpty()) return reading.lastKey() - 1;
            return finished ? order.length : Math.max(0, order.length - 1);
        }
        int current = round > 0 ? round : order.length;
        if (current <= 0) return 0;
        return phase == AddonPhase.REPLICATE && finished ? current : current - 1;
    }

    public int progress() {
        int step = nextStep();
        return step < 0 ? order.length : step;
    }

    public int numbersRead() {
        return reading.size();
    }

    /** Slot to click next, or -1 when finished or not known. */
    public int nextSlot() {
        return slotOfStep(isSolving() ? nextStep() : -1);
    }

    /** Slot to click after {@link #nextSlot()}, or -1 when there is none or it isn't known. */
    public int afterNextSlot() {
        return slotOfStep(isSolving() ? nextStep() + 1 : -1);
    }

    private int slotOfStep(int step) {
        return step >= 0 && step < order.length ? order[step] : UNKNOWN;
    }
}
