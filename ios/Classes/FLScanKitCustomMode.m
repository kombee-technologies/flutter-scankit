//
//  FLScanKitCustomMode.m
//  flutter_scankit
//
//  Created by bruce on 2023/9/3.
//

#import "FLScanKitCustomMode.h"
#import "FLScanKitUtilities.h"

/// Scan view controllers currently owned by a live mode. The SDK camera ([ScanCamera getInstance])
/// is a process-wide singleton, so it may only be stopped once the last scan view goes away.
static NSInteger sLiveScanViewCount = 0;

@implementation FLScanKitCustomMode{
    FlutterEventChannel *_eventChannel;
    FlutterEventSink _eventSink;
    UIImagePickerController *_imagePickerController;
}

- (void)setScanViewController:(HmsCustomScanViewController *)scanViewController {
    if (_scanViewController == scanViewController) return;
    if (_scanViewController == nil) {
        sLiveScanViewCount++;
    } else if (scanViewController == nil) {
        sLiveScanViewCount--;
    }
    _scanViewController = scanViewController;
}


-(instancetype)initWithMessenger:(NSObject<FlutterBinaryMessenger>*)messenger
                          viewId:(NSNumber*)vId{
    self = [super init];
    if(self){
        NSString *channelName = [NSString stringWithFormat:@"xyz.bczl.scankit/embedded/result/%@", vId];
        _eventChannel = [FlutterEventChannel eventChannelWithName:channelName binaryMessenger:messenger];
        [_eventChannel setStreamHandler:self];
    }
    return self;
}

- (FlutterError* _Nullable)onListenWithArguments:(id _Nullable)arguments
                                       eventSink:(FlutterEventSink)events{
    _eventSink = events;
    return nil;
}

- (FlutterError* _Nullable)onCancelWithArguments:(id _Nullable)arguments{
    _eventSink = nil;
    return nil;
}

- (nullable NSNumber *)getLightStatusAndError:(FlutterError * _Nullable __autoreleasing * _Nonnull)error {
    AVCaptureDevice *flashLight =
        [AVCaptureDevice defaultDeviceWithMediaType:AVMediaTypeVideo];
    
    return [NSNumber numberWithBool:[flashLight isTorchActive]];
}


- (void)pickPhotoAndError:(FlutterError * _Nullable __autoreleasing * _Nonnull)error {
    if (_imagePickerController == nil) {
        _imagePickerController = [[UIImagePickerController alloc] init];
        _imagePickerController.delegate = self;
        _imagePickerController.allowsEditing = NO;
        _imagePickerController.sourceType = UIImagePickerControllerSourceTypePhotoLibrary;
        _imagePickerController.modalPresentationStyle = UIModalPresentationOverFullScreen;
    }
    // Presenting a controller that is already on screen throws (fatal), e.g. on a double tap.
    if (_imagePickerController.presentingViewController != nil || _imagePickerController.isBeingPresented) {
        return;
    }
    UIViewController *root = [self topViewControler];
    if (root.isBeingDismissed) {
        root = root.presentingViewController;
    }
    if (root == nil) {
        NSLog(@"FLScanKitCustomMode: no view controller to present the photo picker from");
        return;
    }
    [root presentViewController:_imagePickerController animated:YES completion:nil];
}

- (void)switchLightAndError:(FlutterError * _Nullable __autoreleasing * _Nonnull)error {
    AVCaptureDevice *flashLight =
        [AVCaptureDevice defaultDeviceWithMediaType:AVMediaTypeVideo];
    
    if ([flashLight isTorchAvailable] &&
        [flashLight isTorchModeSupported:AVCaptureTorchModeOn]){
        BOOL success = [flashLight lockForConfiguration:nil];
        if (success){
            if ([flashLight isTorchActive]){
                [flashLight setTorchMode:AVCaptureTorchModeOff];
            }else{
                [flashLight setTorchMode:AVCaptureTorchModeOn];
            }
            [flashLight unlockForConfiguration];
        }
    }
}

