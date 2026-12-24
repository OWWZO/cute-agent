import { useCallback, useEffect, useState } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { hotspotAdminApi } from "@/services/hotspot/adminApi";
import {
  AdminLoading,
  AdminNotice,
  AdminPanel,
  AdminTable,
  errorMessage,
  formatAdminTime,
  StatusBadge,
} from "../shared";

type Row = Record<string, unknown>;

export interface BudgetDraft {
  perMinute: string;
  perHour: string;
  perDay: string;
}

export interface SettingsContentProps {
  budgets: Row[];
  budgetsLoading: boolean;
  notifyTargets: Row[];
  models: Row | null;
  contact: Row;
  error: string | null;
  reason: string;
  budgetDrafts: Record<string, BudgetDraft>;
  modelDrafts: Record<string, string>;
  onReason: (value: string) => void;
  onBudgetDraft: (service: string, patch: Partial<BudgetDraft>) => void;
  onSaveBudget: (service: string) => void;
  onToggleTarget: (key: string, enabled: boolean) => void;
  onModelDraft: (capability: string, model: string) => void;
  onSwitchModel: (capability: string) => void;
  onUploadContact: (slot: string, file: File) => void;
  onReload: () => void;
}

function arr(value: unknown): Row[] {
  return Array.isArray(value) ? (value as Row[]) : [];
}

