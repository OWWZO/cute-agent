import api from "./index";
import { uploadFile } from "./homeTransfer";

export type SkillRow = {
  name: string;
  description?: string | null;
  basePath?: string | null;
  source?: string;
};

export type SkillPackagePreview = {
  name: string;
  description?: string | null;
  contentPreview?: string;
  extraFiles?: string[];
  nameTaken?: boolean;
};

const BASE = "/api/v1/admin/skills";

export const skillAdminApi = {
  list: () =>
    api.get<SkillRow[]>(`${BASE}/list`) as unknown as Promise<SkillRow[]>,

  parsePackage: async (file: File): Promise<SkillPackagePreview> => {
    // 直传解析不安装、不 confirm；后端预览不回 contentPreview/nameTaken，
    // nameTaken 用现有技能列表补判，列表失败不挡预览。
    const { direct } = await uploadFile(file, "skill-parse");
    const name = direct.name || "";
    let nameTaken: boolean | undefined;
    try {
      const rows = (await api.get<SkillRow[]>(
        `${BASE}/list`
      )) as unknown as SkillRow[];
      nameTaken = rows.some((row) => row.name === name);
    } catch {
      nameTaken = undefined;
    }
    return {
      name,
      description: direct.description ?? null,
      extraFiles: direct.files,
      nameTaken,
    };
  },

  upload: async (file: File, replace = false): Promise<SkillRow> => {
    // 直连契约无 replace 字段：同名技能一律覆盖安装，参数仅保留签名兼容。
    void replace;
    const result = await uploadFile(file, "skill");
    return {
      name: result.skillName || result.direct.name || "",
      description: result.direct.description ?? null,
      basePath: result.homePath ?? null,
    };
  },

  create: (payload: {
    name?: string;
    description?: string;
    content: string;
    replace?: boolean;
  }) =>
    api.post<SkillRow>(`${BASE}/create`, payload) as unknown as Promise<SkillRow>,

  importUrl: (url: string, replace = false) =>
    api.post<SkillRow>(`${BASE}/import-url`, {
      url,
      replace,
    }) as unknown as Promise<SkillRow>,

  remove: (name: string) =>
    api.delete<boolean>(
      `${BASE}/${encodeURIComponent(name)}`
    ) as unknown as Promise<boolean>,
};
