import { useRef, useState } from "react";
import { ArrowUpRight, ChevronDown, CirclePlay, Menu, X } from "lucide-react";
import { useMotionValueEvent, useReducedMotion, useScroll } from "motion/react";
import { Link } from "react-router-dom";

import { ROUTES, buildLoginPath } from "@/router/routes";
import { useAuthStore } from "@/stores/auth";
import { TaskDemo, Team } from "./TaskDemo";
import { BrandWave, useProductPinned } from "./BrandWave";
import { Showcase } from "./Showcase";
import "./product.css";

const sections = [
  ["overview", "产品概览"],
  ["demo", "工作演示"],
  ["team", "智能体协作"],
  ["features", "核心能力"],
  ["cases", "精选案例"],
];

export default function Product() {
  const signedIn = useAuthStore(state => state.status === "authenticated");
  const entry = signedIn ? ROUTES.HOME : buildLoginPath(ROUTES.HOME);
  const [menuOpen, setMenuOpen] = useState(false);
  const menuButton = useRef<HTMLButtonElement>(null);
  const container = useRef<HTMLDivElement>(null);
  const overview = useRef<HTMLDivElement>(null);
  const reduced = useReducedMotion();
  const pinned = useProductPinned();
  const { scrollYProgress: storyProgress } = useScroll({ container, target: overview, offset: ["start start", "end end"] });
  const [heroVisible, setHeroVisible] = useState(true);
  useMotionValueEvent(storyProgress, "change", value => {
    if (pinned) setHeroVisible(value < 0.12);
  });

  function jumpTo(id: string) {
    setMenuOpen(false);
    const target = document.getElementById(id);
    target?.focus({ preventScroll: true });
    target?.scrollIntoView({ behavior: reduced ? "instant" : "smooth" });
  }

  return (
    <div className="product" ref={container} onKeyDown={event => {
      if (event.key === "Escape" && menuOpen) {
        setMenuOpen(false);
        menuButton.current?.focus();
      }
    }}>
      <title>Cute · 你的 AI 工作台</title>
      <header>
        <div className="product-width product-bar">
          <button className="product-brand" onClick={() => jumpTo("overview")} aria-label="Cute，回到顶部">
            <span className="product-orb" />Cute
          </button>
          <button className="product-menu" ref={menuButton} aria-label="产品导航" aria-controls="product-nav"
            aria-expanded={menuOpen} onClick={() => setMenuOpen(!menuOpen)}>
            {menuOpen ? <X /> : <Menu />}
          </button>
          <nav id="product-nav" aria-label="产品导航" data-open={menuOpen}>
            {sections.map(([id, label]) => (
              <button key={id} onClick={() => jumpTo(id)}>{label}</button>
            ))}
          </nav>
          <Link className="product-entry" to={entry}>进入工作台 <ArrowUpRight size={16} /></Link>
        </div>
      </header>
      <main onClick={() => setMenuOpen(false)}>
        <div ref={overview} className="product-overview">
        <section id="overview" className="product-hero" tabIndex={-1}>
          <div className={`product-intro${pinned && !heroVisible ? " product-intro-hidden" : ""}`}>
            <h1>让想法，成为结果。</h1>
            <p>Cute，你的 AI 工作台。<span>调研、分析、创作，一气呵成。</span></p>
            <div className="product-actions">
              <Link className="product-entry" to={entry}>立即体验</Link>
              <button onClick={() => jumpTo("demo")}>观看演示 <CirclePlay size={21} strokeWidth={1.7} /></button>
            </div>
          </div>
          <BrandWave container={container} pinned={pinned} />
          <button className={`product-down${pinned && !heroVisible ? " product-down-hidden" : ""}`}
            aria-label="向下探索" tabIndex={pinned && !heroVisible ? -1 : 0}
            onClick={() => jumpTo("demo")}><ChevronDown /></button>
        </section>
        </div>
        <TaskDemo container={container} />
        <Team />
        <Showcase />
        <section className="product-end">
          <span className="product-orb" />
          <h2>接下来，想完成什么？</h2>
          <Link className="product-entry" to={entry}>开始使用 Cute <ArrowUpRight size={20} /></Link>
        </section>
      </main>
      <footer className="product-width">
        <strong>Cute</strong>
        <button onClick={() => jumpTo("overview")}>回到顶部 ↑</button>
      </footer>
    </div>
  );
}
