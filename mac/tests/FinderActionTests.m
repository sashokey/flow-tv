#import <AppKit/AppKit.h>
#import "../QuickAction/Action.m"

@interface FinderProvider : NSItemProvider
@property (nonatomic,strong) NSURL *selection;
@end
@implementation FinderProvider
- (NSProgress *)loadObjectOfClass:(Class<NSItemProviderReading>)type
               completionHandler:(void (^)(__kindof id<NSItemProviderReading>, NSError *))handler {
    handler(self.selection,nil);
    handler(self.selection,nil);
    return [NSProgress progressWithTotalUnitCount:1];
}
@end

@interface FinderContext : NSExtensionContext
@property (nonatomic,strong) NSArray *items;
@property (nonatomic) int errors;
@end
@implementation FinderContext
- (NSArray *)inputItems { return self.items; }
- (void)cancelRequestWithError:(NSError *)error { ++self.errors; }
@end

@interface CapturedAction : Action
@property (nonatomic,strong) NSMutableArray<NSURL *> *opened;
@end
@implementation CapturedAction
- (void)open:(NSURL *)url context:(NSExtensionContext *)context { if (url) [self.opened addObject:url]; }
@end

static int testProviderCallbacks(NSURL *movie) {
    FinderProvider *provider = [FinderProvider new];
    provider.selection = movie;
    [provider registerObject:movie visibility:NSItemProviderRepresentationVisibilityAll];
    NSExtensionItem *item = [NSExtensionItem new];
    item.attachments = @[provider];
    FinderContext *context = [FinderContext new];
    context.items = @[item];
    CapturedAction *action = [CapturedAction new];
    action.opened = [NSMutableArray array];
    [action beginRequestWithExtensionContext:context];
    [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.1]];
    if (action.opened.count != 1 || ![action.opened.firstObject isEqual:movie]) return 10;
    FinderContext *multiple = [FinderContext new];
    multiple.items = @[item,item];
    CapturedAction *other = [CapturedAction new];
    [other beginRequestWithExtensionContext:multiple];
    if (multiple.errors != 1) return 11;
    return 0;
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 2) return 1;
        NSURL *movie = [NSURL fileURLWithPath:arguments[1]];
        NSCAssert([selectedMovie(@[movie]) isEqual:movie], @"testOneLocalMovie");
        NSCAssert(!selectedMovie(@[]), @"testEmpty");
        NSCAssert(!selectedMovie(@[movie, movie]), @"testMultiple");
        NSURL *missing = [movie URLByAppendingPathExtension:@"missing"];
        NSURL *folder = movie.URLByDeletingLastPathComponent;
        NSURL *remote = [NSURL URLWithString:@"https://invalid.invalid/test.mkv"];
        if (!missing || !folder || !remote) return 1;
        NSCAssert(!selectedMovie(@[missing]), @"testMissing");
        NSCAssert(!selectedMovie(@[folder]), @"testFolder");
        NSCAssert(!selectedMovie(@[remote]), @"testRemote");
        NSCAssert(!selectedMovie(@[NSNull.null]), @"testInvalidProvider");
        return testProviderCallbacks(movie);
    }
}
