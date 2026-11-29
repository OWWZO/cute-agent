# B+ 树真正高并发方案

> 项目：`C:\Users\WWZ\Desktop\CMU15445`
> 目标：保留官方 `test/` 零改动，去掉整树级 `writer_mutex_`，让普通读、普通写和读写混合都能并发。
> 结论：不能把锁“直接删掉”。要把“一个整树串行锁”换成“页级 latch + 路径锁协议 + 版本/重试 + 延迟回收”。

## 1. 先说结论

当前 `writer_mutex_` 或 `structure_mutex_` 不是 bug 的根因，它只是把根因暂时遮住了。
真正的问题是：

1. 普通路径和结构修改路径都混在一起；
2. 删除/合并路径存在“子页 -> 父页”的反向加锁；
3. split/merge 不是一条统一、可验证的原子发布流程；
4. 页面的临时状态被写进持久页面字段，跨操作传播；
5. 删除页面后缺少安全回收，读者可能继续拿着旧 page id；
6. Buffer Pool 仍有全局锁和 I/O 等锁问题，会吞掉树的并发收益。

因此，**“不用串行保护”准确说是“不用整树串行保护”**。只要页面可被并发修改，就必须保留页级 latch 或版本校验；完全无保护的可变 B+ 树不能同时保证正确性和高并发。

## 2. 当前实现的具体问题

### 2.1 整树结构门仍然限制上限

当前 `src/include/storage/index/b_plus_tree.h:330` 的 `structure_mutex_` 让：

- 普通读和普通写共享进入；
- 任意一个 split、merge 或换根独占进入。

这意味着只要有一个结构操作，其他所有读和写都要等待。它比整树写锁好，但还不是“真正的高并发”。

### 2.2 删除路径有反向锁

当前代码中至少存在这些反向获取父页的路径：

- `MergeForLeaf()`：已经持有叶子，再去取父页，`b_plus_tree.cpp:1070`；
- `CheckForInternal()`：已经持有内部页，再去取父页，`b_plus_tree.cpp:1330`；
- `DeepDeleteOrUpdate()`：从当前内部页再取父页，`b_plus_tree.cpp:1425`。

并发时，一个线程可能按“父 -> 子”加锁，另一个线程按“子 -> 父”加锁，形成 ABBA 死锁。即使没有死锁，也可能读到已经过期的父项。

### 2.3 结构不变量本身还没稳定

已有诊断看到类似：

```text
invalid optimistic remove route: current=439 child=0 size=0 root=243
```

这说明一个可达内部页已经变成 `size == 0`，但它的父项仍然存在。这个问题在单线程 seed 4/5 也会出现，所以它不是单纯的数据竞争。

当前 `RepairTreeStructure()`（`b_plus_tree.cpp:1773`）和 `PruneEmptyInternalChildren()` 是临时保护，不应该作为正常热路径的一部分。正确做法是让 merge/delete 的发布流程本身就不可能留下空内部页。

### 2.4 页面生命周期没有并发语义

删除页面时，其他线程可能还持有旧的 page guard 或旧 child page id。
如果马上 `DeletePage()` 并复用 page id，后来者读到的是另一个页面。

高并发版本必须满足以下之一：

- 删除前取得该页的独占页 latch，确保没有活跃读者；
- 使用 epoch/hazard/deferred-free，等所有旧读者离开后再复用 page id；
- 在 B-link 方案中通过 right-link、高键和版本校验处理旧页。

## 3. 推荐目标架构

### 3.1 锁层次

建议把锁分成四层，禁止跨层反向获取：

```text
header latch
    -> root/page S-X latch
        -> optimistic version retry
            -> deferred page retirement
```

规则：

1. 只有 header/root 变化才需要 header latch；
2. 普通读只拿页 S latch，或者使用页版本做乐观读；
3. 普通写在目标叶子上拿 X latch；
4. split/merge 只锁实际经过的路径和两个兄弟页；
5. 不允许持有子页后再获取父页；
6. 不允许持有页 latch 等待磁盘 I/O；
7. 删除页前先完成发布并从父项摘除，再做延迟回收。

