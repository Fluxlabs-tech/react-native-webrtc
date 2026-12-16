import React from 'react';
import { NativeSyntheticEvent, ViewProps } from 'react-native';

import NativeRTCVideoView, { Commands } from './RTCVideoViewNativeComponent';

/**
 * Native prop validation was removed from RN in:
 * https://github.com/facebook/react-native/commit/8dc3ba0444c94d9bbb66295b5af885bff9b9cd34
 *
 * So we list them here for documentation purposes.
 */
interface RTCVideoViewBaseProps extends ViewProps {
  /**
   * Indicates whether the video specified by {@link #streamURL} should be
   * mirrored during rendering. Commonly, applications choose to mirror the
   * user-facing camera.
   *
   * mirror: boolean
   */
  mirror?: boolean;

  /**
   * In the fashion of
   * https://www.w3.org/TR/html5/embedded-content-0.html#dom-video-videowidth
   * and https://www.w3.org/TR/html5/rendering.html#video-object-fit,
   * resembles the CSS style object-fit.
   *
   * objectFit: 'contain' | 'cover'
   *
   * Defaults to 'cover'.
   */
  objectFit?: 'contain' | 'cover';

  /**
   * URL / id of the stream that should be rendered.
   *
   * streamURL: string
   */
  streamURL?: string;
  /**
   * Similarly to the CSS property z-index, specifies the z-order of this
   * RTCView in the stacking space of all RTCViews. When RTCViews overlap,
   * zOrder determines which one covers the other. An RTCView with a larger
   * zOrder generally covers an RTCView with a lower one.
   *
   * Non-overlapping RTCViews may safely share a z-order (because one does not
   * have to cover the other).
   *
   * The support for zOrder is platform-dependent and/or
   * implementation-specific. Thus, specifying a value for zOrder is to be
   * thought of as giving a hint rather than as imposing a requirement. For
   * example, video renderers such as RTCView are commonly implemented using
   * OpenGL and OpenGL views may have different numbers of layers in their
   * stacking space. Android has three: a layer bellow the window (aka
   * default), a layer bellow the window again but above the previous layer
   * (aka media overlay), and above the window. Consequently, it is advisable
   * to limit the number of utilized layers in the stacking space to the
   * minimum sufficient for the desired display. For example, a video call
   * application usually needs a maximum of two zOrder values: 0 for the
   * remote video(s) which appear in the background, and 1 for the local
   * video(s) which appear above the remote video(s).
   *
   * zOrder: number
   */
  zOrder?: number;
  /**
   * Silences the remote audio of the stream this view shows, as a video element's `muted` does.
   * Remote audio plays whether or not a view shows its stream, so this is how a player mutes it.
   *
   * The audio plays again when `muted` turns false, when the view shows another stream, and when
   * the view goes away. Audio tracks that join the stream meanwhile are silent too, and a track
   * whose `enabled` is set meanwhile takes that state when the audio plays again. With more than
   * one view on a stream, it stays silent while any of them is muted.
   *
   * Defaults to false.
   */
  muted?: boolean;
  /**
   * Indicates whether this view can manage Picture in Picture.
   * Only one view should be allowed to manage Picture in Picture
   * Defaults to false.
   */
  pictureInPictureEnabled?: boolean;
  /**
   * Indicates whether Picture in Picture starts automatically
   * when the controller embeds its content inline and the app
   * transitions to the background.
   *
   * Defaults to true.
   *
   * iOS: AVPictureInPictureController.canStartPictureInPictureAutomaticallyFromInline
   */
  autoStartPictureInPicture?: boolean;
  /**
   * The preferred size of the PIP window: its shape, which the system scales.
   *
   * Android, and iOS's 'videoCall' window; the iOS player's window takes this view's shape.
   * Defaults on Android to the video's shape with objectFit 'contain' and this view's with
   * 'cover', and to the screen's for the 'videoCall' window.
   */
  pictureInPicturePreferredSize?: {
    width: number;
    height: number;
  };
  /**
   * iOS: the system window Picture in Picture shows the video in.
   *
   * - 'playback': the system player's, as for live video: a LIVE badge and the live bar, stop
   *   and play, and the buttons to close it and to return to the app, in the system's own look
   *   (Liquid Glass from iOS 26). Its skip buttons are greyed out. It takes this view's shape,
   *   and shows the video upright and mirrored as this view does.
   * - 'videoCall': the video call's, which has no controls. It takes the shape of
   *   pictureInPicturePreferredSize, and shows this view's children until the video has a
   *   frame. Apple meant it for a call that is going on.
   *
   * Defaults to 'playback'.
   */
  pictureInPictureKind?: 'playback' | 'videoCall';
  /**
   * Indicates whether Picture in Picture should stop automatically
   * when the app returns to the foreground.
   *
   * Defaults to true.
   */
  autoStopPictureInPicture?: boolean;
  /**
   * Puts the video in Picture in Picture over another app the app opens itself, like a UPI app for
   * a payment, which the system's own Picture in Picture misses. It closes when this turns false
   * and when the viewer comes back to the app. onPictureInPictureChange reports it as usual.
   *
   * Android: the window opens when this turns true with the app in front and the view showing a
   * video, once each time it turns true. The video shows in a window of its own, with the app still
   * full screen behind it. An activity the app opens next in its own task, like a UPI app started
   * for a result, opens under the window, where the app's own Picture in Picture would take it
   * inside the window or end. The system starts that one only when the app leaves for another task.
   * Needs Android 8.
   *
   * iOS: the window starts as the app leaves, as it does by itself for a view on screen, but also
   * for a view a screen of the app's own covers. Needs pictureInPictureEnabled.
   *
   * Defaults to false.
   */
  floatingPictureInPicture?: boolean;
  /**
   * The part of the view the picture is drawn in, for a mini player or a picture-in-picture inside
   * the app: `x`, `y`, `width` and `height` in the view's own coordinates, and `cornerRadius` for
   * the picture's corners. The rest of the view is clear: it shows what is under it, and touches
   * there go to what is under it.
   *
   * The view draws the small picture itself. objectFit fits the video to the frame: with 'cover'
   * the frame shows its own cut of the video, not a cut of the picture the whole view shows. The
   * corners are round on the video, on both platforms.
   *
   * The view moves the picture too. With `duration` (milliseconds), a new frame is reached from
   * wherever the picture is in that time, natively: the app gives the frame once, not every frame.
   * `easing` is 'ease-in-out' (the default), 'ease-in-out-cubic' or 'linear'. A frame the size of
   * the view is the way back to full size. Without `duration` the frame applies at once, so an app
   * can still drive it itself, for a picture that follows a finger: with Reanimated, through
   * `useAnimatedProps`. Nothing is laid out again when the frame changes, and on Android the
   * video's surface keeps its size.
   *
   * The view's children are the small picture's: its buttons. Lay them out where the picture
   * rests, in the view's coordinates (a box at the frame's x and y, of its size). The view carries
   * them along while the picture moves or is dragged, so that at rest they are where React laid
   * them out and what React measures of them is right: a Pressable laid out anywhere else loses
   * its press as soon as the finger moves. They fade in as the picture arrives from full size and
   * out as it leaves, and are not drawn while the picture is whole. A capture of the view
   * (react-native-view-shot) shows the picture without them. Without a frame, Android draws them
   * as it always did and iOS does not draw them. iOS: with pictureInPictureKind 'videoCall' they
   * are its window's fallback.
   *
   * It works under a transform too: the frame is then the part of the unscaled view to show.
   *
   * Android: needs zOrder 0, the default.
   *
   * Picture in Picture is the whole view's, whatever the frame: its window takes this view's
   * shape and the cut of the video the whole view shows. iOS opens it out of the small picture.
   *
   * Unset, or with no width or height, the picture fills the view.
   */
  pictureFrame?: {
    x: number;
    y: number;
    width: number;
    height: number;
    cornerRadius?: number;
    duration?: number;
    easing?: 'ease-in-out' | 'ease-in-out-cubic' | 'linear';
  };
  /**
   * Lets the viewer drag the picture while pictureFrame has it small. `x`, `y`, `width` and
   * `height` are the area it may rest in, in the view's coordinates. Let go, it settles there
   * with a spring: with `snap` 'sides' (the default) against the nearer side, at the height it
   * was let go; with 'corners' in the nearer corner; with 'none' where it was let go.
   *
   * The drag is the view's own, on the UI thread: a press that turns into a drag is cancelled for
   * the children under it. The picture stays where it settled until pictureFrame changes;
   * onPictureDragEnd says where. Give that back as pictureFrame, and lay the children out there:
   * until then React has them where the picture was.
   */
  pictureDrag?: {
    x: number;
    y: number;
    width: number;
    height: number;
    snap?: 'sides' | 'corners' | 'none';
  };
}

