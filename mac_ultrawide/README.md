# AuraDesk — 公司 Mac 纯自编译超宽屏 / 多虚拟屏方案（XREAL Aura）

专为受限的公司 MacBook 设计：
- **零第三方二进制 / 零安装包 / 零 sudo / 零内核驱动（kext）**
- 全部代码只有 2 个可读源码文件（`AuraDesk.swift` + `CGVirtualDisplayPrivate.h`），在本机用 Apple 自带的 `swiftc` 现编现跑。
- 走 **USB-C `adb forward`**（本地 `127.0.0.1` 环回端口，不经过公司 Wi-Fi 防火墙，也支持 `--host <Puck局域网IP>` 无线连接）。
- 全程调用 Apple **VideoToolbox 硬件 H.264 编码** + XREAL Puck **MediaCodec 硬件解码**，60 fps 低延迟。

## 用法（在 Mac 终端直接运行）

```bash
cd mac_ultrawide

# 1. 21:9 清晰超宽屏 (2560x1080 @ 60Hz) — 推荐日常写代码
./build_and_run.sh wide

# 2. 21:9 准 4K 超宽屏 (3440x1440 @ 60Hz)
./build_and_run.sh ultrawide

# 3. 32:9 双 1080p 超级带鱼屏 (3840x1080 @ 60Hz)
./build_and_run.sh superwide

# 4. 同时创建 2 块独立 1920x1080 虚拟屏（在 Puck AuraHacks 里点「主屏 :19850」和「副屏 2 :19851」）
./build_and_run.sh dual

# 5. 同时创建 3 块独立 1920x1080 虚拟屏（端口 19850 / 19851 / 19852）
./build_and_run.sh triple

# 6. 自定义任意组合，比如一块超宽主屏 + 一块竖屏/副屏：
./build_and_run.sh 2560x1080 1920x1080

# 7. 无线模式（不插 USB，走同一局域网）：
./build_and_run.sh wide --host <Puck的Wi-Fi-IP>
```

> **提示**：首次在公司 Mac 运行时，macOS 会提示给终端（Terminal）开启 **录屏权限（Screen Recording）**，这是 `ScreenCaptureKit` 截取虚拟显示器画面的系统要求。按 `Ctrl+C` 停止时会自动销毁全部虚拟显示器，不留残留。
