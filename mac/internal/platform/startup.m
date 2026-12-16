#import <AppKit/AppKit.h>
#include "bridge.h"

static NSString *launchText(NSString *key) {
    return [NSBundle.mainBundle localizedStringForKey:key value:nil table:nil];
}

static NSTextField *launchLabel(NSFont *font, NSColor *color) {
    NSTextField *label = [NSTextField labelWithString:@""];
    label.font = font;
    label.textColor = color;
    label.lineBreakMode = NSLineBreakByTruncatingTail;
    return label;
}

@interface MovieProgress : NSObject
@property(atomic) BOOL cancelled;
@property(nonatomic) BOOL finished;
@property(nonatomic) BOOL presenting;
@property(nonatomic) NSTimeInterval began;
@property(nonatomic) NSTimeInterval changed;
@property(nonatomic) long long sent;
@property(nonatomic,copy) NSString *filename;
@property(nonatomic,copy) NSString *stage;
@property(nonatomic,strong) NSPanel *panel;
@property(nonatomic,strong) NSTextField *movie;
@property(nonatomic,strong) NSTextField *status;
@property(nonatomic,strong) NSTextField *detail;
@property(nonatomic,strong) NSProgressIndicator *bar;
@property(nonatomic,strong) NSTimer *timer;
@end

@implementation MovieProgress
- (instancetype)initWithFilename:(NSString *)filename {
    self = [super init];
    if (self) {
        _filename = [[filename componentsSeparatedByCharactersInSet:NSCharacterSet.newlineCharacterSet]
                     componentsJoinedByString:@" "];
        _stage = @"preparing_video";
        _began = NSProcessInfo.processInfo.systemUptime;
        _changed = _began;
    }
    return self;
}

- (void)buildPanel {
    NSWindowStyleMask style = NSWindowStyleMaskTitled | NSWindowStyleMaskNonactivatingPanel |
                              NSWindowStyleMaskFullSizeContentView;
    NSPanel *panel = [[NSPanel alloc] initWithContentRect:NSMakeRect(0,0,420,132)
        styleMask:style backing:NSBackingStoreBuffered defer:NO];
    self.panel = panel;
    panel.title = launchText(@"app_name");
    panel.titleVisibility = NSWindowTitleHidden;
    panel.titlebarAppearsTransparent = YES;
    panel.hidesOnDeactivate = NO;
    panel.movableByWindowBackground = YES;
    panel.releasedWhenClosed = NO;
    panel.level = NSFloatingWindowLevel;
    panel.becomesKeyOnlyIfNeeded = YES;
    panel.collectionBehavior = NSWindowCollectionBehaviorMoveToActiveSpace | NSWindowCollectionBehaviorFullScreenAuxiliary;
    NSView *body = panel.contentView;
    NSImageView *icon = [[NSImageView alloc] initWithFrame:NSMakeRect(16,72,48,48)];
    icon.image = NSApplication.sharedApplication.applicationIconImage;
    icon.accessibilityElement = NO;
    [body addSubview:icon];

    self.movie = launchLabel([NSFont systemFontOfSize:15 weight:NSFontWeightSemibold],NSColor.labelColor);
    self.movie.frame = NSMakeRect(74,94,326,21);
    self.movie.lineBreakMode = NSLineBreakByTruncatingMiddle;
    self.movie.stringValue = self.filename;
    self.movie.toolTip = self.filename;
    [body addSubview:self.movie];

    self.status = launchLabel([NSFont systemFontOfSize:13],NSColor.labelColor);
    self.status.frame = NSMakeRect(74,73,326,19);
    [body addSubview:self.status];

    self.bar = [[NSProgressIndicator alloc] initWithFrame:NSMakeRect(20,54,380,10)];
    self.bar.style = NSProgressIndicatorStyleBar;
    self.bar.indeterminate = YES;
    self.bar.displayedWhenStopped = YES;
    self.bar.accessibilityElement = NO;
    [body addSubview:self.bar];

    NSButton *stop = [NSButton buttonWithTitle:launchText(@"cancel") target:self action:@selector(cancel:)];
    stop.keyEquivalent = @"\033";
    [stop sizeToFit];
    CGFloat width = MAX(88, NSWidth(stop.frame));
    stop.frame = NSMakeRect(406-width,9,width,32);
    [body addSubview:stop];
    panel.initialFirstResponder = stop;
    self.detail = launchLabel([NSFont monospacedDigitSystemFontOfSize:12 weight:NSFontWeightRegular],
                              NSColor.secondaryLabelColor);
    self.detail.frame = NSMakeRect(20,17,370-width,18);
    [body addSubview:self.detail];
    [self refreshAt:NSProcessInfo.processInfo.systemUptime];
}

