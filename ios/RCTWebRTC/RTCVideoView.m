#import <AVFoundation/AVFoundation.h>
#import <objc/runtime.h>

#import <React/RCTLog.h>

#import <WebRTC/RTCMediaStream.h>
#if TARGET_OS_OSX
#import <WebRTC/RTCMTLNSVideoView.h>
#else
#import <WebRTC/RTCMTLVideoView.h>
#endif
#import <WebRTC/RTCCVPixelBuffer.h>
#import <WebRTC/RTCVideoFrame.h>
#import <WebRTC/RTCVideoTrack.h>

#import "PIPController.h"
#import "RTCVideoView.h"
#import "WebRTCModule+RTCMediaStream.h"
#import "WebRTCModule.h"

/**
 * Holds the video, and under it the layer picture-in-picture plays from, in the part of the view the
 * picture is drawn in, and clips them to it.
 */
@interface RTCVideoPictureView : UIView
@property(nonatomic, copy) void (^onMoveToWindow)(void);
@end

@implementation RTCVideoPictureView

- (void)didMoveToWindow {
    [super didMoveToWindow];
    if (self.onMoveToWindow) {
        self.onMoveToWindow();
    }
}

@end

/** The children fade in over this last part of the way in from full size, and out over the first. */
static const CGFloat kPictureOverlayFade = 0.3;

@interface RTCVideoView ()<UIGestureRecognizerDelegate>
@end

@implementation RTCVideoView {
    RTCVideoPictureView *_pictureView;
    /** Holds the views drawn over the picture, and carries them along with it. */
    UIView *_overlayView;
    /** A picture frame is set: the picture is drawn in _pictureNow, not in the whole view. */
    BOOL _framed;
    /** Where the picture rests: the frame last set. */
    CGRect _pictureFrame;
    CGFloat _pictureCornerRadius;
    /** Where the picture is drawn, or is on its way to. */
    CGRect _pictureNow;
    CGFloat _pictureRadiusNow;
    /**
     * Where React has laid out the views over the picture: the last frame smaller than this view.
     * CGRectNull until there is one.
     */
    CGRect _overlayFrame;
    /** The picture on its way to a new frame, or settling after a drag. */
    UIViewPropertyAnimator *_pictureAnimator;
    UIViewPropertyAnimator *_overlayAnimator;
    BOOL _settling;
    /** The viewer has hold of the picture. */
    BOOL _dragging;
    CGPoint _dragFrom;
#if !TARGET_OS_OSX
    UIPanGestureRecognizer *_picturePan;
#endif
    NSString *_streamURL;
    /** The picture-in-picture window has the video paused, so the stream's remote audio is silent. */
    BOOL _pictureInPicturePaused;
    /** The stream whose remote audio this view holds silent. */
    NSString *_audioHeldStreamURL;
}

@synthesize videoView = _videoView;
@synthesize pipController = _pipController;

/**
 * Tells this view that its window object changed.
 */
- (void)didMoveToWindow {
    // This RTCVideoView strongly retains its videoTrack. The latter strongly
    // retains the former as well though because RTCVideoTrack strongly retains
    // the RTCVideoRenderers added to it. In other words, there is a cycle of
    // strong retainments. In order to break the cycle, and avoid a leak,
    // have this RTCVideoView as the RTCVideoRenderer of its
    // videoTrack only while this view resides in a window.
    RTCVideoTrack *videoTrack = self.videoTrack;

    if (videoTrack) {
        if (self.window) {
            dispatch_async(_module.workerQueue, ^{
                [videoTrack addRenderer:self.videoView];
            });
        } else {
            dispatch_async(_module.workerQueue, ^{
                [videoTrack removeRenderer:self.videoView];
            });
        }
    }
}

/**
 * Picture-in-picture starts from the picture's view: told from there, where its window is already
 * the new one.
 */
- (void)pictureViewDidMoveToWindow {
    if (@available(iOS 15.0, *)) {
        [_pipController sourceViewDidMoveToWindow];
    }
}

- (void)dealloc {
    // The picture-in-picture controller goes with the view: left alone, it stays registered with the
    // system after the view is gone. AVKit is main-thread only, and the last hold on a view can be a
    // block on the worker queue.
    if (@available(iOS 15.0, *)) {
        PIPController *pipController = _pipController;
        if (pipController && NSThread.isMainThread) {
            [pipController invalidate];
        } else if (pipController) {
            dispatch_async(dispatch_get_main_queue(), ^{
                [pipController invalidate];
            });
        }
    }

    // The view's hold on the stream's audio ends with the view.
    NSString *held = _audioHeldStreamURL;
    WebRTCModule *module = _module;
    if (held && module) {
        dispatch_async(module.workerQueue, ^{
            [module setRemoteAudioOfStream:held held:NO];
        });
    }
}

