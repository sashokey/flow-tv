#import <AppKit/AppKit.h>
#import "../QuickAction/Action.m"
#import "../internal/platform/startup.m"

@interface WindowlessApp : NSObject
@property(nonatomic) NSInteger exits;
@end
@implementation WindowlessApp
- (void)activate { abort(); }
- (void)terminate:(id)sender {
    NSCAssert(NSThread.isMainThread, @"termination off main thread");
    self.exits++;
}
@end

static WindowlessApp *probe;
#define NSApp probe
#import "../internal/platform/application.m"
#undef NSApp

static void drain(void) {
    [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.04]];
}

static int startup(void) {
    [NSApplication sharedApplication];
    NSString *movie=@"A long film with a title ミ and spaces #1.mkv";
    MovieProgress *progress=[[MovieProgress alloc] initWithFilename:movie];
    [progress buildPanel];
    [progress updateStage:@"opening_player" sent:0];
    if (progress.panel.visible || progress.panel.canBecomeMainWindow) return 20;
    if (![progress.movie.stringValue isEqualToString:movie]) return 21;
    [progress refreshAt:progress.changed+6];
    if (![progress.detail.stringValue containsString:launchText(@"waiting_progress")]) return 22;
    [progress updateStage:@"sending_video" sent:1048576];
    [progress refreshAt:progress.changed+0.5];
    if (![progress.status.stringValue isEqualToString:launchText(@"sending_video")]) return 27;
    [progress refreshAt:progress.changed+2];
    if (![progress.status.stringValue isEqualToString:launchText(@"waiting_frame")]) return 28;
    if ([progress.detail.stringValue containsString:launchText(@"waiting_progress")] ||
        ![progress.detail.stringValue containsString:[NSByteCountFormatter stringFromByteCount:1048576
             countStyle:NSByteCountFormatterCountStyleFile]]) return 23;
    if (progress.cancelled || progress.panel.visible) return 24;
    [progress cancel:nil];
    if (!progress.cancelled || progress.panel.visible) return 25;
    [progress updateStage:@"opening_player" sent:0];
    if (progress.panel.visible) return 26;
    [progress finish];
    return 0;
}

static int sender(void) {
    int status=startup();
    if (status) return status;
    probe = [WindowlessApp new];
    prepareApplication();
    NSURL *later = [NSURL fileURLWithPath:@"/a/Episode 10.mkv"];
    NSURL *earlier = [NSURL fileURLWithPath:@"/z/Episode 2 #ミ\n.mkv"];
    [application application:NSApplication.sharedApplication openURLs:@[later,earlier]];
    char *selection = nextSelection();
    NSString *expected = [NSString stringWithFormat:@"%@\n%@",earlier.absoluteString,later.absoluteString];
    BOOL ordered = [@(selection) isEqualToString:expected] && application.pending == 1;
    free(selection);
    if (!ordered) return 29;
    void *first = beginActivity();
    finishSelection();
    drain();
    if (probe.exits) return 1;
    [application enqueue:@"next"];
    endActivity(first);
    drain();
    if (probe.exits) return 2;
    free(nextSelection());
    void *next = beginActivity();
    finishSelection();
    drain();
    if (probe.exits) return 3;
    endActivity(next);
    drain();
    if (probe.exits != 1) return 4;
    prepareApplication();
    [application applicationDidFinishLaunching:[NSNotification notificationWithName:NSApplicationDidFinishLaunchingNotification object:nil]];
    free(nextSelection());
    finishSelection();
    drain();
    return probe.exits == 2 ? 0 : 5;
}

@interface Request : NSExtensionContext
@property(nonatomic,copy) void (^acknowledge)(BOOL);
@property(nonatomic,strong) NSArray *items;
@property(nonatomic) BOOL cancelled;
@end
@implementation Request
- (NSArray *)inputItems { return self.items; }
- (void)completeRequestReturningItems:(NSArray *)items completionHandler:(void (^)(BOOL))handler {
    self.acknowledge = handler;
}
- (void)cancelRequestWithError:(NSError *)error { self.cancelled = YES; }
@end

@interface Handoff : Action
@end
@implementation Handoff
- (void)open:(NSArray<NSURL *> *)urls context:(NSExtensionContext *)context { complete(context,urls.count == 1); }
@end

static Request *launch(Handoff *handler, NSURL *movie) {
    Request *context = [Request new];
    NSExtensionItem *item = [NSExtensionItem new];
    item.attachments = @[[[NSItemProvider alloc] initWithObject:movie]];
    context.items = @[item];
    [handler beginRequestWithExtensionContext:context];
    return context;
}

static int finder(NSURL *movie) {
    Handoff *handler = [Handoff new];
    Request *first = launch(handler,movie);
    Request *second = launch(handler,movie);
    for (int i = 0; i < 50 && (!first.acknowledge || !second.acknowledge); i++) drain();
    if (!first.acknowledge || !second.acknowledge) return 6;
    first.acknowledge(NO);
    drain();
    puts("last request");
    fflush(stdout);
    second.acknowledge(NO);
    drain();
    return 7;
}

static int cancel(void) {
    Request *context = [Request new];
    context.items = @[];
    [[Handoff new] beginRequestWithExtensionContext:context];
    if (!context.cancelled) return 8;
    puts("cancelled");
    fflush(stdout);
    drain();
    return 9;
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 2) return 10;
        if ([arguments[1] isEqualToString:@"sender"]) return sender();
        if ([arguments[1] isEqualToString:@"cancel"]) return cancel();
        return finder([NSURL fileURLWithPath:arguments[1]]);
    }
}