export function SettingsContent({
  budgets,
  budgetsLoading,
  notifyTargets,
  models,
  contact,
  error,
  reason,
  budgetDrafts,
  modelDrafts,
  onReason,
  onBudgetDraft,
  onSaveBudget,
  onToggleTarget,
  onModelDraft,
  onSwitchModel,
  onUploadContact,
  onReload,
}: SettingsContentProps) {
  const capabilities = arr(models?.capabilities);
  const catalog = arr(models?.catalog);
  const history = arr(models?.history);

  return (
    <div className="flex flex-col gap-4">
      {error ? <AdminNotice onRetry={onReload}>{error}</AdminNotice> : null}
      <AdminPanel
        title="预算与模型设置"
        actions={
          <div className="flex flex-wrap items-center gap-2">
            <Input
              className="h-8 w-44 text-ui-caption"
              placeholder="操作原因（必填）"
              aria-label="设置操作原因"
              value={reason}
              onChange={(event) => onReason(event.target.value)}
            />
            <Button type="button" size="sm" variant="outline" onClick={onReload}>
              刷新
            </Button>
          </div>
        }
      >
        <p className="text-ui-caption text-foreground-subtle">
          模型切换复用 Cute-agent 模型目录，只影响之后新建立的任务；预算任一值为 0 表示停用该服务。
        </p>
      </AdminPanel>

      <AdminPanel title="付费服务预算">
        {budgetsLoading && budgets.length === 0 ? (
          <AdminLoading />
        ) : (
          <AdminTable
            head={["服务", "每分钟", "每小时", "每天", "近 1 分钟", "近 1 小时", "近 24 小时", "操作"]}
            rows={budgets.map((row) => {
              const service = String(row.service ?? "");
              const draft = budgetDrafts[service] ?? {
                perMinute: String(row.perMinute ?? 0),
                perHour: String(row.perHour ?? 0),
                perDay: String(row.perDay ?? 0),
              };
              return [
                service,
                <Input
                  key="m"
                  className="h-8 w-20 text-ui-caption"
                  aria-label={`${service} 每分钟预算`}
                  value={draft.perMinute}
                  onChange={(event) => onBudgetDraft(service, { perMinute: event.target.value })}
                />,
                <Input
                  key="h"
                  className="h-8 w-20 text-ui-caption"
                  aria-label={`${service} 每小时预算`}
                  value={draft.perHour}
                  onChange={(event) => onBudgetDraft(service, { perHour: event.target.value })}
                />,
                <Input
                  key="d"
                  className="h-8 w-20 text-ui-caption"
                  aria-label={`${service} 每天预算`}
                  value={draft.perDay}
                  onChange={(event) => onBudgetDraft(service, { perDay: event.target.value })}
                />,
                String(row.usedMinute ?? 0),
                String(row.usedHour ?? 0),
                String(row.usedDay ?? 0),
                <Button key="save" type="button" size="xs" variant="outline" onClick={() => onSaveBudget(service)}>
                  保存
                </Button>,
              ];
            })}
          />
        )}
      </AdminPanel>

      <AdminPanel title="模型与用量">
        {!models ? (
          <AdminLoading />
        ) : (
          <>
            <AdminTable
              head={["能力", "当前模型", "来源", "调用", "成功/失败/不明", "P50/P95", "Tokens", "切换"]}
              rows={capabilities.map((row) => {
                const capability = String(row.capability ?? "");
                const usage = (row.usage ?? {}) as Row;
                const options = catalog.map((model) => String(model.modelId ?? "")).filter(Boolean);
                const currentOverride = String(row.currentModel ?? "default");
                const selected = modelDrafts[capability] ?? (currentOverride === "default" ? "" : currentOverride);
                return [
                  capability,
                  String(row.currentModel ?? "default"),
                  String(row.source ?? ""),
                  String(usage.calls ?? 0),
                  `${String(usage.succeeded ?? 0)}/${String(usage.failed ?? 0)}/${String(usage.unknown ?? 0)}`,
                  `${String(usage.p50Ms ?? 0)}/${String(usage.p95Ms ?? 0)} ms`,
                  `${String(usage.promptTokens ?? 0)} + ${String(usage.completionTokens ?? 0)}`,
                  <div key="switch" className="flex items-center gap-1">
                    <select
                      aria-label={`${capability} 模型`}
                      className="h-8 rounded-lg border border-card-border bg-background px-2 text-ui-caption"
                      value={selected}
                      onChange={(event) => onModelDraft(capability, event.target.value)}
                    >
                      <option value="">默认（环境/目录）</option>
                      {options.map((modelId) => (
                        <option key={modelId} value={modelId}>{modelId}</option>
                      ))}
                    </select>
                    <Button type="button" size="xs" variant="outline" onClick={() => onSwitchModel(capability)}>
                      切换
                    </Button>
                  </div>,
                ];
              })}
            />
            <h3 className="mb-1 mt-3 text-ui-caption font-semibold text-foreground">切换历史</h3>
            <AdminTable
              head={["时间", "操作者", "对象", "原因"]}
              empty="暂无切换记录"
              rows={history.map((row) => [
                formatAdminTime(String(row.createdAt ?? "")),
                String(row.actor ?? ""),
                String(row.subject ?? ""),
                String(row.reason ?? ""),
              ])}
            />
          </>
        )}
      </AdminPanel>

      <AdminPanel title="通知目标（默认关闭）">
        <AdminTable
          head={["目标", "用途", "类型", "状态", "最近投递", "最近投递时间", "操作"]}
          rows={notifyTargets.map((row) => {
            const key = String(row.key ?? "");
            const enabled = row.enabled === true;
            return [
              key,
              String(row.purpose ?? ""),
              String(row.kind ?? ""),
              <StatusBadge key="s" value={enabled ? "enabled" : "paused"} />,
              String(row.recentDeliveries ?? 0),
              formatAdminTime(String(row.lastDeliveryAt ?? "")),
              <Button
                key="toggle"
                type="button"
                size="xs"
                variant="outline"
                onClick={() => onToggleTarget(key, !enabled)}
              >
                {enabled ? "关闭" : "启用"}
              </Button>,
            ];
          })}
        />
      </AdminPanel>

      <AdminPanel title="联系二维码">
        <p className="mb-2 text-ui-caption text-foreground-subtle">
          当前：微信 {String(contact.wechatQr ?? "未设置")} · 飞书 {String(contact.feishuQr ?? "未设置")}（PNG/JPEG/WebP，≤2MB，≥120×120）
        </p>
        <div className="flex flex-wrap gap-4 text-ui-caption">
          <label className="flex flex-col gap-1 text-foreground-subtle">
            微信二维码
            <input
              type="file"
              accept="image/png,image/jpeg,image/webp"
              aria-label="上传微信二维码"
              onChange={(event) => {
                const file = event.target.files?.[0];
                if (file) {
                  onUploadContact("wechatQr", file);
                }
              }}
            />
          </label>
          <label className="flex flex-col gap-1 text-foreground-subtle">
            飞书二维码
            <input
              type="file"
              accept="image/png,image/jpeg,image/webp"
              aria-label="上传飞书二维码"
              onChange={(event) => {
                const file = event.target.files?.[0];
                if (file) {
                  onUploadContact("feishuQr", file);
                }
              }}
            />
          </label>
        </div>
      </AdminPanel>
    </div>
  );
}

