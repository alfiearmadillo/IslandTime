package org.example.islandtime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Follows one Chronomatron game. Chronomatron replays the whole sequence, plus one new note, at the
 * start of every round, so the sequence is rebuilt from scratch from every "Remember the pattern!"
 * phase instead of being appended to across rounds. A flash that was missed or recorded twice in one
 * round therefore can't carry over into the next one. The previous round's sequence is only used to
 * sanity-check, and where needed repair, the new recording.
 *
 * <p>Notes are colour names; {@code null} stands for a note that is known to exist but wasn't seen.
 * Holds no game types so it can be checked on its own.
 */
public final class ChronomatronState {

    private final List<String> reading = new ArrayList<>();
    private List<String> sequence = new ArrayList<>();
    private AddonPhase phase = AddonPhase.NONE;
    private int round = -1;
    private int progress;
    private Set<String> litBefore = new HashSet<>();
    // Set by the first click of a replicate phase: from then on a lit pad is the player's own click, not a note
    private boolean clickedThisRound;

    public void reset() {
        reading.clear();
        sequence = new ArrayList<>();
        phase = AddonPhase.NONE;
        round = -1;
        progress = 0;
        litBefore = new HashSet<>();
        clickedThisRound = false;
    }

    /**
     * Feeds one look at the board.
     *
     * @param round      the round the game says it is on, or -1 when it can't be read
     * @param litColours the colours that are lit up right now (empty when no pad is). More than one can
     *                   show up for a moment while the game is still rewriting the board
     */
    public void observe(AddonPhase newPhase, int round, Collection<String> litColours) {
        if (round > 0) this.round = round;
        if (newPhase == AddonPhase.NONE) return;

        if (newPhase != phase) {
            if (newPhase == AddonPhase.READ) {
                reading.clear();
                // Pads still lit as the remember phase begins are glowing from the player's own last clicks,
                // not notes. They only count again once they have gone dark.
                litBefore = new HashSet<>(litColours);
                progress = 0;
            } else {
                commitReading();
                progress = 0;
            }
            clickedThisRound = false;
            phase = newPhase;
        }

        if (phase == AddonPhase.READ) {
            // A note is a colour going from dark to lit, so the same colour twice in a row still counts twice
            for (String colour : litColours) {
                if (!litBefore.contains(colour)) reading.add(colour);
            }
        } else if (!clickedThisRound) {
            // The game can show the "Timer" status before the last note has lit up, or while it still is.
            // Until the player clicks, a pad that lights up and completes the sequence is that note.
            for (String colour : litColours) {
                if (!litBefore.contains(colour)) addLateNote(colour);
            }
        }
        litBefore = new HashSet<>(litColours);
    }

    private void addLateNote(String colour) {
        if (round <= 0) return;
        if (sequence.size() < round) {
            sequence.add(colour);
        } else if (sequence.size() == round && sequence.get(round - 1) == null) {
            sequence.set(round - 1, colour);
        }
    }

    private void commitReading() {
        int n = round;
        List<String> previous = sequence;
        List<List<String>> candidates = new ArrayList<>();
        candidates.add(reading);
        // Should a leftover pad have been counted after all, the real notes are the last n of what was seen
        if (n > 0 && reading.size() > n) candidates.add(reading.subList(reading.size() - n, reading.size()));
        else if (n <= 0 && reading.size() > 1) candidates.add(reading.subList(1, reading.size()));

        List<String> chosen = null;
        for (List<String> candidate : candidates) {
            boolean sizeFits = n <= 0 || candidate.size() == n;
            boolean continuesPrevious = previous.size() != n - 1 || startsWith(candidate, previous);
            if (sizeFits && continuesPrevious) {
                chosen = candidate;
                break;
            }
        }
        if (chosen == null) {
            // Not a continuation of the last round: either a new game, or a recording with a flash missing
            for (List<String> candidate : candidates) {
                if (n <= 0 || candidate.size() == n) {
                    chosen = candidate;
                    break;
                }
            }
        }
        if (chosen == null && n > 0 && previous.size() == n - 1) {
            chosen = new ArrayList<>(previous);
            chosen.add(null);
        }
        if (chosen == null) chosen = reading;

        sequence = new ArrayList<>(chosen);
    }

    private static boolean startsWith(List<String> candidate, List<String> prefix) {
        for (int i = 0; i < prefix.size(); i++) {
            String expected = prefix.get(i);
            if (expected != null && !expected.equals(candidate.get(i))) return false;
        }
        return true;
    }

    /**
     * A pad was clicked. Returns false if it is not the one the sequence asks for next, true otherwise
     * (including when the solver has nothing to say about the click).
     */
    public boolean onPadClicked(String colour) {
        if (phase == AddonPhase.REPLICATE) clickedThisRound = true;
        if (phase != AddonPhase.REPLICATE || progress >= sequence.size()) return true;
        String expected = sequence.get(progress);
        if (expected == null && colour != null) {
            sequence.set(progress, colour);
            progress++;
            return true;
        }
        if (expected != null && expected.equals(colour)) {
            progress++;
            return true;
        }
        return false;
    }

    /** True while the player is repeating a sequence this solver knows. */
    public boolean isSolving() {
        return phase == AddonPhase.REPLICATE && progress < sequence.size();
    }

    public AddonPhase phase() {
        return phase;
    }

    /** One line describing everything this state holds, for the experiment log. "?" is a note not seen. */
    public String debug() {
        return "phase=" + phase + " round=" + round + " reading=" + show(reading) + " sequence=" + show(sequence)
                + " progress=" + progress + " clicked=" + clickedThisRound;
    }

    private static String show(List<String> notes) {
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < notes.size(); i++) {
            if (i > 0) text.append(',');
            text.append(notes.get(i) == null ? "?" : notes.get(i));
        }
        return text.append(']').toString();
    }

    public int round() {
        return round;
    }

    public int progress() {
        return progress;
    }

    public int size() {
        return sequence.size();
    }

    /** Rounds the player has finished: the current one counts once every note of it has been clicked. */
    public int completedRounds() {
        // The round item changes a moment before the status does, so while replicating the sequence's own
        // length is the round, not the number on the board
        if (phase == AddonPhase.REPLICATE && !sequence.isEmpty()) {
            return progress >= sequence.size() ? sequence.size() : sequence.size() - 1;
        }
        return round > 0 ? round - 1 : 0;
    }

    public int notesRead() {
        return reading.size();
    }

    /** The colour to click next, or null when finished or not known. */
    public String next() {
        return isSolving() ? sequence.get(progress) : null;
    }

    /** The colour after {@link #next()}, or null when there is none or it isn't known. */
    public String afterNext() {
        return isSolving() && progress + 1 < sequence.size() ? sequence.get(progress + 1) : null;
    }
}
