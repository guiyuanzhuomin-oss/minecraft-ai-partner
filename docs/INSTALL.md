# 安装与排查

分别下载 Minecraft 26.3 或 1.20.1 的完整 Windows ZIP，解压到长期保留的目录。26.3 需要 Java 25、Fabric Loader 0.19.5+ 和 Fabric API 0.161.0+。1.20.1 需要 Java 17、Fabric Loader 0.15+、对应 Fabric API 和 Fabric Carpet 1.4.112+。所有依赖需要自行安装。

先保存并完全退出游戏，然后在发行包目录执行：

```powershell
python setup.py --instance "D:\Minecraft\MyInstance" --dry-run
python setup.py --instance "D:\Minecraft\MyInstance"
```

游戏目录是启动器实际使用的工作目录。安装器验证 JAR 的 Minecraft 版本、备份旧伙伴 JAR 和宿主配置，并沿用已有宿主数据目录。每个完整 ZIP 含对应版本 JAR。两个 JAR 都手动放入 `dist` 时，使用 `--version 26.3` 或 `--version 1.20.1` 指定。

Python 宿主需要 Python 3.11+ 和已登录且能够使用 `gpt-6.1-terra` 的 Codex 账号。程序每次启动自动寻找桌面版 Codex。可用 `--codex "C:\Tools\codex.exe"` 指定独立 CLI。宿主配置保存在实例的 `config/ai-partner-host.json`，默认会话数据位于 `ai-partner-host-data`。

进入世界后说“跟我”或使用 `/伙伴 follow`。26.3 默认 G 打开行囊、H 标记目标，鼠标上/下侧键坐下/站起，Shift 加侧键抱起/放下。1.20.1 默认键位也在控制设置的游戏类别中，可按整合包实际冲突重新绑定。1.20.1 的伙伴行囊包含护卫、范围、主动清怪、跟随和潜行等按钮。

聊天没有回复时，查看宿主数据目录 `status.json` 中的状态和 `last_error`，并确认游戏未暂停、Codex 已登录且有模型权限。游戏日志和 `events.jsonl` 可以帮助定位问题。不要公开令牌或私人聊天记录。

1.20.1 公共版可以通过实例 `config/ai-partner-companion.png` 加载使用者自己的标准 64×64 皮肤。26.3 公共版使用游戏默认外观。两个游戏版本有独立实现，特殊模组界面和跨模组行为依赖实际整合包。
