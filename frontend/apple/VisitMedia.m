#import <Foundation/Foundation.h>
#import <AVFoundation/AVFoundation.h>
#import <ImageIO/ImageIO.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import <TargetConditionals.h>
#if TARGET_OS_IOS
#import <PhotosUI/PhotosUI.h>
#import <UIKit/UIKit.h>
#else
#import <AppKit/AppKit.h>
#import <Quartz/Quartz.h>
#endif

@interface VisitMedia : NSObject <AVAudioRecorderDelegate, AVAudioPlayerDelegate
#if TARGET_OS_IOS
                                  ,
                                  UIDocumentPickerDelegate, PHPickerViewControllerDelegate, UIAdaptivePresentationControllerDelegate,
                                  UIImagePickerControllerDelegate, UINavigationControllerDelegate
#endif
                                  >
@property(copy) NSString *visit, *mode, *message, *playing, *captureField;
@property(strong) NSURL *recordingURL;
@property(copy) NSString *recordingPhoto;
@property(copy) NSDictionary *attachment;
@property(strong) NSURL *temporaryAttachment;
@property(strong) AVAudioRecorder *recorder;
@property(strong) AVAudioPlayer *player;
@property(copy) NSArray *photos, *clips;
@property(strong) NSMutableSet *transcribing;
@end

void reonic_transcribe(NSURL *audio, NSURL *sidecar, void (^done)(void));