/**
 * Initializes and returns a newly allocated view object with the specified
 * frame rectangle.
 *
 * @param frame The frame rectangle for the view, measured in points.
 */
- (instancetype)initWithFrame:(CGRect)frame {
    if (self = [super initWithFrame:frame]) {
#if TARGET_OS_OSX
        RTCMTLNSVideoView *subview = [[RTCMTLNSVideoView alloc] initWithFrame:CGRectZero];
        subview.wantsLayer = true;
        _videoView = subview;
#else
        RTCMTLVideoView *subview = [[RTCMTLVideoView alloc] initWithFrame:CGRectZero];
        _videoView = subview;
#endif
        _objectFit = RTCVideoViewObjectFitCover;
        _autoStartPictureInPicture = YES;
        _autoStopPictureInPicture = YES;
        _pictureFrame = CGRectNull;
        _pictureNow = self.bounds;
        _overlayFrame = CGRectNull;
        _pictureDragBounds = CGRectNull;

        _pictureView = [[RTCVideoPictureView alloc] initWithFrame:self.bounds];
        // The video fills its view by covering it, past its edges.
        _pictureView.clipsToBounds = YES;
        __weak RTCVideoView *weakSelf = self;
        _pictureView.onMoveToWindow = ^{
            [weakSelf pictureViewDidMoveToWindow];
        };
        [self addSubview:_pictureView];
        [_pictureView addSubview:self.videoView];
        self.videoView.delegate = self;

        _overlayView = [[UIView alloc] initWithFrame:self.bounds];
        // Moved and scaled about its top left corner, which is this view's.
        _overlayView.layer.anchorPoint = CGPointZero;
        // Shown with a picture frame only: without one, children are no part of the view.
        _overlayView.hidden = YES;
        [self addSubview:_overlayView];
#if !TARGET_OS_OSX
        UIPanGestureRecognizer *pan = [[UIPanGestureRecognizer alloc] initWithTarget:self
                                                                              action:@selector(handlePicturePan:)];
        pan.delegate = self;
        pan.maximumNumberOfTouches = 1;
        [_overlayView addGestureRecognizer:pan];
        _picturePan = pan;
#endif
    }

    return self;
}

