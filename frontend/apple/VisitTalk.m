#import <AVFoundation/AVFoundation.h>
#import <TargetConditionals.h>
#if TARGET_OS_IOS
#import <UIKit/UIKit.h>
#else
#import <AppKit/AppKit.h>
#endif

// Audio buffers go straight from the microphone to the live socket. There is no recording file.
@interface VisitTalk : NSObject
@property(nonatomic, strong) AVAudioEngine *engine;
@property(nonatomic, strong) AVAudioPlayerNode *speaker;
@property(nonatomic, strong) AVAudioFormat *output;
@property(nonatomic, strong) NSURLSessionWebSocketTask *socket;
@property(nonatomic, copy) NSString *state;
@property(nonatomic, strong) NSMutableArray *events;
@property(nonatomic) float level;
@property(nonatomic) float outputLevel;
@property(nonatomic) NSUInteger queued;
@property(nonatomic) NSUInteger pending;
@property(nonatomic) NSUInteger generation;
@property(nonatomic) BOOL tapped;
@property(nonatomic) NSTimeInterval lastRecovery;
@property(nonatomic) NSUInteger recoveries;
- (BOOL)startEngine;
@end

static void directions(NSString *address) {
    NSURLComponents *url = [NSURLComponents componentsWithString:@"maps://"];
    url.queryItems = @[[NSURLQueryItem queryItemWithName:@"daddr" value:address]];
#if TARGET_OS_IOS
    if (@available(iOS 18.4, *)) {
        NSURLComponents *navigation = [NSURLComponents componentsWithString:@"geo-navigation:///directions"];
        navigation.queryItems = @[[NSURLQueryItem queryItemWithName:@"destination" value:address]];
        [UIApplication.sharedApplication openURL:navigation.URL options:@{} completionHandler:^(BOOL opened) {
            if (!opened) [UIApplication.sharedApplication openURL:url.URL options:@{} completionHandler:nil];
        }];
    } else {
        [UIApplication.sharedApplication openURL:url.URL options:@{} completionHandler:nil];
    }
#else
    [NSWorkspace.sharedWorkspace openURL:url.URL];
#endif
}

@implementation VisitTalk
- (instancetype)init {
    if ((self = [super init])) {
        _state = @"idle";
        _events = [NSMutableArray new];
        [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(audioChanged:)
            name:AVAudioEngineConfigurationChangeNotification object:nil];
#if TARGET_OS_IOS
        [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(interrupt:)
            name:AVAudioSessionInterruptionNotification object:nil];
#endif
    }
    return self;
}
#if TARGET_OS_IOS
- (void)interrupt:(NSNotification *)note {
    if ([note.userInfo[AVAudioSessionInterruptionTypeKey] unsignedIntegerValue] == AVAudioSessionInterruptionTypeBegan && self.socket)
        [self finish:@"Call interrupted. Restart when ready."];
}
#endif

- (void)stopEngine {
    if (self.tapped) [self.engine.inputNode removeTapOnBus:0];
    self.tapped = NO;
    [self.speaker stop];
    [self.engine stop];
    self.speaker = nil;
    self.engine = nil;
    self.level = self.outputLevel = 0;
    self.queued = 0;
}

// AVAudioEngine stops when iOS changes the hardware format, including just
// after activating the simulator microphone. Rebuild the tap and converter
// using the new format, but only within this still-connected call.
- (void)audioChanged:(NSNotification *)note {
    AVAudioEngine *engine = note.object;
    dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 150 * NSEC_PER_MSEC), dispatch_get_main_queue(), ^{
        if (engine != self.engine || !self.socket || engine.running) return;
        NSTimeInterval now = NSProcessInfo.processInfo.systemUptime;
        if (now - self.lastRecovery > 5) self.recoveries = 0;
        self.lastRecovery = now;
        self.generation++;
        [self stopEngine];
        if (++self.recoveries > 2 || ![self startEngine])
            [self finish:@"Audio changed. Check your microphone and restart the call."];
    });
}

