/* eslint-disable react-refresh/only-export-components -- nextDemoStage 供单测 */
import { useRef, useState, type RefObject } from "react";
import { ChartNoAxesCombined, Check, FileText, Presentation, Search } from "lucide-react";
import { motion, useMotionValueEvent, useReducedMotion, useScroll } from "motion/react";
import { DURATION, EASE_OUT } from "@/lib/motion";

const steps = [
  { icon: FileText, title: "阅读访谈", file: "用户访谈记录.docx" },
  { icon: ChartNoAxesCombined, title: "提炼需求", file: "夜骑场景分析.xlsx" },
  { icon: Presentation, title: "生成提案", file: "城市夜骑提案.pptx" },
];

/** 滚动阶段判定带迟滞：临界点（0.25/0.75）附近往返不连续重挂预览，
 * 明显越过临界（±0.05）才切阶段；大跨度滚动直接落到目标阶段。 */
export function nextDemoStage(progress: number, current: number): number {
  const clamped = Math.min(1, Math.max(0, progress));
  const target = Math.round(clamped * (steps.length - 1));
  if (target === current || Math.abs(target - current) > 1) return target;
  const boundary = (Math.min(target, current) + 0.5) / (steps.length - 1);
  const hysteresis = 0.05;
  if (target > current) return clamped >= boundary + hysteresis ? target : current;
  return clamped <= boundary - hysteresis ? target : current;
}

function Preview({ stage }: { stage: number }) {
  if (stage === 0) return (
    <div className="product-quote">
      <small>通勤骑行者访谈 / 03</small>
      <p>“车灯能照亮前面，但每次过路口，我都担心旁边的车看不见我。”</p>
    </div>
  );
  if (stage === 1) return (
    <table>
      <caption>夜间通勤需求</caption>
      <thead><tr><th>骑行场景</th><th>用户需求</th><th>设计方向</th></tr></thead>
      <tbody>
        <tr><td>路口转弯</td><td>侧面可见</td><td>环形灯带</td></tr>
        <tr><td>急停刹车</td><td>提醒后车</td><td>尾灯增亮</td></tr>
        <tr><td>长途骑行</td><td>安心返程</td><td>低电量提示</td></tr>
      </tbody>
    </table>
  );
  return (
    <div className="product-slide">
      <small>城市骑行 / 产品提案</small>
      <p>夜骑，让侧面<br />也看得见。</p>
    </div>
  );
}

export function TaskDemo({ container }: { container: RefObject<HTMLDivElement | null> }) {
  const target = useRef<HTMLElement>(null);
  const [stage, setStage] = useState(0);
  const reduced = useReducedMotion();
  const { scrollYProgress } = useScroll({ container, target, offset: ["start start", "end end"] });
  const pinnedDistance = () => (target.current?.offsetHeight ?? 0) - (target.current?.firstElementChild?.clientHeight ?? 0);
  useMotionValueEvent(scrollYProgress, "change", progress => {
    if (!reduced && pinnedDistance() > 0) {
      setStage(current => nextDemoStage(progress, current));
    }
  });

  function select(index: number) {
    setStage(index);
    const distance = pinnedDistance();
    if (!reduced && distance > 0 && target.current) {
      const travel = target.current.offsetHeight - (container.current?.clientHeight ?? 0);
      container.current?.scrollTo({ top: target.current.offsetTop + travel * index / (steps.length - 1) });
    }
  }

  return (
    <section id="demo" ref={target} tabIndex={-1} className="product-demo">
      <div className="product-stage">
        <h2>从一句话，到一份提案。</h2>
        <div className="product-window">
          <div className="product-toolbar"><span className="product-orb" />城市骑行调研 <small>任务演示</small></div>
          <div className="product-work">
            <div className="product-chat">
              <p>把这批骑行访谈整理成一份产品提案，重点看夜间通勤。</p>
              {steps.map(({ title, icon: Icon }, index) => (
                <div key={title} data-current={index === stage}>
                  {index < stage ? <Check /> : <Icon />} {title}
                </div>
              ))}
            </div>
            <div className="product-preview" aria-live="polite">
              <motion.div key={stage} className="product-document" initial={{ opacity: 0, y: reduced ? 0 : 4 }}
                animate={{ opacity: 1, y: 0 }} transition={{ ease: EASE_OUT, duration: reduced ? DURATION.reduced : DURATION.quick }}>
                <Preview stage={stage} />
              </motion.div>
              <small>{steps[stage].file}</small>
            </div>
          </div>
        </div>
        <div className="product-steps" role="group" aria-label="演示阶段">
          {steps.map(({ title }, index) => (
            <button key={title} aria-pressed={stage === index} onClick={() => select(index)}>{title}</button>
          ))}
        </div>
      </div>
    </section>
  );
}

const agents = [
  { title: "调研", icon: Search, detail: "从访谈中找到关键原话，整理骑行者反复提到的困扰。" },
  { title: "分析", icon: ChartNoAxesCombined, detail: "对照路口、夜路和长途骑行场景，归纳出三项设计需求。" },
  { title: "创作", icon: Presentation, detail: "把调研发现和设计方案排成幻灯片，交给你预览和修改。" },
];

export function Team() {
  const [selected, setSelected] = useState(0);
  const reduced = useReducedMotion();
  return (
    <section id="team" className="product-team" tabIndex={-1}>
      <h2>一个目标，<wbr />多个智能体协作。</h2>
      <p>交给 Cute 拆解任务，分头推进，再把成果汇集到一起。</p>
      <div className="product-network">
        <span className="product-orb" />
        <svg viewBox="0 0 600 112" preserveAspectRatio="none" aria-hidden="true">
          {agents.map(({ title }, index) => (
            <motion.path key={title} d={`M300 0 C300 65 ${100 + 200 * index} 35 ${100 + 200 * index} 112`}
              initial={reduced ? false : { pathLength: 0 }} whileInView={{ pathLength: 1 }}
              transition={{ duration: DURATION.imageReveal, ease: EASE_OUT }}
              stroke={selected === index ? "var(--apple-accent)" : "currentColor"} fill="none" />
          ))}
        </svg>
        <div role="group" aria-label="查看智能体分工">
          {agents.map(({ title, icon: Icon }, index) => (
            <button key={title} onClick={() => setSelected(index)} aria-pressed={index === selected}>
              <Icon />{title}
            </button>
          ))}
        </div>
      </div>
      <p key={selected} aria-live="polite">{agents[selected].detail}</p>
    </section>
  );
}
