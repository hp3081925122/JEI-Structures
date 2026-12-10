# JEI Structures

Browse every structure's **generation biomes & dimensions**, **mobs & bosses (with drops)**, **special blocks**, **stored container items**, and **block loot tables** (with relative weights, probabilities, roll counts, enchanted books, potions, and item components/NBT) directly inside JEI — with optional EMI support on 1.20.1 / 1.21.1.

## Highlights

- **3D Structure Appearance Previews**: Automatically bakes isometric 3D structure thumbnails offscreen during simulated capture into `config/jei_structures/structure_previews.cache`, docked cleanly on the left outside the JEI/EMI recipe panel (auto-avoiding bookmark/favorite overlays, click to enlarge).
- **One-Command Simulated Capture (`/jei_structures capture`)**: Reuses a compact simulated arena per dimension to place structures, scan containers/spawners/vaults, and run local wake probing to detect delayed or proximity-triggered bosses without exploring the entire world.
- **High-Speed Capture**: In a Minecraft 1.20.1 Forge environment, capturing 500 structures takes only about 4 minutes.
- **Auto-Export & Zero-Restart Hot Sync**: Automatically exports the compressed index to `config/jei_structures/structure_index.cache` when capture finishes or stops, and hot-syncs directly into JEI without restarting the client.
- **Reverse Lookup Everything**: Press `R` / `U` on any item, spawn egg, or biome icon in JEI to find every structure containing it.
- **In-Game Structure HUD & Hotkey**: Displays a toast when entering a structure; press `K` (configurable) to jump straight to that structure's JEI page.
- **Modpack Friendly**: Modpack authors only need to ship `config/jei_structures/structure_index.cache` (plus optional `structure_previews.cache` for 3D previews) so players get the full structure index out of the box.
- **Datapack Workflow & Safeguards**: Players receive a clickable login hint (`hintUncapturedOnLogin`, no OP required) when a modpack has not been captured yet. `/jei_structures export` rebuilds the index live from datapacks (and redirects to `/jei_structures capture all` when uncaptured via `redirectExportToCaptureWhenUncaptured`, enabled by default).

## Commands

Collect all structures and auto-export the final index (enter twice to confirm the safety prompt):

```mcfunction
/jei_structures capture
```

(Equivalent to `/jei_structures capture all`)

Targeted capture & management:

```mcfunction
/jei_structures capture mod <modid>
/jei_structures capture structure <structure_id>
/jei_structures capture dimension <dimension_id>
/jei_structures capture remaining
/jei_structures capture status
/jei_structures capture stop
```

Rebuild the final index live after editing datapacks (loot tables, special blocks, special entity/block info) or `config/jei_structures/exports/`:

```mcfunction
/jei_structures export
```

## Output & Modpack Distribution

Capture writes raw per-batch records under `config/jei_structures/exports/<run_id>/` and automatically merges all batches into:

```text
config/jei_structures/structure_index.cache
config/jei_structures/structure_previews.cache   # optional 3D appearance previews
```

- **Normal players**: No file copying or datapack editing needed — ready immediately in JEI (rejoin the world or restart if EMI does not immediately refresh).
- **Modpack authors**: Ship `config/jei_structures/structure_index.cache` (and optional `structure_previews.cache`) with your modpack so players do not need to run capture themselves.

## Datapack Extensions

- **Special Display Blocks Tag**:
  - 1.20.1: `data/jei_structures/tags/blocks/special_display_blocks.json`
  - 1.21.1+: `data/jei_structures/tags/block/special_display_blocks.json`
- **Special Entity Info**: `data/<namespace>/structure_special_entities/<name>.json` (`{"entity_id": "...", "translation_key": "..."}`, single object or array)
- **Special Block Info**: `data/<namespace>/structure_special_blocks/<name>.json` (`{"block_id": "...", "translation_key": "..."}`, single object or array)

## Notes

- Run `/jei_structures capture` in a separate test world (with cheats enabled) rather than an important survival save.
- During capture, the player's position, game mode, invulnerability, and Peaceful difficulty (temporarily switched to Normal so bosses can spawn) are automatically restored when capture finishes or stops.
- Capture only needs to be re-run when mods, structure generation, or worldgen configs change; datapack loot-table / special-info edits can be refreshed anytime with `/jei_structures export`.

---

# JEI Structures（JEI 结构索引）