- (void)finish:(NSString *)error {
    self.generation++;
    if (error) [self.events addObject:@{@"type":@"error",@"text":error}];
    self.state = error ? @"error" : @"ended";
    NSURLSessionWebSocketTask *ws = self.socket;
    self.socket = nil;
    [ws cancelWithCloseCode:NSURLSessionWebSocketCloseCodeNormalClosure reason:nil];
    [self stopEngine];
    self.pending = self.recoveries = 0;
#if TARGET_OS_IOS
    if (ws) [AVAudioSession.sharedInstance setActive:NO
        withOptions:AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation error:nil];
#endif
}

- (void)send:(NSURLSessionWebSocketMessage *)message {
    NSURLSessionWebSocketTask *ws = self.socket;
    if (!ws) return;
    if (++self.pending > 24) {
        [self finish:@"Connection lost. Restart to check saved answers."];
        return;
    }
    [ws sendMessage:message completionHandler:^(NSError *error) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (self.socket != ws) return;
            self.pending--;
            if (error) [self finish:@"Voice disconnected. Restart to check saved answers."];
        });
    }];
}

- (void)play:(NSData *)data {
    NSUInteger count = data.length / 2;
    if (!count || self.queued > 16800) return;
    AVAudioPCMBuffer *buffer = [[AVAudioPCMBuffer alloc] initWithPCMFormat:self.output frameCapacity:(AVAudioFrameCount)count];
    buffer.frameLength = (AVAudioFrameCount)count;
    const int16_t *input = data.bytes;
    float *output = buffer.floatChannelData[0];
    float sum = 0;
    for (NSUInteger i=0; i<count; i++) {
        output[i] = input[i] / 32768.f;
        sum += output[i]*output[i];
    }
    self.outputLevel = fmaxf(self.outputLevel, fminf(1, sqrtf(sum/count)*8));
    self.queued += count;
    NSUInteger generation = self.generation;
    [self.speaker scheduleBuffer:buffer completionHandler:^{
        dispatch_async(dispatch_get_main_queue(), ^{
            if (generation == self.generation) self.queued -= count;
        });
    }];
}

