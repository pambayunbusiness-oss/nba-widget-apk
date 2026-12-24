package com.pambayun.nbawidget.ui

import android.app.Activity
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

object EdgeToEdgeHelper {
    /**
     * Applies safe-area padding for status bar, navigation bar, and display cutouts/notches
     * (prevents UI clipping on Infinix XOS punch-hole displays and Android 15 edge-to-edge).
     */
    fun applySafeArea(activity: Activity, rootView: View) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val initialLeft = rootView.paddingLeft
        val initialTop = rootView.paddingTop
        val initialRight = rootView.paddingRight
        val initialBottom = rootView.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.updatePadding(
                left = initialLeft + insets.left,
                top = initialTop + insets.top,
                right = initialRight + insets.right,
                bottom = initialBottom + insets.bottom
            )
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }
}
