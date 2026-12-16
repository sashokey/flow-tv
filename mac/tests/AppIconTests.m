#import <AppKit/AppKit.h>

static BOOL hasBrandColors(NSBitmapImageRep *image) {
    NSInteger width = image.pixelsWide;
    NSInteger height = image.pixelsHigh;
    if (width < 16 || height != width) return NO;
    NSInteger teal = 0, white = 0, navy = 0;
    NSInteger step = MAX(1, width / 96);
    for (NSInteger y = 0; y < height; y += step) {
        for (NSInteger x = 0; x < width; x += step) {
            NSColor *color = [[image colorAtX:x y:y] colorUsingColorSpace:NSColorSpace.sRGBColorSpace];
            if (color.alphaComponent < 0.9) continue;
            CGFloat r = color.redComponent, g = color.greenComponent, b = color.blueComponent;
            if (x < width / 2 && r < 0.5 && g > 0.65 && b > 0.55) teal++;
            if (x >= width / 2 && MIN(r, MIN(g, b)) > 0.86) white++;
            if (r < 0.19 && g < 0.31 && b < 0.39 && b > r) navy++;
        }
    }
    NSInteger area = (width / step) * (height / step);
    return teal > area / 60 && white > area / 60 && navy > area / 5;
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 2 && arguments.count != 3) return 1;
        NSImage *icon = [NSWorkspace.sharedWorkspace iconForFile:arguments[1]];
        icon.size = NSMakeSize(512, 512);
        NSData *data = icon.TIFFRepresentation;
        if (!data) return 2;
        NSBitmapImageRep *image = [NSBitmapImageRep imageRepWithData:data];
        if (!image) return 2;
        if (arguments.count == 3) {
            NSData *png = [image representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
            if (![png writeToFile:arguments[2] atomically:YES]) return 3;
        }
        if (!hasBrandColors(image)) return 4;
        puts("Workspace resolved the Flow TV icon");
        return 0;
    }
}
