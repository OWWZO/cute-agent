## 1. Reactor Tool Management API

- [x] 1.1 在 `reactor-tool/reactor_tool/tool/mrag/api/routes/document.py` 中补齐知识库删除与正文查询所需的请求/响应契约，明确工作台消费字段和异常语义。
- [x] 1.2 在 `reactor-tool/reactor_tool/tool/mrag/api/routes/document.py` 中新增整篇正文查询路由，并为处理中、失败、无正文场景返回明确状态。
- [x] 1.3 在 `reactor-tool/reactor_tool/tool/mrag/api/routes/document.py` 与相关枚举/模型中修正网页来源记录的来源类型语义，避免前端继续依赖隐式推断。

## 2. Reactor Tool Content Persistence

- [x] 2.1 在 `reactor-tool/reactor_tool/tool/mrag/document/processor.py` 中接入整篇正文持久化写入流程，确保文件入库成功后保存 canonical 正文记录。
- [x] 2.2 在 `reactor-tool/reactor_tool/tool/mrag/storage/kb_doc_store.py`、`kb_doc_store_sqlite_impl.py` 与相关 model 中补齐单文件整篇正文的最小查询/覆盖能力。
- [x] 2.3 在文件删除与知识库删除链路中补齐正文回显记录的清理逻辑，保证删除后不会残留失效正文数据。

## 3. Workspace Frontend Integration

- [x] 3.1 在 `ui/src/services/mragWorkspace.ts` 中新增知识库删除、正文查询与相关错误映射封装。
- [x] 3.2 在 `ui/src/pages/WorkspaceMRag/useKnowledgeBaseCatalog.ts`、`index.tsx` 与相关状态辅助模块中接入知识库删除后的选中态与空态收敛逻辑。
- [x] 3.3 在 `ui/src/pages/WorkspaceMRag/useKnowledgeBaseFiles.ts` 与 `view.tsx` 中为文件记录补充“查看正文”入口、正文请求状态和不可用提示。
- [x] 3.4 在 `ui/src/pages/WorkspaceMRag/view.tsx` 与相关类型模块中保留原始文件访问入口，并明确区分“原始资料访问”和“整篇正文查看”两条链路。

## 4. Verification

- [x] 4.1 为 `ui/src/services/mragWorkspace.test.ts`、`ui/src/pages/WorkspaceMRag/view.test.tsx` 补充知识库删除、正文查看和不可用状态的前端测试覆盖。
- [x] 4.2 为 `reactor-tool` 侧新增或补齐正文持久化与正文查询接口的定向测试，覆盖成功、处理中、失败和删除后的行为。
- [x] 4.3 执行 MRAG 工作台相关的前端 lint/test 与 `reactor-tool` 定向验证，记录知识库删除、原始文件访问和整篇正文回显闭环结果。