#if TARGET_OS_OSX
- (void)layout {
    [super layout];
#else
- (void)layoutSubviews {
    [super layoutSubviews];
#endif

    // The player's window takes this view's shape, whatever part of the view the picture is in.
    if (@available(iOS 15.0, *)) {
        _pipController.playbackSize = self.bounds.size;
    }

    [self layoutPicture];

    // Without a preferred size the video call's window follows the screen, which turns as the app
    // rotates.
    if (@available(iOS 15.0, *)) {
        _pipController.preferredSize = [self pictureInPictureSize];
    }
}

/**
 * The view was laid out: without a frame the picture fills it, and with one it stays where it is.
 */
- (void)layoutPicture {
    if (!_framed) {
        [self drawPicture:self.bounds cornerRadius:0];
        return;
    }
    // Whether a frame is the whole view is only known once the view has a size.
    if (![self isWholeView:_pictureFrame]) {
        _overlayFrame = _pictureFrame;
    }
    if (!_pictureAnimator) {
        [self drawPicture:_pictureNow cornerRadius:_pictureRadiusNow];
        [self showOverlay:![self isWholeView:_pictureNow]];
    }
}

/**
 * Draws the picture in `frame`. The video fits itself to the view it is in, so a frame of another
 * shape shows its own cut of the video. Inside an animation, this is where the picture goes.
 */
- (void)drawPicture:(CGRect)frame cornerRadius:(CGFloat)cornerRadius {
    _pictureNow = frame;
    _pictureRadiusNow = cornerRadius;

    _pictureView.frame = frame;
    _pictureView.layer.cornerRadius = cornerRadius;

    // Bounds and centre, not the frame: mirroring is a transform on the video's view.
    CGRect bounds = _pictureView.bounds;
    self.videoView.bounds = bounds;
    self.videoView.center = CGPointMake(CGRectGetMidX(bounds), CGRectGetMidY(bounds));
    // Within an animation, the video's own layers go along.
    [self.videoView layoutIfNeeded];
    // And the layer picture-in-picture plays from: it keeps this view's size, scaled into the
    // picture.
    if (@available(iOS 15.0, *)) {
        [_pipController sourceViewDidResize];
    }

    [self placeOverlay];
}

/**
 * Carries the views over the picture along with it. They are this view's React children, in a
 * view the size of this one, so they are where React laid them out: an app lays them out over the
 * frame the picture rests in. That view is moved and scaled by as much as the picture is away
 * from the frame they were laid out for: at rest not at all, and what React measures of them (a
 * press, a tooltip's anchor) is right.
 */
- (void)placeOverlay {
    CGRect bounds = self.bounds;
    _overlayView.bounds = CGRectMake(0, 0, bounds.size.width, bounds.size.height);
    _overlayView.layer.position = CGPointZero;
    CGRect laidOut = _overlayFrame;
    if (!_framed || CGRectIsNull(laidOut) || CGRectIsEmpty(laidOut)) {
        _overlayView.transform = CGAffineTransformIdentity;
        return;
    }
    CGFloat scaleX = _pictureNow.size.width / laidOut.size.width;
    CGFloat scaleY = _pictureNow.size.height / laidOut.size.height;
    // The corner they were laid out from goes to the picture's corner.
    _overlayView.transform = CGAffineTransformMake(scaleX,
                                                   0,
                                                   0,
                                                   scaleY,
                                                   _pictureNow.origin.x - scaleX * laidOut.origin.x,
                                                   _pictureNow.origin.y - scaleY * laidOut.origin.y);
}

/** The views over the picture show while it is small; unseen, they take no touches either. */
- (void)showOverlay:(BOOL)show {
    _overlayView.alpha = show ? 1 : 0;
    _overlayView.hidden = !show;
}

/** Whether a frame covers this whole view. Not before the view has a size. */
- (BOOL)isWholeView:(CGRect)frame {
    CGRect bounds = self.bounds;
    return !CGRectIsEmpty(bounds) && CGRectGetMinX(frame) <= 0.5 && CGRectGetMinY(frame) <= 0.5 &&
           CGRectGetMaxX(frame) >= CGRectGetMaxX(bounds) - 0.5 && CGRectGetMaxY(frame) >= CGRectGetMaxY(bounds) - 0.5;
}

- (BOOL)pictureSmall {
    return _framed && !CGRectIsEmpty(self.bounds) && ![self isWholeView:_pictureNow];
}

/** Stops the picture where it is, on its way to a frame or settling. */
- (void)stopPictureAnimation {
    UIViewPropertyAnimator *picture = _pictureAnimator;
    UIViewPropertyAnimator *overlay = _overlayAnimator;
    _pictureAnimator = nil;
    _overlayAnimator = nil;
    _settling = NO;
    // The views keep the place they had reached.
    if (picture.state == UIViewAnimatingStateActive) {
        [picture stopAnimation:YES];
    }
    if (overlay.state == UIViewAnimatingStateActive) {
        [overlay stopAnimation:YES];
    }
    if (picture) {
        _pictureNow = _pictureView.frame;
        _pictureRadiusNow = _pictureView.layer.cornerRadius;
    }
}

- (void)setPictureFrame:(CGRect)frame
           cornerRadius:(CGFloat)cornerRadius
               duration:(NSTimeInterval)duration
                 easing:(NSString *)easing {
    BOOL framed = !CGRectIsNull(frame);
    if (framed) {
        cornerRadius = MAX(0, MIN(cornerRadius, MIN(frame.size.width, frame.size.height) / 2));
    } else {
        cornerRadius = 0;
    }
    if (framed == _framed && (!framed || (CGRectEqualToRect(frame, _pictureFrame) &&
                                             cornerRadius == _pictureCornerRadius))) {
        // The same resting place: the picture stays where it is, dragged or on its way.
        return;
    }

    if (framed && _framed && (_dragging || _settling) && duration <= 0 && ![self isWholeView:frame] &&
        CGSizeEqualToSize(frame.size, _pictureNow.size)) {
        // In the viewer's hand, or just let go and settling: it stays its course, and rests where
        // that ends. (The app's note of an earlier drag can arrive this late.)
        _pictureFrame = frame;
        _pictureCornerRadius = cornerRadius;
        _overlayFrame = frame;
        _pictureRadiusNow = cornerRadius;
        _pictureView.layer.cornerRadius = cornerRadius;
        [self placeOverlay];
        return;
    }
#if !TARGET_OS_OSX
    // Put somewhere else, the finger on it no longer moves it.
    [self cancelPictureDrag];
#endif

    [self stopPictureAnimation];
    // Where the move starts: where the picture is, or the whole view if it had no frame.
    CGRect from = _framed ? _pictureNow : self.bounds;
    CGFloat fromRadius = _framed ? _pictureRadiusNow : 0;
    BOOL fromWhole = !_framed || [self isWholeView:from];

    _framed = framed;
    _pictureFrame = frame;
    _pictureCornerRadius = cornerRadius;

    // The views over the picture start as opaque as they are: a move caught on its way does not
    // flash them.
    CGFloat fromAlpha = (fromWhole || _overlayView.hidden) ? 0 : _overlayView.alpha;

    if (!framed) {
        _overlayFrame = CGRectNull;
        [self drawPicture:self.bounds cornerRadius:0];
        [self showOverlay:NO];
        return;
    }

    BOOL toWhole = [self isWholeView:frame];
    if (!toWhole && !CGRectIsEmpty(self.bounds)) {
        _overlayFrame = frame;
    }

    if (duration <= 0 || !self.window || CGRectIsEmpty(self.bounds)) {
        [self drawPicture:frame cornerRadius:cornerRadius];
        [self showOverlay:!toWhole];
        return;
    }

    // From where it is.
    [self drawPicture:from cornerRadius:fromRadius];
    CGFloat toAlpha = toWhole ? 0 : 1;
    _overlayView.hidden = NO;
    _overlayView.alpha = fromAlpha;

    UICubicTimingParameters *timing;
    if ([easing isEqualToString:@"linear"]) {
        timing = [[UICubicTimingParameters alloc] initWithAnimationCurve:UIViewAnimationCurveLinear];
    } else if ([easing isEqualToString:@"ease-in-out-cubic"]) {
        timing = [[UICubicTimingParameters alloc] initWithControlPoint1:CGPointMake(0.645, 0.045)
                                                          controlPoint2:CGPointMake(0.355, 1)];
    } else {
        // ease-in-out: a quadratic in and out.
        timing = [[UICubicTimingParameters alloc] initWithControlPoint1:CGPointMake(0.455, 0.03)
                                                          controlPoint2:CGPointMake(0.515, 0.955)];
    }
    UIViewPropertyAnimator *animator = [[UIViewPropertyAnimator alloc] initWithDuration:duration
                                                                       timingParameters:timing];
    __weak RTCVideoView *weakSelf = self;
    [animator addAnimations:^{
        [weakSelf drawPicture:frame cornerRadius:cornerRadius];
    }];
    [animator addCompletion:^(UIViewAnimatingPosition position) {
        RTCVideoView *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_pictureAnimator != animator) {
            return;
        }
        strongSelf->_pictureAnimator = nil;
        strongSelf->_overlayAnimator = nil;
        // By where it is now: the view may have changed size on the way.
        [strongSelf showOverlay:![strongSelf isWholeView:strongSelf->_pictureNow]];
    }];
    _pictureAnimator = animator;
    [animator startAnimation];

    // The views over the picture come in as it arrives from full size, and go as it leaves.
    if (fromAlpha != toAlpha) {
        UIViewPropertyAnimator *fade =
            [[UIViewPropertyAnimator alloc] initWithDuration:duration * kPictureOverlayFade
                                                       curve:UIViewAnimationCurveLinear
                                                  animations:^{
                                                      RTCVideoView *strongSelf = weakSelf;
                                                      if (strongSelf) {
                                                          strongSelf->_overlayView.alpha = toAlpha;
                                                      }
                                                  }];
        _overlayAnimator = fade;
        [fade startAnimationAfterDelay:toWhole ? 0 : duration * (1 - kPictureOverlayFade)];
    }
}