@implementation VisitMedia
- (instancetype)init {
    if ((self = [super init])) {
        _mode = @"idle";
        _message = @"";
        _photos = @[];
        _clips = @[];
        _transcribing = [NSMutableSet set];
#if TARGET_OS_IOS
        [NSNotificationCenter.defaultCenter addObserver:self
                                               selector:@selector(audioInterrupted:)
                                                   name:AVAudioSessionInterruptionNotification
                                                 object:nil];
        [NSNotificationCenter.defaultCenter addObserver:self
                                               selector:@selector(saveOnBackground:)
                                                   name:UIApplicationDidEnterBackgroundNotification
                                                 object:nil];
#endif
    }
    return self;
}
- (NSURL *)folder {
    NSURL *base = [NSFileManager.defaultManager URLsForDirectory:NSApplicationSupportDirectory
                                                       inDomains:NSUserDomainMask]
                      .firstObject;
    return [[base URLByAppendingPathComponent:@"com.reonic.sitevisits"
                                  isDirectory:YES] URLByAppendingPathComponent:self.visit isDirectory:YES];
}
- (void)reload {
    NSFileManager *fs = NSFileManager.defaultManager;
    [fs createDirectoryAtURL:self.folder withIntermediateDirectories:YES attributes:nil error:NULL];
    NSArray *urls = [fs contentsOfDirectoryAtURL:self.folder
                      includingPropertiesForKeys:nil
                                         options:NSDirectoryEnumerationSkipsHiddenFiles
                                           error:NULL];
    NSMutableArray *photos = [NSMutableArray array], *clips = [NSMutableArray array];
    for (NSURL *url in urls) {
        if ([url.pathExtension isEqual:@"photo"]) {
            NSDictionary *meta =
                [NSDictionary dictionaryWithContentsOfURL:[url URLByAppendingPathComponent:@"info.plist"]];
            if (meta)
                [photos addObject:@{
                    @"id" : url.lastPathComponent,
                    @"name" : meta[@"name"],
                    @"field" : meta[@"field"] ?: @"",
                    @"preview" : [[url URLByAppendingPathComponent:@"preview.jpg"] path]
                }];
        } else if ([url.pathExtension isEqual:@"m4a"]) {
            AVAudioPlayer *probe = [[AVAudioPlayer alloc] initWithContentsOfURL:url error:NULL];
            if (probe) {
                NSTimeInterval time = url.lastPathComponent.longLongValue / 1000.0;
                NSString *created =
                    [NSDateFormatter localizedStringFromDate:[NSDate dateWithTimeIntervalSince1970:time]
                                                   dateStyle:NSDateFormatterMediumStyle
                                                   timeStyle:NSDateFormatterShortStyle];
                NSDictionary *text = [NSDictionary dictionaryWithContentsOfURL:[self transcriptURL:url]];
                [clips addObject:@{
                    @"id" : url.lastPathComponent,
                    @"duration" : @((NSInteger)probe.duration),
                    @"created" : created,
                    @"transcription" : [self.transcribing containsObject:url.lastPathComponent]
                        ? @"working"
                        : text[@"status"] ?: @"none",
                    @"lines" : text[@"lines"] ?: @[]
                }];
            }
        }
    }
    NSSortDescriptor *byID = [NSSortDescriptor sortDescriptorWithKey:@"id" ascending:YES];
    self.photos = [photos sortedArrayUsingDescriptors:@[ byID ]];
    self.clips = [clips sortedArrayUsingDescriptors:@[ byID ]];
}
- (NSURL *)transcriptURL:(NSURL *)audio {
    return [audio URLByAppendingPathExtension:@"transcript"];
}
- (void)transcribe:(NSString *)clip {
    if ([self.transcribing containsObject:clip])
        return;
    [self.transcribing addObject:clip];
    NSURL *audio = [self.folder URLByAppendingPathComponent:clip];
    reonic_transcribe(audio, [self transcriptURL:audio], ^{
        [self.transcribing removeObject:clip];
        [self reload];
    });
}
- (NSString *)uniqueID {
    return [NSString stringWithFormat:@"%013lld-%@", (long long)(NSDate.date.timeIntervalSince1970 * 1000),
                                      NSUUID.UUID.UUIDString];
}
- (void)idle:(NSString *)message {
    self.mode = @"idle";
    self.message = message ?: @"";
    self.playing = nil;
}
#if TARGET_OS_IOS
- (void)saveOnBackground:(NSNotification *)notification {
    dispatch_async(dispatch_get_main_queue(), ^{
        [self perform:@"stop" visit:self.visit item:@""];
    });
}
- (void)audioInterrupted:(NSNotification *)notification {
    if ([notification.userInfo[AVAudioSessionInterruptionTypeKey] unsignedIntegerValue] ==
        AVAudioSessionInterruptionTypeBegan)
        [self saveOnBackground:notification];
}
- (void)presentationControllerDidDismiss:(UIPresentationController *)controller {
    if ([self.mode isEqual:@"picking"])
        [self idle:@""];
}
- (UIViewController *)presenter {
    for (UIScene *scene in UIApplication.sharedApplication.connectedScenes) {
        if (![scene isKindOfClass:UIWindowScene.class] ||
            scene.activationState != UISceneActivationStateForegroundActive)
            continue;
        for (UIWindow *window in ((UIWindowScene *)scene).windows) {
            if (!window.isKeyWindow)
                continue;
            UIViewController *vc = window.rootViewController;
            while (vc.presentedViewController)
                vc = vc.presentedViewController;
            return vc;
        }
    }
    return nil;
}
#endif
// The original stays untouched beside a display-sized, orientation-correct JPEG.
- (BOOL)importPhoto:(NSURL *)source name:(NSString *)name folder:(NSURL *)folder {
    NSString *uid = [self uniqueID];
    NSFileManager *fs = NSFileManager.defaultManager;
    NSURL *staging = [folder URLByAppendingPathComponent:[@"." stringByAppendingString:uid]];
    if (![fs createDirectoryAtURL:staging withIntermediateDirectories:YES attributes:nil error:NULL])
        return NO;
    NSString *ext = source.pathExtension;
    NSURL *original = [staging
        URLByAppendingPathComponent:[@"original" stringByAppendingPathExtension:ext.length ? ext : @"image"]];
    BOOL ok = [fs copyItemAtURL:source toURL:original error:NULL];
    CGImageSourceRef input = ok ? CGImageSourceCreateWithURL((__bridge CFURLRef)original, NULL) : NULL;
    NSDictionary *options = @{
        (id)kCGImageSourceCreateThumbnailFromImageAlways : @YES,
        (id)kCGImageSourceCreateThumbnailWithTransform : @YES,
        (id)kCGImageSourceThumbnailMaxPixelSize : @2048
    };
    CGImageRef image =
        input ? CGImageSourceCreateThumbnailAtIndex(input, 0, (__bridge CFDictionaryRef)options) : NULL;
    if (input)
        CFRelease(input);
    NSURL *preview = [staging URLByAppendingPathComponent:@"preview.jpg"];
    CGImageDestinationRef output =
        image ? CGImageDestinationCreateWithURL((__bridge CFURLRef)preview,
                                                (__bridge CFStringRef)UTTypeJPEG.identifier, 1, NULL)
              : NULL;
    if (output)
        CGImageDestinationAddImage(output, image, NULL);
    ok = output && CGImageDestinationFinalize(output);
    if (output)
        CFRelease(output);
    if (image)
        CGImageRelease(image);
    ok =
        ok && [@{@"name" : name.length ? name : source.lastPathComponent, @"field" : self.captureField ?: @""}
                  writeToURL:[staging URLByAppendingPathComponent:@"info.plist"]
                  atomically:YES];
    ok = ok &&
         [fs moveItemAtURL:staging
                     toURL:[folder URLByAppendingPathComponent:[uid stringByAppendingPathExtension:@"photo"]]
                     error:NULL];
    if (!ok)
        [fs removeItemAtURL:staging error:NULL];
    return ok;
}
#if TARGET_OS_IOS
- (void)takePhoto {
    if (![UIImagePickerController isSourceTypeAvailable:UIImagePickerControllerSourceTypeCamera]) {
        [self idle:@"Camera unavailable. Use Photo library."];
        return;
    }
    self.mode = @"picking";
    [AVCaptureDevice requestAccessForMediaType:AVMediaTypeVideo completionHandler:^(BOOL granted) {
        dispatch_async(dispatch_get_main_queue(), ^{
            UIViewController *vc = [self presenter];
            if (!granted || !vc) {
                [self idle:granted ? @"The camera could not open." : @"Allow camera access in Settings or choose a saved photo."];
                return;
            }
            UIImagePickerController *camera = [UIImagePickerController new];
            camera.sourceType = UIImagePickerControllerSourceTypeCamera;
            camera.delegate = self;
            camera.modalPresentationStyle = UIModalPresentationFullScreen;
            [vc presentViewController:camera animated:YES completion:nil];
        });
    }];
}
- (void)imagePickerControllerDidCancel:(UIImagePickerController *)picker {
    [picker dismissViewControllerAnimated:YES completion:nil];
    [self idle:@""];
}
- (void)imagePickerController:(UIImagePickerController *)picker
        didFinishPickingMediaWithInfo:(NSDictionary<UIImagePickerControllerInfoKey, id> *)info {
    UIImage *photo = info[UIImagePickerControllerOriginalImage];
    [picker dismissViewControllerAnimated:YES completion:nil];
    NSURL *folder = self.folder;
    NSURL *url = [[NSURL fileURLWithPath:NSTemporaryDirectory()] URLByAppendingPathComponent:
        [[self uniqueID] stringByAppendingPathExtension:@"jpg"]];
    NSDateFormatter *formatter = [NSDateFormatter new];
    formatter.dateFormat = @"'IMG_'yyyyMMdd_HHmmss'.jpg'";
    NSString *name = [formatter stringFromDate:NSDate.date];
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        NSData *bytes = photo ? UIImageJPEGRepresentation(photo, 0.96) : nil;
        BOOL ok = [bytes writeToURL:url atomically:YES] && [self importPhoto:url name:name folder:folder];
        [NSFileManager.defaultManager removeItemAtURL:url error:NULL];
        dispatch_async(dispatch_get_main_queue(), ^{
            [self reload];
            [self idle:ok ? @"" : @"The photo could not be saved. Take it again."];
        });
    });
}
- (void)chooseCameraOrLibrary {
    UIViewController *vc = [self presenter];
    if (!vc || ![UIImagePickerController isSourceTypeAvailable:UIImagePickerControllerSourceTypeCamera]) {
        [self pick];
        return;
    }
    self.mode = @"picking";
    UIAlertController *sheet = [UIAlertController alertControllerWithTitle:nil message:nil
        preferredStyle:UIAlertControllerStyleActionSheet];
    [sheet addAction:[UIAlertAction actionWithTitle:@"Take photo" style:UIAlertActionStyleDefault
        handler:^(__unused UIAlertAction *action) { [self takePhoto]; }]];
    [sheet addAction:[UIAlertAction actionWithTitle:@"Photo library" style:UIAlertActionStyleDefault
        handler:^(__unused UIAlertAction *action) { [self pick]; }]];
    [sheet addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel
        handler:^(__unused UIAlertAction *action) { [self idle:@""]; }]];
    sheet.popoverPresentationController.sourceView = vc.view;
    sheet.popoverPresentationController.sourceRect = CGRectMake(CGRectGetMidX(vc.view.bounds), CGRectGetMaxY(vc.view.bounds) - 72, 1, 1);
    [vc presentViewController:sheet animated:YES completion:nil];
    sheet.presentationController.delegate = self;
}
#else
- (void)takePhoto {
    self.mode = @"picking";
    [AVCaptureDevice requestAccessForMediaType:AVMediaTypeVideo completionHandler:^(BOOL granted) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (!granted || ![AVCaptureDevice defaultDeviceWithMediaType:AVMediaTypeVideo]) {
                [self idle:@"Camera unavailable. Choose Upload → Gallery."];
                return;
            }
            IKPictureTaker *picker = IKPictureTaker.pictureTaker;
            [picker setInputImage:nil];
            [picker setMirroring:NO];
            [picker setValue:@NO forKey:IKPictureTakerAllowsFileChoosingKey];
            [picker setValue:@NO forKey:IKPictureTakerShowRecentPictureKey];
            [picker setValue:@NO forKey:IKPictureTakerUpdateRecentPictureKey];
            [picker setValue:@NO forKey:IKPictureTakerAllowsEditingKey];
            [picker setValue:@"Take a photo for this visit" forKey:IKPictureTakerInformationalTextKey];
            [picker beginPictureTakerWithDelegate:self
                didEndSelector:@selector(cameraDidEnd:returnCode:contextInfo:) contextInfo:NULL];
        });
    }];
}
- (void)cameraDidEnd:(IKPictureTaker *)picker returnCode:(NSInteger)result contextInfo:(void *)context {
    if (result != NSModalResponseOK || !picker.outputImage) {
        [self idle:@""];
        return;
    }
    NSBitmapImageRep *image = [NSBitmapImageRep imageRepWithData:picker.outputImage.TIFFRepresentation];
    NSData *bytes = [image representationUsingType:NSBitmapImageFileTypeJPEG properties:@{NSImageCompressionFactor: @0.96}];
    NSURL *url = [[NSURL fileURLWithPath:NSTemporaryDirectory()] URLByAppendingPathComponent:
        [[self uniqueID] stringByAppendingPathExtension:@"jpg"]];
    BOOL ok = [bytes writeToURL:url atomically:YES] && [self importPhoto:url name:url.lastPathComponent folder:self.folder];
    [NSFileManager.defaultManager removeItemAtURL:url error:NULL];
    [self reload];
    [self idle:ok ? @"" : @"The photo could not be saved. Take it again."];
}
#endif
- (void)pick {
    self.mode = @"picking";
#if TARGET_OS_IOS
    UIViewController *vc = [self presenter];
    if (!vc) {
        [self idle:@"The photo library could not open."];
        return;
    }
    PHPickerConfiguration *config = [PHPickerConfiguration new];
    config.filter = PHPickerFilter.imagesFilter;
    config.selectionLimit = self.captureField.length ? 1 : 0;
    PHPickerViewController *picker = [[PHPickerViewController alloc] initWithConfiguration:config];
    picker.delegate = self;
    [vc presentViewController:picker animated:YES completion:nil];
    picker.presentationController.delegate = self;
#else
    NSOpenPanel *panel = NSOpenPanel.openPanel;
    panel.allowedContentTypes = @[ UTTypeImage ];
    panel.allowsMultipleSelection = !self.captureField.length;
    NSURL *folder = self.folder;
    [panel beginWithCompletionHandler:^(NSModalResponse result) {
        NSArray *urls = result == NSModalResponseOK ? panel.URLs : @[];
        dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
            BOOL ok = YES;
            for (NSURL *url in urls)
                if (![self importPhoto:url name:url.lastPathComponent folder:folder])
                    ok = NO;
            dispatch_async(dispatch_get_main_queue(), ^{
                [self reload];
                [self idle:ok ? @"" : @"Some photos could not be added."];
            });
        });
    }];
