#import "ViewController.h"
#import "MicCapture.h"

@interface ViewController ()
@property (nonatomic, strong) MicCapture *mic;
@property (nonatomic, strong) UITextField *hostField;
@property (nonatomic, strong) UITextField *portField;
@property (nonatomic, strong) UISlider *gainSlider;
@property (nonatomic, strong) UILabel *gainLabel;
@property (nonatomic, strong) UISwitch *hpSwitch;
@property (nonatomic, strong) UIButton *startBtn;
@property (nonatomic, strong) UILabel *statusLabel;
@end

@implementation ViewController

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = [UIColor colorWithRed:0.055 green:0.043 blue:0.11 alpha:1];
    [[UIApplication sharedApplication] setIdleTimerDisabled:YES]; // 唱歌时防止 iPhone 自动锁屏中断采集
    self.mic = [[MicCapture alloc] init];

    NSUserDefaults *ud = [NSUserDefaults standardUserDefaults];
    NSString *savedHost = [ud stringForKey:@"wm_host"] ?: @"192.168.0.10";
    float savedGain = [ud floatForKey:@"wm_gain"];
    if (savedGain < 1 || savedGain > 8) savedGain = 3;
    self.mic.gain = savedGain;

    UILabel *title = [[UILabel alloc] init];
    title.text = @"🎤 低延迟无线麦克风";
    title.textColor = [UIColor whiteColor];
    title.font = [UIFont boldSystemFontOfSize:24];
    title.textAlignment = NSTextAlignmentCenter;

    UILabel *sub = [[UILabel alloc] init];
    sub.text = @"原生采集 · UDP 直传电视 · 无需证书\n点「开始」后再切到麦动KTV 开唱";
    sub.textColor = [UIColor colorWithRed:0.72 green:0.68 blue:0.85 alpha:1];
    sub.font = [UIFont systemFontOfSize:13];
    sub.numberOfLines = 0;
    sub.textAlignment = NSTextAlignmentCenter;

    self.statusLabel = [[UILabel alloc] init];
    self.statusLabel.text = self.mic.status;
    self.statusLabel.textColor = [UIColor colorWithRed:0.98 green:0.8 blue:0.3 alpha:1];
    self.statusLabel.font = [UIFont systemFontOfSize:14];
    self.statusLabel.textAlignment = NSTextAlignmentCenter;
    self.statusLabel.numberOfLines = 0;

    self.hostField = [[UITextField alloc] init];
    self.hostField.text = savedHost;
    self.hostField.placeholder = @"电视 IP";
    self.hostField.keyboardType = UIKeyboardTypeDecimalPad;
    self.hostField.borderStyle = UITextBorderStyleRoundedRect;
    self.hostField.backgroundColor = [UIColor colorWithWhite:1 alpha:0.1];
    self.hostField.textColor = [UIColor whiteColor];
    self.hostField.attributedPlaceholder = [[NSAttributedString alloc] initWithString:@"电视 IP"
        attributes:@{NSForegroundColorAttributeName: [UIColor lightGrayColor]}];

    self.portField = [[UITextField alloc] init];
    self.portField.text = @"8444";
    self.portField.placeholder = @"端口";
    self.portField.keyboardType = UIKeyboardTypeNumberPad;
    self.portField.borderStyle = UITextBorderStyleRoundedRect;
    self.portField.backgroundColor = [UIColor colorWithWhite:1 alpha:0.1];
    self.portField.textColor = [UIColor whiteColor];

    UIStackView *addrRow = [[UIStackView alloc] initWithArrangedSubviews:@[self.hostField, self.portField]];
    addrRow.axis = UILayoutConstraintAxisHorizontal;
    addrRow.spacing = 10;
    addrRow.distribution = UIStackViewDistributionFill;
    [self.hostField setContentHuggingPriority:UILayoutPriorityDefaultLow forAxis:UILayoutConstraintAxisHorizontal];

    self.gainLabel = [[UILabel alloc] init];
    self.gainLabel.text = [NSString stringWithFormat:@"话筒增益 %.1f×", savedGain];
    self.gainLabel.textColor = [UIColor whiteColor];
    self.gainLabel.font = [UIFont systemFontOfSize:15];

    self.gainSlider = [[UISlider alloc] init];
    self.gainSlider.minimumValue = 1;
    self.gainSlider.maximumValue = 8;
    self.gainSlider.value = savedGain;
    [self.gainSlider addTarget:self action:@selector(gainChanged:) forControlEvents:UIControlEventValueChanged];

    UILabel *hpLabel = [[UILabel alloc] init];
    hpLabel.text = @"85Hz 高通（滤掉伴奏低频）";
    hpLabel.textColor = [UIColor whiteColor];
    hpLabel.font = [UIFont systemFontOfSize:15];
    self.hpSwitch = [[UISwitch alloc] init];
    self.hpSwitch.on = YES;
    [self.hpSwitch addTarget:self action:@selector(hpChanged:) forControlEvents:UIControlEventValueChanged];
    UIStackView *hpRow = [[UIStackView alloc] initWithArrangedSubviews:@[hpLabel, self.hpSwitch]];
    hpRow.axis = UILayoutConstraintAxisHorizontal;
    hpRow.distribution = UIStackViewDistributionEqualSpacing;

    self.startBtn = [UIButton buttonWithType:UIButtonTypeSystem];
    [self.startBtn setTitle:@"开始唱歌" forState:UIControlStateNormal];
    [self.startBtn setTitleColor:[UIColor whiteColor] forState:UIControlStateNormal];
    self.startBtn.backgroundColor = [UIColor colorWithRed:0.55 green:0.25 blue:0.9 alpha:1];
    self.startBtn.layer.cornerRadius = 12;
    self.startBtn.titleLabel.font = [UIFont boldSystemFontOfSize:18];
    [self.startBtn addTarget:self action:@selector(toggleStart:) forControlEvents:UIControlEventTouchUpInside];

    UILabel *tip = [[UILabel alloc] init];
    tip.text = @"手机与电视需在同一局域网；首次点击请允许麦克风权限。\n电视端「无线麦克风」App 页面会显示 UDP 地址。";
    tip.textColor = [UIColor colorWithRed:0.6 green:0.58 blue:0.7 alpha:1];
    tip.font = [UIFont systemFontOfSize:12];
    tip.numberOfLines = 0;
    tip.textAlignment = NSTextAlignmentCenter;

    UIStackView *stack = [[UIStackView alloc] initWithArrangedSubviews:@[
        title, sub, self.statusLabel, addrRow, self.gainLabel, self.gainSlider, hpRow, self.startBtn, tip
    ]];
    stack.axis = UILayoutConstraintAxisVertical;
    stack.spacing = 16;
    stack.translatesAutoresizingMaskIntoConstraints = NO;
    [self.view addSubview:stack];
    [NSLayoutConstraint activateConstraints:@[
        [stack.leadingAnchor constraintEqualToAnchor:self.view.leadingAnchor constant:24],
        [stack.trailingAnchor constraintEqualToAnchor:self.view.trailingAnchor constant:-24],
        [stack.centerYAnchor constraintEqualToAnchor:self.view.centerYAnchor],
        [self.startBtn.heightAnchor constraintEqualToConstant:54]
    ]];
}