- (void)insertPictureOverlayView:(UIView *)view atIndex:(NSInteger)index {
    [_overlayView insertSubview:view atIndex:MIN(index, (NSInteger)_overlayView.subviews.count)];
}

- (void)movePictureOverlayViewsToFallback {
    if (@available(iOS 15.0, *)) {
        if (!_pipController) {
            return;
        }
        for (UIView *view in [_overlayView.subviews copy]) {
            [_pipController insertFallbackView:view];
        }
    }
}

- (void)setPictureDragBounds:(CGRect)pictureDragBounds {
    _pictureDragBounds = pictureDragBounds;
#if !TARGET_OS_OSX
    if (CGRectIsNull(pictureDragBounds) && _dragging) {
        // No longer to be dragged: out of the viewer's hand, and back where it rests.
        [self cancelPictureDrag];
        if (_framed) {
            [self drawPicture:_pictureFrame cornerRadius:_pictureCornerRadius];
        }
    }
#endif
}

#pragma mark The drag

- (BOOL)canDragPicture {
    return !CGRectIsNull(_pictureDragBounds) && self.pictureSmall && (!_pictureAnimator || _settling);
}

#if !TARGET_OS_OSX
// Also UIView's own method, asked of the view a touch is on for every recognizer above it: only
// the picture's pan is this view's to refuse.
- (BOOL)gestureRecognizerShouldBegin:(UIGestureRecognizer *)gestureRecognizer {
    return gestureRecognizer != _picturePan || [self canDragPicture];
}