### 3.2 路径对象

不要继续使用跨函数传递的 `std::vector<WritePageGuard *>`。

建议引入明确的路径对象：

```cpp
struct PathEntry {
  page_id_t page_id;
  int child_index;
  WritePageGuard guard;
};

class SmoPath {
  std::vector<PathEntry> entries;
};
```

要求：

- 路径中每个页面的 guard 生命周期由路径对象统一管理；
- split/merge 只在路径已有父页的前提下修改父项；
- 页面被删除时，路径中对应项立即失效，不能留下野指针；
- 任何需要父页的函数都必须接收“已经持有的父页”，而不是自己去 child 里取 parent。

### 3.3 结构修改统一入口

所有结构修改集中到一个 SMO 流程：

```text
descend with parent->child latch coupling
    -> revalidate child id, page type, fence key
    -> lock sibling(s) in deterministic order
    -> apply split / redistribute / merge
    -> update parent entry and first key
    -> propagate to ancestors already held in path
    -> publish root if necessary
    -> release in reverse order
```

核心原则：**父页是路径的前置条件，不是子页运行过程中再回头拿的锁。**

## 4. 方案 A：InnoDB 风格页级 latch coupling

这是建议先落地的版本，和 MySQL InnoDB 的主要思想一致：

- 普通查找采用 latch crabbing；
- 普通写入只锁目标叶子；
- split/merge 持有一段路径，而不是整棵树；
- 乐观路径失败后重新走悲观路径；
- 删除维护可以延迟，不要求每次删除都立刻 merge。

### 4.1 点查

```text
read header root id / root epoch
  -> S-latch root
  -> find child
  -> S-latch child while holding parent
  -> release parent
  -> repeat
  -> copy leaf result while holding leaf S-latch
```

不同叶子上的查询互不阻塞。父页只在“父 -> 子”短暂切换时被持有。

### 4.2 普通插入

```text
descend with S-latch coupling
  -> X-latch target leaf while holding parent
  -> validate leaf space and duplicate
  -> insert
  -> release
```

如果叶子有空间且不需要改父页，整个过程不需要整树锁，也不修改祖先。

### 4.3 插入触发 split

如果叶子已满：

```text
release optimistic leaf
  -> restart at root with X-latch coupling
  -> hold parent and leaf
  -> allocate right sibling
  -> split leaf data
  -> set right sibling father/link
  -> insert separator into held parent
  -> if parent full, continue split upward using the already-held path
  -> if root split, publish new root under header latch
```

不能在释放叶子后再凭旧 key 去猜父项；必须重新下降或使用已经持有的完整路径。

### 4.4 普通删除

普通删除先走叶子快路径：

```text
descend with S-latch coupling
  -> X-latch leaf
  -> delete / mark tombstone
  -> if page remains above minimum and no separator changes: done
  -> otherwise release fast path and enter SMO
```

如果删除的是叶子首键，父页的 fence key 是否必须立即更新，要由统一的 key 契约决定。
不能再出现“这里靠 stale lower bound 兜住、那里又按旧 key 找父项”的分裂逻辑。

### 4.5 删除触发 merge/redistribute

推荐按下面顺序：

```text
restart from root with X-latch coupling
  -> hold parent
  -> hold current child
  -> choose sibling
  -> acquire sibling in page-id order
  -> revalidate both children still share this parent
  -> redistribute or merge
  -> remove the dead child from the held parent
  -> if parent underflows, continue upward using held ancestors
```

删除 dead child 的父项和修改叶子链必须在同一段结构临界区里完成。
不能先 `DeletePage()` 再从父页删除，也不能先改叶子链再回头找父页。

### 4.6 根页变化

根页变化是低频操作，但不能用整树写锁：

1. 先完成子页分裂/合并；
2. 再获取 header X latch；
3. 发布新的 `root_page_id_`；
4. 增加 `root_epoch`；
5. 旧根页延迟回收，不能立即复用。

读路径可以用 `root_epoch` 做重试：如果读到的 root 在操作期间变化，就重新从新根开始。

## 5. 方案 B：B-link + OLC，追求并发上限

