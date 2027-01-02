#import <AppKit/AppKit.h>
#include "bridge.h"

static NSString *text(NSString *key) {
    return [NSBundle.mainBundle localizedStringForKey:key value:nil table:nil];
}

@interface Application : NSObject <NSApplicationDelegate>
@property(nonatomic,strong) NSCondition *lock;
@property(nonatomic) BOOL receivedDocument;
@property(nonatomic) NSUInteger pending;
@property(nonatomic,strong) NSMutableArray<NSString *> *events;
@end

static Application *application;

void finishSelection(void) {
    dispatch_async(dispatch_get_main_queue(), ^{
        if (--application.pending == 0) [NSApp terminate:nil];
    });
}

void *beginActivity(void) {
    dispatch_async(dispatch_get_main_queue(), ^{ ++application.pending; });
    @autoreleasepool {
        id token = [NSProcessInfo.processInfo beginActivityWithOptions:NSActivityUserInitiated | NSActivityIdleSystemSleepDisabled
            reason:text(@"play")];
        return (__bridge_retained void *)token;
    }
}

void endActivity(void *token) {
    @autoreleasepool {
        [NSProcessInfo.processInfo endActivity:(__bridge_transfer id)token];
        finishSelection();
    }
}

@implementation Application
- (void)enqueue:(NSString *)value {
    ++self.pending;
    [self.lock lock];
    [self.events addObject:value];
    [self.lock signal];
    [self.lock unlock];
}

- (void)applicationDidFinishLaunching:(NSNotification *)note {
    if (!self.receivedDocument) [self enqueue:@""];
}

- (BOOL)applicationShouldHandleReopen:(NSApplication *)sender hasVisibleWindows:(BOOL)visible {
    if (!visible) [self enqueue:@""];
    return YES;
}

- (void)application:(NSApplication *)sender openURLs:(NSArray<NSURL *> *)urls {
    self.receivedDocument = YES;
    NSArray<NSURL *> *ordered = [urls sortedArrayWithOptions:NSSortStable usingComparator:^NSComparisonResult(NSURL *a, NSURL *b) {
        return [(a.lastPathComponent ?: @"") localizedStandardCompare:(b.lastPathComponent ?: @"")];
    }];
    NSMutableArray<NSString *> *selection = [NSMutableArray arrayWithCapacity:ordered.count];
    for (NSURL *url in ordered) {
        NSString *value = url.absoluteString;
        if (!url.isFileURL || url.host.length || !value.length) {
            [self enqueue:@"!"];
            return;
        }
        [selection addObject:value];
    }
    [self enqueue:selection.count ? [selection componentsJoinedByString:@"\n"] : @"!"];
}
@end

void runApplication(void) {
    @autoreleasepool {
        NSApplication *app = NSApplication.sharedApplication;
        app.delegate = application;
        [app run];
    }
}

char *nextSelection(void) {
    @autoreleasepool {
        [application.lock lock];
        while (!application.events.count) [application.lock wait];
        NSString *next = application.events.firstObject;
        [application.events removeObjectAtIndex:0];
        [application.lock unlock];
        return strdup(next.UTF8String);
    }
}

static NSAlert *prompt(NSString *title, NSString *button) {
    [NSApp activate];
    NSAlert *panel = [NSAlert new];
    panel.messageText = text(title);
    [panel addButtonWithTitle:text(button)];
    return panel;
}

int selectTV(const char *names) {
    __block int index = -1;
    dispatch_sync(dispatch_get_main_queue(), ^{
        NSData *data = [@(names) dataUsingEncoding:NSUTF8StringEncoding];
        NSArray *items = [NSJSONSerialization JSONObjectWithData:data options:0 error:nil];
        NSAlert *panel = prompt(@"discover", @"pair");
        NSPopUpButton *choices = [[NSPopUpButton alloc] initWithFrame:NSMakeRect(0,0,320,30) pullsDown:NO];
        for (NSString *name in items) {
            NSMenuItem *item = [[NSMenuItem alloc] initWithTitle:name action:NULL keyEquivalent:@""];
            [choices.menu addItem:item];
        }
        [choices selectItemAtIndex:0];
        choices.accessibilityLabel = text(@"discover");
        panel.accessoryView = choices;
        [panel addButtonWithTitle:text(@"cancel")];
        panel.informativeText = [NSString localizedStringWithFormat:text(@"devices_found"), (int)items.count];
        if ([panel runModal] == NSAlertFirstButtonReturn) index = (int)choices.indexOfSelectedItem;
    });
    return index;
}

char *pairCode(void) {
    __block char *value = NULL;
    dispatch_sync(dispatch_get_main_queue(), ^{
        NSAlert *panel = prompt(@"pair_enter_code", @"pair");
        NSSecureTextField *field = [[NSSecureTextField alloc] initWithFrame:NSMakeRect(0,0,310,32)];
        field.font = [NSFont monospacedSystemFontOfSize:20 weight:NSFontWeightMedium];
        field.alignment = NSTextAlignmentCenter;
        field.accessibilityLabel = text(@"pair_enter_code");
        panel.accessoryView = field;
        panel.window.initialFirstResponder = field;
        [panel addButtonWithTitle:text(@"cancel")];
        if ([panel runModal] == NSAlertFirstButtonReturn) value = strdup(field.stringValue.UTF8String);
        [field setStringValue:@""];
    });
    return value;
}

int notice(const char *key, const char *name, const char *action) {
    __block int retry = 0;
    dispatch_sync(dispatch_get_main_queue(), ^{
        NSAlert *panel = prompt(@(key), @"close");
        if (name && *name) {
            panel.informativeText = [NSString localizedStringWithFormat:text(@"paired_with"), @(name)];
        }
        if (action && *action) {
            [panel addButtonWithTitle:text(@(action))];
        }
        retry = [panel runModal] == NSAlertSecondButtonReturn;
    });
    return retry;
}

void prepareApplication(void) {
    @autoreleasepool {
        application = [Application new];
        application.lock = [NSCondition new];
        application.events = [NSMutableArray array];
    }
}
