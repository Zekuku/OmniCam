# lafa_guard —— SELinux 标签守卫

## 为什么有它

2026-12-07 的事故：一条 chcon -R 把 /data 下大量文件标签改成 vendor_configs_file，
system_server 读不了 /data/system、/data/misc，卡开机第二屏；restorecon -R /data
又因为 /data 是挂载点被跳过，等于没修。

这个模块在手机侧补两件事：
1. 开机自检关键目录，标签被改坏就修回去；
2. 改之前先备份、出事后一键还原。

## 它修什么、不修什么

修复范围是 /data/system、/data/misc、/data/user/0、/data/adb 等白名单目录自身。
后台只读检查 /data/system、/data/misc、/data/user/0 子树，有差异或无法读取时记日志。
模块 payload 和 /data/local/tmp 在处理范围外。

## 命令

    sh /data/adb/modules/lafa_guard/bin/guard.sh check     # 只看差异
    sh /data/adb/modules/lafa_guard/bin/guard.sh fix       # 修复一级目录，检查二级子树
    sh /data/adb/modules/lafa_guard/bin/guard.sh backup before-x
    sh /data/adb/modules/lafa_guard/bin/guard.sh restore before-x
    sh /data/adb/modules/lafa_guard/bin/guard.sh status

备份只记录白名单目录自身的标签。完整采集后才发布备份。还原时只认这些精确路径，任何条目还原失败都会返回错误。

## 开机行为

- post-fs-data：一级目录快检快修（几十毫秒），日志 /data/adb/lafa_guard/boot.log
- service：延迟 45 秒后台跑只读检查，不阻塞开机

## 边界

电脑端 device_gateway 按白名单放行。手机端守卫负责白名单目录的标签修复，并报告子树里检测出的异常。
