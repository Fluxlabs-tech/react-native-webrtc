#import <Foundation/Foundation.h>
#import <TargetConditionals.h>
#import <WebRTC/WebRTC.h>

#import "WRPPlayoutProcessor.h"

// iOS only: the audio session categories it switches between are iOS's. tvOS and macOS keep
// libwebrtc's own audio device.
#if TARGET_OS_IOS

NS_ASSUME_NONNULL_BEGIN

/** What the device runs with, from Info.plist (see LivestreamAudio). */
typedef struct {
    /** Play this far behind live; 0 is WebRTC's own behaviour. */
    double playoutDelayMs;
    double maxPlayoutDelayMs;
    /** The voice leveller is built into the playout path. */
    BOOL leveller;
    double levellerInputGainDb;
    /** The device sets the audio session's category while it plays or records. */
    BOOL manageAudioSession;
} LivestreamAudioDeviceConfig;

/**
 * An `RTCAudioDevice` for livestreams, on RemoteIO rather than the phone-call VoiceProcessingIO.
 *
 * A viewer's remote audio plays under a `.playback` session, through the leveller and the optional
 * playout delay, with the microphone off. A host's microphone is captured through the same unit,
 * under `.playAndRecord` / `.videoRecording`, without the echo cancellation and gain control a call
 * applies: what the host says goes out as it sounds.
 *
 * With `echoCancellation` on, the microphone is captured through VoiceProcessingIO instead, for
 * someone who talks while the stream plays on their loudspeaker: a guest on a live, a co-host.
 * Only while the microphone is live; a viewer always plays through RemoteIO.
 */
@interface LivestreamAudioDevice : NSObject<RTCAudioDevice>

- (instancetype)initWithConfig:(LivestreamAudioDeviceConfig)config NS_DESIGNATED_INITIALIZER;
- (instancetype)init NS_UNAVAILABLE;

@property(nonatomic, readonly) LivestreamAudioDeviceConfig config;

/**
 * Capture through VoiceProcessingIO, which takes what the unit plays out of what the microphone
 * hears. Takes effect at once: a unit with the microphone live is rebuilt. Default NO.
 */
@property(atomic) BOOL echoCancellation;

/**
 * Apple's automatic gain in the echo-cancelling unit. It evens out how loud the speaker is, and for
 * the same reason lifts what is left of the far side, and anyone talking nearby, while the speaker
 * is silent. Only has an effect with `echoCancellation`. Takes effect at once. Default YES, as the
 * unit starts.
 */
@property(atomic) BOOL voiceGainControl;

/**
 * NO leaves the audio session to another part of the app: a broadcaster's own recorder holds it for
 * its microphone, and the play-only session set here for a viewer would take that microphone away.
 * YES again sets the session for whatever is playing or recording. Default: the config's
 * `manageAudioSession`, which also has to be on for this to do anything.
 */
@property(atomic) BOOL sessionManaged;

/** Switch the leveller while playing, e.g. to compare by ear. Re-enabling starts it afresh. */
@property(atomic) BOOL levellerEnabled;

/** The leveller's peaks since the previous call, and resets them. For display only. */
- (WRPPlayoutStats)takeStats;

@end

NS_ASSUME_NONNULL_END

#endif
