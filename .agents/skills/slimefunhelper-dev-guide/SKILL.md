---
name: slimefunhelper-dev-guide
description: >-
  SlimefunHelper 开发架构与常用 API 速查指南。在当前项目下开发、重构、调试或审查功能模块，涉及 BaseModule、Listener/RenderListener 生命周期与 checkNull、背包/箱子 ScreenHandler 与 Click 执行器、utils 工具选择、核心管理模块（服务器/移动/世界交互/物品栏/战斗）、PacketManager 双队列、生存自动化调度器（PathingSchedular / AdjustmentSchedular）、外部 Mod Hooks 或 StateMachine 状态机时使用。
---

# SlimefunHelper 高效开发指南

在 SlimefunHelper 中编写或修改功能时，先按当前任务定位下方对应的专题子文档，按项目既有接口与生命周期约定实现，避免重复造轮子或触发反作弊/同步误区。

> 若涉及新增模块骨架、`ConfigEnum` 或自定义 `NBTType/AttrKeyValue` 序列化链，另见 `.codex/skills/module-creation`。
> 如需统计当前项目静态代码覆盖率（类/字段/方法跨文件引用率）或定位热点字段与低利用率工具类，可运行：[scripts/analyze_code_coverage.py](../../../scripts/analyze_code_coverage.py)。

## 专题子文档索引

### 基础框架、生命周期与工具

1. **模块框架（`BaseModule` / `INSTANCE` / 注册 / `MovementManager` / `checkNull` / `log` / `addCustomWidgets`）**
   - 索引：`BaseModule` 与 `public static Xxx INSTANCE`（非 `final` 自动填充）写法、`ModuleGroup` / `ModuleManager` / `HackModules`、`registerAll()` 与 `unregisterAll()` 自动托管、`bindFlag()` 启停回调、`EventChannel` 优先级、`MovementManager.registerMovementPipeline(this)`、`BaseModule.checkNull()` 蕴含的非空字段、`log` / `logI18N` 播报与 `addCustomWidgets` 配置 UI 扩展。
   - 详情：[references/01-module-framework.md](references/01-module-framework.md)

2. **Listener 完整生命周期、网络线程模型与 Null Check**
   - 索引：以 `newTick` 对齐的整周期流（`crosshairTarget` 更新 $\rightarrow$ `PreTick` $\rightarrow$ `PreGameTick` $\rightarrow$ `PreInputEvent` / `PostInputEvent` $\rightarrow$ `Movement` / `OtherEntities` $\rightarrow$ `PostEntities` $\rightarrow$ `PostGameTick` $\rightarrow$ `TICK_END` $\rightarrow$ `PostTick` $\rightarrow$ `Render & Handle Network Packet`，标注 `clickSlot` 响应、`options.keys` 写入、`Mouse.tick` 转视角与帧首 `packetApplyBatcher.apply()` / `i == 0` / `i > 1` 边界）、`PacketEventChannel` 的 S2C/C2S 通用通道（`getPacketReceiveChannel()` / `getPacketSendChannel()`）与 `PacketManager` 队列、Null Check 表。
   - 详情：[references/02-listener-lifecycle.md](references/02-listener-lifecycle.md)

3. **`utils/` 与 `hacks/utils/` 常见工具概述**
   - 索引：按职责快速查找 `me.matl114.utils`（底层通用工具，`Debug` 需优先让模块改走 `BaseModule.log*`）与 `me.matl114.hacks.utils`（业务/反作弊/运动/交互/渲染/配置工具）中的现有类与子包。
   - 详情：[references/03-utils-overview.md](references/03-utils-overview.md)

### 核心模块细分索引

