# 安装与排查

Windows；Minecraft 26.3 / Java 25 / Fabric Loader 0.19.5+ / Fabric API 0.161.0+；Python 3.11+；已登录且可调用GPT-6.1 Terra的Codex。

## 安装器

下载完整发行ZIP、解压并保留目录，退出游戏后运行：

```powershell
python setup.py --instance "D:\Minecraft\MyInstance" --dry-run
python setup.py --instance "D:\Minecraft\MyInstance"
```

游戏目录指启动器设置中的工作目录，不一定等于 `versions` 中的版本文件夹。
安装器创建 `mods/ai-partner-bridge-0.6.0+26.3.jar` 和 `config/ai-partner-host.json`，已有文件先备份到游戏目录的 `ai-partner-host-backups/`。它不会安装Fabric/API或改写存档。

新安装默认把会话数据放在游戏目录 `ai-partner-host-data/`。更新时沿用现有宿主配置中的绝对 `data_dir`，因此更换发行包目录也能保留原会话。必须保持原数据目录可用。

非桌面端的独立Codex CLI可以使用 `--codex "C:\Tools\codex.exe"`。默认 `auto` 每次启动查找桌面端已安装版本，再尝试PATH；不会更改全局Codex登录或配置。

## 看不到回复

1. 进入单人世界、关闭Esc菜单；确认自己的消息已发送进聊天栏。
2. 根据 `config/ai-partner-host.json` 的 `data_dir` 打开 `status.json`。
3. `ready`：已经创建或恢复会话。`thinking`：正在生成。`waiting_for_game`：世界未进入、已暂停或桥接不可达。`waiting_for_owner`：没有唯一的单人主人。`codex_unavailable`：查看 `last_error`，确认Codex更新完成、已登录并有模型权限。
4. `events.jsonl`、`codex.stderr.log` 和游戏 `logs/latest.log` 包含进一步原因。分享日志前删除私人聊天、路径和账号信息；不要上传桥接令牌配置或账号文件。

主机随Minecraft客户端退出而停止。单开后台宿主可用：

```powershell
python companion_host.py run --instance "D:\Minecraft\MyInstance" --data-dir "D:\Minecraft\MyInstance\ai-partner-host-data"
```

同一个数据目录使用单实例锁，不要同时启动多个服务。手动管理时必须使用与游戏配置相同的 `--data-dir`。

## 其他限制

- G或鼠标侧键冲突：在游戏控制设置中重新绑定。
- 提示模型无权限：当前模型固定Terra，不会悄悄换其他模型。
- 光源效果需要另装对应版本的实体动态光源模组和兼容渲染配置；本发行不附第三方模组或光影。
- 图片是玩家视角的一帧，不是持续视频，也不是伙伴独立视角。
- 首次生成的桥接配置中 `allowDedicatedServer` 默认为false。当前游戏内会话只支持单人主人，不能将其视为已支持多人。