- (void)gainChanged:(UISlider *)s {
    self.mic.gain = s.value;
    self.gainLabel.text = [NSString stringWithFormat:@"话筒增益 %.1f×", s.value];
    [[NSUserDefaults standardUserDefaults] setFloat:s.value forKey:@"wm_gain"];
}

- (void)hpChanged:(UISwitch *)s {
    self.mic.highPass = s.on;
}

- (void)toggleStart:(UIButton *)btn {
    if (self.mic.isRunning) {
        [self.mic stop];
        self.statusLabel.text = self.mic.status;
        [btn setTitle:@"开始唱歌" forState:UIControlStateNormal];
        return;
    }
    NSString *host = [self.hostField.text stringByTrimmingCharactersInSet:[NSCharacterSet whitespaceCharacterSet]];
    int port = [self.portField.text intValue];
    if (port <= 0 || port > 65535) port = 8444;
    [[NSUserDefaults standardUserDefaults] setObject:host forKey:@"wm_host"];
    [self.view endEditing:YES];

    NSError *err = nil;
    BOOL ok = [self.mic startToHost:host port:port error:&err];
    self.statusLabel.text = self.mic.status;
    if (ok) {
        [btn setTitle:@"停止麦克风" forState:UIControlStateNormal];
    } else {
        UIAlertController *alert = [UIAlertController alertControllerWithTitle:@"启动失败"
            message:err.localizedDescription preferredStyle:UIAlertControllerStyleAlert];
        [alert addAction:[UIAlertAction actionWithTitle:@"好" style:UIAlertActionStyleDefault handler:nil]];
        [self presentViewController:alert animated:YES completion:nil];
    }
}

@end
