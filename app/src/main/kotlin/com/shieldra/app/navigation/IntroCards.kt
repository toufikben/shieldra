package com.shieldra.app.navigation

/**
 * P4-22 (owner order 2026-11-26), revised by the owner on 2026-11-28: explanation **pages** at the
 * start of the app, not one card per feature.
 *
 * The owner's own words for the revision: the cards should become pages that explain the essential
 * functions clearly and simply, and two short features may share a page when they are short or when
 * they belong together. Twelve single-feature cards made a tour long enough that an owner would skip
 * it, which defeats the point of explaining anything at all.
 *
 * The list is data on purpose, not a hand-written row of screens. Three reasons:
 *
 * - **The order is the owner's.** He named these features in this order, and the pages follow it.
 * - **Every key is a join.** A page's title and body are resources named `intro_<key>_title` and
 *   `intro_<key>_body`, so a key and its strings can be checked against each other by a test instead of
 *   drifting apart silently. The screen reads the same keys.
 * - **Every feature is still named once.** [features] is the flat list the pages cover, and the truth
 *   test asserts it equals the owner's list exactly: grouping two features into one page must not
 *   silently drop a third.
 *
 * Nothing here claims anything. The numbers a page states (the two-minute siren cap, the ten-minute
 * wipe window, the thirty-day retention, the two-attempt lock threshold) are asserted against the code
 * that enforces them, because a promise printed on the first screen the owner opens is the kind of
 * sentence this project has had to correct before.
 */
object IntroCards {

    /**
     * One page: the key its two resources are named after, and the features it explains. [covers] is
     * what makes the grouping checkable — a page that names a feature the app does not have, or a
     * feature that no page explains, both fail the truth test.
     */
    data class Page(val key: String, val covers: List<String>)

    /**
     * Every page, in the order the owner named the features. Grouping is by relation, not by count:
     * the four guards share one page because they are one idea (a guard that watches while the phone
     * is armed), and the wipe stands alone because it is the one irreversible action.
     */
    val pages: List<Page> = listOf(
        // The four guards are one idea: what watches the phone while it is armed.
        Page("guards", listOf("lock", "motion", "sim", "battery")),
        // A snatch is the event. A safe zone is explained in this paragraph, not listed as a separate
        // feature: the Map tab owns its switch and count, and the Settings row only links there.
        Page("snatch", listOf("snatch")),
        // What is recorded, and how it reaches the owner.
        Page("evidence", listOf("evidence", "delivery")),
        // What the owner can do from a distance: command, siren, and the position trail.
        Page("control", listOf("remote", "siren", "tracking")),
        // Alone, because it cannot be undone.
        Page("wipe", listOf("wipe")),
    )

    /** Every feature the pages explain, flattened in order. The truth test compares this to the owner's list. */
    val features: List<String> get() = pages.flatMap { it.covers }

    /** How many pages the tour has; the screen shows "n of this". */
    val count: Int get() = pages.size
}
