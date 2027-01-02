#import <Foundation/Foundation.h>

static BOOL isLocalMovie(NSURL *url) {
    if (![url isKindOfClass:NSURL.class]) return NO;
    if (!url.isFileURL || url.host.length || !url.path.isAbsolutePath) return NO;
    NSNumber *regular = nil, *local = nil;
    if (![url getResourceValue:&regular forKey:NSURLIsRegularFileKey error:nil] || !regular.boolValue) return NO;
    if (![url getResourceValue:&local forKey:NSURLVolumeIsLocalKey error:nil] || !local.boolValue) return NO;
    NSSet *types = [NSSet setWithArray:@[@"mkv",@"mp4",@"m4v",@"webm",@"mov",@"avi",@"ts",@"m2ts",@"mpg",@"mpeg"]];
    NSString *extension = url.pathExtension.lowercaseString;
    return extension && [types containsObject:extension];
}

static NSArray<NSURL *> *selectedMovies(NSArray *items) {
    if (!items.count) return nil;
    for (NSURL *url in items) {
        if (!isLocalMovie(url)) return nil;
    }
    return items;
}
