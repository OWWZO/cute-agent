# 文件上传与预览

对话附件上传、会话文件清单、右侧文件面板预览（Markdown、Office、
PDF、图片、代码、图表等）与下载。共享根目录模型：每用户 Home、
Python 文件服务持真相、签名票直连传输、预览票不过期（王既定）。
源码：`ui/src/components/ActionPanel/`、`ui/src/components/AttachmentList/`、
`ui/src/lib/filePreview/`、`ui/src/lib/office/`、`ui/src/lib/pdf/`、
`ui/src/pages/Home/useSessionWorkspaceFiles.ts`、`filePanelStateStorage.ts`。

## Sub-features

- `file-upload` 输入框附件上传（左键菜单入口），大文件上限
  单文件上传 500MB/同步 100MB（据记忆口径，待源码复核）。
- `file-list` 会话文件清单与右侧面板文件树，刷新恢复面板状态。
- `file-preview` Markdown/Office(docx/xlsx/pptx)/PDF/图片/代码预览渲染。
- `file-download` 下载落盘本体正确（历史未测满项，必验）。
- `file-agent-output` Agent 产出文件出现在面板，终态自动展开首文件。
- `file-isolation` 不同会话/用户文件不串（生图历史隔离同理）。

## How to get to it (user POV)

- 对话输入框附件入口上传；发消息让 Agent 生成文件后在右侧面板看。
- 点回复里的文件块或面板文件树打开预览。

## Driving it with browser

Preconditions: 已登录；备小样本文件各一：md、docx、xlsx、pdf、png、代码文件；
下载目录可核对。

- **上传。** 逐个上传样本，附件条出现、发送后 Agent 能读内容回答。
- **预览。** 逐个点开预览，渲染完整（中文 PDF 不乱码、表格不错位）。
- **产出。** 让 Agent 生成一个 md 和一个图表文件，面板出现并自动展开首个。
- **下载。** 下载一个文件，落盘内容与源一致（大小/哈希抽查）。
- **刷新。** 刷新后文件清单与面板状态恢复，不报 path not found。
- **Proof。** 上传帧 + 各预览帧 + 下载文件核对记录。

## Gotchas

- workspace 双层路径、嵌图签名长串、预览 CORS 重定向链都是历史
  抓修过的回归面，预览异常先查这三处。
- 预览票不过期是王明确要求，链接长期有效不报安全 bug；
  upload 与 file_download 票仍 900 秒（据记忆）。
- 实际选文件上传与下载落盘本体是历史未测满项，定版必真测，
  不许用接口代替。
- 待验（无证据）：上传入口确切文案、拖拽支持、超限提示、预览格式全清单。

- 仍未验满：实际选文件上传、下载落盘本体未真测（历史未测满项），本轮未驱动，不冒充通过。
