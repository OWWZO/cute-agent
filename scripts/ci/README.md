# db-guards CI job 片段

GitHub App 无 workflows 权限，连接器推不了 .github/workflows/ci.yml（403）。
把同目录 db-guards-job.yml 的内容追加到 .github/workflows/ci.yml 的 jobs 下即可启用；
本地 worktree 分支 feat/correct-mechanical-guards 已含改好的完整 ci.yml，
王本机 pull 该分支或经 SSH 推送也能落地。