#endif
}
#if TARGET_OS_IOS
- (void)picker:(PHPickerViewController *)picker didFinishPicking:(NSArray<PHPickerResult *> *)results {
    [picker dismissViewControllerAnimated:YES completion:nil];
    if (!results.count) {
        [self idle:@""];
        return;
    }
    NSURL *folder = self.folder;
    dispatch_group_t group = dispatch_group_create();
    __block BOOL allSaved = YES;
    for (PHPickerResult *result in results) {
        NSItemProvider *provider = result.itemProvider;
        dispatch_group_enter(group);
        [provider loadFileRepresentationForTypeIdentifier:UTTypeImage.identifier
                                        completionHandler:^(NSURL *url, NSError *error) {
                                            BOOL saved = !error && url &&
                                                         [self importPhoto:url
                                                                      name:provider.suggestedName
                                                                    folder:folder];
                                            dispatch_async(dispatch_get_main_queue(), ^{
                                                if (!saved)
                                                    allSaved = NO;
                                                dispatch_group_leave(group);
                                            });
                                        }];
    }
    dispatch_group_notify(group, dispatch_get_main_queue(), ^{
        [self reload];
        [self idle:allSaved ? @"" : @"Some photos could not be added."];
    });
}
#endif
- (void)attachDocument:(NSURL *)url {
    if (!url) {
        [self idle:@""];
        return;
    }
    self.mode = @"saving";
    self.captureField = @"";
    NSURL *folder = self.folder;
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        BOOL scoped = [url startAccessingSecurityScopedResource];
        if ([[UTType typeWithFilenameExtension:url.pathExtension] conformsToType:UTTypeImage]) {
            BOOL imported = [self importPhoto:url name:url.lastPathComponent folder:folder];
            if (scoped) [url stopAccessingSecurityScopedResource];
            dispatch_async(dispatch_get_main_queue(), ^{
                [self reload];
                [self idle:imported ? @"" : @"Unable to read this photo."];
            });
            return;
        }
        NSNumber *size = nil;
        [url getResourceValue:&size forKey:NSURLFileSizeKey error:NULL];
        NSURL *copy = [[NSURL fileURLWithPath:NSTemporaryDirectory()] URLByAppendingPathComponent:NSUUID.UUID.UUIDString];
        BOOL large = size.longLongValue > 50 * 1024 * 1024;
        BOOL ok = !large && [NSFileManager.defaultManager copyItemAtURL:url toURL:copy error:NULL];
        if (scoped) [url stopAccessingSecurityScopedResource];
        dispatch_async(dispatch_get_main_queue(), ^{
            if (ok) {
                self.temporaryAttachment = copy;
                self.attachment = @{@"name":url.lastPathComponent, @"preview":copy.path, @"photo":@""};
            }
            [self idle:ok ? @"" : large ? @"Choose a file under 50 MB." : @"Unable to read this file."];
        });
    });
}

