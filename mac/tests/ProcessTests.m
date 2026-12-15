#import <AppKit/AppKit.h>
#import "../QuickAction/Action.m"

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

static int sender(void) {
    probe = [WindowlessApp new];
    prepareApplication();
    [application enqueue:@"first"];
    free(nextSelection());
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
- (void)open:(NSURL *)url context:(NSExtensionContext *)context { complete(context,url != nil); }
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