- (BOOL)startEngine {
#if TARGET_OS_IOS
    AVAudioSession *session = AVAudioSession.sharedInstance;
#if __IPHONE_OS_VERSION_MAX_ALLOWED >= 260000
    AVAudioSessionCategoryOptions bluetooth = AVAudioSessionCategoryOptionAllowBluetoothHFP;
#else
    AVAudioSessionCategoryOptions bluetooth = AVAudioSessionCategoryOptionAllowBluetooth;
#endif
    AVAudioSessionMode mode = TARGET_OS_SIMULATOR ? AVAudioSessionModeDefault : AVAudioSessionModeVoiceChat;
    if (![session setCategory:AVAudioSessionCategoryPlayAndRecord mode:mode
            options:(bluetooth | AVAudioSessionCategoryOptionDefaultToSpeaker |
                     AVAudioSessionCategoryOptionMixWithOthers) error:nil] ||
        ![session setActive:YES error:nil]) return NO;
#endif
    self.engine = [AVAudioEngine new];
    AVAudioInputNode *input = self.engine.inputNode;
    if (![input outputFormatForBus:0].channelCount) return NO;
#if !TARGET_OS_SIMULATOR
    [input setVoiceProcessingEnabled:YES error:nil];
#endif
    AVAudioFormat *source = [input outputFormatForBus:0];
    if (source.sampleRate <= 0 || !source.channelCount) return NO;
    self.output = [[AVAudioFormat alloc] initStandardFormatWithSampleRate:24000 channels:1];
    self.speaker = [AVAudioPlayerNode new];
    [self.engine attachNode:self.speaker];
#if defined(__IPHONE_27_0) || defined(__MAC_27_0)
    if (@available(macOS 27, iOS 27, *)) {
        if (![self.engine connect:self.speaker to:self.engine.mainMixerNode format:self.output error:nil]) return NO;
    } else
#endif
    {
        [self.engine connect:self.speaker to:self.engine.mainMixerNode format:self.output];
    }
    AVAudioFormat *pcm = [[AVAudioFormat alloc] initWithCommonFormat:AVAudioPCMFormatInt16
        sampleRate:24000 channels:1 interleaved:YES];
    AVAudioConverter *converter = [[AVAudioConverter alloc] initFromFormat:source toFormat:pcm];
    if (!converter) return NO;
    NSURLSessionWebSocketTask *ws = self.socket;
    NSUInteger generation = self.generation;
    AVAudioNodeTapBlock capture = ^(AVAudioPCMBuffer *buffer, __unused AVAudioTime *when) {
        AVAudioFrameCount frames = (AVAudioFrameCount)ceil(buffer.frameLength * 24000.0 / source.sampleRate) + 32;
        AVAudioPCMBuffer *out = [[AVAudioPCMBuffer alloc] initWithPCMFormat:pcm frameCapacity:frames];
        __block BOOL supplied = NO;
        [converter convertToBuffer:out error:nil withInputFromBlock:^AVAudioBuffer *(__unused AVAudioPacketCount count, AVAudioConverterInputStatus *status) {
            if (supplied) { *status = AVAudioConverterInputStatus_NoDataNow; return nil; }
            supplied = YES;
            *status = AVAudioConverterInputStatus_HaveData;
            return buffer;
        }];
        if (!out.frameLength) return;
        NSData *bytes = [NSData dataWithBytes:out.int16ChannelData[0] length:out.frameLength*2];
        dispatch_async(dispatch_get_main_queue(), ^{
            if (self.socket != ws || generation != self.generation) return;
            BOOL muted = [self.state isEqual:@"muted"];
            if (!muted) {
                float sum = 0;
                for (NSUInteger i=0; i<out.frameLength; i++) {
                    float sample = out.int16ChannelData[0][i]/32768.f;
                    sum += sample*sample;
                }
                self.level = fmaxf(self.level,fminf(1,sqrtf(sum/out.frameLength)*8));
            }
            [self send:[[NSURLSessionWebSocketMessage alloc] initWithData:muted ?
                [NSMutableData dataWithLength:bytes.length] : bytes]];
        });
    };
#if defined(__IPHONE_27_0) || defined(__MAC_27_0)
    if (@available(macOS 27, iOS 27, *)) {
        if (![input installTapOnBus:0 bufferSize:1024 format:source error:nil block:capture]) return NO;
    } else
#endif
    {
        [input installTapOnBus:0 bufferSize:1024 format:source block:capture];
    }
    self.tapped = YES;
    if (![self.engine startAndReturnError:nil]) return NO;
#if defined(__IPHONE_27_0) || defined(__MAC_27_0)
    if (@available(macOS 27, iOS 27, *)) {
        return [self.speaker playAndReturnError:nil];
    } else
#endif
    {
        [self.speaker play];
        return YES;
    }
}

- (void)receive {
    NSURLSessionWebSocketTask *ws = self.socket;
    [ws receiveMessageWithCompletionHandler:^(NSURLSessionWebSocketMessage *msg, NSError *error) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (ws != self.socket) return;
            if (error) { [self finish:@"Voice disconnected. Restart to check saved answers."]; return; }
            if (msg.type == NSURLSessionWebSocketMessageTypeData) [self play:msg.data];
            else {
                NSDictionary *event = [NSJSONSerialization JSONObjectWithData:
                    [msg.string dataUsingEncoding:NSUTF8StringEncoding] options:0 error:nil];
                NSString *type = event[@"type"];
                if ([type isEqual:@"ready"]) {
                    if (![self startEngine]) { [self finish:@"Check your microphone and audio output."]; return; }
                    self.state = @"listening";
                } else if ([type isEqual:@"end"]) { [self finish:nil]; return; }
                else if ([type isEqual:@"error"]) { [self finish:event[@"text"]]; return; }
                else if ([type isEqual:@"directions"]) directions(event[@"address"]);
                else if (event) {
                    if (self.events.count >= 128) [self.events removeObjectAtIndex:0];
                    [self.events addObject:event];
                }
            }
            [self receive];
        });
    }];
}

