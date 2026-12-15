#import <AppKit/AppKit.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import "Selection.h"

static void loadSelectedURL(NSItemProvider *provider, void (^deliver)(NSURL *)) {
    if ([provider.registeredTypeIdentifiers containsObject:UTTypeFileURL.identifier]) {
        [provider loadObjectOfClass:NSURL.class completionHandler:^(id<NSItemProviderReading> value, NSError *error) {
            deliver(!error && [value isKindOfClass:NSURL.class] ? (NSURL *)value : nil);
        }];
        return;
    }
    for (UTType *type in provider.registeredContentTypes) {
        if (![type conformsToType:UTTypeMovie] && ![type conformsToType:UTTypeVideo]) continue;
        [provider loadFileRepresentationForContentType:type openInPlace:YES
            completionHandler:^(NSURL *url, BOOL inPlace, NSError *error) {
                deliver(!error && inPlace ? url : nil);
            }];
        return;
    }
    deliver(nil);
}

@interface Action : NSObject <NSExtensionRequestHandling>
@end

static NSUInteger pendingRequests;

static void finishRequest(void) {
    dispatch_async(dispatch_get_main_queue(), ^{
        @synchronized (Action.class) {
            if (--pendingRequests == 0) exit(EXIT_SUCCESS);
        }
    });
}

static void complete(NSExtensionContext *context, BOOL success) {
    if (success) {
        [context completeRequestReturningItems:context.inputItems completionHandler:^(BOOL expired) {
            if (!expired) finishRequest();
        }];
    } else {
        NSString *detail = [NSBundle.mainBundle localizedStringForKey:@"source_invalid" value:nil table:nil];
        NSError *error = [NSError errorWithDomain:@"local.flowtv.sender.play" code:1
                                         userInfo:@{NSLocalizedDescriptionKey:detail}];
        [context cancelRequestWithError:error];
        finishRequest();
    }
}

@implementation Action
- (void)open:(NSURL *)url context:(NSExtensionContext *)context {
    if (!url) {
        complete(context,NO);
        return;
    }
    BOOL scoped = [url startAccessingSecurityScopedResource];
    NSURL *movie = selectedMovie(@[url]);
    if (!movie) {
        if (scoped) [url stopAccessingSecurityScopedResource];
        complete(context,NO);
        return;
    }
    NSURL *app = NSBundle.mainBundle.bundleURL;
    for (int i = 0; i < 3; i++) app = app.URLByDeletingLastPathComponent;
    NSWorkspaceOpenConfiguration *config = NSWorkspaceOpenConfiguration.configuration;
    config.activates = NO;
    config.addsToRecentItems = NO;
    [NSWorkspace.sharedWorkspace openURLs:@[movie] withApplicationAtURL:app configuration:config
                      completionHandler:^(NSRunningApplication *running, NSError *error) {
        if (scoped) [url stopAccessingSecurityScopedResource];
        complete(context,running != nil && error == nil);
    }];
}

- (void)beginRequestWithExtensionContext:(NSExtensionContext *)context {
    @synchronized (Action.class) {
        ++pendingRequests;
    }
    NSExtensionItem *item = context.inputItems.firstObject;
    if (context.inputItems.count != 1 || item.attachments.count != 1) {
        complete(context,NO);
        return;
    }
    NSItemProvider *provider = item.attachments.firstObject;
    __block BOOL delivered = NO;
    loadSelectedURL(provider, ^(NSURL *url) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (delivered) return;
            delivered = YES;
            [self open:url context:context];
        });
    });
}
@end