export default function SettingsPage() {
  const [budgets, setBudgets] = useState<Row[]>([]);
  const [budgetsLoading, setBudgetsLoading] = useState(true);
  const [notifyTargets, setNotifyTargets] = useState<Row[]>([]);
  const [models, setModels] = useState<Row | null>(null);
  const [contact, setContact] = useState<Row>({});
  const [error, setError] = useState<string | null>(null);
  const [reason, setReason] = useState("后台设置调整");
  const [budgetDrafts, setBudgetDrafts] = useState<Record<string, BudgetDraft>>({});
  const [modelDrafts, setModelDrafts] = useState<Record<string, string>>({});

  const load = useCallback(async () => {
    setBudgetsLoading(true);
    setError(null);
    try {
      const [overview, nextModels] = await Promise.all([
        hotspotAdminApi.settings.overview(),
        hotspotAdminApi.models.overview(7),
      ]);
      const nextBudgets = arr(overview.budgets);
      setBudgets(nextBudgets);
      setNotifyTargets(arr(overview.notifyTargets));
      setContact((overview.contact ?? {}) as Row);
      setModels(nextModels);
      setBudgetDrafts((current) => {
        const next: Record<string, BudgetDraft> = {};
        for (const row of nextBudgets) {
          const service = String(row.service ?? "");
          next[service] = current[service] ?? {
            perMinute: String(row.perMinute ?? 0),
            perHour: String(row.perHour ?? 0),
            perDay: String(row.perDay ?? 0),
          };
        }
        return next;
      });
    } catch (e) {
      setError(errorMessage(e));
    } finally {
      setBudgetsLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  async function action(run: () => Promise<unknown>) {
    setError(null);
    try {
      await run();
      await load();
    } catch (e) {
      setError(errorMessage(e));
    }
  }

  return (
    <SettingsContent
      budgets={budgets}
      budgetsLoading={budgetsLoading}
      notifyTargets={notifyTargets}
      models={models}
      contact={contact}
      error={error}
      reason={reason}
      budgetDrafts={budgetDrafts}
      modelDrafts={modelDrafts}
      onReason={setReason}
      onBudgetDraft={(service, patch) =>
        setBudgetDrafts((current) => ({
          ...current,
          [service]: {
            perMinute: current[service]?.perMinute ?? "0",
            perHour: current[service]?.perHour ?? "0",
            perDay: current[service]?.perDay ?? "0",
            ...patch,
          },
        }))
      }
      onSaveBudget={(service) => {
        const draft = budgetDrafts[service];
        if (!draft) return;
        void action(() => hotspotAdminApi.settings.patchBudget(service, {
          perMinute: Number(draft.perMinute),
          perHour: Number(draft.perHour),
          perDay: Number(draft.perDay),
          reason,
        }));
      }}
      onToggleTarget={(key, enabled) =>
        void action(() => hotspotAdminApi.settings.patchNotifyTarget(key, enabled, reason))
      }
      onModelDraft={(capability, model) =>
        setModelDrafts((current) => ({ ...current, [capability]: model }))
      }
      onSwitchModel={(capability) =>
        void action(() => hotspotAdminApi.models.switchModel(
          capability,
          modelDrafts[capability] || null,
          reason
        ))
      }
      onUploadContact={(slot, file) =>
        void action(() => hotspotAdminApi.settings.uploadContact(slot, file, reason))
      }
      onReload={() => void load()}
    />
  );
}
