package com.oney.WebRTCModule;

import android.animation.TimeAnimator;
import android.animation.TimeInterpolator;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.LinearInterpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.Nullable;

import com.facebook.react.uimanager.events.NativeGestureUtil;

/**
 * Moves a {@link WebRTCView}'s picture by itself: to a new picture frame over a duration, and
 * under the viewer's finger, settling with a spring when it is let go. Every step is a call to
 * {@link WebRTCView#drawPicture}, which costs a transform, so nothing here lays anything out.
 *
 * The clock is its own: a {@link TimeAnimator} reports the time that passed, whatever the
 * system's animator duration scale. An app runs the rest of the same transition from JavaScript,
 * which does not follow that scale either, and the two have to end together.
 */
final class PictureMotion {
    static final String SNAP_SIDES = "sides";
    static final String SNAP_CORNERS = "corners";
    static final String SNAP_NONE = "none";

    /** The children fade in over this last part of the way in from full size, and out over the first. */
    private static final float OVERLAY_FADE = 0.3f;

    /** The settle's spring: stiffness 220, damping 22, mass 1, from rest. */
    private static final double SPRING_STIFFNESS = 220;
    private static final double SPRING_DAMPING = 22;
    /** The spring is within a thousandth of its end by now. */
    private static final long SPRING_MS = 600;

    /** One step of a move: how far along by the clock, and by the move's curve. */
    private interface Step {
        void at(float clock, float eased);
    }

    private final WebRTCView view;

    @Nullable
    private TimeAnimator animator;
    /** {@link #animator} is a drag settling, which a finger may catch; not a move to a new frame. */
    private boolean settling;

    /** The area the picture may rest in, or {@code null} when it cannot be dragged. */
    @Nullable
    private RectF dragBounds;
    private String snap = SNAP_SIDES;

    private boolean dragging;
    /** The finger that went down on the picture, and has it once it is dragged. */
    private int pointerId = MotionEvent.INVALID_POINTER_ID;
    private float downRawX;
    private float downRawY;
    private float dragFromLeft;
    private float dragFromTop;

    PictureMotion(WebRTCView view) {
        this.view = view;
    }

    void setDrag(@Nullable RectF bounds, @Nullable String snap) {
        dragBounds = bounds;
        this.snap = SNAP_CORNERS.equals(snap) || SNAP_NONE.equals(snap) ? snap : SNAP_SIDES;
    }

    /** Whether the picture is on its way somewhere by itself. */
    boolean isMoving() {
        return animator != null;
    }

    /** Whether the viewer has hold of the picture. */
    boolean isDragging() {
        return dragging;
    }

    /** Whether the picture, let go, is settling where it will be reported to rest. */
    boolean isSettling() {
        return animator != null && settling;
    }

    /** The picture was put somewhere else: the finger on it no longer moves it. */
    void cancelDrag() {
        dragging = false;
    }

    /**
     * Takes the picture from where it is to a new frame.
     *
     * @param fromAlpha how opaque the children are as it starts
     * @param toWhole the picture fills the view where it ends, so the children go
     */
    void animate(RectF from, float fromRadius, float fromAlpha, RectF to, float toRadius, boolean toWhole,
            long durationMs, @Nullable String easing) {
        stop();
        dragging = false;

        final RectF start = new RectF(from);
        final RectF end = new RectF(to);
        final RectF now = new RectF();
        run(durationMs, interpolator(easing), (clock, eased) -> {
            now.set(lerp(start.left, end.left, eased), lerp(start.top, end.top, eased),
                    lerp(start.right, end.right, eased), lerp(start.bottom, end.bottom, eased));
            // By the clock, not the curve: the children come in as the picture arrives.
            view.drawPicture(now, lerp(fromRadius, toRadius, eased), overlayAlpha(fromAlpha, toWhole, clock));
        }, () -> {
            view.drawPicture(end, toRadius, toWhole ? 0f : 1f);
            view.onPictureMoveEnd();
        });
    }

    /** Stops the picture where it is. */
    void stop() {
        TimeAnimator running = animator;
        animator = null;
        settling = false;
        if (running != null) {
            running.cancel();
        }
    }

    private void run(final long durationMs, final TimeInterpolator curve, final Step step, final Runnable finished) {
        final TimeAnimator ticker = new TimeAnimator();
        ticker.setTimeListener((animation, totalTime, deltaTime) -> {
            if (animator != animation) {
                return;
            }
            float clock = durationMs <= 0 ? 1f : Math.min(1f, totalTime / (float) durationMs);
            step.at(clock, curve.getInterpolation(clock));
            // A step may have stopped it, or begun another.
            if (clock >= 1f && animator == animation) {
                animator = null;
                settling = false;
                animation.cancel();
                finished.run();
            }
        });
        animator = ticker;
        ticker.start();
    }

    /**
     * The children's opacity on the way: out over the first part of a move to the whole view, in
     * over the last part of any other, from whatever they had when it began.
     */
    private static float overlayAlpha(float fromAlpha, boolean toWhole, float clock) {
        if (toWhole) {
            return fromAlpha * clamp01(1f - clock / OVERLAY_FADE);
        }
        return fromAlpha + (1f - fromAlpha) * clamp01((clock - (1f - OVERLAY_FADE)) / OVERLAY_FADE);
    }

    private static TimeInterpolator interpolator(@Nullable String easing) {
        if ("linear".equals(easing)) {
            return new LinearInterpolator();
        }
        if ("ease-in-out-cubic".equals(easing)) {
            return new PathInterpolator(0.645f, 0.045f, 0.355f, 1f);
        }
        // ease-in-out: a quadratic in and out, as the curves iOS takes.
        return new PathInterpolator(0.455f, 0.03f, 0.515f, 0.955f);
    }