如果目标是“不考虑风险，只要最高并发上限”，推荐最终演进到 B-link 树加乐观并发控制。

### 5.1 页面新增信息

每个页增加：

```text
high_key     当前页负责的键上界
right_link   同层右兄弟 page id
version      页面版本号（奇数表示正在修改）
```

叶子页还可以继续使用现有 `next_page_id_` 作为范围扫描链。

### 5.2 点查

```text
pin node
  -> read version
  -> use local separator to choose child
  -> if key >= high_key and right_link valid:
         follow right_link
  -> descend to child
  -> at leaf, copy result
  -> validate version unchanged
  -> if changed, retry
```

这里的优点：

- split 可以先发布 right-link，再慢慢更新父页；
- 读者不必因为父页还没更新而走错；
- 不同页面的读写不会因为整树结构锁互相等待；
- 读路径可以做到不加页 S latch，只用版本校验。

### 5.3 插入和 split

```text
X-latch target leaf
  -> if space: local insert
  -> if full:
       allocate right sibling
       move upper half
       set right sibling high_key and right_link
       publish left node right_link / new high_key
       update parent separator later in the same SMO
```

父页更新可以按页级路径完成，不需要拿整树结构锁。即使父项暂时还没发布，B-link 的 right-link 也能保证读者找到右兄弟。

### 5.4 删除和 merge

B-link 方案最重要的收益是：**删除不必每次立刻合并。**

推荐：

1. 叶子删除先只修改叶子；
2. underflow 页面标记为候选；
3. 前台只在安全、低成本时做 redistribute；
4. 真正的 merge 延迟到后台或后续操作；
5. merge 仍需父页和兄弟页的页级 latch，但使用统一的“父 -> 子”顺序。

这样就不会让删除路径频繁反向获取父页，也不会让一次删除卡住整棵树。

### 5.5 页面回收

B-link/OLC 必须同时解决 page id 复用问题：

- 读者 pin 住页面后，页面不能被换出；
- 页面从树中摘除后，延迟到没有旧 guard/epoch 才回收；
- 读路径发现版本变化、right-link 变化或 page id generation 变化时必须重试。

没有这一层，B-link 只会把“丢键”换成更难发现的“读到新页面数据”。

## 6. 三种方案的上限对比

| 方案 | 读并发 | 写并发 | 读写混合 | 实现风险 | 结论 |
|---|---:|---:|---:|---:|---|
| 当前整树 `writer_mutex_` | 低 | 接近 1 | 写会压住读 | 低 | 只能做安全网 |
| 当前 `structure_mutex_` SMO 门 | 中 | 普通叶子写可并行 | SMO 会短暂阻塞全树 | 中 | 过渡方案 |
| InnoDB 风格页级 latch coupling | 高 | 不同叶子可并行 | SMO 只锁路径和兄弟页 | 中高 | 推荐的第一个目标 |
| B-link + OLC + 延迟 merge | 很高 | 不同叶子可并行 | 读通常不用等 SMO | 很高 | 并发上限最高 |

如果必须选一个“最高上限”的最终形态，我推荐：

```text
B-link 高键/右链
+ 页级 S/X latch
+ 乐观版本重试
+ 延迟 merge
+ 延迟页面回收
+ 分片 Buffer Pool
```

这不是纯 latch-free；但它是面向磁盘页式 B+ 树在正确性、实现复杂度和并发上限之间最合理的上限方案。

## 7. 实施顺序

### 阶段 0：先让结构不变量收敛

- [ ] 固定唯一一套 internal page key 契约；
- [ ] 修复空内部页、父项、叶子链和首键的发布顺序；
- [ ] 用独立检查器覆盖每一步，而不是只在测试末尾看数量；
- [ ] 运行单线程 seed 4/5，不允许把它们当作“并发才有的问题”跳过；
- [ ] 删除临时 `RepairTreeStructure()` 热路径依赖；
- [ ] 保持 `git.exe diff --exit-code -- test/` 为 0。

验收：官方 5 个 B+ 树测试通过；单线程 seed 4/5 每一步结构合法。

### 阶段 1：路径和锁协议重构

