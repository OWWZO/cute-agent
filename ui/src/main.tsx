import { initTheme } from "@/lib/theme";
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
// 必须排在 global.css 之后：react-ui 的组件样式都在 `@layer openui` 里，
// 而层顺序由「首次声明」决定。放到 Tailwind 之前声明，Preflight 的
// `button { padding: 0; background: transparent }` 会盖掉官方组件的按钮/卡片样式。
import '@openuidev/react-ui/layered/styles/index.css';
initTheme();

const root = document.getElementById('root');

if (root) {
  createRoot(root).render(
    <App />
  );
} else {
  console.error('Root element not found');
}