- (void)start:(NSString *)payload {
    [self finish:nil];
    [self.events removeAllObjects];
    self.state = @"connecting";
    NSUInteger generation = self.generation;
    [AVCaptureDevice requestAccessForMediaType:AVMediaTypeAudio completionHandler:^(BOOL granted) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (self.generation != generation) return;
            if (!granted) { [self finish:@"Allow microphone access in Settings to talk."]; return; }
            NSDictionary *args = [NSJSONSerialization JSONObjectWithData:
                [payload dataUsingEncoding:NSUTF8StringEncoding] options:0 error:nil];
            self.socket = [NSURLSession.sharedSession webSocketTaskWithURL:[NSURL URLWithString:args[@"url"]]];
            [self.socket resume];
            [self send:[[NSURLSessionWebSocketMessage alloc] initWithString:payload]];
            [self receive];
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW,20*NSEC_PER_SEC),dispatch_get_main_queue(),^{
                if (self.generation==generation && [self.state isEqual:@"connecting"])
                    [self finish:@"Couldn’t connect to voice."];
            });
        });
    }];
}
@end

static VisitTalk *sharedTalk(void) {
    static VisitTalk *talk;
    if (!talk) talk = [VisitTalk new];
    return talk;
}

void reonic_talk_action(const char *command,const char *payload) {
    NSString *cmd = @(command), *data = @(payload);
    VisitTalk *talk = sharedTalk();
    if ([cmd isEqual:@"day"]) [NSUserDefaults.standardUserDefaults setObject:data forKey:@"reonic-day-v1" REONIC_VISIT_SUFFIX];
    else if ([cmd isEqual:@"directions"]) directions(data);
    else if ([cmd isEqual:@"start"]) [talk start:data];
    else if ([cmd isEqual:@"stop"]) [talk finish:nil];
    else if ([cmd isEqual:@"mute"] && talk.socket) {
        BOOL mute = ![talk.state isEqual:@"muted"];
        talk.state = mute ? @"muted" : @"listening";
        [talk send:[[NSURLSessionWebSocketMessage alloc] initWithString:mute ?
            @"{\"type\":\"mute\",\"muted\":true}" : @"{\"type\":\"mute\",\"muted\":false}"]];
    }
}

char *reonic_talk_snapshot(bool day) {
    NSDictionary *data;
    if (day) {
        NSDateFormatter *formatter = [NSDateFormatter new];
        formatter.locale = [NSLocale localeWithLocaleIdentifier:@"en_US_POSIX"];
        formatter.dateFormat = @"yyyy-MM-dd";
        data = @{@"date":[formatter stringFromDate:NSDate.date],
                 @"saved":[NSUserDefaults.standardUserDefaults stringForKey:@"reonic-day-v1" REONIC_VISIT_SUFFIX] ?: @""};
    } else {
        VisitTalk *talk = sharedTalk();
        data = @{@"state":talk.state,@"level":@(talk.level),@"output":@(talk.outputLevel),@"events":[talk.events copy]};
        [talk.events removeAllObjects];
        talk.level *= 0.6;
        talk.outputLevel *= 0.65;
    }
    NSData *bytes = [NSJSONSerialization dataWithJSONObject:data options:0 error:nil];
    return strdup([[[NSString alloc] initWithData:bytes encoding:NSUTF8StringEncoding] UTF8String]);
}
