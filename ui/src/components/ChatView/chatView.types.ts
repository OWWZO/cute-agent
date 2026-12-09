export type ActiveRunState = {
  status?: CHAT.RunStatus;
  finishedAt?: string;
};

export type ThrottledStreamController<TValue> = {
  cancel: () => void;
  flush: (force?: boolean) => void;
  schedule: (updater: TValue | ((current: TValue) => TValue), force?: boolean) => void;
  reset: (value: TValue) => void;
};


export type ConversationDraftController<TItem> = {
  conversationId: string;
  getSnapshot: () => CHAT.ConversationHistory;
  replaceLastItem: (item: TItem) => CHAT.ConversationHistory;
  replaceItem: (item: TItem, targetRequestId: string) => CHAT.ConversationHistory;
  commit: (nextConversation: CHAT.ConversationHistory) => void;
};
