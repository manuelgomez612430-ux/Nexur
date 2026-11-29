package com.gomezmart.app.util

import android.content.Context
import android.util.AttributeSet
import androidx.drawerlayout.widget.DrawerLayout

/**
 * DrawerLayout que evita que llamadas a requestLayout() hechas durante onLayout()
 * dejen a sus hijos con PFLAG_FORCE_LAYOUT atascado (lo que bloquearía futuros
 * cambios de fragmentos e indicadores de navegación).
 */
class SafeDrawerLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : DrawerLayout(context, attrs, defStyleAttr) {

    private var inLayoutPass = false
    private var needsFollowUpLayout = false
    private var followUpRetries = 0

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        inLayoutPass = true
        needsFollowUpLayout = false
        try {
            super.onLayout(changed, l, t, r, b)
        } finally {
            inLayoutPass = false
        }

        val childStillDirty = (0 until childCount).any { getChildAt(it).isLayoutRequested }
        if ((needsFollowUpLayout || childStillDirty) && followUpRetries < 5) {
            needsFollowUpLayout = false
            followUpRetries++
            post {
                if (isAttachedToWindow) {
                    super@SafeDrawerLayout.requestLayout()
                }
            }
        } else {
            followUpRetries = 0
        }
    }

    override fun requestLayout() {
        if (inLayoutPass) {
            needsFollowUpLayout = true
        } else {
            super.requestLayout()
        }
    }
}
