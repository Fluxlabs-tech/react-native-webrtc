package com.oney.WebRTCModule;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.util.Log;
import android.util.Rational;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.view.ViewCompat;

import com.facebook.react.bridge.Callback;
import com.facebook.react.bridge.ReactContext;
import com.facebook.react.bridge.ReadableMap;
import com.facebook.react.uimanager.PixelUtil;
import com.facebook.react.uimanager.UIManagerHelper;
import com.facebook.react.uimanager.events.EventDispatcher;

import org.webrtc.EglBase;
import org.webrtc.Logging;
import org.webrtc.MediaStream;
import org.webrtc.RendererCommon;
import org.webrtc.RendererCommon.RendererEvents;
import org.webrtc.RendererCommon.ScalingType;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;
import org.webrtc.VideoTrack;

import java.util.List;
import java.util.Objects;

public class WebRTCView extends ViewGroup {
    /**
     * The scaling type to be utilized by default.
     *
     * The default value is in accord with
     * https://www.w3.org/TR/html5/embedded-content-0.html#the-video-element:
     *
     * In the absence of style rules to the contrary, video content should be
     * rendered inside the element's playback area such that the video content
     * is shown centered in the playback area at the largest possible size that
     * fits completely within it, with the video content's aspect ratio being
     * preserved. Thus, if the aspect ratio of the playback area does not match
     * the aspect ratio of the video, the video will be shown letterboxed or
     * pillarboxed. Areas of the element's playback area that do not contain the
     * video represent nothing.
     */
    private static final ScalingType DEFAULT_SCALING_TYPE = ScalingType.SCALE_ASPECT_FIT;

    private static final String TAG = WebRTCModule.TAG;

    /**
     * How long the picture frame has to hold still before picture-in-picture is told its shape:
     * setting the activity's params is a call to the system, too slow for every frame of a move.
     */
    private static final long PICTURE_FRAME_SETTLE_MS = 150;

    /**
     * The number of instances for {@link SurfaceViewRenderer}, used for logging.
     * When the renderer is initialized, it creates a new {@link javax.microedition.khronos.egl.EGLContext}
     * which can throw an exception, probably due to memory limitations. We log the number of instances that can
     * be created before the exception is thrown.
     */
    private static int surfaceViewRendererInstances;

    /**
     * The height of the last video frame rendered by
     * {@link #surfaceViewRenderer}.
     */
    private int frameHeight;

    /**
     * The rotation (degree) of the last video frame rendered by
     * {@link #surfaceViewRenderer}.
     */
    private int frameRotation;

    /**
     * The width of the last video frame rendered by
     * {@link #surfaceViewRenderer}.
     */
    private int frameWidth;

    /**
     * The {@code Object} which synchronizes the access to the layout-related
     * state of this instance such as {@link #frameHeight},
     * {@link #frameRotation}, {@link #frameWidth}, and {@link #scalingType}.
     */
    private final Object layoutSyncRoot = new Object();

    /**
     * The indicator which determines whether this {@code WebRTCView} is to
     * mirror the video represented by {@link #videoTrack} during its rendering.
     */
    private boolean mirror;

    /**
     * Indicates if the {@link SurfaceViewRenderer} is attached to the video
     * track.
     */
    private boolean rendererAttached;

    /**
     * The {@code RendererEvents} which listens to rendering events reported by
     * {@link #surfaceViewRenderer}.
     */
    private final RendererEvents rendererEvents = new RendererEvents() {
        @Override
        public void onFirstFrameRendered() {
            WebRTCView.this.onFirstFrameRendered();
        }

        @Override
        public void onFrameResolutionChanged(int videoWidth, int videoHeight, int rotation) {
            WebRTCView.this.onFrameResolutionChanged(videoWidth, videoHeight, rotation);
        }
    };

    /**
     * The {@code Runnable} representation of
     * {@link #requestSurfaceViewRendererLayout()}. Explicitly defined in order
     * to allow the use of the latter with {@link #post(Runnable)} without
     * initializing new instances on every (method) call.
     */
    private final Runnable requestSurfaceViewRendererLayoutRunnable = new Runnable() {
        @Override
        public void run() {
            requestSurfaceViewRendererLayout();
        }
    };

    /**
     * The scaling type this {@code WebRTCView} is to apply to the video
     * represented by {@link #videoTrack} during its rendering. An expression of
     * the CSS property {@code object-fit} in the terms of WebRTC.
     */
    private ScalingType scalingType;

    /**
     * The URL, if any, of the {@link MediaStream} (to be) rendered by this
     * {@code WebRTCView}. The value of {@link #videoTrack} is derived from it.
     */
    private String streamURL;

