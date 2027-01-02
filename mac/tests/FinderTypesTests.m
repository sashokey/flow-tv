#import <AppKit/AppKit.h>
#import <UniformTypeIdentifiers/UniformTypeIdentifiers.h>
#import "../QuickAction/Action.m"

@interface TestContext : NSExtensionContext
@property(nonatomic, strong) NSArray *items;
@property(nonatomic) NSInteger rejected;
@end

@implementation TestContext
- (NSArray *)inputItems { return self.items; }
- (void)cancelRequestWithError:(NSError *)error { self.rejected++; }
@end

@interface ObservedAction : Action
@property(nonatomic, strong) NSURL *selection;
@property(nonatomic) NSInteger opened;
@end

@implementation ObservedAction
- (void)open:(NSArray<NSURL *> *)urls context:(NSExtensionContext *)context {
    self.opened++;
    self.selection = selectedMovies(urls).firstObject;
}
@end

static NSExtensionItem *item(NSArray *providers) {
    NSExtensionItem *input = [NSExtensionItem new];
    input.attachments = providers;
    return input;
}

static BOOL matches(NSPredicate *predicate, NSArray *items) {
    return [predicate evaluateWithObject:@{@"extensionItems":items}];
}

static BOOL delivers(NSItemProvider *provider, NSURL *expected) {
    TestContext *context = [TestContext new];
    context.items = @[item(@[provider])];
    ObservedAction *action = [ObservedAction new];
    [action beginRequestWithExtensionContext:context];
    NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:3];
    while (!action.opened && !context.rejected && deadline.timeIntervalSinceNow > 0) {
        [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.01]];
    }
    if (!expected) return context.rejected == 1 && !action.opened;
    return !context.rejected && action.opened == 1 && [action.selection isEqual:expected];
}

static NSItemProvider *fileProvider(NSURL *url, UTType *type, BOOL inPlace) {
    return [[NSItemProvider alloc] initWithContentsOfURL:url contentType:type openInPlace:inPlace
                                            coordinated:NO visibility:NSItemProviderRepresentationVisibilityAll];
}

static BOOL hasVisiblePlayIcon(NSBundle *bundle, NSString *name, NSAppearanceName appearance, BOOL dark) {
    __block BOOL visible = NO;
    [[NSAppearance appearanceNamed:appearance] performAsCurrentDrawingAppearance:^{
        NSImage *icon = [bundle imageForResource:name] ?: [NSImage imageNamed:name];
        if (!icon.isTemplate) return;
        NSBitmapImageRep *bitmap = [[NSBitmapImageRep alloc] initWithBitmapDataPlanes:NULL
            pixelsWide:32 pixelsHigh:32 bitsPerSample:8 samplesPerPixel:4 hasAlpha:YES
            isPlanar:NO colorSpaceName:NSDeviceRGBColorSpace bytesPerRow:0 bitsPerPixel:0];
        [NSGraphicsContext saveGraphicsState];
        NSGraphicsContext.currentContext = [NSGraphicsContext graphicsContextWithBitmapImageRep:bitmap];
        [icon drawInRect:NSMakeRect(0, 0, 32, 32)];
        [NSGraphicsContext restoreGraphicsState];
        NSColor *center = [[bitmap colorAtX:16 y:16] colorUsingColorSpace:NSColorSpace.genericGrayColorSpace];
        visible = center.alphaComponent > 0.9 && [bitmap colorAtX:0 y:0].alphaComponent < 0.1 &&
                  (dark ? center.whiteComponent > 0.8 : center.whiteComponent < 0.2);
        printf("Finder %s brightness %.2f\n", appearance.UTF8String, center.whiteComponent);
    }];
    return visible;
}

