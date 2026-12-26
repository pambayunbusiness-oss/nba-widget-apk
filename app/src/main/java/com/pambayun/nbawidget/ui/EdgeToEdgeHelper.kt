package com.pambayun.nbawidget.ui

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.pambayun.nbawidget.R

object EdgeToEdgeHelper {
    /**
     * Applies safe-area padding for status bar, navigation bar, and display cutouts/notches
     * (prevents header/UI overlap on Infinix XOS punch-hole displays and Android 15 edge-to-edge).
     *
     * When [headerView] is supplied, top inset is applied directly to the header so its dark
     * gradient background extends cleanly behind the status bar/notch while text stays safe.
     */
    fun applySafeArea(activity: Activity, rootView: View, headerView: View? = null) {
        if (rootView.getTag(R.id.tag_safe_area_applied) is SafeAreaState) return
        val state = SafeAreaState()
        rootView.setTag(R.id.tag_safe_area_applied, state)
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        activity.window.statusBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            activity.window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false

        val rootLeft = rootView.paddingLeft
        val rootTop = rootView.paddingTop
        val rootRight = rootView.paddingRight
        val rootBottom = rootView.paddingBottom

        val headerTop = headerView?.paddingTop ?: 0
        val headerLeft = headerView?.paddingLeft ?: 0
        val headerRight = headerView?.paddingRight ?: 0

        val statusFallbackPx = resolveStatusBarHeightPx(activity)

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { view, windowInsets ->
            if (activity.isFinishing || activity.isDestroyed || state.released) {
                return@setOnApplyWindowInsetsListener windowInsets
            }
            val sysInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val safeTop = maxOf(sysInsets.top, statusFallbackPx)
            val applied = AppliedInsets(safeTop, sysInsets.left, sysInsets.right, sysInsets.bottom)
            if (state.lastApplied == applied) {
                return@setOnApplyWindowInsetsListener windowInsets
            }
            state.lastApplied = applied

            if (headerView != null) {
                headerView.updatePadding(
                    top = headerTop + safeTop,
                    left = headerLeft + sysInsets.left,
                    right = headerRight + sysInsets.right
                )
                view.updatePadding(
                    left = rootLeft,
                    top = rootTop,
                    right = rootRight,
                    bottom = rootBottom + sysInsets.bottom
                )
            } else {
                view.updatePadding(
                    left = rootLeft + sysInsets.left,
                    top = rootTop + safeTop,
                    right = rootRight + sysInsets.right,
                    bottom = rootBottom + sysInsets.bottom
                )
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    fun releaseSafeArea(rootView: View) {
        val state = rootView.getTag(R.id.tag_safe_area_applied) as? SafeAreaState ?: return
        state.released = true
        ViewCompat.setOnApplyWindowInsetsListener(rootView, null)
    }

    private fun resolveStatusBarHeightPx(activity: Activity): Int {
        val resId = activity.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (resId > 0) activity.resources.getDimensionPixelSize(resId) else 0
    }

    private class SafeAreaState {
        var released: Boolean = false
        var lastApplied: AppliedInsets? = null
    }

    private data class AppliedInsets(
        val top: Int,
        val left: Int,
        val right: Int,
        val bottom: Int
    )
}
