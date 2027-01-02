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
- (void)open:(NSArray<NSURL *> *)urls context:(NSExtensionContext *)context {
    NSMutableArray<NSURL *> *scoped = [NSMutableArray array];
    for (NSURL *url in urls) {
        if ([url startAccessingSecurityScopedResource]) [scoped addObject:url];
    }
    void (^finish)(BOOL) = ^(BOOL success) {
        for (NSURL *url in scoped) [url stopAccessingSecurityScopedResource];
        complete(context,success);
    };
    NSArray<NSURL *> *movies = selectedMovies(urls);
    if (!movies) {
        finish(NO);
        return;
    }
    NSURL *app = NSBundle.mainBundle.bundleURL;
    for (int i = 0; i < 3; i++) app = app.URLByDeletingLastPathComponent;
    NSWorkspaceOpenConfiguration *config = NSWorkspaceOpenConfiguration.configuration;
    config.activates = NO;
    config.addsToRecentItems = NO;
    [NSWorkspace.sharedWorkspace openURLs:movies withApplicationAtURL:app configuration:config
                      completionHandler:^(NSRunningApplication *running, NSError *error) {
        finish(running != nil && error == nil);
    }];
}

- (void)beginRequestWithExtensionContext:(NSExtensionContext *)context {
    @synchronized (Action.class) {
        ++pendingRequests;
    }
    NSMutableArray<NSItemProvider *> *providers = [NSMutableArray array];
    for (NSExtensionItem *item in context.inputItems) {
        NSArray<NSItemProvider *> *attachments = item.attachments;
        if (!attachments.count) {
            complete(context,NO);
            return;
        }
        [providers addObjectsFromArray:attachments];
    }
    if (!providers.count) {
        complete(context,NO);
        return;
    }
    NSMutableArray<NSURL *> *urls = [NSMutableArray array];
    NSUInteger total = providers.count;
    __block NSUInteger remaining = total;
    for (NSItemProvider *provider in providers) {
        __block BOOL delivered = NO;
        loadSelectedURL(provider, ^(NSURL *url) {
            dispatch_async(dispatch_get_main_queue(), ^{
                if (delivered) return;
                delivered = YES;
                if (url) [urls addObject:url];
                if (--remaining) return;
                if (urls.count == total) [self open:urls context:context];
                else complete(context,NO);
            });
        });
    }
}
@end
