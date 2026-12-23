import { initTheme } from "@/lib/theme";
import { installPageVisibilityGate } from "@/lib/motion";
// 必须排在 App 之前：让 react-lang 的 devtools 自动挂载在模块求值前就看到标记。
import './lib/openui/disableDevtools';
import { createRoot } from 'react-dom/client';
import App from './App';
import './global.css';
import './components/Dialogue/markdown/markdown.css';
import './components/ChatView/workspace-composer.css';
import './components/Dialogue/tools/tool-rows.css';
import './components/Dialogue/thinking-detail.css';
import './components/Dialogue/attention-cards.css';
import './styles/motion-utilities.css';
// OpenUI 样式不在入口静态引入（react-ui 全量约 363KB）：改由
// lib/openui/loadOpenUiStyles 在首个 OpenUI 程序块渲染时懒加载。
// 层顺序不变：global.css 已先声明 Tailwind 层，`@layer openui` 后声明仍排在其后，
// 不会被 Preflight 的 `button { padding: 0; ... }` 盖掉。
initTheme();
// P2 动效性能：后台暂停装饰性持续动画（CSS 侧认 data-page-hidden）。
installPageVisibilityGate();

const root = document.getElementById('root');

if (root) {
  createRoot(root).render(
    <App />
  );
} else {
  console.error('Root element not found');
}