- (void)pickDocument {
    self.mode = @"picking";
    NSArray *types = @[UTTypeImage, UTTypePDF, UTTypeText, UTTypeJSON, UTTypeAudio, UTTypeMPEG4Movie, [UTType typeWithFilenameExtension:@"webm"]];
#if TARGET_OS_IOS
    UIViewController *vc = [self presenter];
    if (!vc) {
        [self idle:@"Files could not open."];
        return;
    }
    UIDocumentPickerViewController *picker = [[UIDocumentPickerViewController alloc]
        initForOpeningContentTypes:types asCopy:YES];
    picker.delegate = self;
    [vc presentViewController:picker animated:YES completion:nil];
    picker.presentationController.delegate = self;
#else
    NSOpenPanel *panel = NSOpenPanel.openPanel;
    panel.allowedContentTypes = types;
    [panel beginWithCompletionHandler:^(NSModalResponse result) {
        [self attachDocument:result == NSModalResponseOK ? panel.URL : nil];
    }];
#endif
}
#if TARGET_OS_IOS
- (void)documentPicker:(UIDocumentPickerViewController *)controller didPickDocumentsAtURLs:(NSArray<NSURL *> *)urls {
    [self attachDocument:urls.firstObject];
}
- (void)documentPickerWasCancelled:(UIDocumentPickerViewController *)controller {
    [self idle:@""];
}
#endif