- [ ] 用 `SmoPath` / `PathEntry` 替代裸 `WritePageGuard *`；
- [ ] 所有 split/merge 只允许父 -> 子加锁；
- [ ] 删除 `DeepDeleteOrUpdate()` 这类反向取父页路径；
- [ ] 兄弟页按固定 page-id 顺序加锁；
- [ ] 页面修改使用统一的 `UpdateParentEntry`、`PublishSplit`、`RetirePage` 原语。

验收：单线程和官方测试不变；人为在父/子锁之间加延迟仍无死锁。

### 阶段 2：普通路径去整树锁

- [ ] 普通点查只做页级 latch coupling；
- [ ] 普通插入和删除只锁目标叶子；
- [ ] 只有 split/merge 进入路径式 SMO；
- [ ] 暂时保留 `structure_mutex_` 只作为调试断言，不进入正常路径；
- [ ] 增加 8/16 线程纯写和 4 读 2 写压力测试。

验收：不同叶子的写能真正并行；没有丢键、重复键或卡死。

### 阶段 3：移除 SMO 全局门

- [ ] `structure_mutex_` 从普通路径和 SMO 路径中移除；
- [ ] 根变化改用 header latch + root epoch；
- [ ] 页面删除改为延迟回收；
- [ ] 兄弟页和祖先页更新全部基于路径，不再按旧 key 猜父项；
- [ ] 让读者在 root/child/parent 变化时重试，而不是等待整树锁。

验收：MixTest1/2 连续长跑通过；结构检查器每一步通过；无 page id 复用错误。

### 阶段 4：B-link/OLC（如果追求最高上限）

- [ ] internal/leaf 增加 high key、right link 和 version；
- [ ] 实现 right-link 搜索修正；
- [ ] 实现 split 先发布 right link、后更新父项；
- [ ] 删除采用延迟 merge；
- [ ] 读路径增加版本校验和重试；
- [ ] 增加页面 generation / deferred free。

验收：读者不被全局 SMO 阻塞；不同叶子写并行；混合负载下读请求不再被写请求饿死。

### 阶段 5：Buffer Pool 和公平性

- [ ] page table 分片；
- [ ] guard 释放不再获取全局 BPM 锁；
- [ ] I/O 不持 page table 全局锁；
- [ ] frame 查找从线性扫描改为直接索引；
- [ ] 混合负载增加 reader reservation 或公平排队；
- [ ] 比较 1/2/4/8/16 线程的 ops/s、p50/p99、latch 等待和 I/O 次数。

## 8. 必须保留的验收线

1. 官方 `test/` 零改动，MixTest1/2 的 `10/6/20` 参数保持原值。
2. 官方 B+ 树测试全部通过。
3. 单线程 seed 4/5 每一步结构合法。
4. MixTest1/2 连续多轮通过，无低概率卡死。
5. 并发插入、删除、读写混合压力测试没有丢键、重复键和幽灵 page id。
6. 1 线程吞吐不明显回退；2/4/8 线程能看到正的扩展趋势。
7. 读写混合时，读吞吐不能再被写吞吐压到接近零。

## 9. 明确不做的事

- 不通过修改官方测试来“修复”问题；
- 不把 `RepairTreeStructure()` 当成并发正确性的核心机制；
- 不把“去掉所有锁”当作目标；
- 不在结构不变量还错误时先做 B-link；
- 不把 InnoDB 的 MVCC、undo、redo、doublewrite 整套搬进课程项目。

## 10. 最终推荐

如果按风险和收益排序：

1. **先做 InnoDB 风格页级 latch coupling**：去掉整树写锁和反向父子锁，这是最现实的第一目标。
2. **再演进到 B-link + OLC**：这是并发上限最高的方案，适合“不考虑风险、追求极限”的版本。
3. **最后做 Buffer Pool 分片和公平性**：否则树锁拆掉后，BPM 全局锁仍会把吞吐压回去。

一句话总结：

> 不是“不要锁”，而是把“整棵树一把锁”改成“每个页面一把锁、每次结构修改一条有顺序的路径、每个读者一个可验证的版本”。