interface NativeVideoViewProps extends RTCVideoViewBaseProps {
  onPictureInPictureChange?: (
    event: NativeSyntheticEvent<{ isInPictureInPicture: boolean; dismissed?: boolean }>
  ) => void;

  onPictureInPicturePlayingChange?: (event: NativeSyntheticEvent<{ playing: boolean }>) => void;

  onPictureDragEnd?: (
    event: NativeSyntheticEvent<{ x: number; y: number; width: number; height: number }>
  ) => void;

  /**
  * Callback function that is called when the dimensions of the video change.
  *
  * @param {Object} event - The event object containing the new dimensions.
  * @param {Object} event.nativeEvent - The native event data.
  * @param {number} event.nativeEvent.width - The width of the video.
  * @param {number} event.nativeEvent.height - The height of the video.
  */
  onDimensionsChange?: (
    event: NativeSyntheticEvent<{ width: number; height: number }>
  ) => void;
}

interface RTCVideoViewProps extends RTCVideoViewBaseProps {
  /**
  * Called when entering or exiting Picture-in-Picture mode.
  *
  * @param {boolean} isInPictureInPicture - Whether the app is now in Picture-in-Picture.
  * @param {Object} details
  * @param {boolean} details.dismissed - Picture-in-Picture ended because the user closed the
  * window, not because they returned to the app. The app is still in the background, so this
  * is the moment to stop playback; the iOS player's window has paused it. Always false on
  * entering.
  */
  onPictureInPictureChange?: (
    isInPictureInPicture: boolean,
    details: { dismissed: boolean }
  ) => void;
  /**
  * iOS, the player's window: the video stopped or played there. The viewer pressed the
  * window's stop or play button; closing the window stops it too, and returning to the app
  * plays it.
  *
  * While stopped the window holds the last frame and the stream's remote audio is silent;
  * playing again goes back to live. The stream still arrives meanwhile: to save data over a
  * long stop, end the session, and start it again when this reports playing.
  *
  * @param {boolean} playing - Whether the video plays.
  */
  onPictureInPicturePlayingChange?: (playing: boolean) => void;
  /**
  * The picture came to rest after the viewer dragged it (see pictureDrag).
  *
  * @param {Object} frame - Where it rests, in the view's coordinates. Give it back as
  * pictureFrame, and lay the children out there: the place is then kept when the view is mounted
  * again, and presses on the children are measured where they are.
  */
  onPictureDragEnd?: (frame: { x: number; y: number; width: number; height: number }) => void;
  /**
  * Callback function that is called when the dimensions of the video change.
  *
  * @param {Object} dimensions - The event object containing the new dimensions.
  * @param {number} dimensions.width - The width of the video.
  * @param {number} dimensions.height - The height of the video.
  */
  onDimensionsChange?: (dimensions:{ width: number; height: number }) => void;
}