static BOOL hasMenuPresentation(NSBundle *bundle, NSDictionary *attributes) {
    NSString *finder = attributes[@"NSExtensionServiceFinderPreviewIconName"];
    NSString *touchBar = attributes[@"NSExtensionServiceTouchBarIconName"];
    BOOL role = [attributes[@"NSExtensionServiceRoleType"] isEqualToString:@"NSExtensionServiceRoleTypeViewer"];
    BOOL preview = [attributes[@"NSExtensionServiceAllowsFinderPreviewItem"] boolValue];
    BOOL touch = [attributes[@"NSExtensionServiceAllowsTouchBarItem"] boolValue];
    BOOL finderIcon = finder.length && hasVisiblePlayIcon(bundle, finder, NSAppearanceNameAqua, NO) &&
                      hasVisiblePlayIcon(bundle, finder, NSAppearanceNameDarkAqua, YES);
    BOOL touchIcon = touchBar.length && [NSImage imageNamed:touchBar].isTemplate;
    printf("Viewer=%d preview=%d template=%d touch=%d touchTemplate=%d\n",
           role, preview, finderIcon, touch, touchIcon);
    return role && preview && finderIcon && touch && touchIcon;
}

static BOOL testSingleMovie(NSPredicate *rule, NSURL *movie, UTType *type) {
    NSItemProvider *provider = fileProvider(movie, type, YES);
    BOOL accepts = matches(rule, @[item(@[provider])]);
    BOOL exact = delivers(provider, movie);
    printf("%s accepted=%d original=%d\n", movie.pathExtension.UTF8String, accepts, exact);
    return accepts && exact;
}

static BOOL testSelectionLimits(NSPredicate *rule, NSURL *movie) {
    NSItemProvider *video = fileProvider(movie, UTTypeMPEG4Movie, YES);
    NSItemProvider *plain = fileProvider(movie, UTTypePlainText, YES);
    NSItemProvider *fileURL = [[NSItemProvider alloc] initWithObject:movie];
    NSItemProvider *multipleTypes = fileProvider(movie, UTTypePlainText, NO);
    [multipleTypes registerFileRepresentationForTypeIdentifier:UTTypeMPEG4Movie.identifier
        fileOptions:NSItemProviderFileOptionOpenInPlace visibility:NSItemProviderRepresentationVisibilityAll
        loadHandler:^NSProgress *(void (^completion)(NSURL *, BOOL, NSError *)) {
            completion(movie, YES, nil);
            return nil;
        }];
    return !matches(rule, @[]) &&
           !matches(rule, @[item(@[])]) &&
           !matches(rule, @[item(@[plain])]) &&
           matches(rule, @[item(@[video, video])]) &&
           matches(rule, @[item(@[video]), item(@[video])]) &&
           !matches(rule, @[item(@[video, plain])]) &&
           !matches(rule, @[item(@[video]), item(@[plain])]) &&
           !matches(rule, @[item(@[video]), item(@[])]) &&
           matches(rule, @[item(@[multipleTypes])]) && delivers(multipleTypes, movie) &&
           matches(rule, @[item(@[fileURL])]) && delivers(fileURL, movie) &&
           delivers([[NSItemProvider alloc] initWithContentsOfURL:movie], movie) &&
           delivers(fileProvider(movie, UTTypeMPEG4Movie, NO), nil);
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 3) return 1;
        NSDictionary *info = [NSDictionary dictionaryWithContentsOfFile:arguments[1]];
        NSString *format = info[@"NSExtension"][@"NSExtensionAttributes"][@"NSExtensionActivationRule"];
        if (!format.length) return 2;
        NSPredicate *rule = [NSPredicate predicateWithFormat:format];
        NSURL *folder = [NSURL fileURLWithPath:arguments[2] isDirectory:YES];
        NSString *bundlePath = [arguments[1] stringByDeletingLastPathComponent].stringByDeletingLastPathComponent;
        BOOL passed = hasMenuPresentation([NSBundle bundleWithPath:bundlePath],
                                          info[@"NSExtension"][@"NSExtensionAttributes"]);
        for (NSString *ext in @[@"mp4", @"mkv", @"mov", @"m4v", @"avi", @"mpg", @"mpeg", @"ts", @"m2ts", @"webm"]) {
            NSString *file = [@"Local movie 01" stringByAppendingPathExtension:ext];
            NSURL *url = [folder URLByAppendingPathComponent:file];
            if (![NSData.data writeToURL:url options:NSDataWritingWithoutOverwriting error:nil]) return 3;
            UTType *type = [UTType typeWithFilenameExtension:ext];
            if (!type || !testSingleMovie(rule, url, type)) passed = NO;
            if ([ext isEqualToString:@"mp4"] && !testSelectionLimits(rule, url)) passed = NO;
        }
        return passed ? 0 : 4;
    }
}