- (void)handlePicturePan:(UIPanGestureRecognizer *)pan {
    switch (pan.state) {
        case UIGestureRecognizerStateBegan:
            // A finger on a settling picture takes it from where it is.
            [self stopPictureAnimation];
            _dragging = YES;
            _dragFrom = _pictureNow.origin;
            // The press the views over the picture saw is no press.
            [self cancelReactTouches];
            break;
        case UIGestureRecognizerStateChanged: {
            if (!_dragging) {
                break;
            }
            CGPoint moved = [pan translationInView:self];
            CGRect frame = _pictureNow;
            frame.origin = CGPointMake(_dragFrom.x + moved.x, _dragFrom.y + moved.y);
            [self drawPicture:frame cornerRadius:_pictureRadiusNow];
            break;
        }
        case UIGestureRecognizerStateEnded:
        case UIGestureRecognizerStateCancelled:
        case UIGestureRecognizerStateFailed:
            if (_dragging) {
                _dragging = NO;
                [self settlePicture];
            }
            break;
        default:
            break;
    }
}

/** Takes the picture out of the viewer's hand, without settling it. */
- (void)cancelPictureDrag {
    if (!_dragging) {
        return;
    }
    _dragging = NO;
    _picturePan.enabled = NO;
    _picturePan.enabled = YES;
}

/** A picture let go rests inside the drag bounds, against a side or in a corner, with a spring. */
- (void)settlePicture {
    CGRect bounds = CGRectIsNull(_pictureDragBounds) ? _pictureNow : _pictureDragBounds;
    CGRect rest = _pictureNow;
    CGFloat minX = CGRectGetMinX(bounds);
    CGFloat maxX = MAX(minX, CGRectGetMaxX(bounds) - rest.size.width);
    CGFloat minY = CGRectGetMinY(bounds);
    CGFloat maxY = MAX(minY, CGRectGetMaxY(bounds) - rest.size.height);
    BOOL corners = [_pictureDragSnap isEqualToString:@"corners"];
    BOOL none = [_pictureDragSnap isEqualToString:@"none"];
    rest.origin.x = none ? MIN(MAX(rest.origin.x, minX), maxX) : (rest.origin.x < (minX + maxX) / 2 ? minX : maxX);
    rest.origin.y = corners ? (rest.origin.y < (minY + maxY) / 2 ? minY : maxY) : MIN(MAX(rest.origin.y, minY), maxY);

    CGFloat radius = _pictureRadiusNow;
    UISpringTimingParameters *spring = [[UISpringTimingParameters alloc] initWithMass:1
                                                                            stiffness:220
                                                                              damping:22
                                                                      initialVelocity:CGVectorMake(0, 0)];
    UIViewPropertyAnimator *animator = [[UIViewPropertyAnimator alloc] initWithDuration:0 timingParameters:spring];
    __weak RTCVideoView *weakSelf = self;
    [animator addAnimations:^{
        [weakSelf drawPicture:rest cornerRadius:radius];
    }];
    [animator addCompletion:^(UIViewAnimatingPosition position) {
        RTCVideoView *strongSelf = weakSelf;
        if (!strongSelf || strongSelf->_pictureAnimator != animator) {
            return;
        }
        strongSelf->_pictureAnimator = nil;
        strongSelf->_settling = NO;
        if (position == UIViewAnimatingPositionEnd && strongSelf.onPictureDragEnd) {
            strongSelf.onPictureDragEnd(@{
                @"x" : @(rest.origin.x),
                @"y" : @(rest.origin.y),
                @"width" : @(rest.size.width),
                @"height" : @(rest.size.height)
            });
        }
    }];
    _pictureAnimator = animator;
    _settling = YES;
    [animator startAnimation];
}

/**
 * Ends the touch React Native is following: its handler, a gesture recognizer on a view above
 * this one, is not told when a recognizer inside its tree takes the touch over.
 */
- (void)cancelReactTouches {
    Class handlerClass = NSClassFromString(@"RCTSurfaceTouchHandler");
    if (!handlerClass) {
        return;
    }
    for (UIView *view = self; view; view = view.superview) {
        for (UIGestureRecognizer *recognizer in view.gestureRecognizers) {
            if ([recognizer isKindOfClass:handlerClass] && recognizer.enabled) {
                recognizer.enabled = NO;
                recognizer.enabled = YES;
                return;
            }
        }
    }
}

/**
 * With the picture small, only the picture and the views over it take touches: the rest of this
 * view is clear, and what is under it gets them.
 */
