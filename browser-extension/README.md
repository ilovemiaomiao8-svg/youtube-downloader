# Download Studio Browser Extension (Chrome / Edge MV3)

## 安装方法 / Installation

1. 打开 Chrome (`chrome://extensions`) 或 Edge (`edge://extensions`)，开启右上角 **开发者模式 (Developer Mode)**。
2. 点击 **加载已解压的扩展程序 (Load unpacked)**，选择本仓库的 `browser-extension` 目录。
3. 在 **Download Studio 桌面端 → 偏好设置 → 浏览器扩展与本地接口** 中点击 **复制接口密钥 (Copy API Token)**，粘贴到浏览器扩展弹窗的 **Connection Settings** 并点击 **Save & Test Connection** 即可。

## 功能 / Features
- 右键任意链接、磁力链或视频页面一键 **用 Download Studio 下载** 或 **直接推送至群晖 Download Station**。
- 可选自动接管大于指定体积（默认 ≥ 10 MB）的浏览器下载任务。
- 仅通过 `127.0.0.1` + Bearer Token 与本机桌面端通信，不上传任何数据到外部服务器。
