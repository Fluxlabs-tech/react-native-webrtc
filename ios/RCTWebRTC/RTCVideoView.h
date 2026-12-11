#import <UIKit/UIKit.h>

#import <WebRTC/RTCVideoRenderer.h>
#import <WebRTC/RTCVideoTrack.h>
#if TARGET_OS_OSX
#import <WebRTC/RTCMTLNSVideoView.h>
#else
#import <WebRTC/RTCMTLVideoView.h>
#endif

#import "PIPController.h"
#import "RTCVideoViewObjectFit.h"

@class WebRTCModule;

/**
 * An event for JS: RTCVideoViewComponentView emits it through the view's event emitter.
 */
typedef void (^RTCVideoViewEventBlock)(NSDictionary *body);

/**
 * Implements an equivalent of {@code HTMLVideoElement} i.e. Web's video
 * element.
 */
@interface RTCVideoView : UIView<PIPControllerDelegate, RTCVideoViewDelegate>

/**
 * The indicator which determines whether this {@code RTCVideoView} is to mirror
 * the video specified by {@link #videoTrack} during its rendering. Typically,
 * applications choose to mirror the front/user-facing camera.
 */
@property(nonatomic) BOOL mirror;

@property(nonatomic) BOOL pictureInPictureEnabled;

@property(nonatomic) BOOL autoStartPictureInPicture;

@property(nonatomic) BOOL autoStopPictureInPicture;

@property(nonatomic, assign) CGSize pictureInPicturePreferredSize;

/**
 * Has picture-in-picture start as the app leaves for another app it opens itself, even with this
 * view off screen. Needs pictureInPictureEnabled. See PIPController's startFloating.
 */
@property(nonatomic) BOOL floatingPictureInPicture;

/** The system window picture-in-picture uses: the player's, by default, or the video call's. */
@property(nonatomic, assign) PIPControllerKind pictureInPictureKind;

@property(nonatomic, copy) RTCVideoViewEventBlock onPictureInPictureChange;

@property(nonatomic, copy) RTCVideoViewEventBlock onPictureInPicturePlayingChange;

/**
 * In the fashion of
 * https://www.w3.org/TR/html5/embedded-content-0.html#dom-video-videowidth
 * and https://www.w3.org/TR/html5/rendering.html#video-object-fit, resembles
 * the CSS style {@code object-fit}.
 */
@property(nonatomic) RTCVideoViewObjectFit objectFit;

@property(nonatomic, strong) API_AVAILABLE(ios(15.0)) PIPController *pipController;

/**
 * Silences the remote audio of the stream this view shows, until it is NO again, the view shows
 * another stream, or the view goes away.
 */
@property(nonatomic) BOOL muted;

/**
 * The area the viewer may drag the picture in while a picture frame has it small, in the view's
 * coordinates. CGRectNull, the default, is a picture that stays put.
 */
@property(nonatomic, assign) CGRect pictureDragBounds;

/** Where a dragged picture settles: "sides" (the default), "corners" or "none". */
@property(nonatomic, copy) NSString *pictureDragSnap;

/** The picture came to rest after the viewer dragged it: x, y, width and height. */
@property(nonatomic, copy) RTCVideoViewEventBlock onPictureDragEnd;

/** Whether the picture is drawn in part of this view: then only the picture takes touches. */
@property(nonatomic, readonly) BOOL pictureSmall;

/** Whether a point of this view is on the picture, while the picture is small. */
- (BOOL)isPointOnPicture:(CGPoint)point;

/** Hands the views added by insertPictureOverlayView to picture-in-picture as its fallback views. */
- (void)movePictureOverlayViewsToFallback;

/**
 * The {@link RRTCVideoRenderer} which implements the actual rendering.
 */
#if TARGET_OS_OSX
@property(nonatomic, readonly) RTCMTLNSVideoView *videoView;
#else
@property(nonatomic, readonly) RTCMTLVideoView *videoView;
#endif

/**
 * The {@link RTCVideoTrack}, if any, which this instance renders.
 */
@property(nonatomic, strong) RTCVideoTrack *videoTrack;

/**
 * Reference to the main WebRTC RN module.
 */
@property(nonatomic, weak) WebRTCModule *module;

@property(nonatomic, copy) RTCVideoViewEventBlock onDimensionsChange;

/**
 * Renders the first video track of the stream with the given react tag, or nothing if nil.
 */
- (void)setStreamURL:(NSString *)streamURL;

/**
 * Adds a view for picture-in-picture to show until the video has a frame.
 */
- (void)insertFallbackView:(UIView *)view;

/**
 * Sets the part of this view the picture rests in, in the view's coordinates, for a mini player or
 * a picture-in-picture inside the app. CGRectNull is the whole view, with no frame. With a
 * duration the picture moves there from where it is; without one it is there at once. `easing` is
 * "ease-in-out" (also for nil), "ease-in-out-cubic" or "linear".
 */
- (void)setPictureFrame:(CGRect)frame
           cornerRadius:(CGFloat)cornerRadius
               duration:(NSTimeInterval)duration
                 easing:(NSString *)easing;

/** Adds a view over the picture, which moves with it. */
- (void)insertPictureOverlayView:(UIView *)view atIndex:(NSInteger)index;

- (void)startPIPWithParams:(BOOL)shouldApplyParams API_AVAILABLE(ios(15.0));
- (void)stopPIP API_AVAILABLE(ios(15.0));

@end
