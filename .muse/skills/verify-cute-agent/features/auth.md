# 登录与注册

未登录访问工作台被分流到登录页，登录后进工作台，刷新后登录态恢复；
注册页可建新账号。源码：`ui/src/pages/Auth/index.tsx`（mode=login/register）、
`ui/src/router/index.tsx`（RequireAuth 包 Home 与 Memory）、
`ui/src/router/routes.ts`（LOGIN/REGISTER、buildLoginPath 带 returnUrl）、
`ui/src/App.tsx`（restoreAuthSession、恢复中 Spinner「正在恢复登录状态」）。

## Sub-features

- `auth-redirect` 未登录访问 `/` 跳 `/login`，带 returnUrl。
- `auth-login` 账号登录成功进工作台并回到 returnUrl。
- `auth-register` 注册新账号（字段与校验待验（无证据））。
- `auth-restore` 刷新页面登录态恢复，不闪回登录页。
- `auth-product-redirect` `/product` 重定向 `/` 走同一分流（展示页暂不启用）。

## How to get to it (user POV)

- 未登录直接打开 `/` 或任意需登录深链（如 `/memory`）。
- 直接打开 `/login`、`/register`。
- 登录页与注册页互跳入口（文案待验（无证据））。

## Driving it with browser

Preconditions: 全栈健康（见 verify 草案 Doctor）；备一个验收账号；
先清登录态或用无痕上下文。

- **分流。** 打开 `/`，应落 `/login` 且 URL 带 returnUrl。
- **登录。** 填验收账号提交，应进工作台对话视图，侧栏与输入框可见。
- **恢复。** 在工作台刷新，应直接回工作台，不停在登录页；
  恢复 Spinner 只应短暂出现（时长待验（无证据））。
- **深链回跳。** 未登录打开 `/memory`，登录后应回到 `/memory`。
- **注册。** 打开 `/register` 走一遍建号（是否需邀请/验证码待核实），
  成功后进工作台或回登录页，以实测为准回填。
- **Proof。** 登录前分流、登录后工作台、刷新后工作台三帧截图。

## Gotchas

- returnUrl 有防开放重定向校验（routes.ts normalizeReturnUrl），
  构造外部 returnUrl 应被打回 `/`，可作负例验。
- 登录态恢复与 Home chunk 预载并行（App.tsx），冷加载慢不等于卡死，
  等待条件用工作台可见元素不用固定 sleep。
- 验收账号口令不写进地图；注册产生的测试账号清理方式待验（无证据）。
- 待验（无证据）：表单字段、错误提示文案、登录失败锁定策略（如有）。

- 实测（2027-01-02，Instabox 运行实例，截图 vmap-01/02/04）：未登录打开 `/` 跳 `/login?returnUrl=%2F`；填验收账号（口令在机器 `/data/run/preview-account.txt`，不入仓）登录进 `/`；刷新后仍在工作台不跳登录。第二上下文未登录被登录墙挡住（2027-01-02 凌晨验收）。
