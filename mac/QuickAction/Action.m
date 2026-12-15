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
@property(nonatomic,strong) NSExtensionContext *context;
@end

@implementation Action
- (void)complete:(BOOL)success {
    @synchronized (self) {
        if (!self.context) return;
        NSExtensionContext *context = self.context;
        self.context = nil;
        if (success) {
            [context completeRequestReturningItems:context.inputItems completionHandler:nil];
        } else {
            NSString *detail = [NSBundle.mainBundle localizedStringForKey:@"source_invalid" value:nil table:nil];
            NSError *error = [NSError errorWithDomain:@"local.flowtv.sender.play" code:1
                                             userInfo:@{NSLocalizedDescriptionKey:detail}];
            [context cancelRequestWithError:error];
        }
    }
}

- (void)open:(NSURL *)url {
    if (!url) {
        [self complete:NO];
        return;
    }
    BOOL scoped = [url startAccessingSecurityScopedResource];
    NSURL *movie = selectedMovie(@[url]);
    if (!movie) {
        if (scoped) [url stopAccessingSecurityScopedResource];
        [self complete:NO];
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
        [self complete:running != nil && error == nil];
    }];
}

- (void)beginRequestWithExtensionContext:(NSExtensionContext *)context {
    self.context = context;
    NSExtensionItem *item = context.inputItems.firstObject;
    if (context.inputItems.count != 1 || item.attachments.count != 1) {
        [self complete:NO];
        return;
    }
    NSItemProvider *provider = item.attachments.firstObject;
    __block BOOL delivered = NO;
    loadSelectedURL(provider, ^(NSURL *url) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (delivered || self.context != context) return;
            delivered = YES;
            [self open:url];
        });
    });
}
@end
