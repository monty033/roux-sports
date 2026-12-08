package net.montycasa.roux.ui.common

import net.montycasa.roux.domain.model.League

/**
 * How much of its slot a league's club crest artwork is drawn at.
 *
 * The slot is the same size in every league; the artwork inside it is not equally large. Measured across every club in
 * a 44 dp slot, hockey's real marks cover a median 0.22 of the box's area, football's a median 0.40 — ESPN's logos are
 * square and nearly fill their canvas, while the NHL SVGs carry wide margins — and up to 5.6% of the football ink is
 * cut off by the circle at one-to-one. Drawing football at 0.74 (sqrt(0.22 / 0.40)) gives the median football mark the
 * same visible share of the box as the median hockey mark. Patrick ruled one factor per league on 2026-12-07.
 *
 * Only the artwork is scaled: the slot, the circle, and the abbreviation badge underneath keep their size, so no
 * layout moves. Hockey's factor stays 1 so its screens are pixel-identical.
 */
internal object CrestArtwork {
    /** The factor for [league]; the one place a league is turned into its artwork scale. */
    fun of(league: League): Float =
        when (league) {
            League.NHL -> 1f
            League.NFL -> 0.74f
        }
}
