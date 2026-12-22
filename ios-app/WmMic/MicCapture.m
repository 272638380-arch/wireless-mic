#import "MicCapture.h"
#import <AudioToolbox/AudioToolbox.h>
#import <AVFoundation/AVFoundation.h>
#import <arpa/inet.h>
#import <sys/socket.h>
#import <unistd.h>
#include <math.h>
#include <string.h>

static const int kSampleRate = 48000;
static const int kMaxFrames = 1024;

static OSStatus inputCallback(void *inRefCon,
                              AudioUnitRenderActionFlags *ioActionFlags,
                              const AudioTimeStamp *inTimeStamp,
                              UInt32 inBusNumber,
                              UInt32 inNumberFrames,
                              AudioBufferList *ioData) {
    MicCapture *me = (__bridge MicCapture *)inRefCon;
    if (![me isRunning] || inNumberFrames > kMaxFrames) return noErr;

    SInt16 buf[kMaxFrames];
    AudioBufferList bl;
    bl.mNumberBuffers = 1;
    bl.mBuffers[0].mNumberChannels = 1;
    bl.mBuffers[0].mDataByteSize = inNumberFrames * sizeof(SInt16);
    bl.mBuffers[0].mData = buf;

    OSStatus err = AudioUnitRender([me audioUnit], ioActionFlags, inTimeStamp, 1, inNumberFrames, &bl);
    if (err != noErr) return err;

    if ([me processSamples:buf frames:inNumberFrames]) {
        [me sendBytes:buf length:inNumberFrames * sizeof(SInt16)];
    }
    return noErr;
}

@interface MicCapture ()
@property (nonatomic, assign) AudioComponentInstance audioUnit;
@property (nonatomic, assign) int sockfd;
@property (nonatomic, assign) struct sockaddr_in dest;
@property (nonatomic, assign) BOOL running;
@property (nonatomic, assign) float hpX;
@property (nonatomic, assign) float hpY;
@property (nonatomic, assign) float alpha;
@property (nonatomic, copy, readwrite) NSString *status;
@end

@implementation MicCapture

- (instancetype)init {
    self = [super init];
    if (self) {
        _gain = 3.0f;
        _highPass = YES;
        _sockfd = -1;
        _audioUnit = NULL;
        _running = NO;
        _alpha = 1.0f / (1.0f + 2.0f * (float)M_PI * (85.0f / kSampleRate));
        _status = @"未启动";
    }
    return self;
}

- (AudioComponentInstance)audioUnit { return _audioUnit; }

- (BOOL)isRunning { return _running; }