- (UIView *)hitTest:(CGPoint)point withEvent:(UIEvent *)event {
    if (!self.pictureSmall) {
        return [super hitTest:point withEvent:event];
    }
    UIView *hit = _overlayView.hidden ? nil
                                      : [_overlayView hitTest:[self convertPoint:point toView:_overlayView]
                                                    withEvent:event];
    if (hit && hit != _overlayView) {
        // A view over the picture, wherever React laid it out.
        return hit;
    }
    if (![self isPointOnPicture:point]) {
        return nil;
    }
    return hit ?: self;
}

- (BOOL)isPointOnPicture:(CGPoint)point {
    return self.pictureSmall && CGRectContainsPoint(CGRectIntersection(_pictureView.frame, self.bounds), point);
}

/**
 * A capture of this view, as react-native-view-shot takes one. With the picture small it shows
 * the picture alone, where it is: the views over it are its controls, not part of the video. On
 * Android a capture leaves them out as well, since the video's surface is drawn over them.
 */
- (BOOL)drawViewHierarchyInRect:(CGRect)rect afterScreenUpdates:(BOOL)afterUpdates {
    CGRect bounds = self.bounds;
    if (!self.pictureSmall || CGRectIsEmpty(bounds)) {
        return [super drawViewHierarchyInRect:rect afterScreenUpdates:afterUpdates];
    }
    CGFloat scaleX = CGRectGetWidth(rect) / CGRectGetWidth(bounds);
    CGFloat scaleY = CGRectGetHeight(rect) / CGRectGetHeight(bounds);
    CGRect frame = _pictureView.frame;
    CGRect picture = CGRectMake(CGRectGetMinX(rect) + CGRectGetMinX(frame) * scaleX,
                                CGRectGetMinY(rect) + CGRectGetMinY(frame) * scaleY,
                                CGRectGetWidth(frame) * scaleX,
                                CGRectGetHeight(frame) * scaleY);
    return [_pictureView drawViewHierarchyInRect:picture afterScreenUpdates:afterUpdates];
}
#endif

/**
 * Implements the setter of the {@link #mirror} property of this
 * {@code RTCVideoView}.
 *
 * @param mirror The value to set on the {@code mirror} property of this
 * {@code RTCVideoView}.
 */
- (void)setMirror:(BOOL)mirror {
    if (_mirror != mirror) {
        _mirror = mirror;

        self.videoView.transform = mirror ? CGAffineTransformMakeScale(-1.0, 1.0) : CGAffineTransformIdentity;
        if (@available(iOS 15.0, *)) {
            _pipController.mirror = mirror;
        }
    }
}

- (void)setPictureInPictureKind:(PIPControllerKind)pictureInPictureKind {
    if (_pictureInPictureKind != pictureInPictureKind) {
        _pictureInPictureKind = pictureInPictureKind;
        if (@available(iOS 15.0, *)) {
            // Each kind has a content source, and so a controller, of its own.
            if (_pipController) {
                [self discardPictureInPictureController];
                [self applyPictureInPictureParams];
            }
        }
    }
}

- (void)setPictureInPictureEnabled:(BOOL)pictureInPictureEnabled {
    _pictureInPictureEnabled = pictureInPictureEnabled;
    if (@available(iOS 15.0, *)) {
        [self applyPictureInPictureParams];
    }
}

- (void)setAutoStartPictureInPicture:(BOOL)autoStartPictureInPicture {
    if (_autoStartPictureInPicture != autoStartPictureInPicture) {
        _autoStartPictureInPicture = autoStartPictureInPicture;
        if (@available(iOS 15.0, *)) {
            [self applyPictureInPictureParams];
        }
    }
}

- (void)setAutoStopPictureInPicture:(BOOL)autoStopPictureInPicture {
    if (_autoStopPictureInPicture != autoStopPictureInPicture) {
        _autoStopPictureInPicture = autoStopPictureInPicture;
        if (_autoStartPictureInPicture) {
            if (@available(iOS 15.0, *)) {
                [self applyPictureInPictureParams];
            }
        }
    }
}

- (void)setFloatingPictureInPicture:(BOOL)floatingPictureInPicture {
    if (_floatingPictureInPicture != floatingPictureInPicture) {
        _floatingPictureInPicture = floatingPictureInPicture;
        if (@available(iOS 15.0, *)) {
            [self applyFloatingPictureInPicture];
        }
    }
}

- (void)API_AVAILABLE(ios(15.0))applyFloatingPictureInPicture {
    if (_floatingPictureInPicture) {
        [_pipController startFloating];
    } else {
        [_pipController stopFloating];
    }
}

