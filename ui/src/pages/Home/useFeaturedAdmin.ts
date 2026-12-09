import { useCallback, useEffect, useState } from "react";
import { toast } from "sonner";
import type { ConversationSessionItem } from "@/services/agentConversation";
import {
  featuredConversationApi,
  type FeaturedConversationCard,
} from "@/services/featuredConversation";
import {
  featuredConversationAdminApi,
  type FeaturedConversationAdminRecord,
} from "@/services/featuredConversationAdmin";
import {
  buildFeaturedConversationFormState,
  canFeatureConversationSession,
  type FeaturedConversationFormState,
  isFeaturedConversationOnline,
  toFeaturedConversationUpsertPayload,
  validateFeaturedConversationForm,
} from "./featuredConversationAdminModel";

const EMPTY_FEATURED_FORM: FeaturedConversationFormState = {
  sessionId: "",
  title: "",
  summary: "",
  coverUrl: "",
  tagsText: "",
  sortOrder: "100",
  operator: "ui-featured-manager",
};

export function useFeaturedAdmin(operatorHint?: string) {
  const [featuredCards, setFeaturedCards] = useState<FeaturedConversationCard[]>(
    []
  );
  const [featuredAdminDialogOpen, setFeaturedAdminDialogOpen] = useState(false);
  const [featuredAdminLoading, setFeaturedAdminLoading] = useState(false);
  const [featuredAdminSubmitting, setFeaturedAdminSubmitting] = useState(false);
  const [featuredAdminTargetSession, setFeaturedAdminTargetSession] =
    useState<ConversationSessionItem | null>(null);
  const [featuredAdminRecord, setFeaturedAdminRecord] =
    useState<FeaturedConversationAdminRecord | null>(null);
  const [featuredAdminForm, setFeaturedAdminForm] =
    useState<FeaturedConversationFormState>(EMPTY_FEATURED_FORM);

  const loadFeaturedCards = useCallback(async () => {
    // 精品对话属于首页附属内容，单独维护失败边界，不影响当前会话主链路。
    try {
      const cards = await featuredConversationApi.listHome(6);
      setFeaturedCards(cards || []);
    } catch (error) {
      console.error("加载精品对话失败", error);
      setFeaturedCards([]);
    }
  }, []);

  useEffect(() => {
    void loadFeaturedCards();
  }, [loadFeaturedCards]);

  const syncFeaturedAdminRecord = useCallback(
    async (session: ConversationSessionItem, operator?: string) => {
      const page = await featuredConversationAdminApi.queryList({
        sessionId: session.sessionId,
        pageNo: 1,
        pageSize: 1,
      });
      const record = page.list?.[0] || null;
      setFeaturedAdminRecord(record);
      setFeaturedAdminForm(
        buildFeaturedConversationFormState({
          session,
          existingRecord: record,
          operator,
        })
      );
      return record;
    },
    []
  );

  const resetFeaturedAdminDialog = useCallback(() => {
    setFeaturedAdminDialogOpen(false);
    setFeaturedAdminLoading(false);
    setFeaturedAdminSubmitting(false);
    setFeaturedAdminTargetSession(null);
    setFeaturedAdminRecord(null);
    setFeaturedAdminForm((prev) => ({
      ...EMPTY_FEATURED_FORM,
      operator: prev.operator || EMPTY_FEATURED_FORM.operator,
    }));
  }, []);

  const handleFeaturedAdminFormChange = useCallback(
    (patch: Partial<FeaturedConversationFormState>) => {
      setFeaturedAdminForm((prev) => ({
        ...prev,
        ...patch,
      }));
    },
    []
  );

  const handleOpenFeaturedAdmin = useCallback(
    (session: ConversationSessionItem) => {
      if (!canFeatureConversationSession(session)) {
        toast.error("请先让该会话至少产生一轮内容，再设为精品");
        return;
      }

      const operator = operatorHint || featuredAdminForm.operator;
      setFeaturedAdminDialogOpen(true);
      setFeaturedAdminLoading(true);
      setFeaturedAdminTargetSession(session);
      setFeaturedAdminRecord(null);
      setFeaturedAdminForm(
        buildFeaturedConversationFormState({
          session,
          operator,
        })
      );

      syncFeaturedAdminRecord(session, operator)
        .catch((error) => {
          console.error("加载精品对话配置失败", error);
          toast.error("加载精品对话配置失败");
        })
        .finally(() => {
          setFeaturedAdminLoading(false);
        });
    },
    [featuredAdminForm.operator, operatorHint, syncFeaturedAdminRecord]
  );

  const handleSaveFeaturedDraft = useCallback(
    async (publishAfterSave: boolean) => {
      if (!featuredAdminTargetSession) {
        return;
      }

      const validationError = validateFeaturedConversationForm(featuredAdminForm);
      if (validationError) {
        toast.error(validationError);
        return;
      }

      setFeaturedAdminSubmitting(true);
      try {
        const payload = toFeaturedConversationUpsertPayload(
          featuredAdminForm,
          featuredAdminRecord
        );

        if (featuredAdminRecord) {
          await featuredConversationAdminApi.update(payload);
        } else {
          await featuredConversationAdminApi.create(payload);
        }

        let latestRecord = await syncFeaturedAdminRecord(
          featuredAdminTargetSession,
          featuredAdminForm.operator
        );

        if (publishAfterSave) {
          if (!latestRecord?.featuredId) {
            throw new Error("未查询到新创建的精品记录");
          }
          if (!isFeaturedConversationOnline(latestRecord.status)) {
            await featuredConversationAdminApi.online(
              latestRecord.featuredId,
              featuredAdminForm.operator.trim()
            );
            latestRecord = await syncFeaturedAdminRecord(
              featuredAdminTargetSession,
              featuredAdminForm.operator
            );
          }
          toast.success("精品对话已上线");
        } else {
          toast.success(
            featuredAdminRecord ? "精品对话已更新" : "精品草稿已创建"
          );
        }

        await loadFeaturedCards();
      } catch (error) {
        console.error("保存精品对话失败", error);
      } finally {
        setFeaturedAdminSubmitting(false);
      }
    },
    [
      featuredAdminForm,
      featuredAdminRecord,
      featuredAdminTargetSession,
      loadFeaturedCards,
      syncFeaturedAdminRecord,
    ]
  );

  const handleToggleFeaturedStatus = useCallback(async () => {
    if (!featuredAdminTargetSession || !featuredAdminRecord?.featuredId) {
      return;
    }

    const operator = featuredAdminForm.operator.trim();
    if (!operator) {
      toast.error("请填写操作人");
      return;
    }

    setFeaturedAdminSubmitting(true);
    try {
      if (isFeaturedConversationOnline(featuredAdminRecord.status)) {
        await featuredConversationAdminApi.offline(
          featuredAdminRecord.featuredId,
          operator
        );
        toast.success("精品对话已下线");
      } else {
        await featuredConversationAdminApi.online(
          featuredAdminRecord.featuredId,
          operator
        );
        toast.success("精品对话已上线");
      }

      await syncFeaturedAdminRecord(featuredAdminTargetSession, operator);
      await loadFeaturedCards();
    } catch (error) {
      console.error("切换精品对话状态失败", error);
    } finally {
      setFeaturedAdminSubmitting(false);
    }
  }, [
    featuredAdminForm.operator,
    featuredAdminRecord,
    featuredAdminTargetSession,
    loadFeaturedCards,
    syncFeaturedAdminRecord,
  ]);

  return {
    featuredCards,
    featuredAdminDialogOpen,
    setFeaturedAdminDialogOpen,
    featuredAdminLoading,
    featuredAdminSubmitting,
    featuredAdminTargetSession,
    featuredAdminRecord,
    featuredAdminForm,
    resetFeaturedAdminDialog,
    handleFeaturedAdminFormChange,
    handleOpenFeaturedAdmin,
    handleSaveFeaturedDraft,
    handleToggleFeaturedStatus,
  };
}
