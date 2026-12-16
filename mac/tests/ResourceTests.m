#import <Foundation/Foundation.h>
int main(void){
 @autoreleasepool {
    NSArray<NSString *> *arguments = NSProcessInfo.processInfo.arguments;
    int passed=0;
    for(NSUInteger i=1;i<arguments.count;++i){
        NSString *resources=[arguments[i] stringByAppendingPathComponent:@"Contents/Resources"];
        for(NSString *tag in [@"en zh-Hans hi es fr bn pt id ru de ja" componentsSeparatedByString:@" "]){
            NSString *folder=[resources stringByAppendingPathComponent:[tag stringByAppendingString:@".lproj"]];
            NSBundle *bundle=[NSBundle bundleWithPath:folder];
            NSDictionary *catalog=[NSDictionary dictionaryWithContentsOfFile:[folder stringByAppendingPathComponent:@"Localizable.strings"]];
            if(!bundle||!catalog||catalog.count==0)return 1;
            for(NSString *key in catalog){
                NSString *result=[bundle localizedStringForKey:key value:nil table:nil];
                NSString *expected=catalog[key];
                if(!expected||![result isEqualToString:expected]||[result isEqualToString:key])return 2;
            }
            NSString *format=[bundle localizedStringForKey:@"devices_found" value:nil table:nil];
            NSString *label=[NSString localizedStringWithFormat:format,2];
            if(!label.length||[label containsString:@"%"]||[label isEqualToString:@"devices_found"])return 3;
            ++passed;
        }
    }
    printf("%d localized bundles passed\n",passed);
    return passed==22 ? 0:4;
 }
}