- (BOOL)startToHost:(NSString *)host port:(int)port error:(NSError **)error {
    if (_running) return YES;

    // 1) 配置音频会话：极低 I/O 缓冲（5ms），48kHz
    AVAudioSession *ses = [AVAudioSession sharedInstance];
    NSError *e = nil;
    [ses setCategory:AVAudioSessionCategoryPlayAndRecord
         withOptions:AVAudioSessionCategoryOptionDefaultToSpeaker | AVAudioSessionCategoryOptionAllowBluetooth
               error:&e];
    if (e) { if (error) *error = e; self.status = @"音频会话配置失败"; return NO; }
    [ses setPreferredSampleRate:kSampleRate error:nil];
    [ses setPreferredIOBufferDuration:0.005 error:nil];
    [ses setActive:YES error:&e];
    if (e) { if (error) *error = e; self.status = @"音频会话激活失败"; return NO; }

    // 2) UDP socket
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) {
        if (error) *error = [NSError errorWithDomain:@"WmMic" code:1 userInfo:@{NSLocalizedDescriptionKey:@"无法创建 UDP socket"}];
        self.status = @"UDP 创建失败";
        return NO;
    }
    int sndBuf = 32 * 1024;
    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sndBuf, sizeof(sndBuf));

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons((uint16_t)port);
    if (inet_pton(AF_INET, host.UTF8String, &addr.sin_addr) != 1) {
        close(fd);
        if (error) *error = [NSError errorWithDomain:@"WmMic" code:2 userInfo:@{NSLocalizedDescriptionKey:@"电视 IP 格式不正确"}];
        self.status = @"IP 格式错误";
        return NO;
    }
    _sockfd = fd;
    _dest = addr;

    // 3) RemoteIO 采集单元
    AudioComponentDescription desc;
    desc.componentType = kAudioUnitType_Output;
    desc.componentSubType = kAudioUnitSubType_RemoteIO;
    desc.componentManufacturer = kAudioUnitManufacturer_Apple;
    desc.componentFlags = 0;
    desc.componentFlagsMask = 0;
    AudioComponent comp = AudioComponentFindNext(NULL, &desc);
    if (!comp) { [self cleanup]; self.status = @"找不到音频输入组件"; return NO; }

    OSStatus err = AudioComponentInstanceNew(comp, &_audioUnit);
    if (err != noErr) { [self cleanup]; self.status = @"音频组件创建失败"; return NO; }

    UInt32 one = 1, zero = 0;
    AudioUnitSetProperty(_audioUnit, kAudioOutputUnitProperty_EnableIO,
                         kAudioUnitScope_Input, 1, &one, sizeof(one));
    AudioUnitSetProperty(_audioUnit, kAudioOutputUnitProperty_EnableIO,
                         kAudioUnitScope_Output, 0, &zero, sizeof(zero));

    AudioStreamBasicDescription fmt;
    memset(&fmt, 0, sizeof(fmt));
    fmt.mSampleRate = kSampleRate;
    fmt.mFormatID = kAudioFormatLinearPCM;
    fmt.mFormatFlags = kAudioFormatFlagIsSignedInteger | kAudioFormatFlagIsPacked;
    fmt.mFramesPerPacket = 1;
    fmt.mChannelsPerFrame = 1;
    fmt.mBitsPerChannel = 16;
    fmt.mBytesPerFrame = 2;
    fmt.mBytesPerPacket = 2;

    err = AudioUnitSetProperty(_audioUnit, kAudioUnitProperty_StreamFormat,
                               kAudioUnitScope_Output, 1, &fmt, sizeof(fmt));
    if (err != noErr) { [self cleanup]; self.status = @"音频格式设置失败"; return NO; }

    UInt32 maxFrames = kMaxFrames;
    AudioUnitSetProperty(_audioUnit, kAudioUnitProperty_MaximumFramesPerSlice,
                         kAudioUnitScope_Global, 0, &maxFrames, sizeof(maxFrames));

    AURenderCallbackStruct cb;
    cb.inputProc = inputCallback;
    cb.inputProcRefCon = (__bridge void *)self;
    err = AudioUnitSetProperty(_audioUnit, kAudioOutputUnitProperty_SetInputCallback,
                               kAudioUnitScope_Global, 0, &cb, sizeof(cb));
    if (err != noErr) { [self cleanup]; self.status = @"采集回调注册失败"; return NO; }

    err = AudioUnitInitialize(_audioUnit);
    if (err != noErr) { [self cleanup]; self.status = @"音频单元初始化失败"; return NO; }

    err = AudioOutputUnitStart(_audioUnit);
    if (err != noErr) { [self cleanup]; self.status = @"采集启动失败"; return NO; }

    _running = YES;
    self.status = [NSString stringWithFormat:@"采集中 → %@:%d (48kHz / 5ms)", host, port];
    return YES;
}

/// 高通滤波 + 增益 + tanh 软限幅，返回是否发送该帧
- (BOOL)processSamples:(SInt16 *)buf frames:(UInt32)frames {
    float g = _gain;
    float a = _alpha;
    float xPrev = _hpX, yPrev = _hpY;
    float peak = 0;
    for (UInt32 i = 0; i < frames; i++) {
        float x = buf[i] / 32768.0f;
        float y = _highPass ? a * (yPrev + x - xPrev) : x;
        xPrev = x;
        yPrev = y;
        float s = tanhf(y * g);
        if (fabsf(s) > peak) peak = fabsf(s);
        buf[i] = (SInt16)(s < 0 ? s * 32768.0f : s * 32767.0f);
    }
    _hpX = xPrev;
    _hpY = yPrev;
    return peak > 0.0005f; // 静音时不发包，省电省带宽
}

- (void)sendBytes:(const void *)bytes length:(UInt32)len {
    if (_sockfd < 0 || !_running) return;
    sendto(_sockfd, bytes, len, 0, (const struct sockaddr *)&_dest, sizeof(_dest));
}

- (void)stop {
    [self cleanup];
    self.status = @"已停止";
}

- (void)cleanup {
    _running = NO;
    if (_audioUnit) {
        AudioOutputUnitStop(_audioUnit);
        AudioUnitUninitialize(_audioUnit);
        AudioComponentInstanceDispose(_audioUnit);
        _audioUnit = NULL;
    }
    if (_sockfd >= 0) {
        close(_sockfd);
        _sockfd = -1;
    }
    [[AVAudioSession sharedInstance] setActive:NO error:nil];
}

- (void)dealloc { [self cleanup]; }

@end