4. **服务器模块（兼容服务器与反作弊特性）**
   - 索引：主要集中在兼容服务器行为差异与反作弊（AC）特性上——涵盖 `ServerFeature`（基于 Paper `updateEquipmentOnPlayerActions` 的 `attributeSwap`、`attackStrengthUpdateWithHand` 蓄力重置与 `trackClientAttrUpdate`）、`DisablerManager`（对应 Grim `handleQueuedPlaces`、`CompensatedCameraEntity.isSelf()`、`MultiActionsC`、`PacketOrderF`、`ElytraB`）、`PostManager`（基于 Grim 负数 Transaction / Pong 对齐插值/Velocity/切栏与避开 `PacketOrderF`）、`PacketOrderManager`（Grim `PacketOrderProcessor` 与 `isTickPacket` 客户端镜像）。
   - 详情：[references/04-modules-server.md](references/04-modules-server.md)

5. **移动与视角模块**
   - 索引：`MovementModifier`（优先级常量与 Tick 内各阶段回调）及 `LegalMovementManager` 字段与热点方法（`playerStatus`、`playerPostHackStatus`、`resetPos`、`markForResetRot`、`pushImportantRotation`）、`PlayerStateManager`（热点字段 `lastYaw` / `lastPitch` / `fallDistance` / `lastKnownRealMovementSpeed` 等）、`PlayerInputManager`、`RotationManager`、`LegacySnapRotManager`（Via 1.20.5 / Grim `onePointSeventeenDuplicate` 瞬时转头）、`MovExtra`、`FloatingUtils`（`setGrimFloatingTick` 运动暂停与状态回滚）、`ElytraExtra`（鞘翅会话维持与 `serverSideCancelFly` 恢复、自动重缩放算法 `Al`、`delayQueue` / 存活追踪 / `fireworksLagDelay` 烟花管理）。
   - 详情：[references/05-modules-movement.md](references/05-modules-movement.md)

6. **世界交互与挖掘模块**
   - 索引：`InteractExtra`（`isWithinInteractRange` / `getCurrentInteractBlocksAround`）、`Interact`（`interactBlock` / `placeBlockStrict`）、`SequencedActionManager`（`sequence` 编号、客户端 `PendingUpdateManager` 预测、服务端 `PlayerActionResponseS2CPacket` ACK 与 `EntityInteractionTracker` 实体交互等待）、`MineExtra`、`QueueMine`（`sumitMine`）。
   - 详情：[references/06-modules-world-interact.md](references/06-modules-world-interact.md)

7. **物品栏交互模块（含背包界面与 Click 执行器）**
   - 索引：`InvExtra`（鬼手切物/归位队列、`swapItemToHand` 在四种 `GhostHandMode` 下的行为与 `swapItemToHotbarCache`）、`InventoryManager` / `InvTasks` / `PlayerEntityAccess.getCurrentServerHandler()`（兼容 `KeepInv` 伪关闭界面）、`InvTasks.closeServerScreen()` / `InventoryManager.closeServerScreen()`（替代 `player.closeHandledScreen()`）、`InvTasks.getClickExecutor()`（常规模块点击限速防踢）、正常同步点击走 `mc.interactionManager.clickSlot()`（Mixin 已重定向 `handler`）而 `clickSlotAsync` 面向线程安全与 JS 异步执行器、严禁用 `mc.currentScreen`（可能是客户端界面）判定服务端容器开闭、`ChestHistory` / `CraftHelper` / `FastInv` / `AutoSteal` / `AutoStore`。
   - 详情：[references/07-modules-inventory.md](references/07-modules-inventory.md)

8. **战斗模块**
   - 索引：`InteractExtra`（战斗放置距离与眼高/邻域基准）、`CombatExtra`（攻击距离扩展与武器范围）、`TargetSelector`（`isWithinAttackRange` / `getAttackableEntities` / 好友判断）、`PositionPredict`（`attackPredictArgument` / `getPredictor`）、`CombatManager`。
   - 详情：[references/08-modules-combat.md](references/08-modules-combat.md)

### 网络队列、调度器、外部 Hooks 与状态机

