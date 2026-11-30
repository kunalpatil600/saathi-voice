package com.saathi.app.screen

/**
 * The last check before a tap lands. Between the safety checks and the touch, the phone shows where Maya will tap
 * (the ghost finger, a moment long); meanwhile a pop-up, an ad or a new message can move something else under that
 * point. The touch goes to whatever is there, so the screen is read again just before it, and it must still show
 * the element that was checked.
 */
object TapGuard {

    /**
     * Element [index] of [now] is the element of [checked] that passed the checks: same app and window app, same
     * kind, place, uncovered part, tap point and words (so its risk is the same), and no money window appeared.
     */
    fun stillSame(checked: CompressedScreen, now: CompressedScreen, index: Int): Boolean {
        val before = checked.elements[index] ?: return false
        val after = now.elements[index] ?: return false
        return checked.packageName == now.packageName &&
            checked.packageOf(index) == now.packageOf(index) &&
            before.className == after.className &&
            before.bounds == after.bounds &&
            (before.uncovered ?: before.bounds) == (after.uncovered ?: after.bounds) &&
            checked.tapPoint(index) == now.tapPoint(index) &&
            checked.riskText(index) == now.riskText(index) &&
            !now.moneyPage &&
            (now.moneyHidden == checked.moneyHidden)
    }
}
