import { type RefObject, useEffect, useRef, useState } from "react";
import { toast } from "sonner";

type AddFiles = (files: File[] | FileList) => void;

type UsePromptInputDropOptions = {
  add: AddFiles;
  formRef: RefObject<HTMLFormElement | null>;
  globalDrop?: boolean;
};

function hasFiles(event: DragEvent) {
  return Boolean(event.dataTransfer?.types?.includes("Files"));
}

/**
 * 输入框是否真的在屏上（动效批次 D 保活后对话切走不卸载，
 * 插槽 visibility:hidden + inert）。隐藏时 document 兜底必须
 * 放行，否则在其它视图拖文件会被隐藏的输入框收走/拦下。
 */
function isFormVisible(form: HTMLFormElement | null) {
  if (!form) {
    return false;
  }
  if (typeof form.checkVisibility === "function") {
    return form.checkVisibility({ visibilityProperty: true });
  }
  return form.offsetParent !== null;
}

/**
 * 文件拖拽：输入框内拖入给可视反馈（dragActive），框外松手由 document
 * 兜底 preventDefault —— 否则浏览器会直接打开文件顶掉当前会话页。
 * dragenter/leave 用计数防子元素间移动闪烁。
 */
export function usePromptInputDrop(options: UsePromptInputDropOptions) {
  const { add, formRef, globalDrop } = options;
  const [dragActive, setDragActive] = useState(false);
  // add 常来自内联回调；用 ref 读取最新值，避免每次渲染重绑拖拽监听。
  const addRef = useRef(add);
  useEffect(() => {
    addRef.current = add;
  }, [add]);

  useEffect(() => {
    const form = formRef.current;
    if (!form) {
      return;
    }
    let depth = 0;
    const reset = () => {
      depth = 0;
      setDragActive(false);
    };
    const onDragEnter = (event: DragEvent) => {
      if (!hasFiles(event)) return;
      event.preventDefault();
      depth += 1;
      setDragActive(true);
    };
    const onDragLeave = (event: DragEvent) => {
      if (!hasFiles(event)) return;
      depth = Math.max(0, depth - 1);
      if (depth === 0) setDragActive(false);
    };
    const onDragOver = (event: DragEvent) => {
      if (hasFiles(event)) {
        event.preventDefault();
        if (event.dataTransfer) event.dataTransfer.dropEffect = "copy";
      }
    };
    const onDrop = (event: DragEvent) => {
      if (hasFiles(event)) {
        event.preventDefault();
      }
      reset();
      if (event.dataTransfer?.files && event.dataTransfer.files.length > 0) {
        addRef.current(event.dataTransfer.files);
      }
    };
    form.addEventListener("dragenter", onDragEnter);
    form.addEventListener("dragleave", onDragLeave);
    form.addEventListener("dragover", onDragOver);
    form.addEventListener("drop", onDrop);
    return () => {
      form.removeEventListener("dragenter", onDragEnter);
      form.removeEventListener("dragleave", onDragLeave);
      form.removeEventListener("dragover", onDragOver);
      form.removeEventListener("drop", onDrop);
    };
  }, [formRef]);

  useEffect(() => {
    // document 兜底：globalDrop 时框外也收文件；否则只拦默认打开并提示落点。
    const onDragOver = (event: DragEvent) => {
      if (hasFiles(event) && isFormVisible(formRef.current)) {
        event.preventDefault();
      }
    };
    const onDrop = (event: DragEvent) => {
      if (!hasFiles(event) || !isFormVisible(formRef.current)) return;
      event.preventDefault();
      setDragActive(false);
      const form = formRef.current;
      const insideForm =
        form != null &&
        event.target instanceof Node &&
        form.contains(event.target);
      if (insideForm) {
        // 表单自己的 drop 处理器已收文件，这里只防默认行为。
        return;
      }
      if (globalDrop) {
        if (event.dataTransfer?.files && event.dataTransfer.files.length > 0) {
          addRef.current(event.dataTransfer.files);
        }
      } else if (event.dataTransfer?.files?.length) {
        toast.warning("把文件拖到输入框里添加附件", { id: "prompt-drop-outside" });
      }
    };
    document.addEventListener("dragover", onDragOver);
    document.addEventListener("drop", onDrop);
    return () => {
      document.removeEventListener("dragover", onDragOver);
      document.removeEventListener("drop", onDrop);
    };
  }, [formRef, globalDrop]);

  return { dragActive };
}
