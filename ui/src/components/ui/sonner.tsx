import { Toaster as Sonner, type ToasterProps } from "sonner"
import { Spinner } from "./spinner"
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme"

// toast 状态图标内联 SVG（lucide circle-check/info/triangle-alert/
// octagon-x 的 path，ISC）：Toaster 在 Layout 入口链上，为 4 个图标
// import 图标 barrel 会让 dev 逐个请求上千图标模块拖住骨架屏。
const ICON_ATTRS = {
  xmlns: "http://www.w3.org/2000/svg",
  width: 24,
  height: 24,
  viewBox: "0 0 24 24",
  fill: "none",
  stroke: "currentColor",
  strokeWidth: 2,
  strokeLinecap: "round",
  strokeLinejoin: "round",
  className: "size-4",
  "aria-hidden": true,
} as const

const SuccessIcon = () => (
  <svg {...ICON_ATTRS}>
    <circle cx="12" cy="12" r="10" />
    <path d="m9 12 2 2 4-4" />
  </svg>
)
const InfoIcon = () => (
  <svg {...ICON_ATTRS}>
    <circle cx="12" cy="12" r="10" />
    <path d="M12 16v-4" />
    <path d="M12 8h.01" />
  </svg>
)
const WarningIcon = () => (
  <svg {...ICON_ATTRS}>
    <path d="m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3" />
    <path d="M12 9v4" />
    <path d="M12 17h.01" />
  </svg>
)
const ErrorIcon = () => (
  <svg {...ICON_ATTRS}>
    <path d="m15 9-6 6" />
    <path d="M2.586 16.726A2 2 0 0 1 2 15.312V8.688a2 2 0 0 1 .586-1.414l4.688-4.688A2 2 0 0 1 8.688 2h6.624a2 2 0 0 1 1.414.586l4.688 4.688A2 2 0 0 1 22 8.688v6.624a2 2 0 0 1-.586 1.414l-4.688 4.688a2 2 0 0 1-1.414.586H8.688a2 2 0 0 1-1.414-.586z" />
    <path d="m9 9 6 6" />
  </svg>
)

/**
 * 全局 toast 容器。
 *
 * 主题跟随本项目**纯 CSS** 的 `.dark` class（见 `useIsDarkTheme`），
 * 不用 next-themes —— 仓库里没有 ThemeProvider，`useTheme()` 只会恒返回 undefined。
 */
const Toaster = ({ ...props }: ToasterProps) => {
  const isDark = useIsDarkTheme()

  return (
    <Sonner
      theme={isDark ? "dark" : "light"}
      closeButton
      className="toaster group"
      toastOptions={{ classNames: { toast: "apple-material-toast" } }}
      icons={{
        success: (
          <SuccessIcon />
        ),
        info: (
          <InfoIcon />
        ),
        warning: (
          <WarningIcon />
        ),
        error: (
          <ErrorIcon />
        ),
        loading: (
          <Spinner />
        ),
      }}
      {...props}
    />
  )
}

export { Toaster }
