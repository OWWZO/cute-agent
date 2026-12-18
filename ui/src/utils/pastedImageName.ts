/**
 * 浏览器粘贴截图时通常给出 image.png / blob 这类通用名。
 * 这里只在“通用名 + 图片”时改成带 slot 的唯一显示名，不改上传目录与后端路径规则。
 */
const GENERIC_IMAGE_NAME =
  /^(image|screenshot|blob|pasted[-_ ]?image)(\.(png|jpe?g|webp|gif|bmp|avif|svg))?$/i;

const IMAGE_EXTENSIONS = new Set([
  "png",
  "jpg",
  "jpeg",
  "webp",
  "gif",
  "bmp",
  "avif",
  "svg",
]);

const MIME_EXTENSION: Record<string, string> = {
  "image/png": "png",
  "image/jpeg": "jpg",
  "image/jpg": "jpg",
  "image/webp": "webp",
  "image/gif": "gif",
  "image/bmp": "bmp",
  "image/avif": "avif",
  "image/svg+xml": "svg",
};

function extensionOfName(name: string): string {
  const dot = name.lastIndexOf(".");
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : "";
}

export function resolvePastedImageFileName(file: File, slot?: number): File {
  if (!slot || slot <= 0) {
    return file;
  }
  const name = (file.name || "").trim();
  if (!GENERIC_IMAGE_NAME.test(name)) {
    return file;
  }
  const isImage =
    (file.type || "").toLowerCase().startsWith("image/") ||
    IMAGE_EXTENSIONS.has(extensionOfName(name));
  if (!isImage) {
    return file;
  }
  const extension =
    extensionOfName(name) ||
    MIME_EXTENSION[(file.type || "").toLowerCase()] ||
    "png";
  const renamed = `粘贴图片-${slot}.${extension}`;
  if (renamed === file.name) {
    return file;
  }
  return new File([file], renamed, {
    type: file.type || `image/${extension}`,
    lastModified: file.lastModified,
  });
}
