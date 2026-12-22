#import <Foundation/Foundation.h>

NS_ASSUME_NONNULL_BEGIN

/// 低延迟麦克风采集 + UDP 裸 PCM 发送（48kHz / 16bit / mono）
@interface MicCapture : NSObject

@property (nonatomic, assign) float gain;          // 1.0 ~ 8.0
@property (nonatomic, assign) BOOL highPass;       // 85Hz 高通滤波
@property (nonatomic, copy, readonly) NSString *status;

- (BOOL)startToHost:(NSString *)host port:(int)port error:(NSError **)error;
- (void)stop;
- (BOOL)isRunning;

@end

NS_ASSUME_NONNULL_END
