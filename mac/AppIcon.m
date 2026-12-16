#import <AppKit/AppKit.h>

static NSColor *rgb(unsigned color) {
    return [NSColor colorWithSRGBRed:(color >> 16) / 255.0
                              green:((color >> 8) & 255) / 255.0
                               blue:(color & 255) / 255.0
                              alpha:1];
}

static void drawTile(CGFloat scale) {
    NSRect square = NSMakeRect(100, 100, 824, 824);
    NSBezierPath *tile = [NSBezierPath bezierPathWithRoundedRect:square xRadius:188 yRadius:188];
    [NSGraphicsContext saveGraphicsState];
    NSShadow *shadow = [NSShadow new];
    shadow.shadowColor = [NSColor colorWithWhite:0 alpha:0.23];
    shadow.shadowOffset = NSMakeSize(0, -12 * scale);
    shadow.shadowBlurRadius = 18 * scale;
    [shadow set];
    [rgb(0x101a26) setFill];
    [tile fill];
    [NSGraphicsContext restoreGraphicsState];

    NSGradient *surface = [[NSGradient alloc] initWithColors:@[rgb(0x1d3c4a), rgb(0x101a26), rgb(0x090f19)]];
    [surface drawInBezierPath:tile angle:-65];
    [[NSColor colorWithWhite:1 alpha:0.14] setStroke];
    tile.lineWidth = 3;
    [tile stroke];
}

static void drawChevron(CGFloat left, unsigned top, unsigned bottom) {
    [NSGraphicsContext saveGraphicsState];
    NSAffineTransform *transform = [NSAffineTransform transform];
    [transform translateXBy:left yBy:512];
    [transform scaleBy:4.7];
    [transform concat];

    NSBezierPath *mark = [NSBezierPath bezierPath];
    [mark moveToPoint:NSMakePoint(12, 23.5)];
    [mark appendBezierPathWithArcFromPoint:NSMakePoint(0, 47) toPoint:NSMakePoint(76, 0) radius:3.2];
    [mark appendBezierPathWithArcFromPoint:NSMakePoint(76, 0) toPoint:NSMakePoint(0, -47) radius:4];
    [mark appendBezierPathWithArcFromPoint:NSMakePoint(0, -47) toPoint:NSMakePoint(24, 0) radius:3.2];
    [mark appendBezierPathWithArcFromPoint:NSMakePoint(24, 0) toPoint:NSMakePoint(0, 47) radius:5];
    [mark closePath];
    NSGradient *gradient = [[NSGradient alloc] initWithStartingColor:rgb(top) endingColor:rgb(bottom)];
    [gradient drawInBezierPath:mark angle:-90];
    [NSGraphicsContext restoreGraphicsState];
}

static NSData *render(NSInteger pixels) {
    NSBitmapImageRep *image = [[NSBitmapImageRep alloc]
        initWithBitmapDataPlanes:NULL pixelsWide:pixels pixelsHigh:pixels bitsPerSample:8
        samplesPerPixel:4 hasAlpha:YES isPlanar:NO colorSpaceName:NSCalibratedRGBColorSpace
        bytesPerRow:0 bitsPerPixel:0];
    NSGraphicsContext *context = [NSGraphicsContext graphicsContextWithBitmapImageRep:image];
    if (!context) return nil;
    [NSGraphicsContext saveGraphicsState];
    NSGraphicsContext.currentContext = context;
    CGFloat scale = (CGFloat)pixels / 1024.0;
    CGContextScaleCTM(context.CGContext, scale, scale);
    drawTile(scale);
    drawChevron(206, 0x55ead1, 0x21bcae);
    drawChevron(466, 0xffffff, 0xe4f0f7);
    [NSGraphicsContext restoreGraphicsState];
    return [image representationUsingType:NSBitmapImageFileTypePNG properties:@{}];
}

int main(void) {
    @autoreleasepool {
        NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
        if (arguments.count != 2) return 1;
        NSURL *folder = [NSURL fileURLWithPath:arguments[1] isDirectory:YES];
        for (NSNumber *size in @[@16, @32, @128, @256, @512]) {
            for (int scale = 1; scale <= 2; scale++) {
                NSString *name = [NSString stringWithFormat:@"icon_%@x%@%@.png",
                                  size, size, scale == 2 ? @"@2x" : @""];
                NSData *png = render(size.integerValue * scale);
                NSURL *destination = [folder URLByAppendingPathComponent:name];
                if (!destination || ![png writeToURL:destination atomically:YES]) return 2;
            }
        }
        return 0;
    }
}