直接在 JEI 中查询任意结构的**生成群系与维度**、**结构生物与 Boss（含掉落物）**、**特殊方块**、**容器内存储物品**以及**方块战利品表**（完整展示相对权重、随机概率、抽取次数、附魔书、药水与组件/NBT 数据）；1.20.1 与 1.21.1 版本同时提供可选 EMI 兼容。

## 核心特性

- **3D 结构外观预览**：模拟采集时自动离屏烘焙结构等轴测 3D 外观图至 `config/jei_structures/structure_previews.cache`，停靠在 JEI / EMI 配方窗体外部左侧（不占正文区、自动避让书签/收藏栏，左键点击可放大查看）。
- **一条指令模拟采集（`/jei_structures capture`）**：在各维度复用小型模拟试验场完成结构放置、容器/刷怪笼/宝库扫描与局部唤醒探测，精准捕获延迟唤醒或靠近触发的 Boss，无需全图跑图。
- **高速结构采集**：在 Minecraft 1.20.1 Forge 环境下，采集 500 个结构信息仅需约 4 分钟。
- **自动导出与不重启热同步**：采集完成或停止后自动生成压缩索引 `config/jei_structures/structure_index.cache`，无需移动文件、无需重启客户端即可在 JEI 中实时查看最新结果。
- **全要素反查**：在 JEI 中对任意物品、刷怪蛋或群系图标按 `R` / `U`，即可反查所有关联结构。
- **当前结构提示与快捷键**：进入结构时弹出提示，按 `K`（可自定义按键）一键打开当前结构的 JEI 索引页。
- **开箱即用的整合包分发**：整合包作者只需随包附带 `config/jei_structures/structure_index.cache`（如需外观预览，一并附带 `structure_previews.cache`），玩家即可直接使用，无需重复采集。
- **数据包刷新与防呆设计**：当整合包尚未采集结构信息时，进服会自动发送带可点击指令的聊天提示（`hintUncapturedOnLogin`，默认开启、不限权限）；`/jei_structures export` 会结合最新数据包实时重解析战利品表并生成索引（未采集状态下默认自动切换为 `/jei_structures capture all`，可通过 `redirectExportToCaptureWhenUncaptured` 关闭）。

## 常用指令

一键收集全部结构并自动导出成品（首次执行会弹出安全确认提示，再次输入即可开始）：

```mcfunction
/jei_structures capture
```

（等价于 `/jei_structures capture all`）

按需筛选与任务管理：

```mcfunction
/jei_structures capture mod <模组ID>
/jei_structures capture structure <结构ID>
/jei_structures capture dimension <维度ID>
/jei_structures capture remaining
/jei_structures capture status
/jei_structures capture stop
```

修改数据包（战利品表、特殊方块、特殊说明）或手动调整 `config/jei_structures/exports/` 后，不重新采集直接实时刷新成品索引：

```mcfunction
/jei_structures export
```

## 输出产物与整合包分发

采集原始批次保存在 `config/jei_structures/exports/<批次ID>/`，完成后自动合并所有批次导出到：

```text
config/jei_structures/structure_index.cache
config/jei_structures/structure_previews.cache   # 可选：结构 3D 外观预览图包
```

- **普通玩家**：无需复制或移动任何文件，导出后即可直接在 JEI 中查询（使用 EMI 且未即时刷新时，重进存档或重启客户端即可）。
- **整合包作者**：只需随整合包分发 `config/jei_structures/structure_index.cache`（及可选 `structure_previews.cache`）即可让玩家开箱即用。

## 数据包扩展

- **特殊方块展示标签**：
  - 1.20.1：`data/jei_structures/tags/blocks/special_display_blocks.json`
  - 1.21.1+：`data/jei_structures/tags/block/special_display_blocks.json`
- **生物特殊说明**：`data/<namespace>/structure_special_entities/<name>.json`（`{"entity_id": "...", "translation_key": "..."}`，支持单个对象或对象数组）
- **方块特殊说明**：`data/<namespace>/structure_special_blocks/<name>.json`（`{"block_id": "...", "translation_key": "..."}`，支持单个对象或对象数组）

## 注意事项

- 建议在单独新建的开启作弊测试存档中执行 `/jei_structures capture`，不建议在重要游玩存档中直接运行。
- 采集过程中会自动临时传送并切换和平难度以确保 Boss 可生成，完成或停止后会自动恢复玩家原坐标、原游戏模式、无敌状态与原世界难度。
- 仅在增删模组或改动结构生成配置后才需重新采集；修改数据包战利品表或特殊说明后直接执行 `/jei_structures export` 即可生效。