9. **`PacketManager` 双队列与延迟收发**
   - 索引：`packetQueueIn`（`getPacketQueueInEvent` / `ScheduleService` 1ms 轮询与 `FakeLag` 严格放行时序一致 / `ElytraExtra.onArmorGlideDelay` + `scheduleImmediateFlush` 中断防倒挂重排）与 `packetQueueOut`（无轮询仅 Store+Flush、`ElytraJump` 批量发包、`PacketManager.schedule` Netty 线程顺序屏障、`RotationManager` 缓冲优化 `INTERACT -> POST_MOVEMENT` 一次性发送行为、`flushOutBound` + `FlushAction.{FLUSH, DROP, QUEUE}`）、`schedulePostScheduleCallback`、`clearAndShutdown()`。
   - 详情：[references/09-packet-manager.md](references/09-packet-manager.md)

10. **生存调度器（`survival-schedulars`）使用**
    - 索引：`AdjustmentSchedular`（近距局部走位微调）、`PathingSchedular`（长距寻路与补给卸货状态机，共享 `SchedularSettings` 配置）。
    - 详情：[references/10-survival-schedulars.md](references/10-survival-schedulars.md)

11. **`hooks/` 外部模组兼容支持**
    - 索引：`IHooks` 探测降级模式、`BaritoneHooks`、`ViaFabricPlusHooks`、`ViaProtocols`、`LitematicaHooks`、`MeteorHooks`、`XaeroHooks`、`IMBlockerHooks`、`hooks/mixin/*`。
    - 详情：[references/11-hooks.md](references/11-hooks.md)

12. **`StateMachine` 使用规范**
    - 索引：参考 `InfMiner`、`BatchMiner`、`ElytraBot`、`TravellingControl` 的设计风格——按枚举/常量状态拆分独立方法传入 `StateMachine`，配合 `StateUpdater`（守卫抢占与 `queuedPhase` 消费）、`registerListener(...)`（对称启停 Baritone/清理资源与恢复豁免时序）及 `markForEndState()` 控制同 Tick/跨 Tick 转移，严禁大 `switch-case` 分发与执行期调用 `setState`。
    - 详情：[references/12-state-machine.md](references/12-state-machine.md)

## 高频红线速查

- **判空与线程**：`PreTick`、`PostTick`、输入/包事件、`onEnableModule`/`onDisableModule` 均**不保证**玩家与世界非空，必须 `if (checkNull()) return;`；`PacketPoint` 中**入站包（S2C）**以及 `PacketManager`（`packetQueueInEvent` / `packetQueueOutEvent`）运行在 Netty 线程（`PacketPoint` 出站包一般是在主线程运行的），**警告：修改渲染/主线程状态时需注意异步并发与线程安全**。
- **开箱与背包判定 / 关箱**：`mc.currentScreen` 可能是纯客户端界面或被 `KeepInv` 伪关闭，不能据此判定服务端容器开闭；统一使用 `InvTasks.getCurrentHandler()` 或 `PlayerEntityAccess.of(mc.player).getCurrentServerHandler()`，并与 `mc.player.playerScreenHandler` 比较；模块主动关闭服务端容器时使用 `InvTasks.closeServerScreen()` / `InventoryManager.closeServerScreen()` 替代 `mc.player.closeHandledScreen()`。
- **点击发包与鬼手**：常规限速点击通过 `InvTasks.getClickExecutor().execute(...)` 防止点击过快被踢，回调内二次校验 `handler` 未变后直接调用 `mc.interactionManager.clickSlot(...)`（`clickSlotAsync` 用于线程安全与 JS 异步执行器）；正常鬼手/瞬时切手走 `InvExtra`。
- **转头/输入/挖矿/交互**：多模块协作优先走 `RotationManager`、`PlayerInputManager`、`InteractExtra`、`MineExtra.handleMineMode(...)` / `QueueMine.INSTANCE.sumitMine(...)` 与 `PlayerStateManager` 同步状态。
- **状态机**：使用 `StateMachine` 的 `StateAction` 方法引用数组 + `registerListener`，不要写庞大 `switch-case`。