- (void)imagePickerController:(UIImagePickerController *)picker didFinishPickingMediaWithInfo:(NSDictionary<NSString *,id> *)info{
    UIImage *image = [info objectForKey:UIImagePickerControllerOriginalImage];
    [picker dismissViewControllerAnimated:YES completion:nil];
    if (image == nil) {
        [self sendEvent:nil];
        return;
    }

    // Decode off the main thread: large photos can take long enough to freeze the UI.
    int formatType = self.scanFormatType;
    __weak typeof(self) weakSelf = self;
    dispatch_async(dispatch_get_global_queue(QOS_CLASS_USER_INITIATED, 0), ^{
        HmsScanOptions *options = [[HmsScanOptions alloc] initWithScanFormatType:formatType Photo:true];
        NSDictionary *dic = [HmsBitMap bitMapForImage:image withOptions:options];
        dispatch_async(dispatch_get_main_queue(), ^{
            [weakSelf sendEvent:dic];
        });
    });
}

- (void)imagePickerControllerDidCancel:(UIImagePickerController *)picker{
    [picker dismissViewControllerAnimated:YES completion:nil];
}

- (void)customizedScanDelegateForResult:(NSDictionary *)resultDic{
    __weak typeof(self) weakSelf = self;
    dispatch_async(dispatch_get_main_queue(), ^{
        [weakSelf sendEvent:resultDic];
    });
}

-(void)sendEvent:(nullable NSDictionary *)resultDic{
    if(_eventSink == nil){
        return;
    }

    // NSDictionary literals throw on nil values, so build the result defensively.
    // An empty value is decoded by Dart as an empty ScanResult ("no code found").
    NSMutableDictionary *scanResult = [NSMutableDictionary dictionary];
    id text = resultDic[@"text"];
    if ([text isKindOfClass:[NSString class]]) {
        scanResult[@"originalValue"] = text;
        id format = resultDic[@"formatValue"];
        NSNumber *type = (format != nil) ? getFormatDict()[format] : nil;
        if (type != nil) {
            scanResult[@"scanType"] = type;
        }
    }

    _eventSink(@{
        @"event":@0,
        @"value":scanResult
    });
}

- (UIViewController *)topViewControler{
    UIViewController *root = nil;
    if (@available(iOS 13.0, *)) {
        for (UIScene *scene in [UIApplication sharedApplication].connectedScenes) {
            if (scene.activationState != UISceneActivationStateForegroundActive ||
                ![scene isKindOfClass:[UIWindowScene class]]) {
                continue;
            }
            for (UIWindow *window in ((UIWindowScene *)scene).windows) {
                if (window.isKeyWindow) {
                    root = window.rootViewController;
                    break;
                }
            }
            if (root != nil) break;
        }
    }
    if (root == nil) {
        root = [UIApplication sharedApplication].delegate.window.rootViewController;
    }
    while (root.presentedViewController) {
        root = root.presentedViewController;
    }
    return root;
}

-(void)dispose{
    [_eventChannel setStreamHandler:nil];
    _eventSink = nil;

    HmsCustomScanViewController *vc = self.scanViewController;
    if (vc != nil) {
        vc.customizedScanDelegate = nil;
        [vc pauseContinuouslyScan];
        self.scanViewController = nil;
        // The view controller is never in a VC hierarchy, so its viewWillDisappear (which suspends
        // the camera) never runs, and its dealloc does not stop the camera either. backAction is the
        // SDK's public call that stops the shared camera. With no parent and nothing presented, its
        // dismissal step does nothing. Skip it while another scan view is still live, so we don't
        // stop that view's camera (e.g. a fast pop/push between scan screens).
        if (sLiveScanViewCount == 0) {
            [vc backAction];
        }
    }
    if(self.view !=nil){
        [self.view removeFromSuperview];
        self.view = nil;
    }
    if (_imagePickerController != nil) {
        _imagePickerController.delegate = nil;
        _imagePickerController = nil;
    }
}

@end
