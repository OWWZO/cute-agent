import { Toaster as Sonner, type ToasterProps } from "sonner"
import { Spinner } from "./spinner"
import { CircleCheckIcon, InfoIcon, TriangleAlertIcon, OctagonXIcon } from "lucide-react"
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme"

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
          <CircleCheckIcon className="size-4" />
        ),
        info: (
          <InfoIcon className="size-4" />
        ),
        warning: (
          <TriangleAlertIcon className="size-4" />
        ),
        error: (
          <OctagonXIcon className="size-4" />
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