    /**
     * Whether the remote audio of the stream this view shows is silent: the {@code muted} prop.
     */
    private boolean muted;

    /**
     * The stream whose remote audio this view holds silent, if any.
     */
    private String audioHeldStreamURL;

    /**
     * The URL most recently passed to {@link #setStreamURL(String)}. The track
     * lookup is asynchronous, so a callback for an older URL must be ignored.
     */
    private String requestedStreamURL;

    /**
     * The sink currently added to {@link #videoTrack}. It forwards frames to
     * {@link #surfaceViewRenderer} only while it is open, and it is closed on
     * the UI thread as soon as the track is let go, so frames of a previous
     * track are never drawn even if the asynchronous removeSink runs late.
     */
    private TrackSink trackSink;

    private final class TrackSink implements VideoSink {
        final VideoTrack track;
        private boolean open = true;

        TrackSink(VideoTrack track) {
            this.track = track;
        }

        @Override
        public synchronized void onFrame(VideoFrame frame) {
            if (open) {
                surfaceViewRenderer.onFrame(frame);
            }
        }

        synchronized void close() {
            open = false;
        }
    }

    /**
     * The {@link View} which actually renders {@link #videoTrack} on behalf of
     * this instance. It is not added to the track directly: frames reach it
     * through the {@link TrackSink} in {@link #trackSink}.
     */
    private final SurfaceViewRenderer surfaceViewRenderer;

    /**
     * Holds {@link #surfaceViewRenderer}, and clips it to {@link #pictureFrame}.
     */
    private final PictureLayout pictureLayout;

    /**
     * The {@code pictureFrame} prop: the part of this view the picture is drawn in, in pixels, or
     * {@code null} for all of it.
     */
    @Nullable
    private RectF pictureFrame;

    /** The radius of the picture's corners, in pixels. Only with a {@link #pictureFrame}. */
    private float pictureCornerRadius;

    /** {@link #pictureFrame} as the clip has it: whole pixels. */
    private final Rect pictureClip = new Rect();

    private final Runnable pictureFrameSettled = new Runnable() {
        @Override
        public void run() {
            pictureInPicture.onVideoChanged();
        }
    };

    /**
     * The {@code VideoTrack}, if any, rendered by this {@code WebRTCView}.
     */
    private VideoTrack videoTrack;

    /**
     * Android picture-in-picture for this view, off until the {@code pictureInPictureEnabled}
     * prop turns it on.
     */
    private final PictureInPictureController pictureInPicture;

    /**
     * Picture-in-picture in a window of this view's own, off until the
     * {@code floatingPictureInPicture} prop turns it on.
     */
    private final FloatingPictureInPicture floatingPictureInPicture;

