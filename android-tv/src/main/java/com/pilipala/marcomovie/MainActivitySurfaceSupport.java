package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Self-contained surface, glass-freeze, TV stage layout, and onboarding-finish coordinators
 * extracted from {@link MainActivity}.
 */
final class MainActivitySurfaceSupport {
    private MainActivitySurfaceSupport() {}

    static final class GlassFreezeController implements PlayerTransitionHelper.GlassFreezeCallback {
        private static final class DeferredFrame {
            final GlassFreezeFrameLayout host;
            final Runnable ready;

            DeferredFrame(GlassFreezeFrameLayout host, Runnable ready) {
                this.host = host;
                this.ready = ready;
            }
        }

        private int freezeDepth;
        private final Runnable onUnfreeze;
        private final List<DeferredFrame> deferredFrames = new ArrayList<>();

        GlassFreezeController(Runnable onUnfreeze) {
            this.onUnfreeze = onUnfreeze;
        }

        @Override
        public void setGlassFrozen(boolean frozen) {
            List<DeferredFrame> toResume = null;
            boolean unfroze = false;
            synchronized (this) {
                if (frozen) {
                    freezeDepth++;
                } else if (freezeDepth > 0) {
                    freezeDepth--;
                    if (freezeDepth == 0) {
                        unfroze = true;
                        if (!deferredFrames.isEmpty()) {
                            toResume = new ArrayList<>(deferredFrames);
                            deferredFrames.clear();
                        }
                    }
                }
            }
            if (unfroze) {
                if (onUnfreeze != null) {
                    onUnfreeze.run();
                }
                resumeDeferred(toResume);
            }
        }

        void forceUnfreeze() {
            List<DeferredFrame> toResume = null;
            boolean unfroze = false;
            synchronized (this) {
                if (freezeDepth > 0) {
                    freezeDepth = 0;
                    unfroze = true;
                    if (!deferredFrames.isEmpty()) {
                        toResume = new ArrayList<>(deferredFrames);
                        deferredFrames.clear();
                    }
                }
            }
            if (unfroze) {
                if (onUnfreeze != null) {
                    onUnfreeze.run();
                }
                resumeDeferred(toResume);
            }
        }

        synchronized boolean isFrozen() {
            return freezeDepth > 0;
        }

        boolean shouldReduceTransparency(boolean userReducedTransparency) {
            return userReducedTransparency;
        }

        boolean deferCaptureIfFrozen(GlassFreezeFrameLayout host, Runnable ready) {
            if (ready == null) return false;
            synchronized (this) {
                if (freezeDepth <= 0) {
                    return false;
                }
                deferredFrames.add(new DeferredFrame(host, ready));
                return true;
            }
        }

        synchronized void clearDeferredForHost(GlassFreezeFrameLayout host) {
            for (int i = deferredFrames.size() - 1; i >= 0; i--) {
                if (deferredFrames.get(i).host == host) {
                    deferredFrames.remove(i);
                }
            }
        }

        synchronized int getDeferredCaptureCount() {
            return deferredFrames.size();
        }

        private void resumeDeferred(List<DeferredFrame> toResume) {
            if (toResume == null) return;
            for (int i = 0; i < toResume.size(); i++) {
                DeferredFrame item = toResume.get(i);
                if (isFrozen()) {
                    synchronized (this) {
                        for (int j = i; j < toResume.size(); j++) {
                            deferredFrames.add(toResume.get(j));
                        }
                    }
                    return;
                }
                item.host.dispatchUnfrozenFrame(item.ready);
            }
        }
    }