- (void)refreshAt:(NSTimeInterval)now {
    if (!self.panel || !self.stage.length || self.finished) return;
    NSInteger elapsed = (NSInteger)MAX(0,now-self.began);
    NSString *clock = [NSString stringWithFormat:@"%ld:%02ld",(long)(elapsed/60),(long)(elapsed%60)];
    NSTimeInterval idle = now-self.changed;
    BOOL delayed = idle >= 5;
    NSString *status = launchText(self.sent > 0 && idle >= 1 ? @"waiting_frame" : self.stage);
    if (![self.status.stringValue isEqualToString:status]) {
        self.status.stringValue = status;
        self.status.toolTip = status;
        if (self.panel.visible) NSAccessibilityPostNotification(self.status,NSAccessibilityValueChangedNotification);
    }
    NSMutableArray<NSString *> *parts = [NSMutableArray arrayWithObject:clock];
    if (self.sent>0) {
        [parts addObject:[NSByteCountFormatter stringFromByteCount:self.sent countStyle:NSByteCountFormatterCountStyleFile]];
    }
    if (delayed) [parts addObject:launchText(@"waiting_progress")];
    self.detail.textColor = delayed ? NSColor.labelColor : NSColor.secondaryLabelColor;
    self.detail.stringValue = [parts componentsJoinedByString:@"  ·  "];
    self.detail.toolTip = self.detail.stringValue;
    if (delayed || NSWorkspace.sharedWorkspace.accessibilityDisplayShouldReduceMotion) {
        [self.bar stopAnimation:nil];
    } else if (self.presenting) {
        [self.bar startAnimation:nil];
    }
}

- (void)updateStage:(NSString *)stage sent:(long long)sent {
    if (self.finished || self.cancelled) return;
    self.stage = stage;
    self.sent = sent;
    self.changed = NSProcessInfo.processInfo.systemUptime;
    if (!stage.length) {
        [self.panel orderOut:nil];
        return;
    }
    [self refreshAt:self.changed];
    if (self.presenting && !self.panel.visible) [self.panel orderFrontRegardless];
}

- (void)present {
    if (self.finished || self.cancelled) return;
    [self buildPanel];
    NSScreen *screen = NSScreen.mainScreen;
    NSRect visible = screen.visibleFrame;
    NSRect frame = self.panel.frame;
    [self.panel setFrameTopLeftPoint:NSMakePoint(NSMaxX(visible)-NSWidth(frame)-20,NSMaxY(visible)-20)];
    self.presenting = YES;
    [self refreshAt:NSProcessInfo.processInfo.systemUptime];
    if (self.stage.length) [self.panel orderFrontRegardless];
    __weak MovieProgress *weakSelf = self;
    self.timer = [NSTimer scheduledTimerWithTimeInterval:0.5 repeats:YES block:^(NSTimer *timer) {
        MovieProgress *item = weakSelf;
        if (!item) [timer invalidate];
        [item refreshAt:NSProcessInfo.processInfo.systemUptime];
    }];
}

- (void)finish {
    self.finished = YES;
    [self.timer invalidate];
    [self.bar stopAnimation:nil];
    [self.panel orderOut:nil];
    [self.panel close];
    self.panel = nil;
}

- (void)cancel:(id)sender {
    self.cancelled = YES;
    [self finish];
}
@end

static MovieProgress *currentLaunch;

void *beginLaunchProgress(const char *filename) {
    @autoreleasepool {
        MovieProgress *item = [[MovieProgress alloc] initWithFilename:@(filename)];
        dispatch_async(dispatch_get_main_queue(), ^{
            [currentLaunch finish];
            currentLaunch = item;
            dispatch_after(dispatch_time(DISPATCH_TIME_NOW, 150*NSEC_PER_MSEC),dispatch_get_main_queue(), ^{
                [item present];
            });
        });
        return (__bridge_retained void *)item;
    }
}

void setLaunchProgress(void *handle, const char *stage, long long sent) {
    @autoreleasepool {
        MovieProgress *item = (__bridge MovieProgress *)handle;
        NSString *key = @(stage);
        dispatch_async(dispatch_get_main_queue(), ^{
            [item updateStage:key sent:sent];
        });
    }
}

int launchCancelled(void *handle) {
    return ((__bridge MovieProgress *)handle).cancelled;
}

void endLaunchProgress(void *handle) {
    MovieProgress *item = (__bridge_transfer MovieProgress *)handle;
    dispatch_async(dispatch_get_main_queue(), ^{
        [item finish];
        if (currentLaunch==item) currentLaunch = nil;
    });
}
