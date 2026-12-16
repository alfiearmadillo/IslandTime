package org.example.islandtime;

/** Which half of an Experimentation Table add-on round the game is in. */
public enum AddonPhase {
    /** The status slot shows something this solver doesn't recognise (transitions, game over, ...). */
    NONE,
    /** "Remember the pattern!" (glowstone): the game is showing the sequence. */
    READ,
    /** "Timer: Ns" (clock): the player has to repeat the sequence. */
    REPLICATE
}
