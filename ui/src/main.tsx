import { initTheme } from "@/lib/theme";
import { installPageVisibilityGate } from "@/lib/motion";
// 必须排在 App 之前：让 react-lang 的 devtools 自动挂载在模块求值前就看到标记。
import { createRoot } from 'react-dom/client';
import App from './App';
import './global.css';
import './components/Dialogue/markdown/markdown.css';
import './components/ChatView/workspace-composer.css';
import './components/Dialogue/tools/tool-rows.css';
import './components/Dialogue/thinking-detail.css';
import './components/Dialogue/attention-cards.css';
import './styles/motion-utilities.css';
// 智能界面样式在入口同步引入（合计约 81KB 未压缩）：首块挂载时样式已就绪，
// 不再动态 import 三份 CSS 造成首块无样式跳变。loadCuteUiStyles 保留给独立入口页。
import './lib/cuteui/cuteui.css';
import './lib/cuteui/legacy/theme.css';
import './lib/cuteui/legacy/components.css';
import './lib/cuteui/legacy/map/map.css';
initTheme();
// 空闲时预热智能界面编译 Worker 与沙箱（QuickJS WASM），首块不冷启动；
// 动态 import 不进首屏包，requestIdleCallback 不阻塞首屏渲染。
const prewarmCuteUi = () => {
  void import('./lib/cuteui/compile-client')
    .then((mod) => mod.prewarmSharedCompileWorker())
    .catch(() => undefined);
  void import('./lib/cuteui/runtime/shared-pool')
    .then((mod) => mod.prewarmSandboxIdle())
    .catch(() => undefined);
};
if (typeof window.requestIdleCallback === 'function') {
  window.requestIdleCallback(prewarmCuteUi, { timeout: 3000 });
} else {
  window.setTimeout(prewarmCuteUi, 1500);
}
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
