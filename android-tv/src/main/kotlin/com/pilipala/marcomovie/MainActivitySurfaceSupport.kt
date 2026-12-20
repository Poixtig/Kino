// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.pilipala.glass.GlassworkSurface

/**
 * Self-contained surface, glass-freeze, TV stage layout, and onboarding-finish coordinators
 * extracted from [MainActivity].
 */
internal object MainActivitySurfaceSupport {
    internal class GlassFreezeController(private val onUnfreeze: Runnable?) :
        PlayerTransitionHelper.GlassFreezeCallback {

        private class DeferredFrame(val host: GlassFreezeFrameLayout, val ready: Runnable)

        private var freezeDepth = 0
        private val deferredFrames = ArrayList<DeferredFrame>()

        override fun setGlassFrozen(frozen: Boolean) {
            var toResume: List<DeferredFrame>? = null
            var unfroze = false
            synchronized(this) {
                if (frozen) {
                    freezeDepth++
                } else if (freezeDepth > 0) {
                    freezeDepth--
                    if (freezeDepth == 0) {
                        unfroze = true
                        if (deferredFrames.isNotEmpty()) {
                            toResume = ArrayList(deferredFrames)
                            deferredFrames.clear()
                        }
                    }
                }
            }
            if (unfroze) {
                onUnfreeze?.run()
                resumeDeferred(toResume)
            }
        }

        fun forceUnfreeze() {
            var toResume: List<DeferredFrame>? = null
            var unfroze = false
            synchronized(this) {
                if (freezeDepth > 0) {
                    freezeDepth = 0
                    unfroze = true
                    if (deferredFrames.isNotEmpty()) {
                        toResume = ArrayList(deferredFrames)
                        deferredFrames.clear()
                    }
                }
            }
            if (unfroze) {
                onUnfreeze?.run()
                resumeDeferred(toResume)
            }
        }

        @Synchronized
        fun isFrozen(): Boolean = freezeDepth > 0

        fun shouldReduceTransparency(userReducedTransparency: Boolean): Boolean =
            userReducedTransparency

        fun deferCaptureIfFrozen(host: GlassFreezeFrameLayout, ready: Runnable?): Boolean {
            if (ready == null) return false
            synchronized(this) {
                if (freezeDepth <= 0) return false
                deferredFrames.add(DeferredFrame(host, ready))
                return true
            }
        }

        @Synchronized
        fun clearDeferredForHost(host: GlassFreezeFrameLayout) {
            for (i in deferredFrames.size - 1 downTo 0) {
                if (deferredFrames[i].host === host) {
                    deferredFrames.removeAt(i)
                }
            }
        }

        @Synchronized
        fun getDeferredCaptureCount(): Int = deferredFrames.size

        private fun resumeDeferred(toResume: List<DeferredFrame>?) {
            if (toResume == null) return
            for (i in toResume.indices) {
                val item = toResume[i]
                synchronized(this) {
                    if (freezeDepth > 0) {
                        for (j in i until toResume.size) {
                            deferredFrames.add(toResume[j])
                        }
                        return
                    }
                }
                item.host.dispatchUnfrozenFrame(item.ready)
            }
        }
    }

    internal open class GlassFreezeFrameLayout(
        context: Context,
        private val freezeController: GlassFreezeController?
    ) : FrameLayout(context), GlassworkSurface.FrameSource {

        override fun prepareGlassFrame(ready: Runnable?) {
            if (ready == null) return
            if (freezeController != null && freezeController.deferCaptureIfFrozen(this, ready)) {
                return
            }
            dispatchUnfrozenFrame(ready)
        }

        override fun glassFrameAdvancing(): Boolean {
            if (freezeController != null && freezeController.isFrozen()) return false
            val child = findDescendantFrameSource(this)
            return child != null && child.glassFrameAdvancing()
        }

        fun dispatchUnfrozenFrame(ready: Runnable?) {
            if (ready == null) return
            val child = findDescendantFrameSource(this)
            if (child != null) {
                child.prepareGlassFrame(ready)
            } else {
                ready.run()
            }
        }

        override fun onDetachedFromWindow() {
            freezeController?.clearDeferredForHost(this)
            super.onDetachedFromWindow()
        }

        companion object {
            private fun findDescendantFrameSource(group: ViewGroup?): GlassworkSurface.FrameSource? {
                if (group == null) return null
                for (i in 0 until group.childCount) {
                    val found = findFrameSourceInSubtree(group.getChildAt(i))
                    if (found != null) return found
                }
                return null
            }

            private fun findFrameSourceInSubtree(view: View?): GlassworkSurface.FrameSource? {
                if (view == null || view.visibility != View.VISIBLE) return null
                if (view is GlassworkSurface.FrameSource) return view
                if (view is ViewGroup) {
                    for (i in 0 until view.childCount) {
                        val found = findFrameSourceInSubtree(view.getChildAt(i))
                        if (found != null) return found
                    }
                }
                return null
            }
        }
    }

