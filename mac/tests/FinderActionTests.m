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
@property (nonatomic,strong) NSArray<NSURL *> *opened;
@property (nonatomic) int count;
@end
@implementation CapturedAction
- (void)open:(NSArray<NSURL *> *)urls context:(NSExtensionContext *)context {
    self.opened = urls;
    ++self.count;
}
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
    [action beginRequestWithExtensionContext:context];
    [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.1]];
    if (action.count != 1 || action.opened.count != 1 || ![action.opened.firstObject isEqual:movie]) return 10;
    FinderContext *multiple = [FinderContext new];
    FinderProvider *second = [FinderProvider new];
    second.selection = [movie.URLByDeletingLastPathComponent URLByAppendingPathComponent:@"Episode 2.mkv"];
    [second registerObject:second.selection visibility:NSItemProviderRepresentationVisibilityAll];
    NSExtensionItem *more = [NSExtensionItem new];
    more.attachments = @[second,provider];
    multiple.items = @[item,more];
    CapturedAction *other = [CapturedAction new];
    [other beginRequestWithExtensionContext:multiple];
    [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.1]];
    if (other.count != 1 || multiple.errors || other.opened.count != 3 ||
        ![other.opened containsObject:second.selection] || ![other.opened containsObject:movie]) return 11;
    second.selection = nil;
    [other beginRequestWithExtensionContext:multiple];
    [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.1]];
    if (other.count != 1 || multiple.errors != 1) return 12;
    return 0;
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 2) return 1;
        NSURL *movie = [NSURL fileURLWithPath:arguments[1]];
        NSCAssert([selectedMovies(@[movie]) isEqual:@[movie]], @"testOneLocalMovie");
        NSCAssert(!selectedMovies(@[]), @"testEmpty");
        NSCAssert(selectedMovies(@[movie, movie]).count == 2, @"testMultiple");
        NSURL *missing = [movie URLByAppendingPathExtension:@"missing"];
        NSURL *folder = movie.URLByDeletingLastPathComponent;
        NSURL *remote = [NSURL URLWithString:@"https://invalid.invalid/test.mkv"];
        if (!missing || !folder || !remote) return 1;
        NSCAssert(!selectedMovies(@[missing]), @"testMissing");
        NSCAssert(!selectedMovies(@[movie, folder]), @"testFolder");
        NSCAssert(!selectedMovies(@[remote]), @"testRemote");
        NSCAssert(!selectedMovies(@[NSNull.null]), @"testInvalidProvider");
        return testProviderCallbacks(movie);
    }
}