- (void)record {
    self.mode = @"requesting";
    [AVCaptureDevice
        requestAccessForMediaType:AVMediaTypeAudio
                completionHandler:^(BOOL granted) {
                    dispatch_async(dispatch_get_main_queue(), ^{
                        if (!granted) {
                            [self idle:@"Allow microphone access in Settings to record a visit."];
                            return;
                        }
                        NSError *error = nil;
#if TARGET_OS_IOS
                        AVAudioSession *session = AVAudioSession.sharedInstance;
                        if (![session setCategory:AVAudioSessionCategoryPlayAndRecord
                                      withOptions:AVAudioSessionCategoryOptionDefaultToSpeaker
                                            error:&error] ||
                            ![session setActive:YES error:&error]) {
                            [self idle:error.localizedDescription];
                            return;
                        }
#endif
                        NSString *uid = [self uniqueID];
                        self.recordingURL = [self.folder
                            URLByAppendingPathComponent:[uid stringByAppendingPathExtension:@"m4a"]];
                        NSURL *temporary = [self.folder
                            URLByAppendingPathComponent:[@"."
                                                            stringByAppendingString:self.recordingURL
                                                                                        .lastPathComponent]];
                        self.recorder =
                            [[AVAudioRecorder alloc] initWithURL:temporary
                                                        settings:@{
                                                            AVFormatIDKey : @(kAudioFormatMPEG4AAC),
                                                            AVSampleRateKey : @44100,
                                                            AVNumberOfChannelsKey : @1,
                                                            AVEncoderBitRateKey : @64000
                                                        }
                                                           error:&error];
                        self.recorder.delegate = self;
                        if ([self.recorder record])
                            self.mode = @"recording";
                        else
                            [self finishRecording:NO];
                    });
                }];
}
- (void)finishRecording:(BOOL)success {
    NSURL *from = self.recorder.url;
    self.recorder = nil;
    BOOL saved = success && from &&
                 [NSFileManager.defaultManager moveItemAtURL:from toURL:self.recordingURL error:NULL];
#if TARGET_OS_IOS
    [AVAudioSession.sharedInstance setActive:NO
                                 withOptions:AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation
                                       error:NULL];
#endif
    // Recognition starts only after the recording is safely in place, and never blocks it.
    if (saved)
        [self transcribe:self.recordingURL.lastPathComponent];
    [self reload];
    if (saved && self.recordingPhoto.length) {
        [self.recordingPhoto writeToURL:[self.recordingURL URLByAppendingPathExtension:@"context"]
                             atomically:YES encoding:NSUTF8StringEncoding error:NULL];
    }
    if (saved) {
        self.attachment = @{@"name":self.recordingURL.lastPathComponent, @"preview":self.recordingURL.path,
                             @"photo":self.recordingPhoto ?: @""};
    }
    self.recordingPhoto = nil;
    [self idle:saved ? @"" : @"The recording could not be saved."];
}
- (void)audioRecorderDidFinishRecording:(AVAudioRecorder *)recorder successfully:(BOOL)flag {
    if (recorder == self.recorder)
        [self finishRecording:flag];
}
- (void)audioRecorderEncodeErrorDidOccur:(AVAudioRecorder *)recorder error:(NSError *)error {
    if (recorder == self.recorder)
        [self finishRecording:NO];
}
- (void)audioPlayerDidFinishPlaying:(AVAudioPlayer *)player successfully:(BOOL)flag {
    self.player = nil;
    [self idle:flag ? @"" : @"Playback stopped."];
}
- (void)perform:(NSString *)action visit:(NSString *)visit item:(NSString *)item {
    if ([action isEqual:@"stop"]) {
        if ([self.mode isEqual:@"recording"]) {
            self.mode = @"saving";
            [self.recorder stop];
        } else if ([self.mode isEqual:@"playing"]) {
            [self.player stop];
            self.player = nil;
            [self idle:@""];
        }
        return;
    }
    if (![self.mode isEqual:@"idle"])
        return;
    self.message = @"";
    if ([action isEqual:@"load"]) {
        self.visit = visit;
        [NSUserDefaults.standardUserDefaults setObject:visit forKey:@"reonic-current-visit" REONIC_VISIT_SUFFIX];
        [self reload];
        return;
    }
    if (![visit isEqual:self.visit])
        return;
    if ([action isEqual:@"photos"] || [action isEqual:@"photo-library"] || [action isEqual:@"camera"]) {
        self.captureField = item;
        if ([action isEqual:@"camera"]) [self takePhoto];
#if TARGET_OS_IOS
        else if ([action isEqual:@"photos"]) [self chooseCameraOrLibrary];
#endif
        else [self pick];
    }
    if ([action isEqual:@"transcribe"] && [[self.clips valueForKey:@"id"] containsObject:item])
        [self transcribe:item];
    if ([action isEqual:@"document"]) [self pickDocument];
    if ([action isEqual:@"consume"]) {
        self.attachment = nil;
        if (self.temporaryAttachment)
            [NSFileManager.defaultManager removeItemAtURL:self.temporaryAttachment error:NULL];
        self.temporaryAttachment = nil;
    }
    if ([action isEqual:@"share-recording"] && [[self.clips valueForKey:@"id"] containsObject:item]) {
        NSURL *url = [self.folder URLByAppendingPathComponent:item];
        NSString *context = [NSString stringWithContentsOfURL:[url URLByAppendingPathExtension:@"context"]
                                                    encoding:NSUTF8StringEncoding error:NULL];
        self.attachment = @{@"name":item, @"preview":url.path, @"photo":context ?: @""};
    }
    if ([action isEqual:@"record"]) {
        self.recordingPhoto = item;
        [self record];
    }
    NSTimeInterval start = 0;
    if ([action isEqual:@"play-at"]) {
        NSRange slash = [item rangeOfString:@"/"];
        if (slash.location == NSNotFound || slash.location == 0) return;
        start = [[item substringToIndex:slash.location] doubleValue];
        item = [item substringFromIndex:slash.location + 1];
        action = @"play";
    }
    if ([action isEqual:@"play"] && [[self.clips valueForKey:@"id"] containsObject:item]) {
        self.player =
            [[AVAudioPlayer alloc] initWithContentsOfURL:[self.folder URLByAppendingPathComponent:item]
                                                   error:NULL];
        self.player.delegate = self;
        if (start > 0 && start < self.player.duration) self.player.currentTime = start;
        if ([self.player play]) {
            self.playing = item;
            self.mode = @"playing";
        } else
            [self idle:@"Unable to play this recording."];
    }
}
@end