    public WebRTCView(Context context) {
        super(context);

        surfaceViewRenderer = new SurfaceViewRenderer(context);
        pictureLayout = new PictureLayout(context);
        pictureLayout.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(pictureClip, pictureCornerRadius);
            }
        });
        pictureLayout.addView(surfaceViewRenderer);
        addView(pictureLayout);
        pictureInPicture =
                new PictureInPictureController(this, surfaceViewRenderer, this::dispatchPictureInPictureChange);
        floatingPictureInPicture = new FloatingPictureInPicture(this, this::dispatchPictureInPictureChange);

        setMirror(false);
        setScalingType(DEFAULT_SCALING_TYPE);
    }

    /**
     * "Cleans" the {@code SurfaceViewRenderer} by setting the view part to
     * opaque black and the surface part to transparent.
     */
    private void cleanSurfaceViewRenderer() {
        surfaceViewRenderer.setBackgroundColor(Color.BLACK);
        surfaceViewRenderer.clearImage();
    }

    /**
     * Asynchronously retrieves the VideoTrack for the given streamURL.
     * This method avoids blocking the UI thread by performing the lookup
     * on the WebRTC executor thread and posting the result back to the UI thread.
     *
     * @param streamURL The stream URL to lookup
     * @param callback Callback invoked on UI thread with the VideoTrack (or null if not found)
     */
    private void getVideoTrackForStreamURL(String streamURL, java.util.function.Consumer<VideoTrack> callback) {
        if (streamURL == null) {
            callback.accept(null);
            return;
        }

        ReactContext reactContext = (ReactContext) getContext();
        WebRTCModule module = reactContext.getNativeModule(WebRTCModule.class);

        // Submit lookup to executor thread to avoid blocking UI thread
        ThreadUtils.runOnExecutor(() -> {
            try {
                MediaStream stream = module.getStreamForReactTag(streamURL);
                if (stream == null) {
                    Log.w(TAG, "Stream not found for URL: " + streamURL);
                    post(() -> callback.accept(null));
                    return;
                }

                VideoTrack videoTrack = null;
                List<VideoTrack> videoTracks = stream.videoTracks;
                if (!videoTracks.isEmpty()) {
                    videoTrack = videoTracks.get(0);
                }

                if (videoTrack == null) {
                    Log.w(TAG, "No video stream for react tag: " + streamURL);
                    post(() -> callback.accept(null));
                    return;
                }

                // Post result back to UI thread
                final VideoTrack result = videoTrack;
                post(() -> callback.accept(result));
            } catch (Throwable tr) {
                Log.e(TAG, "Error getting video track for stream URL: " + streamURL, tr);
                post(() -> callback.accept(null));
            }
        });
    }

    @Override
    protected void onAttachedToWindow() {
        try {
            // Generally, OpenGL is only necessary while this View is attached
            // to a window so there is no point in having the whole rendering
            // infrastructure hooked up while this View is not attached to a
            // window. Additionally, a memory leak was solved in a similar way
            // on iOS.
            if (surfaceViewRenderer.getParent() == null) {
                // Picture-in-picture had moved it into the window when this view detached.
                pictureLayout.addView(surfaceViewRenderer);
            }
            tryAddRendererToVideoTrack();
            pictureInPicture.onAttachedToWindow();
            floatingPictureInPicture.onAttachedToWindow();
        } finally {
            super.onAttachedToWindow();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        try {
            // Generally, OpenGL is only necessary while this View is attached
            // to a window so there is no point in having the whole rendering
            // infrastructure hooked up while this View is not attached to a
            // window. Additionally, a memory leak was solved in a similar way
            // on iOS.
            removeCallbacks(pictureFrameSettled);
            pictureInPicture.onDetachedFromWindow();
            removeRendererFromVideoTrack();
        } finally {
            super.onDetachedFromWindow();
        }
    }

    /**
     * Callback fired by {@link #surfaceViewRenderer} when the first frame is
     * rendered. Here we will set the background of the view part of the
     * SurfaceView to transparent, so the surface (where video is actually
     * rendered) shines through.
     */
    private void onFirstFrameRendered() {
        post(() -> {
            Log.d(TAG, "First frame rendered.");
            surfaceViewRenderer.setBackgroundColor(Color.TRANSPARENT);
        });
    }

    /**
     * Callback fired by {@link #surfaceViewRenderer} when the resolution or
     * rotation of the frame it renders has changed.
     *
     * @param videoWidth The new width of the rendered video frame.
     * @param videoHeight The new height of the rendered video frame.
     * @param rotation The new rotation of the rendered video frame.
     */
    private void onFrameResolutionChanged(int videoWidth, int videoHeight, int rotation) {
        boolean changed = false;

        synchronized (layoutSyncRoot) {
            if (this.frameHeight != videoHeight) {
                this.frameHeight = videoHeight;
                changed = true;
            }
            if (this.frameRotation != rotation) {
                this.frameRotation = rotation;
                changed = true;
            }
            if (this.frameWidth != videoWidth) {
                this.frameWidth = videoWidth;
                changed = true;
            }
        }
        if (changed) {
            // The onFrameResolutionChanged method call executes on the
            // surfaceViewRenderer's render Thread.
            post(requestSurfaceViewRendererLayoutRunnable);
            post(pictureInPicture::onVideoChanged);

            // Always sent: the new architecture passes no event props to tell whether JS listens.
            post(() -> dispatchDimensionsChange(videoWidth, videoHeight));
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        layoutPicture(r - l, b - t);
    }

    /**
     * Lays {@link #surfaceViewRenderer} out in this view, {@code width} by {@code height}, and
     * places it in {@link #pictureFrame}.
     */
    private void layoutPicture(int width, int height) {
        pictureLayout.layout(0, 0, width, height);
        if (!isRendererInline()) {
            // Picture-in-picture has it filling the window, which lays it out.
            return;
        }
        int l;
        int t;
        int r;
        int b;

        if (height == 0 || width == 0) {
            l = t = r = b = 0;
        } else {
            int frameHeight;
            int frameRotation;
            int frameWidth;
            ScalingType scalingType;

            synchronized (layoutSyncRoot) {
                frameHeight = this.frameHeight;
                frameRotation = this.frameRotation;
                frameWidth = this.frameWidth;
                scalingType = this.scalingType;
            }
            float frameAspectRatio = frameHeight == 0 || frameWidth == 0
                    ? 0
                    : (frameRotation % 180 == 0) ? frameWidth / (float) frameHeight : frameHeight / (float) frameWidth;

            switch (scalingType) {
                case SCALE_ASPECT_FILL:
                    if (pictureFrame != null && frameAspectRatio != 0) {
                        // The whole frame, covering this view and cut by it, rather than a
                        // surface of this view's shape that the renderer crops the frame to: a
                        // picture frame of another shape then shows its own cut of the frame,
                        // and the surface keeps its size whatever the frame does.
                        int coverWidth = Math.max(width, Math.round(height * frameAspectRatio));
                        int coverHeight = Math.max(height, Math.round(width / frameAspectRatio));
                        // As much over on one side as the other, to the pixel.
                        coverWidth += (coverWidth - width) % 2;
                        coverHeight += (coverHeight - height) % 2;

                        l = (width - coverWidth) / 2;
                        t = (height - coverHeight) / 2;
                        r = l + coverWidth;
                        b = t + coverHeight;
                    } else {
                        // Fill this ViewGroup with surfaceViewRenderer and the latter
                        // will take care of filling itself with the video similarly to
                        // the cover value the CSS property object-fit.
                        r = width;
                        l = 0;
                        b = height;
                        t = 0;
                    }
                    break;
                case SCALE_ASPECT_FIT:
                default:
                    // Lay surfaceViewRenderer out inside this ViewGroup in accord
                    // with the contain value of the CSS property object-fit.
                    // SurfaceViewRenderer will fill itself with the video similarly
                    // to the cover or contain value of the CSS property object-fit
                    // (which will not matter, eventually).
                    if (frameAspectRatio == 0) {
                        l = t = r = b = 0;
                    } else {
                        Point frameDisplaySize =
                                RendererCommon.getDisplaySize(scalingType, frameAspectRatio, width, height);

                        l = (width - frameDisplaySize.x) / 2;
                        t = (height - frameDisplaySize.y) / 2;
                        r = l + frameDisplaySize.x;
                        b = t + frameDisplaySize.y;
                    }
                    break;
            }
        }
        surfaceViewRenderer.layout(l, t, r, b);
        placePicture();
    }

    /**
     * Moves {@link #surfaceViewRenderer}, as laid out for the whole view, into
     * {@link #pictureFrame}, and clips it there.
     *
     * The move is a scale and a shift of the view, which the system applies to the surface as it
     * is: nothing is laid out again and the surface is not resized, so a frame that changes on
     * every frame of an animation costs no more than a transform does.
     */
    private void placePicture() {
        if (!isRendererInline()) {
            return;
        }
        RectF frame = pictureFrame;
        int width = surfaceViewRenderer.getWidth();
        int height = surfaceViewRenderer.getHeight();
        if (frame == null || width == 0 || height == 0) {
            resetRendererTransform();
            pictureLayout.setClipToOutline(false);
            pictureLayout.setClipBounds(null);
            return;
        }

        int left = Math.round(frame.left);
        int top = Math.round(frame.top);
        pictureClip.set(
                left, top, Math.max(left + 1, Math.round(frame.right)), Math.max(top + 1, Math.round(frame.bottom)));
        // The outline rounds the corners; the bounds keep the picture to its frame wherever a
        // round clip is not applied to the hole a surface shows through.
        pictureLayout.setClipBounds(pictureClip);
        pictureLayout.setClipToOutline(true);
        pictureLayout.invalidateOutline();

        if (pictureClip.left <= 0 && pictureClip.top <= 0 && pictureClip.right >= getWidth()
                && pictureClip.bottom >= getHeight()) {
            // The whole view: as laid out, pixel for pixel.
            resetRendererTransform();
            return;
        }

        boolean cover = getScalingType() == ScalingType.SCALE_ASPECT_FILL;
        // A pixel over on each side, so no rounding leaves a line of the window at an edge.
        float bleed = cover ? 2 : 0;
        float scaleX = (frame.width() + bleed) / width;
        float scaleY = (frame.height() + bleed) / height;
        float scale = cover ? Math.max(scaleX, scaleY) : Math.min(scaleX, scaleY);

        surfaceViewRenderer.setScaleX(scale);
        surfaceViewRenderer.setScaleY(scale);
        surfaceViewRenderer.setTranslationX(
                frame.centerX() - (surfaceViewRenderer.getLeft() + surfaceViewRenderer.getRight()) / 2f);
        surfaceViewRenderer.setTranslationY(
                frame.centerY() - (surfaceViewRenderer.getTop() + surfaceViewRenderer.getBottom()) / 2f);
    }

    private void resetRendererTransform() {
        surfaceViewRenderer.setScaleX(1);
        surfaceViewRenderer.setScaleY(1);
        surfaceViewRenderer.setTranslationX(0);
        surfaceViewRenderer.setTranslationY(0);
    }

    /**
     * Stops rendering {@link #videoTrack} and releases the associated acquired
     * resources (if rendering is in progress).
     */
    private void removeRendererFromVideoTrack() {
        if (rendererAttached) {
            // Capture the sink now: by the time the executor runs, the
            // videoTrack field may already be null or the next track.
            final TrackSink sink = trackSink;
            trackSink = null;
            if (sink != null) {
                sink.close();
                ThreadUtils.runOnExecutor(() -> {
                    try {
                        sink.track.removeSink(sink);
                    } catch (IllegalStateException e) {
                        // XXX If WebRTCModule#mediaStreamTrackRelease has already been
                        // invoked on the track this sink was added to, then the track is
                        // disposed and removeSink throws IllegalStateException. That is
                        // expected and there is nothing left to remove.
                    } catch (Throwable tr) {
                        Log.w(TAG, "Failed to remove renderer", tr);
                    }
                });
            }

            surfaceViewRenderer.release();
            surfaceViewRendererInstances--;
            rendererAttached = false;

            // Since this WebRTCView is no longer rendering anything, make sure
            // surfaceViewRenderer displays nothing as well.
            synchronized (layoutSyncRoot) {
                frameHeight = 0;
                frameRotation = 0;
                frameWidth = 0;
            }
            requestSurfaceViewRendererLayout();
        }
    }

    /**
     * Request that {@link #surfaceViewRenderer} be laid out (as soon as
     * possible) because layout-related state either of this instance or of
     * {@code surfaceViewRenderer} has changed.
     */
    @SuppressLint("WrongCall")
    private void requestSurfaceViewRendererLayout() {
        // Google/WebRTC just call requestLayout() on surfaceViewRenderer when
        // they change the value of its mirror or surfaceType property.
        surfaceViewRenderer.requestLayout();
        // The above is not enough though when the video frame's dimensions or
        // rotation change. The following will suffice.
        if (isRendererInline() && !ViewCompat.isInLayout(this)) {
            layoutPicture(getWidth(), getHeight());
        }
    }

    /**
     * Sets the indicator which determines whether this {@code WebRTCView} is to
     * mirror the video represented by {@link #videoTrack} during its rendering.
     *
     * @param mirror If this {@code WebRTCView} is to mirror the video
     * represented by {@code videoTrack} during its rendering, {@code true};
     * otherwise, {@code false}.
     */
    public void setMirror(boolean mirror) {
        if (this.mirror != mirror) {
            this.mirror = mirror;
            surfaceViewRenderer.setMirror(mirror);
            // SurfaceViewRenderer takes the value of its mirror property into
            // account upon its layout.
            requestSurfaceViewRendererLayout();
        }
    }

    /**
     * In the fashion of
     * https://www.w3.org/TR/html5/embedded-content-0.html#dom-video-videowidth
     * and https://www.w3.org/TR/html5/rendering.html#video-object-fit,
     * resembles the CSS style {@code object-fit}.
     *
     * @param objectFit For details, refer to the documentation of the
     * {@code objectFit} property of the JavaScript counterpart of
     * {@code WebRTCView} i.e. {@code RTCView}.
     */
    public void setObjectFit(String objectFit) {
        ScalingType scalingType =
                "cover".equals(objectFit) ? ScalingType.SCALE_ASPECT_FILL : ScalingType.SCALE_ASPECT_FIT;

        setScalingType(scalingType);
    }

    private void setScalingType(ScalingType scalingType) {
        synchronized (layoutSyncRoot) {
            if (this.scalingType == scalingType) {
                return;
            }
            this.scalingType = scalingType;
            surfaceViewRenderer.setScalingType(scalingType);
        }
        // Both this instance ant its SurfaceViewRenderer take the value of
        // their scalingType properties into account upon their layouts.
        requestSurfaceViewRendererLayout();
        pictureInPicture.onVideoChanged();
    }

    /**
     * Sets the {@code MediaStream} to be rendered by this {@code WebRTCView}.
     * The implementation renders the first {@link VideoTrack}, if any, of the
     * specified {@code mediaStream}.
     *
     * @param streamURL The URL of the {@code MediaStream} to be rendered by
     * this {@code WebRTCView} or {@code null}.
     */
    void setStreamURL(String streamURL) {
        Log.d(TAG,
                "Set stream URL " + streamURL + " requested: " + this.requestedStreamURL
                        + " applied: " + this.streamURL);
        // Compare with the last requested URL, not the applied one, which is
        // only updated once the asynchronous lookup below completes.
        if (Objects.equals(streamURL, this.requestedStreamURL)) {
            return;
        }
        this.requestedStreamURL = streamURL;

        // The value of this.streamURL is really changing. Look up the new
        // videoTrack asynchronously and, once the lookup completes, let go of
        // the old videoTrack (only if the track really changes) and render
        // the new one. removeRendererFromVideoTrack removes exactly the
        // TrackSink that was added to the old videoTrack and closes it right
        // away, so the old track's frames are not drawn after the switch even
        // if the asynchronous removeSink runs late.
        getVideoTrackForStreamURL(streamURL, videoTrack -> {
            Log.d(TAG, "Got video track for stream URL " + streamURL + " -> " + videoTrack);
            if (!Objects.equals(streamURL, this.requestedStreamURL)) {
                // A newer setStreamURL call superseded this one.
                Log.d(TAG, "Ignoring stale track lookup for " + streamURL + ", requested: " + requestedStreamURL);
                return;
            }
            if (this.videoTrack != videoTrack) {
                setVideoTrack(null);
            }

            this.streamURL = streamURL;
            // The hold follows whichever stream the view shows.
            updateAudioHold();

            // After realizing/applying the change in the value of
            // this.streamURL, reflect it on the value of videoTrack.
            setVideoTrack(videoTrack);
        });
    }

    /**
     * Sets whether the remote audio of the stream this view shows is silent.
     */
    void setMuted(boolean muted) {
        this.muted = muted;
        updateAudioHold();
    }

    /**
     * Lets go of this view's hold on its stream's audio, as the view goes away.
     */
    void releaseAudioHold() {
        muted = false;
        updateAudioHold();
    }

    /**
     * Holds the remote audio of the stream this view shows while the view is muted, and lets it
     * play again after.
     */
    private void updateAudioHold() {
        String held = muted ? streamURL : null;
        if (Objects.equals(held, audioHeldStreamURL)) {
            return;
        }

        WebRTCModule module = ((ReactContext) getContext()).getNativeModule(WebRTCModule.class);
        String released = audioHeldStreamURL;
        audioHeldStreamURL = module != null ? held : null;
        if (module == null) {
            return;
        }
        if (released != null) {
            module.setRemoteAudioOfStreamHeld(released, false);
        }
        if (held != null) {
            module.setRemoteAudioOfStreamHeld(held, true);
        }
    }

    /**
     * Sets the {@code VideoTrack} to be rendered by this {@code WebRTCView}.
     *
     * @param videoTrack The {@code VideoTrack} to be rendered by this
     * {@code WebRTCView} or {@code null}.
     */
    private void setVideoTrack(VideoTrack videoTrack) {
        VideoTrack oldVideoTrack = this.videoTrack;

        if (oldVideoTrack != videoTrack) {
            if (oldVideoTrack != null) {
                if (videoTrack == null) {
                    // If we are not going to render any stream, clean the
                    // surface.
                    cleanSurfaceViewRenderer();
                }
                removeRendererFromVideoTrack();
            }

            this.videoTrack = videoTrack;

            if (videoTrack != null) {
                tryAddRendererToVideoTrack();
                if (oldVideoTrack == null) {
                    // If there was no old track, clean the surface so we start
                    // with black.
                    cleanSurfaceViewRenderer();
                }
            }
            pictureInPicture.onVideoChanged();
            floatingPictureInPicture.onVideoTrackChanged();
        }
    }

    /**
     * Sets the z-order of this {@link WebRTCView} in the stacking space of all
     * {@code WebRTCView}s. For more details, refer to the documentation of the
     * {@code zOrder} property of the JavaScript counterpart of
     * {@code WebRTCView} i.e. {@code RTCView}.
     *
     * @param zOrder The z-order to set on this {@code WebRTCView}.
     */
    public void setZOrder(int zOrder) {
        switch (zOrder) {
            case 0:
                surfaceViewRenderer.setZOrderMediaOverlay(false);
                break;
            case 1:
                surfaceViewRenderer.setZOrderMediaOverlay(true);
                break;
            case 2:
                surfaceViewRenderer.setZOrderOnTop(true);
                break;
        }
    }

    /**
     * Starts rendering {@link #videoTrack} if rendering is not in progress and
     * all preconditions for the start of rendering are met.
     */
    private void tryAddRendererToVideoTrack() {
        if (!rendererAttached && videoTrack != null && ViewCompat.isAttachedToWindow(this)) {
            EglBase.Context sharedContext = EglUtils.getRootEglBaseContext();

            if (sharedContext == null) {
                // If SurfaceViewRenderer#init() is invoked, it will throw a
                // RuntimeException which will very likely kill the application.
                Log.e(TAG, "Failed to render a VideoTrack!");
                return;
            }

            try {
                surfaceViewRenderer.init(sharedContext, rendererEvents);
                surfaceViewRendererInstances++;
            } catch (Exception e) {
                Logging.e(
                        TAG, "Failed to initialize surfaceViewRenderer on instance " + surfaceViewRendererInstances, e);
                return;
            }

            // Add a sink for exactly this track; the videoTrack field may
            // already hold another track when the executor runs.
            final TrackSink sink = new TrackSink(videoTrack);
            trackSink = sink;
            ThreadUtils.runOnExecutor(() -> {
                try {
                    sink.track.addSink(sink);
                } catch (IllegalStateException e) {
                    // XXX If WebRTCModule#mediaStreamTrackRelease has already been
                    // invoked on the track this sink is for, then the track is
                    // disposed and addSink throws IllegalStateException. That is
                    // expected: the track is gone, so there is nothing to render.
                } catch (Throwable tr) {
                    Log.w(TAG, "Failed to add renderer", tr);
                }
            });

            rendererAttached = true;
        }
    }

    @Nullable
    Activity getCurrentActivity() {
        ReactContext reactContext = (ReactContext) getContext();
        return reactContext.getCurrentActivity();
    }

    ScalingType getScalingType() {
        synchronized (layoutSyncRoot) {
            return scalingType;
        }
    }

    /**
     * The shape of the video as displayed, rotation applied, or {@code null} before the first
     * frame.
     */
    @Nullable
    Rational getVideoAspectRatio() {
        synchronized (layoutSyncRoot) {
            if (frameWidth == 0 || frameHeight == 0) {
                return null;
            }
            return frameRotation % 180 == 0 ? new Rational(frameWidth, frameHeight)
                                            : new Rational(frameHeight, frameWidth);
        }
    }

    boolean hasVideoTrack() {
        return videoTrack != null;
    }

    @Nullable
    VideoTrack getVideoTrack() {
        return videoTrack;
    }

    boolean isMirror() {
        return mirror;
    }

    /** The params a window of this view's own opens with: its PiP's shape and starting point. */
    @RequiresApi(Build.VERSION_CODES.O)
    PictureInPictureParams pictureInPictureWindowParams() {
        return pictureInPicture.windowParams();
    }

    /** Whether {@link #surfaceViewRenderer} is in this view, not in the window for picture-in-picture. */
    boolean isRendererInline() {
        return surfaceViewRenderer.getParent() == pictureLayout;
    }

    /**
     * Takes {@link #surfaceViewRenderer} out of this view, for picture-in-picture to put in the
     * window, as it is laid out there: unmoved.
     */
    void detachRenderer() {
        if (isRendererInline()) {
            pictureLayout.removeView(surfaceViewRenderer);
            resetRendererTransform();
        }
    }

    /**
     * Puts {@link #surfaceViewRenderer} back in this view after picture-in-picture moved it into
     * the window.
     */
    void reattachRenderer() {
        ViewParent parent = surfaceViewRenderer.getParent();
        if (parent == pictureLayout) {
            return;
        }
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).removeView(surfaceViewRenderer);
        }
        pictureLayout.addView(surfaceViewRenderer);
        requestSurfaceViewRendererLayout();
    }

    /**
     * Sets the part of this view the picture is drawn in, as {@code {x, y, width, height,
     * cornerRadius}} in density-independent pixels. {@code null}, or a frame with no size, draws
     * it in the whole view.
     */
    void setPictureFrame(@Nullable ReadableMap value) {
        RectF frame = null;
        float cornerRadius = 0;
        if (value != null) {
            float width = PixelUtil.toPixelFromDIP(number(value, "width"));
            float height = PixelUtil.toPixelFromDIP(number(value, "height"));
            if (width > 0 && height > 0) {
                float x = PixelUtil.toPixelFromDIP(number(value, "x"));
                float y = PixelUtil.toPixelFromDIP(number(value, "y"));
                frame = new RectF(x, y, x + width, y + height);
                float radius = PixelUtil.toPixelFromDIP(number(value, "cornerRadius"));
                cornerRadius = Math.min(Math.max(0, radius), Math.min(width, height) / 2);
            }
        }
        if (Objects.equals(frame, pictureFrame) && cornerRadius == pictureCornerRadius) {
            return;
        }

        // With a frame the renderer is laid out for cover another way: see layoutPicture.
        boolean relayout = (frame == null) != (pictureFrame == null);
        pictureFrame = frame;
        pictureCornerRadius = cornerRadius;
        if (relayout) {
            requestSurfaceViewRendererLayout();
        } else {
            placePicture();
        }

        // Picture-in-picture takes the picture's shape, once it holds still.
        removeCallbacks(pictureFrameSettled);
        postDelayed(pictureFrameSettled, PICTURE_FRAME_SETTLE_MS);
    }

    private static double number(ReadableMap map, String key) {
        return map.hasKey(key) && !map.isNull(key) ? map.getDouble(key) : 0;
    }

    /**
     * The shape of the picture as drawn: the picture frame's, or this view's without one.
     * {@code null} before the view has a size.
     */
    @Nullable
    Rational getPictureAspectRatio() {
        RectF frame = pictureFrame;
        int width = frame != null ? Math.round(frame.width()) : getWidth();
        int height = frame != null ? Math.round(frame.height()) : getHeight();
        return width > 0 && height > 0 ? new Rational(width, height) : null;
    }

    /**
     * Where the picture shows in the window: the picture frame, or this view without one, cut to
     * what is on screen. As {@link View#getGlobalVisibleRect(Rect)}.
     */
    boolean getPictureVisibleRect(Rect rect) {
        RectF frame = pictureFrame;
        if (frame == null) {
            return getGlobalVisibleRect(rect);
        }
        if (getWidth() == 0 || getHeight() == 0) {
            return false;
        }
        frame.round(rect);
        if (!rect.intersect(0, 0, getWidth(), getHeight())) {
            return false;
        }
        ViewParent parent = getParent();
        return parent == null || parent.getChildVisibleRect(this, rect, null);
    }

    /**
     * Sets whether this view handles picture-in-picture. Only one view should: the most recently
     * enabled one does.
     */
    void setPictureInPictureEnabled(boolean enabled) {
        pictureInPicture.setEnabled(enabled);
    }

    /** Sets whether leaving the app enters picture-in-picture by itself. */
    void setAutoStartPictureInPicture(boolean autoStart) {
        pictureInPicture.setAutoStart(autoStart);
    }

    /**
     * Sets the shape of the picture-in-picture window. {@code null} derives it from the view and
     * its {@code objectFit}.
     */
    void setPictureInPicturePreferredSize(@Nullable ReadableMap size) {
        Rational aspectRatio = null;
        if (size != null && size.hasKey("width") && size.hasKey("height") && !size.isNull("width")
                && !size.isNull("height")) {
            double width = size.getDouble("width");
            double height = size.getDouble("height");
            if (width > 0 && height > 0) {
                aspectRatio = new Rational((int) Math.round(width * 1000), (int) Math.round(height * 1000));
            }
        }
        pictureInPicture.setPreferredAspectRatio(aspectRatio);
    }

    void enterPictureInPicture() {
        pictureInPicture.enterPictureInPicture();
    }

    /** Sets whether the video shows in a picture-in-picture window of its own. */
    void setFloatingPictureInPicture(boolean floating) {
        floatingPictureInPicture.setRequested(floating);
    }

    /** The view is gone: a window of its own closes with it. */
    void releaseFloatingPictureInPicture() {
        floatingPictureInPicture.release();
    }

    private void dispatchDimensionsChange(int width, int height) {
        ReactContext reactContext = (ReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(reactContext, getId());
        if (dispatcher == null) {
            return;
        }
        dispatcher.dispatchEvent(new DimensionsChangeEvent(UIManagerHelper.getSurfaceId(this), getId(), width, height));
    }

    private void dispatchPictureInPictureChange(boolean isInPictureInPicture, boolean dismissed) {
        ReactContext reactContext = (ReactContext) getContext();
        EventDispatcher dispatcher = UIManagerHelper.getEventDispatcherForReactTag(reactContext, getId());
        if (dispatcher == null) {
            return;
        }
        dispatcher.dispatchEvent(new PictureInPictureChangeEvent(
                UIManagerHelper.getSurfaceId(this), getId(), isInPictureInPicture, dismissed));
    }

    /**
     * Holds the renderer and nothing else. {@link WebRTCView} lays the renderer out itself, and sets
     * this view's outline to the picture frame, which the renderer is then clipped to: a surface
     * under the window shows through the hole its view leaves there, so clipping the view clips
     * the video, round corners included.
     */
    private static final class PictureLayout extends ViewGroup {
        PictureLayout(Context context) {
            super(context);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {}
    }
}
