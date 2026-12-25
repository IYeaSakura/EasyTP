# EasyTP

<div align="center">

[![PaperMC](https://img.shields.io/badge/PaperMC-1.20.1%20--%2026.4.1-004ee9?logo=minecraft&logoColor=white)](https://papermc.io/)
[![Purpur](https://img.shields.io/badge/Purpur-1.20.1%20--%2026.4.1-9b59b6)](https://purpurmc.org/)
[![Folia](https://img.shields.io/badge/Folia-1.20.1%20--%2026.3-ff9800)](https://papermc.io/software/folia)
[![Java](https://img.shields.io/badge/Java-17%2B-e76f00?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![Maven](https://img.shields.io/badge/Maven-3.9+-C71A36?logo=apache-maven)](https://maven.apache.org/)
[![Adventure](https://img.shields.io/badge/Adventure-MiniMessage-00bfa5?logo=bookstack)](https://docs.advntr.dev/minimessage/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

</div>

适用于 PaperMC、Purpur 1.20.1 – 1.21.11 以及 26.1.2 – 26.4.1（Folia 支持至 26.3）的轻量级传送插件，提供随机传送、TPA 请求和多回家管理。所有传送都使用可配置的延迟倒计时，支持移动和受伤取消、粒子效果，以及 MiniMessage 格式化的聊天输出。

[功能特性](#功能特性) | [技术栈](#技术栈) | [项目结构](#项目结构) | [快速开始](#快速开始) | [开发](#开发) | [构建与部署](#构建与部署) | [配置](#配置) | [命令与权限](#命令与权限) | [核心设计](#核心设计) | [故障排除](#故障排除) | [贡献](#贡献) | [许可证](#许可证)

---

## 功能特性

### 随机传送
- **标准 RTP**：传送到可配置半径内的随机安全地面位置。
- **螺旋采样**：坐标来自带权重环带上的黄金角螺旋，搜索不会退化成在海洋或岩浆湖上的重试循环。
- **异步校验**：候选区块在主线程之外通过 `ChunkSnapshot` 检查，随后同步传送。
- **空间记忆**：已判定为安全或不安全的格子会跳过、不加载区块，并以有界 LRU 缓存并持久化到 SQLite。
- **预载池**：安全位置提前进入热/冷/候选三级池，因此 `/rtp` 通常能立即返回。
- **结构 RTP（已废弃）**：`/rtp structure <structure>` 由 `rtp.structure.enabled` 控制，默认关闭，并计划移除。
- **世界边界感知**：越界坐标在任何校验之前就被丢弃。
- **单次性能日志**：每次 `/rtp` 都会输出一行 `[RTP-PERF]` 控制台日志，包含搜索与总耗时、进程 CPU 时间与负载、堆内存、TPS 与平均 tick 耗时。默认开启，可用 `rtp.performance-report.enabled: false` 关闭。
- **不安全方块过滤**：可配置被视为不安全落脚点的方块列表。
- **液体规避**：可选禁止传送到水、岩浆、海带和气泡柱上。

### TPA 请求
- **/tpa <player>**：请求传送到另一名玩家身边。
- **/tphere <player>**：请求另一名玩家传送到你身边。
- **/tpaccept**：一键点击或命令接受待处理请求。
- **/tpdeny**：拒绝待处理请求。
- **可点击消息**：聊天消息中嵌入同意/拒绝按钮，支持悬停和点击事件。
- **请求超时**：待处理请求在配置超时后自动过期。

### 家
- **/sethome [name]**：将当前位置保存为命名家。
- **/home [name]**：传送至已保存的家。
- **/delhome [name]**：删除已保存的家。
- **/homelist**：打开分页箱子 GUI 列出所有家。
- **家 GUI**：左键传送，Shift + 右键删除，右键编辑；编辑菜单可将家重置为当前位置，或通过聊天重命名。图标按家所在维度选择（草方块、地狱岩、末地石）。
- **多个家**：可配置每位玩家最多可设置的家数量。
- **持久化存储**：家存储在内置 SQLite 数据库（`plugins/EasyTP/data.db`）中。首次启动会导入已有的 `homes.yml` 并重命名为 `homes.yml.migrated`。

### 购买家上限
- **/buyhome [数量]**：用服务器货币购买额外的家上限；不带参数时显示当前上限、下一个价格和剩余可购买次数。
- **/homelist 里的绿宝石按钮**：同一个功能的图形入口，左键买 1 个。
- **阶梯价格**：`home.slots.first-price` 是第一个的价格，`home.slots.formula` 决定之后怎么涨。公式只支持一元一次式，`x` 代表上一次的价格：
  - `x`（默认）不涨；`1.5x` 每次 1.5 倍；`1.1x+50` 每次 1.1 倍再加 50；`x+50` 每次加 50；`250` 固定价。
  - 结果四舍五入到整数，最低 0。写错会在控制台报警并退回 `x`。
- **上限来源**：`base + 已购买`，再被 `home.slots.max` 截断。数据库只存"买了几个"，不存结果——所以改配置对所有人立即生效。
- **钱不会白花**：扣款先于写库；写库时由事务判定真正给了几个，没给够的部分自动退回。

### 世界地标（/swarp）
- **/swarp**：打开地标列表，按热度从高到低。左键传送，右键（自己的地标）编辑，Shift + 右键删除（会先弹确认）。
- **新建**：列表底部有「新建地标」按钮，点一下在聊天里输入名字即可，不用敲 `/swarp create`。创建成功后自动进入编辑界面。
- **操作说明**：列表底部还有「操作说明」按钮（`/swarp help` 同样打开），列出每个按键的作用，不用记指令。
- **/swarp create <name>**：在当前位置创建一个地标，花费 `swarp.create-cost`（默认 20000）。**必须站在自己的领地上**——判定的是"所有者"，被信任、有建造权限都不算，因为地标会把全服玩家传送进来。
- **/swarp edit <name>**：打开编辑界面，可以设置图标（从背包里点选，不消耗物品）、三行介绍、传送单价、购买热度、删除。
- **传送收费**：`/swarp price <name> <amount>` 设置单价（默认 0 = 免费），费用在**抵达时**从乘客扣给地标所有者。倒计时被取消（移动/受伤/掉线）不会扣钱。
- **热度**：
  - 别人每成功传送来一次，地标 +10 热度（`swarp.heat.per-teleport`）。
  - 每个玩家每天最多贡献 100 点（`swarp.heat.daily-per-player`），可以给同一个地标，也可以分散给多个。
  - 地标所有者传送到自己的地标不贡献热度（`swarp.heat.owner-contributes`）。
  - 每天按 `swarp.heat.decay-percent`（默认 5%）衰减一次，时间点由 `swarp.heat.decay-hour` 决定；服务器当时离线则顺延到下次启动。
  - 可以直接买热度：`swarp.heat.buy-price-per-100`（默认 1000 金币 / 100 热度），`/swarp buyheat <name> <heat>`，必须是 100 的倍数。
- **为什么这样设计**：创建要花钱（防刷），热度只能由别人来产生（防自刷），而且每天衰减（榜单会新陈代谢）。地标是玩家用脚投票投出来的，不是买出来的。

### CTP 付费广播（/ctp）
- **/ctp <消息>**：花 `ctp.cost`（默认 100 金币）向全服喊一句，所有人的聊天栏里出现一条 **`【点击传送】 你的名字：消息`**。
- **点一下就走**：任何人点【点击传送】，会被传送到**你发送这条广播时所站的位置**——不是你现在的位置。位置在发送瞬间就记下来，所以广播挂了几分钟也不会把人送到一个你已经走开的点。
- **有效期**：广播的可点击时长由 `ctp.broadcast-ttl-seconds` 决定（默认 300 秒）。过期后按钮还在聊天记录里，但点击会提示「广播已过期」，位置快照同时丢弃。
- **钱怎么算**：发送时扣一次，点击免费；发送受 `commands.ctp.cooldown`（默认 60 秒）限制，防止刷屏。经济系统不可用且价格大于 0 时直接拒绝发送，不会免费送出付费服务。
- **领地**：默认开启 `griefprevention.ctp.block-target-in-claim`——广播位置落在你没有建造权限的领地里时，点击会被拒绝。这一项默认是**开的**（和 `/tpa`、`/tphere` 相反），因为广播面向全服，陌生人也点得到，不该成为进别人领地的后门。
- **消息是纯文本**：玩家输入里的 MiniMessage 标签会被原样显示，不会被解析，所以伪造颜色、假前缀、甚至伪造点击事件都不成立。
- **权限**：`easytp.command.ctp`（默认所有人）。撤销它就等于同时禁止该玩家发送广播和点击别人的广播。

### 从 EssentialsX 迁移
- **/easytp migrate-essentials [dry-run]**：把 EssentialsX 里的家导入 EasyTP（权限 `easytp.admin.migrate`，默认 `op`），控制台同样可用。
- **仅限管理员**：整条 `/easytp` 命令由 `easytp.admin.access` 门禁（默认 `op`）把守。没有它的玩家既看不到这条命令，也执行不了——导数据同样不行。
- **数据在哪**：EssentialsX 为每位玩家在 `plugins/Essentials/userdata` 下存一个 YAML 文件。该目录会被自动发现；`migration.essentials.folder` 可以覆盖它，也可以直接指向 `userdata` 目录或填写绝对路径。
- **两种格式都读**：EssentialsX 2.20 及以后的文件以玩家 UUID 命名、世界以 UUID 记录；更早的文件以玩家名命名、世界以名称记录。两者都能导入；若世界后来改过名，也能通过 UUID 找到。
- **只读**：不会向 EssentialsX 写回任何东西，也不移动或删除任何文件，因此可以重复导入，也便于两边对照。
- **同名冲突**：EasyTP 里已有的同名家默认保留；把 `migration.essentials.overwrite` 设为 `true` 才会被覆盖。
- **试运行**：加 `dry-run` 只会报告结果，不写入任何数据。
- **改名**：EssentialsX 允许 EasyTP 不接受的名字，比如文件夹家 `base/room`，这类家会导入为 `base_room`，并在结果里报告改名。
- **跳过的家**：所在世界未加载的家无法传送，会被跳过；服务器不认识的玩家的家同样跳过。
- **覆盖所有玩家**：导入会遍历 EssentialsX 目录下的每一个玩家文件，不只是在线玩家。结果会说明其中有多少名玩家被同步（`已同步 14/16 名玩家`），无法匹配到 UUID 的玩家会按名字列出——这些人的家仍只留在 EssentialsX 里。
- **超出上限**：超过 `home.max-homes` 的家照样导入——玩家本来就有的家不会被收走——但在删掉一个之前，该玩家不能再新建家。

### 主城与出生点
- **/sethub [name]**：将当前位置保存为全服共享的主城（权限 `easytp.command.sethub`，默认仅 OP）。
- **/hub [name]**：传送至主城。任何玩家都能使用，只有管理员能创建或删除主城。
- **/hubs**：列出所有主城及其世界与坐标，玩家据此知道有哪些名字可用。
- **/delhub [name]**：删除主城（权限 `easytp.command.delhub`，默认仅 OP）。控制台同样可以执行。
- **可建多个主城**：一个服务器可以同时保留多个主城——主城本身、副本入口、市场——按名字切换。
- **/spawn**：传送到玩家当前世界的出生点，与原版 `/spawn` 一致；可用 `commands.spawn.world` 固定到某一个世界。
- **与家不同**：主城全服共享，单独建表存放——玩家既不能用 `/sethome` 覆盖服务器出生点，也不会因为删掉一个家而把主城一起删掉。
- **持久化存储**：主城与家存在同一个 SQLite 数据库里（`easytp_hubs` 表），启动时载入内存。

### 返回
- **/back**：回到上一次传送前所在的位置——随机传送、家、玩家互传都算。
- **死亡点**：若在那之后死亡过，`/back` 会把你送到死亡的位置。
- **点击返回**：重生后，聊天里会出现一条可点击的提示，点一下就回到死亡的位置。底层就是 `/back`，规则完全一致。默认开启，用 `death.clickable-return.enabled: false` 关闭。
- **来回切换**：使用 `/back` 时会记录你当前所在的位置，因此再执行一次 `/back` 就能再回去——两个位置互换，与大多数服务器上的 `/back` 行为一致。
- **仅存于内存**：返回点保存在内存中，重启即清空；死亡点在再次传送后即失效。
- **允许跨维度**：默认允许，因为回程本来就可能跨维度；需要限制时用 `dimensions.back`。

### 延迟传送
- **倒计时计时器**：传送完成前可配置延迟。
- **标题倒计时**：可选屏幕标题显示剩余秒数。
- **移动取消**：移动会取消待处理传送。
- **受伤取消**：受到伤害会取消待处理传送。
- **粒子效果**：倒计时期间产生传送门与附魔粒子，到达时产生末地烛与村民粒子。

### 冷却与权限
- **按命令冷却**：每个命令都有自己的 `commands.<command>.cooldown`，**按玩家独立计时**，绝不跨玩家共享。设为 `0` 即关闭冷却。
- **按命令延迟**：倒计时长度按命令配置在 `commands.<command>.delay`。
- **命令类**：命令分为六类，每类有独立开关：

  | 类 | 开关 | 包含命令 |
  |----|------|----------|
  | RTP | `commands.rtp.enable` | `/rtp` |
  | 玩家传送 | `commands.player-teleport.enable` | `/tpa`、`/tphere`、`/tpaccept`、`/tpdeny` |
  | 家 | `commands.home.enable` | `/home`、`/sethome`、`/homelist`、`/delhome` |
  | 返回 | `commands.back.enable` | `/back` |
  | 主城 | `commands.hub.enable` | `/hub`、`/sethub`、`/hubs`、`/delhub` |
  | 出生点 | `commands.spawn.enable` | `/spawn` |

  关闭某一类会**注销**该类命令，玩家无法看到或执行。修改开关需要重启服务器。
- **管理员绕过**：`easytp.admin.bypass-cooldown` 允许管理员跳过冷却。

### 维度控制

有两个互相独立的设置，一个管**命令能在哪使用**，另一个管**能把玩家送到哪**：

- **按命令白名单**：`dimensions.<command>` 把命令限制在指定维度内。每个命令都有自己的列表
  （`rtp`、`home`、`sethome`、`delhome`、`tpa`、`tphere`、`tpaccept`、`tpdeny`、`hub`、`sethub`、
  `delhub`、`spawn`）。列表缺失或为空表示**不做限制**，这也是默认行为。
- **跨维度开关**：将 `teleport.allow-cross-dimension` 设为 `false` 后，任何会把玩家送到其他维度的
  传送都会被拒绝，并在提示中说明来源与目标维度。覆盖 `/home`、`/tpa`、`/tphere`、同意请求，
  以及从 `/homelist` GUI 传送。`/rtp` 不受影响——它只在玩家当前世界内搜索。
- **按维度区分家的图标**：`/homelist` 中主世界的家显示为草方块、下界为地狱岩、末地为末地石，
  物品 lore 中也会标注维度。

#### `/homelist` 的限制方式

`/homelist` 是**查看**入口，因此刻意不做维度限制：在任何维度都能打开，只有关闭整个家命令类
（`commands.home.enable: false`）才会禁用它。它**能做什么**则按动作分别限制，各自遵循对应的命令：

| GUI 中的动作 | 受什么限制 |
|---|---|
| 左键点击家（传送） | `dimensions.home` + `teleport.allow-cross-dimension` |
| 编辑菜单 → 重置坐标 | `dimensions.sethome`——家会被移动到玩家当前所在维度 |
| Shift + 右键（删除） | `dimensions.delhome` |
| 编辑菜单 → 重命名 | 不受维度限制——重命名不会移动家 |

因此：若 `sethome` 不包含 `THE_END`，站在末地时无法修改家的坐标；若关闭了跨维度传送，
即使能浏览列表，也无法从 GUI 传送到其他维度的家。

### 领地联动（GriefPrevention）

装了 GriefPrevention 的服务器可以让传送功能"尊重领地"，四条规则各自独立开关。
没装 GriefPrevention 时整节自动失效，插件行为与之前完全一致。

| 规则 | 配置项 | 默认 | 说明 |
|---|---|---|---|
| 家 | `griefprevention.home.block-untrusted` | **开** | 不能在自己没有权限的领地里 `/sethome`；已设好的家若之后失去权限，`/home` 会拒绝传送并说明是谁的领地 |
| `/tpa` | `griefprevention.tpa.block-target-in-claim` | 关 | 目标玩家站在你没有权限的领地里时，拒绝请求 |
| `/tphere` | `griefprevention.tphere.block-target-in-claim` | 关 | 同上——避免把别人从他的领地里"拽"出来 |
| `/rtp` | `griefprevention.rtp.skip-claims` | **开** | 落点跳过所有领地（含管理员领地） |

**判定标准**是"你有没有权限在这里建造"：自己的领地、被信任的领地、被授权建造的领地都算有权限。
`/homelist` 的"重置坐标"与 `/sethome` 同规则；`/tpaccept` 时会再检查一次，因为请求发出到接受之间，
信任可能已经被撤销。

**`/rtp` 为什么几乎不花钱**：候选点在**加载区块之前**就被丢弃。落点判定用的是插件自己维护的粗网格索引
（边长 32 格），一次查询就是一次二分查找，不碰 GriefPrevention 的数据结构，也不分配对象——因此可以放心地
在异步校验线程里对每个候选点调用。索引默认每 30 秒重建一次（`griefprevention.rtp.refresh-seconds`），
但**真正传送前还有一次精确复核**，所以刚圈好的地不会被误闯。

**避让距离**：`griefprevention.rtp.padding`（默认 32 格）。受格子粒度影响，实际避让距离最大可能达到
`padding + 32`。宁可多让一格，也不要把玩家丢进别人的工地。

**出问题时的表现**：如果 GriefPrevention 的接口发生变化，插件会在控制台打一行警告，然后**放行**所有操作
——领地限制失效，但传送功能不受影响。这比让所有人无法传送要好。

**权限**：`easytp.admin.bypass-claims`（默认 `op`）跳过上述全部限制，管理员建主城时需要它。

### 本地化
- **语言文件**：玩家可见文本位于 `lang/messages_en.yml` 和 `lang/messages_zh.yml`，由 `language` 设置选择。
- **控制台日志**：控制台文本位于 `lang/console_en.yml` 和 `lang/console_zh.yml`，同样跟随 `language`。这两份文件**只从 JAR 读取**，不会复制到 `plugins/EasyTP/`——数据目录里的旧副本会静默掩盖新版本新增的键。
- **回退**：三级覆盖，后者胜出——内置英文文件 → 内置的同语言文件 → `plugins/EasyTP/` 里的文件。中间这一层是为升级准备的：语言文件只在首次启动时复制一次，之后永不覆盖，所以老服务器上的副本会缺掉新版本加入的键。若直接从旧副本回退到英文，就会出现「中文界面里冒出一个英文按钮」；现在缺的键由**同语言**的内置文件补上，只有真正没翻译的键才显示英文。补齐时控制台会打印一行提示（`lang/messages_zh.yml 缺少 N 个键…`），想自定义这些键请手动补进文件。
- **记录行固定英文**：`[RTP-PERF]` 与周期性 `[DEBUG][rtp]` 汇总中的 `key=value` 行是记录格式，会被逐字段贴进 issue，因此有意不翻译。
- **价格只用 `<price>`**：经济桥的 `format()` 返回值**已经带货币标记**（符号或名称），所以消息模板只放 `<price>`，不再追加 `<currency>`——两者同时用会拼出 `100.00 $ coins` 这种重复。
- **注释为中文**：内置的 `config.yml` 与 `plugin.yml` 使用中文注释；英文用户请以 `README.md` 的配置参考为准。

### 管理
- **热重载**：`/easytp reload` 无需重启服务器即可重新应用 `config.yml` 与语言文件（权限 `easytp.admin.reload`，默认 `op`）。

---

## 技术栈

### 核心技术

| 类别 | 技术 | 版本 |
|------|------|------|
| 平台 | PaperMC / Purpur | 1.20.1 – 1.21.11 与 26.1.2 – 26.4.1 |
| 平台 | Folia | 1.20.1 – 1.21.11 与 26.1.2 – 26.3 |
| 语言 | Java | 17+（在更新版本的 Java 21/25 服务端上同样运行） |
| 构建工具 | Maven | 3.9+ |
| 核心 API | `io.papermc.paper:paper-api` | 1.20.1-R0.1-SNAPSHOT（已固定，最低支持版本） |
| 文本格式 | Adventure / MiniMessage | 由 Paper 提供 |

### 支持的平台

| 服务端 | 状态 | 说明 |
|--------|------|------|
| **PaperMC 1.20.1 – 1.21.11** | 支持 | 以 1.20.1 API 编译并产出 Java 17 字节码，因此同一个 JAR 可在该区间的所有版本上加载（也能运行在 1.21.x 所需的 Java 21 上）。 |
| **PaperMC 26.1.2 – 26.4.1** | 支持 | 新的 `year.drop` 版本号系列。这些服务端接受 `api-version: '1.20'`，且插件用到的 API 在 26.4.1 上全部仍然存在。26.4.1 是目前最新的 Paper 构建，但仍为 beta；26.3 是当前稳定线。 |
| **PurpurMC 1.20.1 – 1.21.11 与 26.1.2 – 26.4.1** | 支持 | Purpur 是 Paper 的直接替换品。EasyTP 没有引入任何 `org.purpurmc` 代码，也不使用 NMS，因此行为完全一致。 |
| **Folia** | 支持 | 已声明 `folia-supported: true`，且只使用 Paper 与 Folia 共有的区域感知调度器。已在 Folia 26.3（build 30）上验证。见下方 [Folia 支持](#folia-支持)。 |

截至 2026-12-25，Paper 26.4.1 build 90 是最新的 Paper 构建但仍为 beta；26.3 是当前稳定线。
Folia 尚无 26.4.1 构建，因此 Folia 的验证范围仍为 26.3。

### 跨版本支持

同一个 JAR 覆盖整个区间，构建时**固定编译最低** API（`1.20.1`），原因有两个：

- `plugin.yml` 中的 `api-version: '1.20'` 正是 1.20.1 所报告的版本。若声明 `26.x`，所有
  1.20.1 – 1.21.11 服务端都会以 `Unsupported API version` 拒绝加载；声明低于 1.20.1 也没有必要。
- 以 1.20.1 编译可以从根本上避免误用仅存在于更新版本中的 API。版本间被重命名的常量不再以
  编译期常量引用，而是由
  [`ServerCompat`](src/main/java/net/sakurain/mc/easytp/util/ServerCompat.java) 在运行期解析：
  `Material.GRASS` → `Material.SHORT_GRASS`（1.20.3），以及 `ENCHANTMENT_TABLE` /
  `SMOKE_NORMAL` / `FIREWORKS_SPARK` / `VILLAGER_HAPPY` 四个粒子（1.20.5）。若直接引用其中任一
  名称，要么无法编译，要么会在另一半版本区间抛 `NoSuchFieldError`。

源码另外已验证可在 `1.21.11`、`26.1.2`、`26.3` 与 `26.4.1` API 下编译通过（见 [开发](#开发)），产物也在真实服务端上
做过加载测试：

| 服务端 | 测试构建号 | 验证内容 |
|--------|-----------|----------|
| Paper 1.20.1 | 196 | 插件正常启用、`/easytp reload`、创建 SQLite `data.db`，以及背包 / 标题 / 物品元数据 / PDC / MiniMessage / 粒子调用全部成功 |
| Paper 1.21.11 | 132 | 同上，且同一个 JAR 能通过 Paper 的插件重映射器加载 |
| Paper 26.2 | 135 | 同上，运行于 Adventure 5 运行时 |
| Paper 26.3 | 273 | 同上，运行于 Adventure 5 运行时，并额外验证了性能报告的采样与输出 |
| Paper 26.4.1 | 90（beta） | 冒烟测试：1.20.1 基线的 JAR 能在 26.4.1 beta 运行时加载并启用；未重复执行完整 API 探针 |
| Purpur 26.3 | 2662 | 与 Paper 26.3 相同的检查（Purpur 是 Paper 的直接替换品） |
| Folia 26.3 | 30 | 以 `folia-supported: true` 加载、启用、重载并通过全部 API 探针；TPS/MSPT 显示 `n/a`，因为 Folia 未提供 Paper 的 tick 时间 API |

---

## 项目结构

```
EasyTP/
├── pom.xml                                # Maven 构建配置
├── LICENSE                                # MIT 许可证
├── README.md                              # 英文文档
├── README_zh.md                           # 中文文档
├── AGENTS.md                              # 面向 Agent 的开发指南
└── src/
    ├── main/
    │   ├── java/net/sakurain/mc/easytp/
    │   │   ├── EasyTPPlugin.java          # 插件入口
    │   │   ├── command/                   # 每个命令一个执行器，外加 Tab 补全
    │   │   ├── gui/                       # 家与地标的 列表/编辑/帮助/确认 界面、图标、点击分发
    │   │   ├── listener/
    │   │   │   └── PlayerListener.java    # 移动、受伤和退出处理
    │   │   ├── manager/
    │   │   │   ├── TeleportManager.java   # 冷却、延迟传送、TPA、家、特效
    │   │   │   ├── HubManager.java         # 全服主城：缓存、增删改查、传送
    │   │   │   ├── SpawnManager.java       # 世界出生点
    │   │   │   ├── CtpManager.java         # /ctp 付费广播：快照、扣费、可点击按钮
    │   │   │   └── BackHistory.java        # /back 的返回点
    │   │   ├── rtp/                       # 随机传送引擎
    │   │   │   ├── RtpEngine.java         # 预载池调度、异步校验、安全检查
    │   │   │   ├── RtpStorage.java        # RTP 状态的写回式持久化
    │   │   │   ├── SearchParams.java      # 由配置解析出的搜索参数
    │   │   │   ├── memory/                # 空间记忆缓存与格子状态
    │   │   │   ├── pool/                  # 热/冷/候选三级预载池
    │   │   │   ├── scheduler/             # 线程抽象（Bukkit 实现）
    │   │   │   └── spiral/                # 螺旋坐标生成器与环带
    │   │   ├── storage/                   # SQLite 连接、家/主城仓库与记录
    │   │   └── util/
    │   │       ├── MessageUtil.java       # MiniMessage 加载与发送工具
    │   │       ├── ConsoleLog.java        # 本地化的控制台模板
    │   │       └── NameValidator.java     # 家名与主城名共用的命名规则
    │   └── resources/
    │       ├── plugin.yml                 # 插件元数据与权限
    │       ├── config.yml                 # 默认配置
    │       └── lang/                      # messages_en/zh.yml、console_en/zh.yml
    └── test/java/net/sakurain/mc/easytp/storage/  # JUnit 5：DatabaseManager、HomeRepository、HubRepository
```

---

## 快速开始

### 前置条件

- **服务器**：PaperMC 或 Purpur 1.20.1 – 1.21.11 或 26.1.2 – 26.4.1；Folia 1.20.1 – 1.21.11 或 26.1.2 – 26.3
- **Java**：OpenJDK 17 或更新版本（以服务端自身要求为准：1.20.1 为 17，1.21.x 为 21，26.x 为 25）
- **构建工具**：Maven 3.9+（仅从源码构建时需要）

### 安装

```bash
# 1. 构建插件 JAR
cd EasyTP
mvn clean package

# 2. 将产物复制到服务器 plugins 目录
cp target/EasyTP-1.20.1_26.4.1-1.jar /path/to/server/plugins/

# 3. 启动或重启 Paper 服务器
```

首次启动时，插件会生成：

- `plugins/EasyTP/config.yml`
- `plugins/EasyTP/data.db`（SQLite；家与 RTP 空间记忆）
- `plugins/EasyTP/lang/messages_<locale>.yml`（控制台模板保留在 JAR 内）

---

## 开发

### 构建命令

| 命令 | 说明 |
|------|------|
| `mvn clean package` | 构建插件 JAR（Java 17 字节码，1.20.1 API） |
| `mvn test` | 运行单元测试（JUnit 5，覆盖存储层） |
| `mvn verify` | 构建 + 测试，与 CI 一致 |
| `mvn -o clean package` | 离线构建（跳过远程元数据检查） |
| `mvn -Dpaper.api.version=1.21.11-R0.1-SNAPSHOT -DskipTests package` | 用 1.21.11 API 交叉验证源码 |
| `mvn -Dpaper.api.version=26.3.build.278-stable -DskipTests package` | 用 26.3 API 交叉验证源码 |
| `mvn -Dpaper.api.version=26.4.1.build.90-beta -DskipTests package` | 用 26.4.1 API 交叉验证源码 |

> **跨版本校验。** 最后两条命令不会产出发布用的 JAR，它们只用来证明源码引用的每个符号在更新的
> API 系列上仍然存在。如果将来的版本移除了插件用到的 API，对应命令会在编译期失败，而不是让
> JAR 在玩家的服务端上抛 `NoSuchMethodError`。它们保留 `-Dmaven.compiler.release=17`，只换 API
> 版本，这样连「用了 Java 17 不支持的语言特性」也一并被抓住。跑完后记得重新执行
> `mvn clean package`，否则 `target/classes` 里留下的是针对新 API 编译的产物。

> **测试覆盖到哪。** `mvn test` 用 JUnit 5 对临时目录里的**真实 SQLite 文件**跑：建表、WAL、
> 事务提交与回滚、家数据 CRUD 契约、每玩家家数量限额。`sqlite-jdbc` 与 JUnit 都是 `test` scope，
> 不进 JAR。RTP 引擎、GUI 与线程跳转仍无自动化覆盖——插件只能在真实服务端上做端到端验证，
> 构建通过≠可以上线，仍需在真实 Paper 服务端上跑一次 smoke。

### 代码风格

#### 命名规范

| 项目 | 规范 | 示例 |
|------|------|------|
| 类 | PascalCase | `EasyTPPlugin.java`、`TeleportManager.java` |
| 方法 | camelCase | `randomTeleport`、`sendRequest` |
| 变量 | camelCase | `pendingRequests`、`cooldowns` |
| 常量 | SCREAMING_SNAKE_CASE | `MINI_MESSAGE` |
| 包 | lowercase | `net.sakurain.mc.easytp.command` |

### 约定

- 源码标识符使用英文。
- 玩家可见文本使用 MiniMessage。
- 修改玩家的传送操作在主线程执行。
- `/rtp` 的位置搜索异步执行，随后同步传送。

---

## 构建与部署

### 生产构建

```bash
cd EasyTP
mvn clean package
```

构建产物位于 `target/EasyTP-1.20.1_26.4.1-1.jar`。

发布产物遵循 `<项目名>-<最低支持Paper版本>_<最高支持Paper版本>-<构建次数>.jar`，
例如 `EasyTP-1.20.1_26.4.1-1.jar`；每次发布递增构建次数。

### 构建阶段

| 阶段 | 说明 |
|------|------|
| 1. 编译 | 以 1.20.1 API 将源码编译为 Java 17 字节码 |
| 2. 测试 | JUnit 5 对真实 SQLite 文件跑存储层测试；`-DskipTests` 可跳过 |
| 3. 打包 | 生成插件 JAR |

测试依赖（`junit-jupiter`、`sqlite-jdbc`）都是 `test` scope，不进 JAR，产物仍然无第三方依赖。

### 部署

1. 将 `target/EasyTP-1.20.1_26.4.1-1.jar` 复制到 Paper 服务器的 `plugins/` 目录。
2. 启动或重启服务器。
3. 编辑 `plugins/EasyTP/config.yml` 以自定义消息、RTP 范围和冷却时间。

---

## 配置

所有配置位于 `plugins/EasyTP/config.yml`。

### 默认分区

| 分区 | 说明 |
|------|------|
| `language` | 玩家消息与控制台日志的语言：`en` 或 `zh` |
| `database` | SQLite 数据库文件名 |
| `commands` | 类级开关与按命令的冷却 / 延迟 |
| `rtp` | 螺旋采样、空间记忆、预载池与安全选项 |
| `home` | 每位玩家最大家数量、购买家上限的阶梯价格 |
| `economy` | 经济接入方式（Vault / EasyEconomy 内置） |
| `swarp` | 世界地标：创建费用、每人上限、热度与衰减 |
| `hub` | 主城的默认名称 |
| `tpa` | TPA 开关与请求超时 |
| `effects` | 粒子与音效 |

### 配置参考

权威默认值位于 [`src/main/resources/config.yml`](src/main/resources/config.yml)，
生成的 `plugins/EasyTP/config.yml` 与其保持一致。主要配置项：

| 配置项 | 默认值 | 说明 |
|--------|--------|------|
| `language` | `zh` | 消息与控制台日志的语言 |
| `database.file` | `data.db` | SQLite 文件，相对于 `plugins/EasyTP/` |
| `commands.<class>.enable` | `true` | 类级开关：`rtp`、`player-teleport`、`home`、`back`、`hub`、`spawn`。关闭即注销该类命令 |
| `commands.<command>.cooldown` | `rtp` 15、`tpa`/`tphere` 15、其余 0 | 冷却秒数，按玩家独立计时 |
| `commands.<command>.delay` | `rtp`/`tpa`/`tphere` 5、`home`/`hub` 3、`back`/`spawn` 0 | 倒计时秒数 |
| `rtp.enabled` | `true` | `/rtp` 总开关 |
| `rtp.performance-report.enabled` | `true` | 每次 `/rtp` 输出一行 `[RTP-PERF]`，含耗时与资源开销 |
| `rtp.min-radius` / `max-radius` | `2000` / `5000` | 回退距离范围，仅在未配置 `ring-zones` 时使用 |
| `rtp.overworld-surface-only` | `true` | 主世界是否要求落点上方露天 |
| `rtp.max-scan-depth` | `16` | 从地表向下扫描的最大格数 |
| `rtp.spiral.grid-spacing` | `16` | 螺旋采样点之间的平均间距 |
| `rtp.spiral.ring-zones` | near/mid/far | 带权重的距离环带 |
| `rtp.spatial-memory.cell-size` | `32` | 空间记忆格子边长（格） |
| `rtp.spatial-memory.max-entries` | `50000` | 内存格子缓存上限（按最近最少使用淘汰） |
| `rtp.pool.base-size` | `12` | 预载池基础容量 |
| `rtp.pool.size-multiplier` | `2.0` | 每名在线玩家额外预载的位置数 |
| `rtp.pool.max-validations-per-tick` | `2` | 每 tick 校验的候选数 |
| `rtp.pool.max-chunk-loads-per-tick` | `2` | 每 tick 异步加载的区块数 |
| `rtp.pool.max-in-flight-loads` | `8` | 同时在途区块加载的硬上限（真正的背压） |
| `rtp.pool.player-wait-timeout-seconds` | `15` | 排队玩家等待预载池的最长秒数 |
| `rtp.pool.max-queued-players` | `10` | 预载池补充期间的排队上限 |
| `rtp.biome-blacklist` | 海洋、河流 | 主世界中跳过的生态域 |
| `rtp.allow-liquid` | `false` | 是否允许落在液体上 |
| `rtp.unsafe-blocks` | 岩浆、仙人掌、火…… | 永远不会被视为安全落脚点的方块 |
| `rtp.structure.max-safe-distance` | `256` | 在目标结构周围的搜索半径 |
| `rtp.structure.enabled` | `false` | 已废弃的结构传送，默认关闭 |
| `home.max-homes` | `5` | 每位玩家的家数量上限。**全局值**：按权限分级（`easytp.max-homes.<n>`）尚未实现 |
| `hub.default-name` | `main` | `/hub`、`/sethub`、`/delhub` 不带参数时使用的主城名 |
| `migration.essentials.folder` | `""` | 导入时读取的 EssentialsX 数据目录。留空 = 依次查找 `plugins/Essentials` 与 `plugins/EssentialsX` |
| `migration.essentials.overwrite` | `false` | 同名家已存在时，是否用导入的数据覆盖 |
| `death.clickable-return.enabled` | `true` | 重生后提供一条可点击的返回死亡点提示（底层执行 `/back`） |
| `tpa.enabled` | `true` | TPA 请求总开关 |
| `tpa.timeout` | `30` | 待处理请求的过期秒数 |
| `griefprevention.enabled` | `true` | 领地联动总开关；未安装 GriefPrevention 时自动失效 |
| `griefprevention.home.block-untrusted` | `true` | 禁止在自己没有权限的领地设家/回家 |
| `griefprevention.tpa.block-target-in-claim` | `false` | 目标在无权限领地内时拒绝 `/tpa` |
| `griefprevention.tphere.block-target-in-claim` | `false` | 目标在无权限领地内时拒绝 `/tphere` |
| `griefprevention.rtp.skip-claims` | `true` | `/rtp` 跳过所有领地 |
| `griefprevention.rtp.padding` | `32` | 落点与领地边界的最小距离（格） |
| `griefprevention.rtp.refresh-seconds` | `30` | 领地索引重建间隔（最小 5 秒） |
| `teleport.show-title` | `true` | 屏幕标题倒计时 |
| `teleport.allow-cross-dimension` | `true` | 是否允许把玩家送到其他维度 |
| `dimensions.<command>` | 全部维度 | 该命令允许被使用的维度 |
| `commands.spawn.world` | `""` | `/spawn` 使用哪个世界的出生点。留空表示玩家当前所在的世界 |
| `effects.enabled` | `true` | 传送粒子与音效 |
| `debug.enabled` | `false` | 输出 `[DEBUG]` 详细控制台诊断 |
| `debug.summary-interval-seconds` | `30` | RTP 流水线汇总的打印间隔 |

消息**不在** `config.yml` 中，而是位于 [本地化](#本地化) 一节所述的语言文件里。

---

## 命令与权限

### 玩家命令

| 命令 | 权限 | 默认 | 说明 |
|------|------|------|------|
| `/rtp` | `easytp.command.rtp` | `true` | 随机传送至安全位置 |
| `/tpa <player>` | `easytp.command.tpa` | `true` | 请求传送到玩家身边 |
| `/tphere <player>` | `easytp.command.tphere` | `true` | 请求玩家传送到你身边 |
| `/tpaccept` | `easytp.command.tpaccept` | `true` | 接受待处理 TPA 请求 |
| `/tpdeny` | `easytp.command.tpdeny` | `true` | 拒绝待处理 TPA 请求 |
| `/sethome [name]` | `easytp.command.sethome` | `true` | 设置命名家（默认 `home`） |
| `/home [name]` | `easytp.command.home` | `true` | 传送至命名家 |
| `/delhome [name]` | `easytp.command.delhome` | `true` | 删除命名家 |
| `/homelist` | `easytp.command.homelist` | `true` | 打开家管理 GUI |
| `/back` | `easytp.command.back` | `true` | 返回上一次传送前的位置，或死亡的位置 |
| `/hub [name]` | `easytp.command.hub` | `true` | 传送至主城（默认 `main`） |
| `/hubs` | `easytp.command.hubs` | `true` | 列出所有主城 |
| `/spawn` | `easytp.command.spawn` | `true` | 传送至当前世界的出生点 |
| `/buyhome [数量]` | `easytp.command.buyhome` | `true` | 用货币购买额外的家上限 |
| `/swarp [name]` | `easytp.command.swarp` | `true` | 打开地标列表，或传送到指定地标 |
| `/swarp create/edit/delete/lore/price/buyheat` | `easytp.command.swarp` | `true` | 创建、编辑、删除地标，设置介绍/单价，购买热度 |
| `/swarp ...`（任意地标） | `easytp.command.swarp.admin` | `op` | 无视所有者限制与创建费用 |

> `/rtp structure <structure>` **已废弃且默认关闭**。可通过 `rtp.structure.enabled: true` 重新启用，但计划移除。

`/easytp reload` 见 [管理员命令](#管理员命令)。

### 管理员权限

| 权限 | 默认 | 说明 |
|------|------|------|
| `easytp.command.sethub` | `op` | 使用 `/sethub` 创建或移动主城 |
| `easytp.command.delhub` | `op` | 使用 `/delhub` 删除主城 |
| `easytp.admin.bypass-cooldown` | `op` | 绕过所有传送冷却 |
| `easytp.admin.bypass-claims` | `op` | 绕过 GriefPrevention 领地限制 |
| `easytp.admin` | `op` | 完整管理权限：`/easytp` 的全部子命令 |
| `easytp.admin.access` | `op` | 命令级门禁：能否使用 `/easytp` |
| `easytp.admin.reload` | `op` | 使用 `/easytp reload` |
| `easytp.admin.migrate` | `op` | 使用 `/easytp migrate-essentials` |

`/easytp` 的三个权限构成一个小层级，上表的顺序即是它们的关系：

- `easytp.admin.access` 是**门禁**。`/easytp` 把它挂在命令上，没有它这条命令既不列出也执行不了。
  它本身不授予任何子操作。
- `easytp.admin.reload` 与 `easytp.admin.migrate` 把门禁列为 child，因此只能重载配置的管理员依然
  能敲开这条命令——而导数据依然不在其列。
- `easytp.admin` 是整套权限，一次给全：门禁与两个子命令都包含在内。

门禁刻意不与两个子命令权限共用前缀：权限插件会把 `easytp.admin` 视作 `easytp.admin.migrate` 的
父节点，并在给出父节点时一并给出子节点，那样单个子命令就会悄悄变成整套权限。

若你的权限插件不理会 plugin.yml 里的 children 关系（LuckPerms 只在关闭
`apply-bukkit-child-permissions` 时才会这样），请把 `easytp.admin.access` 与要授予的子命令一起给。

### 管理员命令

| 命令 | 权限 | 说明 |
|------|------|------|
| `/sethub [name]` | `easytp.command.sethub` | 将当前位置设为主城 |
| `/delhub [name]` | `easytp.command.delhub` | 删除主城（控制台可用） |
| `/easytp reload` | `easytp.admin.reload` | 重新读取 `config.yml` 与语言文件 |
| `/easytp migrate-essentials [dry-run]` | `easytp.admin.migrate` | 导入 EssentialsX 里的家（控制台可用） |

两条 `/easytp` 子命令都还需要门禁 `easytp.admin.access`；控制台本身就是 OP，两条都能执行。

### 热重载

`/easytp reload` 无需重启服务器即可重新读取 `config.yml` 与语言文件。

- **立即生效**：消息与 `language`；全部 `commands.<command>.cooldown` / `.delay`；`home.max-homes`；
  `hub.default-name`；`commands.spawn.world`；`death.clickable-return.enabled`；`tpa.*`；
  `rtp.enabled`；`teleport.show-title`；`effects.enabled`；以及 `rtp.spiral`、`rtp.spatial-memory`、
  `rtp.pool`、安全选项与结构传送各节。
- **需重启生效**：`commands.<class>.enable`（命令只在启动时注册一次）与 `database.file`
  （SQLite 连接已打开）。重载会检测到并明确告知。
- **失败安全**：应用之前会先解析文件。若 `config.yml` 不是合法 YAML，重载会被中止、当前配置继续
  正常工作——否则所有设置会静默回退到默认值。

---

## 核心设计

### 随机传送流程

预加载刻意保持"懒"：**没有玩家在线时完全不做任何事**，且区块加载有硬性并发上限，而不只是速率限制。

1. **生成** — 后台任务在带权重的环带上按黄金角螺旋采样坐标。螺旋索引按「世界 + 环带」持久化，因此一个完整周期内不会重复同一个点。生成是**自限的**：会统计已入池与已排队的数量，达到目标（`pool.base-size + 在线人数 × pool.size-multiplier`）即停止。
2. **跳过已知格子** — 每个坐标映射到空间记忆的格子，已记录为不安全的格子直接丢弃，不加载区块。
3. **拒绝越界** — 世界边界之外的坐标在任何校验之前就被丢弃。
4. **校验** — 异步加载候选区块，通过 `ChunkSnapshot` 检查，主线程不接触区块。加载同时受 `pool.max-validations-per-tick`（每 tick 请求数）与 `pool.max-in-flight-loads`（同时在途上限）约束。后者才是关键：没有它，地形生成一旦变慢，待处理的区块 IO 请求就会无界堆积。
5. **判定** — 按维度对纵列分级：
   - **主世界**：从最高的非空气方块向下扫描，最多 `max-scan-depth` 格。地板必须为固体且不在 `unsafe-blocks` 中，脚部与头部必须可通行；开启 `overworld-surface-only` 时还要求落点上方露天。
   - **下界 / 末地**：从天花板之下向下扫描，跳过基岩与液体表面。
6. **入池或丢弃** — 安全点进入预载池（区块已加载进热池，否则进冷池）；失败结果写入空间记忆，避免再次从磁盘检查同一格子。
7. **交付** — `/rtp` 从池中取出就绪位置并启动延迟传送。池为空时玩家会短暂排队，同时按需生成候选。若池中位置的区块已被卸载则会重新加载，若复核发现已不再安全，则回退到新生成的落点，而不是直接失败。

### 家 GUI

- `/homelist` 打开 54 格界面，每页显示 45 个家。
- 图标按世界维度选择（草方块、下界岩、末地石）。
- 左键传送，Shift + 右键删除，右键打开编辑菜单。
- 编辑菜单可将家重置为玩家当前位置，或发起重命名——重命名会消费下一条聊天消息。

### TPA 流程

1. 请求者向目标玩家发送请求。
2. 目标玩家收到带同意/拒绝按钮的可点击聊天消息。
3. 若接受，则在配置延迟后将正确玩家传送。
4. 若拒绝或超时，则通知双方且不执行传送。

### 延迟传送流程

1. 启动倒计时任务，每秒显示标题并生成粒子。
2. 若玩家移动或受伤，则取消任务。
3. 倒计时归零时异步传送玩家。
4. 在主线程显示到达粒子和完成消息。

---

## Folia 支持

EasyTP 在 Paper、Purpur 与 Folia 上无需改动即可运行。插件声明了 `folia-supported: true`，并且**完全
不使用**旧的 `BukkitScheduler`——它在 Folia 上会抛异常，因为根本不存在可供调度工作的单一主线程。

### 线程模型

Folia 把每个世界拆分成独立计时的区域，只有拥有对应区域的线程才能触碰服务端 API。因此插件只使用
Paper 与 Folia **共有**的四个调度器：

| 调度器 | 用途 |
|--------|------|
| `AsyncScheduler` | 区块校验、空间记忆探测、存储落盘——均不触碰服务端 API |
| `GlobalRegionScheduler` | 预载池记账，以及不属于任何具体位置的共享插件状态 |
| `RegionScheduler` | 与具体位置绑定的工作：到达特效、结构查找、同步纵列扫描 |
| `Entity#getScheduler()` | 任何触碰玩家的操作：倒计时、聊天、标题、GUI、传送完成回调 |

在 Paper 上它们分别落在主线程与异步池，因此**同一套代码路径同时服务两个平台**。没有单独的 Folia
构建产物，也没有运行时的平台判断。

已在 Folia 26.3（build 30）上验证：插件能加载、启用、重载，并通过全部 API 探针。区块只在拥有它的
线程上读取——校验快照在区块自身线程生成，结果再通过全局区域发布。Folia 不提供 TPS 与平均 tick
耗时，因此性能报告在那里显示 `tps=n/a mspt=n/a`。

### 区域边界规则

三条不变量保证插件在区域化下正确工作。

- **只有拥有某个区块区域的线程才能读取该区块。** `/rtp` 有意面向数千格以外的区块，因此候选校验走
  `getChunkAtAsync`；仅剩的两处同步读取由 `Bukkit.isOwnedByCurrentRegion(...)` 保护。守卫失败时跳过
  热池条目、走常规异步路径——代价是多一次区块加载，而不是崩溃。
- **特效与完成回调所属的区域通常不同于传送本身。** 到达时粒子在目标位置的区域播放，完成回调则在
  到达玩家自己的区域执行，因为在 Folia 上这两者几乎不可能落在同一线程。
- **倒计时跟随玩家而非全局计时器。** 它通过玩家的实体调度器驱动，因此会随玩家跨区域迁移，并在玩家
  断开时被自动注销——用平台自身的生命周期信号替代了原先的"玩家是否仍在线"检查。

### 面向区域化服务端的搜索调优

区域化让 RTP 搜索在一个方面更省、另一个方面更贵。区域线程会并行执行 Paper 只能串行到单线程上的校验，
但 `/rtp` 仍会读取任何玩家区域之外的区块，而每次读取都会记在拥有该区域的那条线程账上。现有的限制项
正好覆盖这一点：

| 配置项 | 作用 |
|--------|------|
| `rtp.pool.max-in-flight-loads` | 限制同时在途的区块加载数量 |
| `rtp.spiral.ring-zones` | 决定候选点的取样距离，因而也决定搜索会触及多少冷区域 |

在 Folia 服务端上，建议把 `ring-zones` 范围设置得比 Paper 上更小。

---

## 故障排除

### RTP 总是失败

**问题**：`/rtp` 反复提示找不到安全位置。

**解决**：
- 确认世界边界覆盖所配置的环带——边界外的采样点会在校验前被拒绝。
- 缩小 `rtp.spiral.ring-zones` 的半径，或在过于严格时放宽 `rtp.biome-blacklist` / `rtp.unsafe-blocks`。
- 若 `/rtp` 反复重新检查同一区域，调大 `rtp.spatial-memory.max-entries`（被淘汰的格子会重新从 SQLite 读取）。
- 对于下界或末地，确认世界边界足够大。
- 检查服务器日志：异步区块加载失败会被记录，并向玩家反馈 `rtp-failed`。

### TPA 请求未收到

**问题**：目标玩家没有看到请求消息。

**解决**：
- 确保 `tpa.enabled` 为 `true`。
- 确认目标在线且未屏蔽聊天消息。
- 检查请求是否已过期。

### 回家传送失败

**问题**：`/home` 提示家未设置或世界未加载。

**解决**：
- 使用 `/homelist` 确认家名。
- 确保家所在世界已加载。
- 若设置新家失败，检查 `home.max-homes`。

### 构建失败

**问题**：构建时出现 `UnsupportedClassVersionError`。

**解决**：安装 JDK 17 或更新版本并正确设置 `JAVA_HOME`。插件产出的是 Java 17 字节码，而服务端
自身要求更高（1.21.x 为 21，26.x 为 25）。

```bash
java -version
# 预期：openjdk version "17" 或更高
```

### RTP 性能报告

每次 `/rtp` 结束后都会向服务端控制台写一行日志，无论成功、失败还是被取消。该功能默认开启，可用
`rtp.performance-report.enabled: false` 关闭：

```
[RTP-PERF] player=Steve world=world result=success source=cold_pool dest=world[1432.5, 71.0, -388.5]
  search=487.3ms total=5.51s cpu=96.4ms(1.7% of wall) cpuLoad=8.4%
  heap=1024MB/4096MB(delta=+37MB) tps=19.99/20.00/20.00 mspt=2.9ms online=4
```

实际输出是一条完整日志记录，此处为便于阅读而换行。

| 字段 | 含义 |
|------|------|
| `result` | `success`（成功）、`failed`（找不到安全点）、`cancelled`（倒计时被移动、受伤、退出或关服打断） |
| `search` | 从命令执行到找到安全点，即插件真正控制的部分：预载池命中、区块加载与排队等待。未找到位置就失败时为 `n/a` |
| `total` | 从命令执行到玩家真正落地，因此包含配置的倒计时 |
| `source` | `hot_pool` 表示区块已加载、投递无需再加载；`cold_pool` 表示投递前加载了一个区块；未投递时为 `-` |
| `cpu` | 从开始到结束时进程消耗的 CPU 时间，以及它占墙钟时间的比例。该值可能超过 100%，因为它汇总了服务端所有线程（地形生成是多线程的）。短于 250ms 的请求显示 `n/a`，因为进程级计数无法有意义地归因到这么短的窗口 |
| `cpuLoad` | 结束采样时的进程 CPU 负载 |
| `heap` | 已用 / 最大堆内存，以及相对请求开始时的变化量 |
| `tps` | 服务端 1 / 5 / 15 分钟 TPS |
| `mspt` | 平均每 tick 耗时（毫秒） |
| `online` | 写报告时的在线玩家数 |

CPU 与堆内存是**进程级**数据而非单次请求独占：区块加载与地形生成跑在服务端的区块工作线程上，
不存在可归属的单一请求线程。请把它们理解为"这次传送进行时服务端在忙什么"：`search` 很小且
`cpu` 接近 0，说明只是命中预载池后在等倒计时；`cpu` 占比明显或 `mspt` 升高，则说明搜索本身很重。

### 用调试日志定位问题

设置 `debug.enabled: true` 并执行 `/easytp reload`，EasyTP 会输出它正在做什么。每行都带
`[DEBUG][分类]` 前缀，便于从服务器日志中 grep；分类有 `rtp`、`storage`、`teleport`、`cooldown`、
`reload`。

`rtp` 分类还会每隔 `debug.summary-interval-seconds` 打印一次汇总，**且在没有玩家在线时同样打印**
——那恰恰是最难察觉问题的场景：

```
[DEBUG][rtp] ---- RTP summary over 30s ----
[DEBUG][rtp] chunk loads: requested=36 ok=36 failed=0 slow(>=500ms)=4 slowest=1840ms
[DEBUG][rtp] throttle: in-flight=0/8 backpressureSkips=12 idleSkips=0
[DEBUG][rtp] pipeline: generated=36 borderRejected=0 memoryRejected=8 validated=28 unsafe=8
[DEBUG][rtp] serve: hot=0 cold=1 queued=0 queueRejected=0 waitTimeouts=0 staleFallbacks=0
[DEBUG][rtp] spatial memory: hits=214 misses=52 cachedCells=266
[DEBUG][rtp] storage: cellsFlushed=44 spiralFlushed=2 failures=0 pendingCells=0
[DEBUG][rtp] pool[world]: hot=12 cold=2 candidates=0 waiting=0 chunksStillLoaded=14/14
```

怎么读：

| 现象 | 含义 |
|------|------|
| 无人在线却 `idleSkips=0`，且 `requested` 每次汇总都在涨 | 预加载没有进入静止状态——正是当年撑爆堆的那个失控行为 |
| `slow` / `slowest` 持续偏高 | 地形生成跟不上；调低 `rtp.pool.max-in-flight-loads` |
| `backpressureSkips` 与 `requested` 相当 | 在途上限正在起作用 |
| 服务器空闲时 `chunksStillLoaded` 仍接近池容量 | 这些被探测过的区块正被钉在内存里 |
| `misses` 远高于 `hits` 且 `cachedCells` 很低 | `rtp.spatial-memory.max-entries` 太小，LRU 在颠簸 |
| `pendingCells` 持续增长 | 落盘失败，或数据库跟不上 |
| `waitTimeouts` 大于 0 | 玩家请求 `/rtp` 的速度超过了池子的供给速度 |

生产环境请保持 debug **关闭**：输出很啰嗦，每次区块加载都会单独打印一行。

---

## 贡献

欢迎贡献。请遵循以下流程：

1. Fork 仓库。
2. 创建功能分支：`git checkout -b feature/your-feature`。
3. 按代码风格指南进行修改。
4. 本地构建并测试：`mvn verify`。
5. 提交：`git commit -m 'feat: add new feature'`。
6. 推送：`git push origin feature/your-feature`。
7. 创建 Pull Request。

### 代码质量要求

提交 PR 前请确认：

- [ ] 构建成功且测试通过（`mvn verify`）
- [ ] 代码符合项目命名规范
- [ ] 无新增编译警告
- [ ] 玩家传送操作保留在主线程
- [ ] 新增消息使用 MiniMessage 并支持占位符

---

## 许可证

本项目采用 MIT 许可证。详情请参见 [LICENSE](LICENSE) 文件。

```
MIT License

Copyright (c) 2026 Yuyang.Wang

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 联系方式

- **作者**：Yuyang.Wang
- **网站**：[https://sakurain.net](https://sakurain.net)
- **邮箱**：[Yae_SakuRain@outlook.com](mailto:Yae_SakuRain@outlook.com)
- **GitHub**：[https://github.com/IYeaSakura](https://github.com/IYeaSakura)

---

<p align="center">
  Made by Yuyang.Wang
</p>