static VisitMedia *shared(void) {
    static VisitMedia *media;
    if (!media)
        media = [VisitMedia new];
    return media;
}

bool reonic_share_draft(const unsigned char *bytes, size_t length, double x, double y) {
    NSString *text = [[NSString alloc] initWithBytes:bytes length:length encoding:NSUTF8StringEncoding];
    if (!text.length)
        return false;
#if TARGET_OS_IOS
    UIViewController *presenter = [shared() presenter];
    if (!presenter.view.window || [presenter isKindOfClass:UIActivityViewController.class])
        return false;
    UIActivityViewController *sheet =
        [[UIActivityViewController alloc] initWithActivityItems:@[ text ] applicationActivities:nil];
    // On iPad the popover needs an anchor in the presenting view.
    sheet.popoverPresentationController.sourceView = presenter.view;
    sheet.popoverPresentationController.sourceRect = CGRectMake(x, y, 1, 1);
    [presenter presentViewController:sheet animated:YES completion:nil];
#else
    NSView *view = NSApp.keyWindow.contentView;
    if (!view)
        return false;
    NSRect anchor = NSMakeRect(x, view.isFlipped ? y : NSHeight(view.bounds) - y, 1, 1);
    // Let GPUI finish handling the click before AppKit starts tracking the picker.
    dispatch_async(dispatch_get_main_queue(), ^{
        NSSharingServicePicker *picker = [[NSSharingServicePicker alloc] initWithItems:@[ text ]];
        [picker showRelativeToRect:anchor ofView:view preferredEdge:NSRectEdgeMinY];
    });
#endif
    return true;
}

void reonic_media_action(const char *action, const char *visit, const char *item) {
    [shared() perform:@(action) visit:@(visit) item:@(item)];
}
char *reonic_media_snapshot(void) {
    VisitMedia *media = shared();
    NSDictionary *state = @{
        @"mode" : media.mode,
        @"message" : media.message,
        @"photos" : media.photos,
        @"attachment" : media.attachment ?: NSNull.null,
        @"clips" : media.clips,
        @"playing" : media.playing ?: @"",
        @"seconds" : @((NSInteger)(media.recorder.currentTime + media.player.currentTime))
    };
    NSData *json = [NSJSONSerialization dataWithJSONObject:state options:0 error:NULL];
    return strdup([[[NSString alloc] initWithData:json encoding:NSUTF8StringEncoding] UTF8String]);
}
void reonic_media_free(char *value) { free(value); }

char *reonic_preferred_visit(void) {
    return strdup(
        ([NSUserDefaults.standardUserDefaults stringForKey:@"reonic-current-visit" REONIC_VISIT_SUFFIX] ?: @"").UTF8String);
}