- (void)setPictureInPicturePreferredSize:(CGSize)pictureInPicturePreferredSize {
    if (!CGSizeEqualToSize(_pictureInPicturePreferredSize, pictureInPicturePreferredSize)) {
        _pictureInPicturePreferredSize = pictureInPicturePreferredSize;
        if (_autoStartPictureInPicture) {
            if (@available(iOS 15.0, *)) {
                [self applyPictureInPictureParams];
            }
        }
    }
}

- (void)insertFallbackView:(UIView *)view {
    [_pipController insertFallbackView:view];
}

- (void)API_AVAILABLE(ios(15.0))applyPictureInPictureParams {
    if (!_pictureInPictureEnabled) {
        [self discardPictureInPictureController];
        return;
    }

    if (!_pipController) {
        // From the picture's view: the window opens out of the picture, wherever the view draws it.
        // In this view's shape all the same: a small picture inside the app goes into the window
        // the whole view does.
        _pipController = [[PIPController alloc] initWithSourceView:_pictureView kind:_pictureInPictureKind];
        _pipController.playbackSize = self.bounds.size;
        _pipController.delegate = self;
        _pipController.mirror = _mirror;
        _pipController.objectFit = _objectFit;
        _pipController.videoTrack = _videoTrack;
    }

    _pipController.preferredSize = [self pictureInPictureSize];
    _pipController.startAutomatically = _autoStartPictureInPicture;
    _pipController.stopAutomatically = _autoStopPictureInPicture;
    _pipController.objectFit = _objectFit;
    // A controller made after the request still floats; one that floats already does nothing new.
    if (_floatingPictureInPicture) {
        [_pipController startFloating];
    }
}

- (void)API_AVAILABLE(ios(15.0))discardPictureInPictureController {
    BOOL paused = _pipController.paused;
    [_pipController invalidate];
    _pipController = nil;
    // Nothing is left to play it from: the video plays on.
    if (paused) {
        [self didChangePictureInPicturePlaying:YES];
    }
}

/**
 * The video call window's shape: the preferred size, or without one the screen's, as the app holds
 * it. The player's window takes the video's.
 */
- (CGSize)pictureInPictureSize {
    if (!CGSizeEqualToSize(_pictureInPicturePreferredSize, CGSizeZero)) {
        return _pictureInPicturePreferredSize;
    }
    UIScreen *screen = self.window.windowScene.screen ?: UIScreen.mainScreen;
    return screen.bounds.size;
}

- (void)API_AVAILABLE(ios(15.0))startPIPWithParams:(BOOL)shouldApplyParams {
    if (shouldApplyParams) {
        [self applyPictureInPictureParams];
    }
    [_pipController startPIP];
}

- (void)API_AVAILABLE(ios(15.0))stopPIP {
    [_pipController stopPIP];
}

/**
 * Implements the setter of the {@link #objectFit} property of this
 * {@code RTCVideoView}.
 *
 * @param objectFit The value to set on the {@code objectFit} property of this
 * {@code RTCVideoView}.
 */
- (void)setObjectFit:(RTCVideoViewObjectFit)fit {
    if (_objectFit != fit) {
        _objectFit = fit;

#if !TARGET_OS_OSX
        if (fit == RTCVideoViewObjectFitCover) {
            self.videoView.videoContentMode = UIViewContentModeScaleAspectFill;
        } else {
            self.videoView.videoContentMode = UIViewContentModeScaleAspectFit;
        }
#endif
        if (@available(iOS 15.0, *)) {
            _pipController.objectFit = fit;
        }
    }
}

/**
 * Implements the setter of the {@link #videoTrack} property of this
 * {@code RTCVideoView}.
 *
 * @param videoTrack The value to set on the {@code videoTrack} property of this
 * {@code RTCVideoView}.
 */
