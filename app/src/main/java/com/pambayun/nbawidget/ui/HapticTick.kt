package com.pambayun.nbawidget.ui

import android.view.HapticFeedbackConstants
import android.view.View

/** Light confirmation tick for team, tab, and refresh actions. */
object HapticTick {
    fun light(view: View?) {
        view ?: return
        view.performHapticFeedback(
            HapticFeedbackConstants.CLOCK_TICK,
            HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
        )
    }
}
