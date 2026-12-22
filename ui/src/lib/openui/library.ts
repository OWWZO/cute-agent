// 组件样式不在这里静态引入：统一走 loadOpenUiStyles 懒加载，避免进首屏 CSS。

/**
 * 智能界面默认库：官方 GenUI (`@openuidev/react-ui/genui-lib`) 为主体，
 * 只补官方没有等价能力、且产品在用的组件。
 *
 * 历史程序（旧 DSL）由 `library-legacy.ts` 兜底，见 `openUiValidation.ts` 的选库逻辑。
 * 这里保留 `library` 这个导出名，生成脚本和 Renderer 都不用改。
 */
export { officialLibrary as library } from "./library-official";

// The CLI (npm run openui:build) picks up these exports by name.
export { dashboardPromptOptions, promptOptions } from "./prompt-options";
