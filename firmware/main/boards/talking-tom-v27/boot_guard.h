#ifndef _BOOT_GUARD_H_
#define _BOOT_GUARD_H_

// 连续启动未通过健康检查时，尝试切换到另一个有效 ESP32 应用。
// 回退依赖另一分区内的应用及其联网能力，不保护松翰固件。
namespace BootGuard {
void Init();
void MarkGood();
// 只有健康检查通过，20 秒计时器才会清掉失败计数；
// 健康条件由板级代码提供。
void SetHealthCheck(bool (*fn)());
}

#endif // _BOOT_GUARD_H_
