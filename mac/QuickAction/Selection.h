#import <Foundation/Foundation.h>

static NSURL *selectedMovie(NSArray *items) {
    if (items.count != 1 || ![items.firstObject isKindOfClass:NSURL.class]) return nil;
    NSURL *url = items.firstObject;
    if (!url.isFileURL || url.host.length || !url.path.isAbsolutePath) return nil;
    NSNumber *regular = nil, *local = nil;
    if (![url getResourceValue:&regular forKey:NSURLIsRegularFileKey error:nil] || !regular.boolValue) return nil;
    if (![url getResourceValue:&local forKey:NSURLVolumeIsLocalKey error:nil] || !local.boolValue) return nil;
    NSSet *types = [NSSet setWithArray:@[@"mkv",@"mp4",@"m4v",@"webm",@"mov",@"avi",@"ts",@"m2ts",@"mpg",@"mpeg"]];
    NSString *extension = url.pathExtension.lowercaseString;
    return extension && [types containsObject:extension] ? url : nil;
}