- (void)setVideoTrack:(RTCVideoTrack *)videoTrack {
    RTCVideoTrack *oldValue = self.videoTrack;

    if (oldValue != videoTrack) {
        if (oldValue) {
            dispatch_async(_module.workerQueue, ^{
                [oldValue removeRenderer:self.videoView];
            });
        }

        [_pipController setVideoTrack:videoTrack];
        _videoTrack = videoTrack;

        // Clear the videoView by rendering a 2x2 blank frame.
        CVPixelBufferRef pixelBuffer;
        CVReturn err = CVPixelBufferCreate(NULL, 2, 2, kCVPixelFormatType_32BGRA, NULL, &pixelBuffer);
        if (err == kCVReturnSuccess) {
            const int kBytesPerPixel = 4;
            CVPixelBufferLockBaseAddress(pixelBuffer, 0);
            int bufferWidth = (int)CVPixelBufferGetWidth(pixelBuffer);
            int bufferHeight = (int)CVPixelBufferGetHeight(pixelBuffer);
            size_t bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer);
            uint8_t *baseAddress = CVPixelBufferGetBaseAddress(pixelBuffer);

            for (int row = 0; row < bufferHeight; row++) {
                uint8_t *pixel = baseAddress + row * bytesPerRow;
                for (int column = 0; column < bufferWidth; column++) {
                    pixel[0] = 0;  // BGRA, Blue value
                    pixel[1] = 0;  // Green value
                    pixel[2] = 0;  // Red value
                    pixel[3] = 0;  // Alpha value
                    pixel += kBytesPerPixel;
                }
            }

            CVPixelBufferUnlockBaseAddress(pixelBuffer, 0);
            int64_t time = (int64_t)(CFAbsoluteTimeGetCurrent() * 1000000000);
            RTCCVPixelBuffer *buffer = [[RTCCVPixelBuffer alloc] initWithPixelBuffer:pixelBuffer];
            RTCVideoFrame *frame = [[[RTCVideoFrame alloc] initWithBuffer:buffer
                                                                 rotation:RTCVideoRotation_0
                                                              timeStampNs:time] newI420VideoFrame];

            [self.videoView renderFrame:frame];

            CVPixelBufferRelease(pixelBuffer);
        }

        // See "didMoveToWindow" above.
        if (videoTrack && self.window) {
            dispatch_async(_module.workerQueue, ^{
                [videoTrack addRenderer:self.videoView];
            });
        }
    }
}

- (void)setStreamURL:(NSString *)streamURL {
    _streamURL = [streamURL copy];
    // The hold follows whichever stream the view shows.
    [self updateAudioHold];

    if (!streamURL) {
        self.videoTrack = nil;
        return;
    }

    WebRTCModule *module = self.module;
    if (!module) {
        RCTLogWarn(@"WebRTCModule not loaded, cannot render stream %@", streamURL);
        return;
    }

    dispatch_async(module.workerQueue, ^{
        RTCMediaStream *stream = [module streamForReactTag:streamURL];
        NSArray *videoTracks = stream ? stream.videoTracks : @[];
        RTCVideoTrack *videoTrack = [videoTracks firstObject];
        if (!videoTrack) {
            RCTLogWarn(@"No video stream for react tag: %@", streamURL);
        } else {
            dispatch_async(dispatch_get_main_queue(), ^{
                self.videoTrack = videoTrack;
            });
        }
    });
}

- (void)setMuted:(BOOL)muted {
    _muted = muted;
    [self updateAudioHold];
}

/**
 * Silences the stream's remote audio while the view is muted, or while the picture-in-picture window
 * has the video paused, as a player's pause would, and lets it play again after.
 */
- (void)updateAudioHold {
    NSString *streamURL = (_muted || _pictureInPicturePaused) ? _streamURL : nil;
    if (streamURL == _audioHeldStreamURL || [streamURL isEqualToString:_audioHeldStreamURL]) {
        return;
    }

    WebRTCModule *module = self.module;
    NSString *released = _audioHeldStreamURL;
    _audioHeldStreamURL = module ? streamURL : nil;
    if (!module) {
        return;
    }
    dispatch_async(module.workerQueue, ^{
        if (released) {
            [module setRemoteAudioOfStream:released held:NO];
        }
        if (streamURL) {
            [module setRemoteAudioOfStream:streamURL held:YES];
        }
    });
}

#pragma mark PIPControllerDelegate

- (void)didChangePictureInPicture:(BOOL)isInPictureInPicture dismissed:(BOOL)dismissed {
    if (self.onPictureInPictureChange) {
        self.onPictureInPictureChange(
            @{@"isInPictureInPicture" : @(isInPictureInPicture), @"dismissed" : @(dismissed)});
    }
}

- (void)didChangePictureInPicturePlaying:(BOOL)playing {
    _pictureInPicturePaused = !playing;
    [self updateAudioHold];
    if (self.onPictureInPicturePlayingChange) {
        self.onPictureInPicturePlayingChange(@{@"playing" : @(playing)});
    }
}

#pragma mark RTCVideoViewDelegate
- (void)videoView:(id)videoView didChangeVideoSize:(CGSize)size {
    // Capture the callback block to avoid accessing it across threads
    RTCVideoViewEventBlock callback = self.onDimensionsChange;
    if (callback) {
        NSDictionary *eventData = @{@"width" : @(size.width), @"height" : @(size.height)};

        dispatch_async(dispatch_get_main_queue(), ^{
            callback(eventData);
        });
    }
}

@end
