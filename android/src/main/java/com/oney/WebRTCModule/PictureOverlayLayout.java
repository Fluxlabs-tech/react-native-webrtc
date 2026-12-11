package com.oney.WebRTCModule;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ViewGroup;

import androidx.annotation.Nullable;

import com.facebook.react.touch.ReactHitSlopView;
import com.facebook.react.uimanager.PointerEvents;
import com.facebook.react.uimanager.ReactPointerEventsView;

/**
 * Holds an {@code RTCView}'s React children. It is the size of the view, so the children are
 * where React laid them out: an app lays them out over the place the small picture rests in.
 * {@link WebRTCView} then moves and scales it by as much as the picture is away from that place,
 * so the children ride along while the picture moves or is dragged, and are back where React has
 * them once it rests. What React measures of them (a press, a tooltip's anchor) is then right
 * whenever the picture is at rest.
 *
 * It takes the touches on the picture and hands them to {@link PictureMotion}, which turns a press
 * that moves into a drag of the picture.
 */
final class PictureOverlayLayout extends ViewGroup implements ReactPointerEventsView, ReactHitSlopView {
    private final PictureMotion motion;

    /** The picture's place in this view's own coordinates, or {@code null} for the whole of it. */
    @Nullable
    private RectF picture;
    /** {@link #picture} as a hit slop: how far short of this view's edges a touch is still on it. */
    @Nullable
    private Rect hitSlop;
    /** The touch now down began on the picture. */
    private boolean touchOnPicture;

    PictureOverlayLayout(Context context, PictureMotion motion) {
        super(context);
        this.motion = motion;
        // Children keep whatever React gives them, as they did as children of the view itself.
        setClipChildren(false);
    }

    /**
     * Says where in this view the picture is. Beside it this view is clear: a touch there is not
     * on it, though it is on a child laid out there.
     */
    void setPicture(@Nullable RectF area) {
        if (area == null) {
            picture = null;
            hitSlop = null;
            return;
        }
        if (picture == null) {
            picture = new RectF();
            hitSlop = new Rect();
        }
        picture.set(area);
        // A hit slop counts outwards from each edge, so inwards is negative.
        hitSlop.set(-Math.round(area.left), -Math.round(area.top), Math.round(area.right) - getWidth(),
                Math.round(area.bottom) - getHeight());
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        if (picture != null) {
            setPicture(picture);
        }
    }

    @Nullable
    @Override
    public Rect getHitSlopRect() {
        return hitSlop;
    }

    /**
     * Hidden, on the picture's way to or from the whole view, neither it nor the children take a
     * touch. The system leaves a hidden view out by itself; React Native, which picks the view a
     * touch is reported on, does not look.
     */
    @Override
    public PointerEvents getPointerEvents() {
        return getVisibility() == VISIBLE ? PointerEvents.AUTO : PointerEvents.NONE;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchOnPicture = isOnPicture(event);
        }
        return touchOnPicture && motion.onInterceptTouchEvent(event, this);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            touchOnPicture = isOnPicture(event);
        }
        return touchOnPicture && motion.onTouchEvent(event, this);
    }

    private boolean isOnPicture(MotionEvent event) {
        return picture == null || picture.contains(event.getX(), event.getY());
    }
}