type RefType = React.ComponentRef<typeof NativeRTCVideoView>;

class RTCView extends React.PureComponent<RTCVideoViewProps> {
    // Inferred: createRef's type differs between the React 17 and React 19 typings.
    private readonly ref = React.createRef<RefType>();

    constructor(props: RTCVideoViewProps) {
        super(props);
        this.onPictureInPictureChange = this.onPictureInPictureChange.bind(this);
        this.onPictureInPicturePlayingChange = this.onPictureInPicturePlayingChange.bind(this);
        this.onPictureDragEnd = this.onPictureDragEnd.bind(this);
        this.onDimensionsChange = this.onDimensionsChange.bind(this);
    }

    /**
   * Programmatically start Picture In Picture
   */
    public startPictureInPicture() {
        try {
            Commands.startPictureInPicture(this.view);
        } catch (error) {
            console.warn(error);
        }
    }
    /**
   * Programmatically stop Picture In Picture
   * @ios
   */
    public stopPictureInPicture() {
        try {
            Commands.stopPictureInPicture(this.view);
        } catch (error) {
            console.warn(error);
        }
    }

    private get view(): RefType {
        const view = this.ref.current;

        if (!view) {
            throw new Error('RTCView not found in React tree.');
        }

        return view;
    }

    private onPictureInPictureChange(
        event: NativeSyntheticEvent<{ isInPictureInPicture: boolean; dismissed?: boolean }>
    ) {
        this.props.onPictureInPictureChange?.(
            event.nativeEvent.isInPictureInPicture,
            { dismissed: event.nativeEvent.dismissed ?? false }
        );
    }

    private onPictureInPicturePlayingChange(event: NativeSyntheticEvent<{ playing: boolean }>) {
        this.props.onPictureInPicturePlayingChange?.(event.nativeEvent.playing);
    }

    private onPictureDragEnd(
        event: NativeSyntheticEvent<{ x: number; y: number; width: number; height: number }>
    ) {
        const { x, y, width, height } = event.nativeEvent;

        this.props.onPictureDragEnd?.({ x, y, width, height });
    }

    private onDimensionsChange(
        event: NativeSyntheticEvent<{ width: number; height: number }>
    ) {
        this.props.onDimensionsChange?.(
            event.nativeEvent
        );
    }

    render(): React.ReactNode {
        const { ...props } = this.props;

        return (
            <NativeRTCVideoView
                {...props}
                ref={this.ref}
                onPictureInPictureChange={this.onPictureInPictureChange}
                onPictureInPicturePlayingChange={this.onPictureInPicturePlayingChange}
                onPictureDragEnd={this.onPictureDragEnd}
                onDimensionsChange={this.onDimensionsChange}
            />
        );
    }
}

export { RTCVideoViewProps, NativeRTCVideoView , NativeVideoViewProps };

export default RTCView;
