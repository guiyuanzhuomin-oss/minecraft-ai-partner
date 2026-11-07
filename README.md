# Minecraft AI 伙伴 · Codex Bridge

一个没有恐怖元素的 Minecraft 实体伙伴：陪伴、护卫、背包与装备、本地工作，以及通过本机 Codex 登录运行的游戏内 AI 对话。

**目前面向 Windows 单人游戏：Minecraft 26.3、Java 25、Fabric Loader 0.19.5+、Fabric API 0.161.0+、Python 3.11+。** 其他游戏版本、平台和多人服务器尚未完成支持验证。

## 下载与安装

到 [Releases](https://github.com/guiyuanzhuomin-oss/minecraft-ai-partner/releases/latest) 下载 `minecraft-ai-partner-0.8.0-windows.zip`，解压到准备长期保留的位置。完整 ZIP 包含模组 JAR、Python 宿主、安装器和源码。仅下载 JAR 可以使用本地伙伴功能，游戏内 AI 对话还需要配套宿主。

1. 安装并启动过一次 **26.3 + Fabric**，安装对应的 [Fabric API](https://modrinth.com/mod/fabric-api)。使用 Java 25。
2. 安装 Python 3.11 或以上，以及 [Codex 桌面端](https://developers.openai.com/codex/app/)，在自己的账号中完成登录。当前伙伴固定使用 `gpt-6.1-terra`、low 推理，需要账号能够调用该模型；不能保证所有账号都可用。程序不会向你索要模型 API Key。
3. **保存并完全退出 Minecraft。** 在解压目录打开 PowerShell，运行以下命令，将路径换成启动器实际使用的**游戏目录**（里面应有 `mods`、`config` 或 `saves`，不是启动器 EXE 所在目录）：

```powershell
python setup.py --instance "D:\Minecraft\MyInstance"
```

可以先加 `--dry-run` 查看安装计划。安装器只部署本项目 JAR 与伙伴宿主配置；会备份已有同名模组和宿主配置，并保留已有会话数据目录。Fabric、Fabric API、Java、Python 和 Codex 由你自行安装。

4. 启动游戏并进入单人世界。按 **G** 打开伙伴菜单，可生成/召回伙伴。给本地服务几秒连接时间，按 **T** 输入“你好，向我挥手”。也支持 `@伙伴` 或 `@Codex` 前缀。回复显示在聊天栏和伙伴头顶。

**保留解压目录。** Minecraft 配置会指向其中的 Python 宿主。升级时将新版解压到新目录后再次运行安装命令；安装器会沿用已有会话数据目录。Codex 每次启动/重连都会自动定位当前已安装版本，无需跟着桌面端更新手工改路径。

## 能做什么

- 实体伙伴支持跟随、停留、召回、无敌、抱起、按准星放下、挥手、坐下、物品栏与装备管理。G可远距离隔墙打开行囊，受困时会自动召回。
- 赶路与追击会自动疾跑、尝试短跳，支持基础连续平台跳跃。可说“跳一下”“跑快点”“慢慢走”。复杂或超出短跳范围的地形可能触发脱困召回。
- 游戏内Terra拥有最高游戏指令权限，可按主人对话自行选择当前游戏注册的指令。例如“放晴、调到正午，再给我两颗钻石”。默认执行身份和相对坐标以主人为准，也支持以伙伴为执行者。
- 护卫以怪物到主人的距离优先选敌，近战追击围绕主人进行。伙伴可吸引反击仇恨并保持无敌，支持近战、远程攻击和玩家误伤保护。
- 常驻环境能力：接触拾取掉落物、开门；不主动踩压力板或破坏耕地。
- 本地任务支持定点拆除、有限混合方块拆除、砍树、收获后补种或换种、收集、取水、取岩浆、钓鱼、喂食。工具、硬度、耐久与掉落采用原版规则。收获可以使用刚收集的作物补种，满包时溢出物品留在地面。
- 按需看图：说“看看眼前的建筑”，取得**玩家视角**的一帧，包含当前材质与光影。尚无伙伴独立相机或语音聊天。
- 本地 MCP：可将现有 Codex 对话接入游戏，读取状态与调用伙伴工具；与游戏内独立会话分别管理。
- 可切换的存档爆炸地形保护；该功能保留原版生物伤害。新存档不默认继承开发者的保护设置。

## 操作

| 操作 | 默认键位 |
| --- | --- |
| 打开伙伴菜单 | G / 右键伙伴 |
| 记住准星目标，随后问“这个是什么” | 对准目标按 H |
| 坐到指向的方块或实体上 | 鼠标上侧键（Mouse5） |
| 站起 | 鼠标下侧键（Mouse4） |
| 抱起 / 放下 | Shift + 上侧键 / 下侧键 |

键位可在游戏控制设置中修改。坐着也可以钓鱼。

在聊天栏说“停下”“回来”“别攻击”会先由模组本地执行，不必等待模型生成。普通闲聊保留正在执行的本地工作，新消息会取消旧的模型回合，阻止迟到动作。

## 会话、数据与运行方式

游戏模组处理寻路、护卫、任务和动作；Python 宿主接收主人消息，通过 Codex App Server 创建/恢复按世界路径与主人 UUID 保存的独立会话。同一世界、同一玩家退出重进会恢复原会话，临时连接失败不会直接换一个新对话。移动存档路径或更换玩家 UUID 会改变会话归属。

平时只附简短状态，自动附加内容最多 2400 字符。背包、目标、资源和完整环境通过工具按需读取。模型空闲时不发起推理；仍有本地状态轮询。聊天、选中的游戏状态、明确请求的截图会经 Codex 发送给模型服务，并使用你自己的账号额度；它不是离线大模型。

桥接监听 `127.0.0.1`，首次启动随机生成访问令牌。宿主通过动态游戏工具与MCP指令扩展连接Terra，恢复原会话时也会加载扩展。指令和动作附带会话、回合及请求标识，取消旧回合后拒绝迟到动作，重复指令请求复用执行结果。请把生成的 `config/ai-partner-bridge.json`、宿主记忆、日志与截图保留在本机。

安装后的 `config/ai-partner-host.json` 指定 `data_dir`。该目录中的 `status.json` 显示连接状态，`events.jsonl` 记录回合/工具/用量，`memory.json` 保存世界与玩家对应的 thread_id、明确记忆和近期对话。删除它会影响会话接续。游戏聊天不会自动出现在你当前打开的 Codex 聊天窗口中。

详细配置与故障处理见 [安装与排查](docs/INSTALL.md)，MCP 配置见 [MCP 接入](docs/MCP.md)。

## 源码与验证

源码仓库与 GitHub 自动生成的 Source ZIP 不附游戏 JAR、第三方模组或构建依赖。直接游玩请下载上面的完整发行 ZIP。

```powershell
python host_verify.py
python -m unittest discover -s tests -v
```

这两项只执行本地模拟与安装器检查，不启动 Minecraft 或请求模型。`python host_session_verify.py` 会额外调用你登录的真实 Terra 模型，验证同一会话跨宿主重启恢复，并归档它专用的测试对话；会消耗账号额度。

本项目使用本地已安装的 26.3 开发 classpath 编译，不下载或再分发 Minecraft：

```powershell
python build.py --instance "D:\Minecraft\.minecraft\versions\Fabric26.3" --jdk "C:\Java\jdk-25"
```

构建脚本目前要求该版本目录有**同名 JSON/JAR 及展开后的 libraries 元数据**，依赖在其两层上级的 `libraries` 中，且版本目录的 `mods` 中已有对应 Fabric API。继承式官方启动器元数据或不同实例布局需要先整理 classpath；脚本不是通用启动器。产物为 `dist/ai-partner-bridge-0.8.0+26.3.jar`。

已有验证范围与限制见 [验证记录](docs/VERIFICATION.md)，版本变化见 [CHANGELOG](CHANGELOG.md)。开发版本仍可能有兼容问题，使用存档前请保留备份。

## 许可

本项目代码与随附伙伴资源按 [MIT](LICENSE) 发布。Minecraft、Fabric、Python、Codex 等第三方产品遵守各自许可，本仓库不打包其运行时、账号、其他模组、光影包或存档。项目由社区维护，与 Mojang、Microsoft 或 OpenAI 没有官方隶属关系。见 [CREDITS](CREDITS.md) 与 [第三方说明](THIRD_PARTY_NOTICES.md)。