    internal class TvStageLayout(context: Context) : FrameLayout(context) {
        @JvmField
        var activeRoot: View? = null

        fun setActiveRoot(nextActive: View?) {
            if (activeRoot === nextActive) return
            activeRoot = nextActive
            invalidate()
        }

        override fun onViewRemoved(child: View?) {
            super.onViewRemoved(child)
            if (activeRoot === child) {
                activeRoot = null
            }
        }

        override fun dispatchDraw(canvas: Canvas) {
            val active = activeRoot
            if (active != null && active.parent === this && active.visibility == VISIBLE) {
                drawChild(canvas, active, drawingTime)
                return
            }
            super.dispatchDraw(canvas)
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            val active = activeRoot
            if (active != null && active.parent === this && active.visibility == VISIBLE) {
                return active.dispatchTouchEvent(ev)
            }
            return super.dispatchTouchEvent(ev)
        }

        override fun addFocusables(views: ArrayList<View>, direction: Int, focusableMode: Int) {
            val active = activeRoot
            if (active != null && active.parent === this && active.visibility == VISIBLE) {
                active.addFocusables(views, direction, focusableMode)
                return
            }
            super.addFocusables(views, direction, focusableMode)
        }

        override fun addChildrenForAccessibility(outChildren: ArrayList<View>) {
            val active = activeRoot
            if (active != null && active.parent === this && active.visibility == VISIBLE) {
                outChildren.add(active)
                return
            }
            super.addChildrenForAccessibility(outChildren)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            val wMode = MeasureSpec.getMode(widthMeasureSpec)
            val hMode = MeasureSpec.getMode(heightMeasureSpec)
            if (wMode == MeasureSpec.EXACTLY && hMode == MeasureSpec.EXACTLY && w > 0 && h > 0) {
                setMeasuredDimension(w, h)
                val childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
                val childHSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    if (child.visibility == GONE) continue
                    if (child !== activeRoot &&
                        child.measuredWidth == w &&
                        child.measuredHeight == h
                    ) {
                        continue
                    }
                    child.measure(childWSpec, childHSpec)
                }
                return
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            val w = right - left
            val h = bottom - top
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                if (child !== activeRoot &&
                    !changed &&
                    child.left == 0 &&
                    child.top == 0 &&
                    child.right == w &&
                    child.bottom == h
                ) {
                    continue
                }
                child.layout(0, 0, w, h)
            }
        }
    }

    internal class OnboardingFinishCoordinator(private val initialScale: Int) {
        private var followUpActionRequested = false
        private var recreateScheduled = false
        private var recreateExecuted = false

        fun onFinished(
            currentScale: Int,
            postDeferredRecreate: Runnable?,
            restoreFocus: Runnable?
        ): Boolean {
            if (currentScale != initialScale) {
                if (!followUpActionRequested && !recreateScheduled) {
                    recreateScheduled = true
                    postDeferredRecreate?.run()
                }
                return true
            }
            if (!followUpActionRequested) {
                restoreFocus?.run()
            }
            return false
        }

        fun runDeferredRecreateIfStillNeeded(
            activityAlive: Boolean,
            recreateAction: Runnable?
        ): Boolean {
            if (followUpActionRequested || recreateExecuted || !activityAlive) {
                recreateScheduled = false
                return false
            }
            recreateScheduled = false
            recreateExecuted = true
            recreateAction?.run()
            return true
        }

        fun beginFollowUpAction(activityAlive: Boolean): Boolean {
            followUpActionRequested = true
            recreateScheduled = false
            return activityAlive && !recreateExecuted
        }

        fun isRecreateScheduled(): Boolean = recreateScheduled

        fun isRecreateExecuted(): Boolean = recreateExecuted
    }
}
