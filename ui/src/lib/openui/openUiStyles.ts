// OpenUI 样式包：只被 loadOpenUiStyles 动态 import，不要静态引用，
// 否则 400KB 级样式会重新回到首屏入口 CSS。
// 顺序与此前一致：官方 react-ui 在前，自研 theme/components/map 在后覆盖。
import "@openuidev/react-ui/layered/styles/index.css";
import "./components/theme.css";
import "./components/components.css";
import "./components/map/map.css";

export {};
