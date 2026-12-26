package com.pambayun.nbawidget.ui

import android.app.Activity
import android.os.Build
import android.view.View

/**
 * Makes match-detail back/finish return immediately: no window animation, no inset relayout,
 * and no view mutations on the exit frame.
 */
object MatchDetailExitHelper {

    fun applyOpenTransition(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }

    fun applyCloseTransition(activity: Activity) {
        if (Build.VERSION.SDK_INT >= 34) {
            activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }

    fun prepareExit(activity: Activity, rootView: View?) {
        if (rootView != null) {
            EdgeToEdgeHelper.releaseSafeArea(rootView)
        }
        applyCloseTransition(activity)
    }
}
