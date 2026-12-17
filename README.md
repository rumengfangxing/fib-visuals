# FIB Visuals (`fibvisuals`)

《菌染亵渎 / Fungal Infection : Blasphemy》专用纯客户端视觉与启动特效模组（Minecraft 1.20.1 / Forge 47.4.16）。

## 三阶段无缝启动链路

1. **阶段一：Forge 早期启动窗口 (`com.fibvisuals.early`)**
   - 实现 `ImmediateWindowProvider` SPI，纯 LWJGL / OpenGL 3.2 Core 绘制，零 `net.minecraft.*` 依赖。
   - 深炭黑胶片颗粒底 + 微尘划痕 + 粗体无衬线白字亮红乱码逐字解密 + 细红进度线。
   - **启用方式**：在整合包 `config/fml.toml` 中修改一行：
     ```toml
     earlyWindowProvider = "fibvisuals"
     ```
   - **自定义解密词表**（可选）：新建 `config/fibvisuals-early.json`：
     ```json
     { "words": ["QUARANTINE", "DECRYPT", "PROTOCOL", "FUNGAL", "BLASPHEMY"] }
     ```

2. **阶段二：动态壁纸加载界面 (`com.fibvisuals.loading`)**
   - `FibLoadingOverlay` 接管原生红底 Mojang 加载屏；`ScreenDirtBackgroundMixin` 替换进存档/切维度泥土背景。
   - 支持多层视差壁纸 PNG 或循环帧序列；未放置壁纸贴图时自动回退至程序化暗黑红晕 + 孢子微粒 + 扫描线动态底。

3. **阶段三：战术终端主菜单 (`com.fibvisuals.menu`)**
   - 与阶段二共用 `WallpaperRenderer` 单例与连续时间戳，做到加载完成 → 主菜单**零黑闪无缝衔接**。
   - 左侧战术导航、右上可折叠隔离区通告板、左下自动识别 DLC 徽章栏、右下角一键切回原版界面。

## 壁纸替换与资源路径

- 视差壁纸默认读取：
  - `assets/fibvisuals/textures/gui/wallpaper/bg_far.png`
  - `assets/fibvisuals/textures/gui/wallpaper/bg_mid.png`
- 循环帧序列模式：在 `assets/fibvisuals/fib_visuals/theme.json` 将 `"mode"` 改为 `"sequence"` 并设置 `frame_count` / `fps`，贴图命名为 `frame_000.png`、`frame_001.png` ...

## DLC 扩展规范

任何未来 DLC 只需在自身资源包或模组中加入：

```
assets/<dlc_modid>/fib_visuals/extension.json
```

示例：

```json
{
  "display_name": "POLAR EXPEDITION",
  "version": "1.0",
  "accent_color": "#4AD0FF",
  "notices": [
    { "tag": "DLC", "title": "极寒远征已激活", "body": "已解锁极寒维度主题壁纸与档案语录。" }
  ],
  "loading_tips": [
    "DLC 档案：极寒地带的地下地铁枢纽仍残留着旧世界的电力信标。"
  ]
}
```

模组会自动发现并展示 DLC 徽章、追加通告与语录（亦可通过 `override_wallpaper_layers` 覆盖壁纸图层）。

## 服务端兼容性

`mods.toml` 已配置 `displayTest="IGNORE_ALL_VERSION"`，全部逻辑与 Mixin 均仅在客户端运行，可安全用于联机整合包。