    // The drag

    private boolean canDrag() {
        return dragBounds != null && view.isPictureSmall() && (animator == null || settling);
    }

    boolean onInterceptTouchEvent(MotionEvent event, View source) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down(event);
                return false;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && canDrag() && movedPastSlop(event, source)) {
                    startDrag(event, source);
                }
                return dragging;
            default:
                return false;
        }
    }

    boolean onTouchEvent(MotionEvent event, View source) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down(event);
                // The picture itself, between the children. A small picture lies over something
                // else, which this touch is not for: taken, and watched for a drag.
                return view.isPictureSmall();
            case MotionEvent.ACTION_MOVE:
                if (!dragging && canDrag() && movedPastSlop(event, source)) {
                    startDrag(event, source);
                }
                if (dragging) {
                    drag(event);
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                // The finger that has the picture lifted, with another still down: let go.
                if (dragging && event.getPointerId(event.getActionIndex()) == pointerId) {
                    endDrag(event, source);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    endDrag(event, source);
                }
                return true;
            default:
                return dragging;
        }
    }

    private void down(MotionEvent event) {
        pointerId = event.getPointerId(0);
        downRawX = event.getRawX();
        downRawY = event.getRawY();
        dragging = false;
    }

    /**
     * Where the finger that went down is on the screen, or {@code null} once it is gone. Only the
     * first pointer's place on the screen is given by every Android this runs on; the others are
     * as far from it on the screen as they are in the view.
     */
    @Nullable
    private float[] raw(MotionEvent event) {
        int index = event.findPointerIndex(pointerId);
        if (index < 0) {
            return null;
        }
        return new float[] {
            event.getRawX() + event.getX(index) - event.getX(0), event.getRawY() + event.getY(index) - event.getY(0)
        };
    }

    private boolean movedPastSlop(MotionEvent event, View source) {
        float[] at = raw(event);
        if (at == null) {
            return false;
        }
        int slop = ViewConfiguration.get(source.getContext()).getScaledTouchSlop();
        return Math.hypot(at[0] - downRawX, at[1] - downRawY) > slop;
    }

    private void startDrag(MotionEvent event, View source) {
        float[] at = raw(event);
        if (at == null) {
            return;
        }
        // A finger on a settling picture takes it from where it is.
        stop();
        dragging = true;
        // From here, so the picture does not jump by the slop.
        downRawX = at[0];
        downRawY = at[1];
        RectF now = view.pictureNow();
        dragFromLeft = now.left;
        dragFromTop = now.top;

        // The press the children saw is no press.
        NativeGestureUtil.notifyNativeGestureStarted(source, event);
        ViewParent parent = source.getParent();
        if (parent != null) {
            parent.requestDisallowInterceptTouchEvent(true);
        }
    }

    private void drag(MotionEvent event) {
        float[] at = raw(event);
        if (at == null) {
            return;
        }
        RectF now = new RectF(view.pictureNow());
        now.offsetTo(dragFromLeft + at[0] - downRawX, dragFromTop + at[1] - downRawY);
        view.drawPicture(now, view.pictureRadiusNow(), 1f);
    }

    private void endDrag(MotionEvent event, View source) {
        dragging = false;
        NativeGestureUtil.notifyNativeGestureEnded(source, event);

        final RectF start = new RectF(view.pictureNow());
        final RectF end = settled(start);
        final float radius = view.pictureRadiusNow();
        final RectF now = new RectF();
        run(SPRING_MS, PictureMotion::spring, (clock, eased) -> {
            now.set(start);
            now.offsetTo(lerp(start.left, end.left, eased), lerp(start.top, end.top, eased));
            view.drawPicture(now, radius, 1f);
        }, () -> {
            view.drawPicture(end, radius, 1f);
            view.onPictureDragEnd(end);
            view.onPictureMoveEnd();
        });
        settling = true;
    }

    /** Where a picture let go at {@code at} rests: inside the bounds, against a side or in a corner. */
    private RectF settled(RectF at) {
        RectF bounds = dragBounds != null ? dragBounds : at;
        float minX = bounds.left;
        float maxX = Math.max(minX, bounds.right - at.width());
        float minY = bounds.top;
        float maxY = Math.max(minY, bounds.bottom - at.height());

        float x = SNAP_NONE.equals(snap) ? clamp(at.left, minX, maxX) : nearer(at.left, minX, maxX);
        float y = SNAP_CORNERS.equals(snap) ? nearer(at.top, minY, maxY) : clamp(at.top, minY, maxY);
        RectF rest = new RectF(at);
        rest.offsetTo(x, y);
        return rest;
    }

    /** A spring from rest, as far along at {@code fraction} of {@link #SPRING_MS} as a share of its way. */
    private static float spring(float fraction) {
        if (fraction >= 1f) {
            return 1f;
        }
        double t = fraction * SPRING_MS / 1000.0;
        double omega = Math.sqrt(SPRING_STIFFNESS);
        double zeta = SPRING_DAMPING / (2 * omega);
        double damped = omega * Math.sqrt(1 - zeta * zeta);
        double decay = Math.exp(-zeta * omega * t);
        return (float) (1 - decay * (Math.cos(damped * t) + zeta * omega / damped * Math.sin(damped * t)));
    }

    private static float nearer(float value, float low, float high) {
        return value < (low + high) / 2 ? low : high;
    }

    private static float clamp(float value, float low, float high) {
        return Math.min(Math.max(value, low), high);
    }

    private static float clamp01(float value) {
        return clamp(value, 0f, 1f);
    }

    private static float lerp(float from, float to, float p) {
        return from + (to - from) * p;
    }
}
