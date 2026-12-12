#import <Foundation/Foundation.h>
#import <Speech/Speech.h>

// On-device speech recognition for a saved recording. The result is written to `sidecar`;
// the recording itself is never touched, so a refusal or failure leaves the audio intact.
static NSMutableDictionary *running;

static void finish(NSURL *sidecar, NSDictionary *result, void (^done)(void)) {
    [running removeObjectForKey:sidecar.path];
    [result writeToURL:sidecar atomically:YES];
    done();
}

API_AVAILABLE(ios(13), macos(10.15))
static SFSpeechRecognizer *onDeviceRecognizer(void) {
    for (NSLocale *locale in @[ NSLocale.currentLocale, [NSLocale localeWithLocaleIdentifier:@"de-DE"] ]) {
        SFSpeechRecognizer *recognizer = [[SFSpeechRecognizer alloc] initWithLocale:locale];
        if (recognizer.supportsOnDeviceRecognition && recognizer.isAvailable)
            return recognizer;
    }
    return nil;
}

// Words separated by a pause longer than 1.2 s start a new timestamped line.
static NSArray *lines(SFTranscription *transcription) {
    NSMutableArray *lines = [NSMutableArray array];
    NSMutableString *text = nil;
    NSTimeInterval start = 0, end = 0;
    for (SFTranscriptionSegment *word in transcription.segments) {
        if (!text || word.timestamp - end > 1.2) {
            if (text.length)
                [lines addObject:@{@"seconds" : @((NSInteger)start), @"text" : text}];
            text = [NSMutableString string];
            start = word.timestamp;
        }
        if (text.length)
            [text appendString:@" "];
        [text appendString:word.substring];
        end = word.timestamp + word.duration;
    }
    if (text.length)
        [lines addObject:@{@"seconds" : @((NSInteger)start), @"text" : text}];
    return lines;
}

void reonic_transcribe(NSURL *audio, NSURL *sidecar, void (^done)(void)) {
    if (!running)
        running = [NSMutableDictionary dictionary];
    if (@available(iOS 13, macOS 10.15, *)) {
        [SFSpeechRecognizer requestAuthorization:^(SFSpeechRecognizerAuthorizationStatus status) {
            dispatch_async(dispatch_get_main_queue(), ^{
                if (status != SFSpeechRecognizerAuthorizationStatusAuthorized) {
                    finish(sidecar,
                           @{@"status" : status == SFSpeechRecognizerAuthorizationStatusRestricted
                                 ? @"restricted"
                                 : @"denied"},
                           done);
                    return;
                }
                SFSpeechRecognizer *recognizer = onDeviceRecognizer();
                if (!recognizer) {
                    finish(sidecar, @{@"status" : @"unavailable"}, done);
                    return;
                }
                SFSpeechURLRecognitionRequest *request = [[SFSpeechURLRecognitionRequest alloc] initWithURL:audio];
                request.requiresOnDeviceRecognition = YES;
                request.shouldReportPartialResults = NO;
                if (@available(iOS 16, macOS 13, *))
                    request.addsPunctuation = YES;
                NSString *locale = recognizer.locale.localeIdentifier;
                SFSpeechRecognitionTask *task = [recognizer
                    recognitionTaskWithRequest:request
                                 resultHandler:^(SFSpeechRecognitionResult *result, NSError *error) {
                                     if (!error && !result.isFinal)
                                         return;
                                     NSDictionary *outcome =
                                         result.isFinal
                                             ? @{@"status" : @"done", @"locale" : locale,
                                                 @"lines" : lines(result.bestTranscription)}
                                             : @{@"status" : @"failed",
                                                 @"detail" : error.localizedDescription ?: @""};
                                     dispatch_async(dispatch_get_main_queue(), ^{
                                         if (running[sidecar.path])
                                             finish(sidecar, outcome, done);
                                     });
                                 }];
                // The recognizer and task must outlive this scope until the final result arrives.
                running[sidecar.path] = @[ recognizer, task ];
            });
        }];
    } else {
        finish(sidecar, @{@"status" : @"unavailable"}, done);
    }
}
