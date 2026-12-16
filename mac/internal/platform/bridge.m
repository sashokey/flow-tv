#import <Foundation/Foundation.h>
#include <arpa/inet.h>
#include "bridge.h"

static NSString *localizedFormat(const char *key) {
    NSString *name = @(key);
    if (!name) return nil;
    NSString *format = [NSBundle.mainBundle localizedStringForKey:name value:@"" table:nil];
    return [format isEqualToString:name] ? nil : format;
}

char *translateString(const char *key, const char *argument) {
    @autoreleasepool {
        NSString *format = localizedFormat(key);
        if (!format) return NULL;
        return strdup([NSString localizedStringWithFormat:format, @(argument)].UTF8String);
    }
}

char *translateCount(const char *key, int count) {
    @autoreleasepool {
        NSString *format = localizedFormat(key);
        if (!format) return NULL;
        return strdup([NSString localizedStringWithFormat:format, count].UTF8String);
    }
}

@interface TVBrowser : NSObject <NSNetServiceBrowserDelegate, NSNetServiceDelegate>
@property(nonatomic,strong) NSMutableArray<NSNetService *> *services;
@property(nonatomic,strong) NSMutableArray<NSDictionary *> *results;
@end

@implementation TVBrowser
- (void)netServiceBrowser:(NSNetServiceBrowser *)browser didFindService:(NSNetService *)service moreComing:(BOOL)more {
    if (self.services.count >= 64) return;
    [self.services addObject:service];
    service.delegate = self;
    [service resolveWithTimeout:6.0];
}

- (void)netServiceDidResolveAddress:(NSNetService *)service {
    for (NSData *address in service.addresses) {
        if (address.length < sizeof(struct sockaddr_in)) continue;
        const struct sockaddr_in *v4 = address.bytes;
        char ip[INET_ADDRSTRLEN];
        if (v4->sin_family != AF_INET || !inet_ntop(AF_INET, &v4->sin_addr, ip, sizeof(ip))) continue;
        NSString *host = @(ip);
        if (!host) continue;
        [self.results addObject:@{@"Name":service.name, @"Address":host, @"Port":@(service.port)}];
    }
}
@end

char *browseTelevisions(void) {
    @autoreleasepool {
        TVBrowser *delegate = [TVBrowser new];
        delegate.services = [NSMutableArray array];
        delegate.results = [NSMutableArray array];
        NSNetServiceBrowser *browser = [NSNetServiceBrowser new];
        browser.delegate = delegate;
        [browser searchForServicesOfType:@"_androidtvremote2._tcp." inDomain:@"local."];
        NSDate *deadline = [NSDate dateWithTimeIntervalSinceNow:7];
        while (!delegate.results.count && deadline.timeIntervalSinceNow > 0) {
            [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.1]];
        }
        if (delegate.results.count) {
            [NSRunLoop.currentRunLoop runUntilDate:[NSDate dateWithTimeIntervalSinceNow:0.5]];
        }
        [browser stop];
        for (NSNetService *service in delegate.services) [service stop];
        NSData *data = [NSJSONSerialization dataWithJSONObject:delegate.results options:0 error:nil];
        return strdup([[NSString alloc] initWithData:data encoding:NSUTF8StringEncoding].UTF8String);
    }
}
