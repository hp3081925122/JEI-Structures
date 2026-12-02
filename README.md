# JEI Structures

只需一条指令 `/jei_structures capture` 即可一键搜集当前整合包中所有结构的生物（含延迟唤醒的 Boss）、容器战利品与硬编码掉落信息，并在完成后**自动导出成品索引** `config/jei_structures/structure_index.cache`，玩家**无需移动任何文件或制作数据包**即可直接在 JEI / EMI 中使用。

A single command `/jei_structures capture` collects structure mobs (including tick/proximity-triggered bosses), container loot, and hardcoded drops for your modpack, then **automatically exports the final index** to `config/jei_structures/structure_index.cache`. No manual file moving or datapack creation is required before using it in JEI / EMI.

## 结构信息采集用法 / Capture Usage

`/jei_structures capture` 使用模拟结构放置与局部唤醒技术：在各维度复用小型试验场区块完成结构放置、战利品扫描与 Boss/机关唤醒探测，结束后自动合并并导出最终成品缓存文件。

`/jei_structures capture` uses simulated structure placement and local wake probing: it reuses a small arena per dimension to place structures, scan loot, and wake delayed bosses/spawners, then automatically merges and exports the final cache file.

一键收集全部结构并自动导出成品（推荐，首次执行会弹出安全提示，再次输入即可开始）：

Collect all structures and auto-export the final index (recommended; enter twice to confirm the safety prompt):

```mcfunction
/jei_structures capture
```

（等价于 `/jei_structures capture all` / equivalent to `/jei_structures capture all`）

只收集某个模组的结构：

Collect structures from one mod:

```mcfunction
/jei_structures capture mod cataclysm
```

只收集某个结构：

Collect one structure:

```mcfunction
/jei_structures capture structure minecraft:village_plains
```

只收集某个维度中的结构：

Collect structures in one dimension:

```mcfunction
/jei_structures capture dimension minecraft:overworld
```

继续收集剩余尚未采集的结构（支持断点续采）：

Continue collecting remaining uncaptured structures:

```mcfunction
/jei_structures capture remaining
```

查看当前收集进度：

Check current capture progress:

```mcfunction
/jei_structures capture status
```

停止当前收集任务（停止后仍会自动导出已收集完成的数据）：

Stop the current capture task (collected results are still auto-exported):

```mcfunction
/jei_structures capture stop
```

修改数据包（黑名单、特殊方块、特殊说明）或手动调整 `exports/` 后，不重新采集直接重新生成成品索引：

Rebuild the final index after editing datapacks (blacklists, special blocks/info) or `exports/` without re-capturing:

```mcfunction
/jei_structures export
```

（默认防呆机制：若当前尚未采集过结构信息，执行 `/jei_structures export` 会自动转为执行 `/jei_structures capture all`，可在配置 `redirectExportToCaptureWhenUncaptured` 中关闭；未采集时的进服聊天提示可在配置 `hintUncapturedOnLogin` 中关闭。）

(Default safeguard: if no structure data has been captured yet, running `/jei_structures export` automatically switches to `/jei_structures capture all`, configurable via `redirectExportToCaptureWhenUncaptured`; the login reminder can be toggled via `hintUncapturedOnLogin`.)

## 收集完成后 / After Collection

采集完成或停止后，模组会自动把本次原始记录写入 `config/jei_structures/exports/<批次ID>/`，并自动合并所有批次生成 JEI / EMI 共用读取的最终成品索引文件：

When capture finishes or stops, the mod automatically saves raw batch files under `config/jei_structures/exports/<run_id>/` and merges all batches into the final index file read by both JEI and EMI:

```text
config/jei_structures/structure_index.cache
```

- **普通玩家**：无需复制或移动任何文件即可直接查询（若在当前存档中 EMI 或旧缓存未立即刷新，重进存档或重启客户端即可）。
- **整合包作者**：只需随整合包分发 `config/jei_structures/structure_index.cache` 这一个文件，玩家即可开箱即用，无需自己重新采集。

- **Normal players**: No file copying or moving needed (if EMI or an older cache does not immediately refresh in the current session, rejoin the world or restart the client).
- **Modpack authors**: Simply ship `config/jei_structures/structure_index.cache` with your modpack so players do not need to run capture themselves.

## 数据包扩展 / Data Pack Extensions

如果想让某些结构里的方块作为“特殊方块”优先显示，需要把方块加入这个 tag：

If you want some blocks inside structures to be displayed first as special blocks, add them to this tag:

```text
data/jei_structures/tags/blocks/special_display_blocks.json
```

示例：

Example:

```json
{
  "replace": false,
  "values": [
    "minecraft:spawner",
    "minecraft:chest"
  ]
}
```

导出时，如果结构模板中包含这个 tag 里的方块，它们会进入 JEI 结构页的“特殊方块”区域。

During export, if a structure template contains blocks from this tag, they will be shown in the "Special Blocks" section of the JEI structure page.

如果想给某个生物绑定特殊介绍，可以在数据包中添加：

If you want to bind special information to an entity, add:

```text
data/<namespace>/structure_special_entities/<file_name>.json
```

示例：

Example:

```json
{
  "entity_id": "minecraft:warden",
  "translation_key": "jei_structures.special.minecraft.warden"
}
```

如果某个结构中包含这个生物，JEI 结构页顶部会显示“特殊信息”，并在对应刷怪蛋 tooltip 中显示这个汉化键的内容。

If a structure contains this entity, the JEI structure page will show "Special Information" at the top, and the translation text will be shown in the tooltip of the corresponding spawn egg.

如果想给某个方块绑定特殊介绍，可以在数据包中添加：

If you want to bind special information to a block, add:

```text
data/<namespace>/structure_special_blocks/<file_name>.json
```

示例：

Example:

```json
{
  "block_id": "minecraft:spawner",
  "translation_key": "jei_structures.special.minecraft.spawner"
}
```

如果某个结构中包含这个方块，JEI 结构页顶部会显示“特殊信息”，并在对应方块 tooltip 中显示这个汉化键的内容。

If a structure contains this block, the JEI structure page will show "Special Information" at the top, and the translation text will be shown in the tooltip of the corresponding block.

特殊介绍文件支持单个对象，也支持对象数组。

Special information files support either a single object or an array of objects.

## 注意事项 / Notes

建议在新建的测试世界或备份世界中执行 `/jei_structures capture`，不建议在重要游玩存档中直接运行。

It is recommended to run `/jei_structures capture` in a separate test world or backup world rather than an important playthrough save.

收集过程中玩家会被临时传送并加载试验场区块，完成后会自动恢复到原位置与原模式。

During collection, the player is temporarily teleported while arena chunks are processed, and restored to the original position and game mode afterwards.

信息收集通常只需要执行一次。只有在模组列表、结构生成、数据包、配置或战利品表发生变化后，才需要重新执行 `/jei_structures capture`。

Information collection usually only needs to be done once. You only need to run `/jei_structures capture` again after changing mods, structure generation, datapacks, configs, or loot tables.