    static class GlassFreezeFrameLayout extends FrameLayout
            implements com.pilipala.glass.GlassworkSurface.FrameSource {
        private final GlassFreezeController freezeController;

        GlassFreezeFrameLayout(Context context, GlassFreezeController freezeController) {
            super(context);
            this.freezeController = freezeController;
        }

        @Override
        public void prepareGlassFrame(Runnable ready) {
            if (ready == null) return;
            if (freezeController != null && freezeController.deferCaptureIfFrozen(this, ready)) {
                return;
            }
            dispatchUnfrozenFrame(ready);
        }

        @Override
        public boolean glassFrameAdvancing() {
            if (freezeController != null && freezeController.isFrozen()) {
                return false;
            }
            com.pilipala.glass.GlassworkSurface.FrameSource child = findDescendantFrameSource(this);
            return child != null && child.glassFrameAdvancing();
        }

        void dispatchUnfrozenFrame(Runnable ready) {
            if (ready == null) return;
            com.pilipala.glass.GlassworkSurface.FrameSource child = findDescendantFrameSource(this);
            if (child != null) {
                child.prepareGlassFrame(ready);
            } else {
                ready.run();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            if (freezeController != null) {
                freezeController.clearDeferredForHost(this);
            }
            super.onDetachedFromWindow();
        }

        private static com.pilipala.glass.GlassworkSurface.FrameSource findDescendantFrameSource(
                ViewGroup group) {
            if (group == null) return null;
            for (int i = 0; i < group.getChildCount(); i++) {
                com.pilipala.glass.GlassworkSurface.FrameSource found =
                        findFrameSourceInSubtree(group.getChildAt(i));
                if (found != null) return found;
            }
            return null;
        }

        private static com.pilipala.glass.GlassworkSurface.FrameSource findFrameSourceInSubtree(
                View view) {
            if (view == null || view.getVisibility() != View.VISIBLE) return null;
            if (view instanceof com.pilipala.glass.GlassworkSurface.FrameSource) {
                return (com.pilipala.glass.GlassworkSurface.FrameSource) view;
            }
            if (view instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) view;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    com.pilipala.glass.GlassworkSurface.FrameSource found =
                            findFrameSourceInSubtree(vg.getChildAt(i));
                    if (found != null) return found;
                }
            }
            return null;
        }
    }

    static final class TvStageLayout extends FrameLayout {
        View activeRoot;

        TvStageLayout(Context context) {
            super(context);
        }

        void setActiveRoot(View nextActive) {
            if (activeRoot == nextActive) return;
            activeRoot = nextActive;
            invalidate();
        }

        @Override
        public void onViewRemoved(View child) {
            super.onViewRemoved(child);
            if (activeRoot == child) {
                activeRoot = null;
            }
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                drawChild(canvas, active, getDrawingTime());
                return;
            }
            super.dispatchDraw(canvas);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                return active.dispatchTouchEvent(ev);
            }
            return super.dispatchTouchEvent(ev);
        }

        @Override
        public void addFocusables(ArrayList<View> views, int direction, int focusableMode) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                active.addFocusables(views, direction, focusableMode);
                return;
            }
            super.addFocusables(views, direction, focusableMode);
        }

        @Override
        public void addChildrenForAccessibility(ArrayList<View> outChildren) {
            View active = activeRoot;
            if (active != null && active.getParent() == this && active.getVisibility() == VISIBLE) {
                outChildren.add(active);
                return;
            }
            super.addChildrenForAccessibility(outChildren);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            int wMode = MeasureSpec.getMode(widthMeasureSpec);
            int hMode = MeasureSpec.getMode(heightMeasureSpec);
            if (wMode == MeasureSpec.EXACTLY && hMode == MeasureSpec.EXACTLY && w > 0 && h > 0) {
                setMeasuredDimension(w, h);
                int childWSpec = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
                int childHSpec = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY);
                for (int i = 0, count = getChildCount(); i < count; i++) {
                    View child = getChildAt(i);
                    int vis = child.getVisibility();
                    if (vis == GONE) continue;
                    if (child != activeRoot
                            && child.getMeasuredWidth() == w
                            && child.getMeasuredHeight() == h) {
                        continue;
                    }
                    child.measure(childWSpec, childHSpec);
                }
                return;
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int w = right - left;
            int h = bottom - top;
            for (int i = 0, count = getChildCount(); i < count; i++) {
                View child = getChildAt(i);
                int vis = child.getVisibility();
                if (vis == GONE) continue;
                if (child != activeRoot
                        && !changed
                        && child.getLeft() == 0
                        && child.getTop() == 0
                        && child.getRight() == w
                        && child.getBottom() == h) {
                    continue;
                }
                child.layout(0, 0, w, h);
            }
        }
    }

    static final class OnboardingFinishCoordinator {
        private final int initialScale;
        private boolean followUpActionRequested;
        private boolean recreateScheduled;
        private boolean recreateExecuted;

        OnboardingFinishCoordinator(int initialScale) {
            this.initialScale = initialScale;
        }

        boolean onFinished(int currentScale, Runnable postDeferredRecreate, Runnable restoreFocus) {
            if (currentScale != initialScale) {
                if (!followUpActionRequested && !recreateScheduled) {
                    recreateScheduled = true;
                    if (postDeferredRecreate != null) {
                        postDeferredRecreate.run();
                    }
                }
                return true;
            }
            if (!followUpActionRequested && restoreFocus != null) {
                restoreFocus.run();
            }
            return false;
        }

        boolean runDeferredRecreateIfStillNeeded(boolean activityAlive, Runnable recreateAction) {
            if (followUpActionRequested || recreateExecuted || !activityAlive) {
                recreateScheduled = false;
                return false;
            }
            recreateScheduled = false;
            recreateExecuted = true;
            if (recreateAction != null) {
                recreateAction.run();
            }
            return true;
        }

        boolean beginFollowUpAction(boolean activityAlive) {
            followUpActionRequested = true;
            recreateScheduled = false;
            return activityAlive && !recreateExecuted;
        }

        boolean isRecreateScheduled() {
            return recreateScheduled;
        }

        boolean isRecreateExecuted() {
            return recreateExecuted;
        }
    }
}
