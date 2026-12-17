export type BrowserStepView = {
  goal: string;
  status: string;
};

export type BrowserToolCardView = {
  action: string;
  steps: BrowserStepView[];
};
