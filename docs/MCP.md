# 从Codex接入MCP

除游戏内独立Terra会话外，也可在自己的Codex工作区配置本地MCP：

```toml
[mcp_servers.minecraft_ai]
command = "C:/Python/python.exe"
args = ["-X", "utf8", "D:/Tools/minecraft-ai-partner/mcp_server.py", "--instance", "D:/Minecraft/MyInstance"]
enabled = true
```

将示例路径替换为自己的绝对路径。重连MCP后进入世界，先读真实状态再操作。

接口包括状态/准星/H标记、背包、周围环境、伙伴状态/观察/控制/任务、按需截图、聊天、时间天气、物品与传送、爆炸地形保护。完整参数见 `mcp_server.py`。

访问令牌由本机模组生成并由MCP在本地读取，不写入上述示例。工具调用本身不会唤醒空闲的Codex聊天；游戏内常驻宿主负责监听新玩家消息并发起它自己的模型回合。

0.8.0增加`minecraft_execute_command`和`minecraft_companion_motion`。前者支持当前游戏注册的全部指令，具有最高游戏权限，默认`actor=player`，也可选择`companion`。后者支持`auto`、`walk`、`sprint`和`jump`。游戏内宿主自动配置带回合标识的MCP扩展，并为这两个已授权游戏工具设置直接调用。

0.9.0 增加 `minecraft_companion_interact` 和 `minecraft_companion_menu`：前者使用伙伴背包物品放置或与世界交互，后者查看并操作伙伴打开的原版菜单。槽位编号、点击面、目标 UUID 和支持的动作详见工具描述。任务先在本地执行，使用伙伴状态查询结果；打开菜单后按照返回的当前菜单 ID 操作，结束时关闭。原版消耗和配方规则生效，客户端文字编辑及特殊模组界面尚未全部支持。

1.20.1 适配了常用的伙伴控制、任务和交互，具体操作以该版本返回的结果为准。
