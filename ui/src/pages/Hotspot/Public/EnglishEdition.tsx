import { lazy, Suspense, type ReactNode } from "react";
import { Navigate, Route, Routes } from "react-router-dom";
import { PublicLoading } from "./components";

const Home = lazy(() => import("./Home"));
const All = lazy(() => import("./All"));
const ItemDetail = lazy(() => import("./ItemDetail"));
const Hot = lazy(() => import("./Hot"));
const Stories = lazy(() => import("./Stories"));
const StoryDetail = lazy(() => import("./StoryDetail"));
const ReportLatest = lazy(() => import("./ReportLatest"));
const ReportArchive = lazy(() => import("./ReportArchive"));
const ReportDetail = lazy(() => import("./ReportDetail"));
const Topics = lazy(() => import("./Topics"));
const Topic = lazy(() => import("./Topic"));
const Starred = lazy(() => import("./Starred"));
const Feedback = lazy(() => import("./Feedback"));
const AboutPage = lazy(() =>
  import("./StaticPages").then((m) => ({ default: m.AboutPage }))
);
const TermsPage = lazy(() =>
  import("./StaticPages").then((m) => ({ default: m.TermsPage }))
);
const PrivacyPage = lazy(() =>
  import("./StaticPages").then((m) => ({ default: m.PrivacyPage }))
);
const ChangelogPage = lazy(() =>
  import("./StaticPages").then((m) => ({ default: m.ChangelogPage }))
);
const MorePage = lazy(() =>
  import("./StaticPages").then((m) => ({ default: m.MorePage }))
);
const AgentConnect = lazy(() => import("./AgentConnect"));

function Page({ children }: { children: ReactNode }) {
  return <Suspense fallback={<PublicLoading />}>{children}</Suspense>;
}

export default function EnglishEdition() {
  return (
    <Routes>
      <Route index element={<Page><Home /></Page>} />
      <Route path="all" element={<Page><All /></Page>} />
      <Route path="items/:id" element={<Page><ItemDetail /></Page>} />
      <Route path="items/:id/original" element={<Page><ItemDetail original /></Page>} />
      <Route path="hot" element={<Page><Hot /></Page>} />
      <Route path="stories" element={<Page><Stories /></Page>} />
      <Route path="stories/page/:page" element={<Page><Stories /></Page>} />
      <Route path="story/:publicId" element={<Page><StoryDetail /></Page>} />
      <Route path="daily" element={<Page><ReportLatest kind="daily" /></Page>} />
      <Route path="daily/archive" element={<Page><ReportArchive /></Page>} />
      <Route path="daily/:key" element={<Page><ReportDetail kind="daily" /></Page>} />
      <Route path="weekly" element={<Page><ReportLatest kind="weekly" /></Page>} />
      <Route path="weekly/:key" element={<Page><ReportDetail kind="weekly" /></Page>} />
      <Route path="monthly" element={<Page><ReportLatest kind="monthly" /></Page>} />
      <Route path="monthly/:key" element={<Page><ReportDetail kind="monthly" /></Page>} />
      <Route path="topics" element={<Page><Topics /></Page>} />
      <Route path="topics/:slug" element={<Page><Topic /></Page>} />
      <Route path="topics/:slug/page/:page" element={<Page><Topic /></Page>} />
      <Route path="starred" element={<Page><Starred /></Page>} />
      <Route path="feedback" element={<Page><Feedback /></Page>} />
      <Route path="about" element={<Page><AboutPage /></Page>} />
      <Route path="terms" element={<Page><TermsPage /></Page>} />
      <Route path="privacy" element={<Page><PrivacyPage /></Page>} />
      <Route path="changelog" element={<Page><ChangelogPage /></Page>} />
      <Route path="more" element={<Page><MorePage /></Page>} />
      <Route path="agent" element={<Page><AgentConnect /></Page>} />
      <Route path="*" element={<Navigate to="/hotspot/en" replace />} />
    </Routes>
  );
}
