import { useState } from "react";
import { ArrowRight, ArrowUpRight, ChevronLeft, ChevronRight } from "lucide-react";
import { Link } from "react-router-dom";
import { ROUTES } from "@/router/routes";

const works = [
  {
    name: "图像创作",
    title: "把花香，拍进一束光里。",
    prompt: "为春季香水设计一张海报，用晨光和花瓣衬托磨砂玻璃瓶。",
    image: <img loading="lazy" src="/images/petal.webp" alt="暖橙色花瓣间的磨砂玻璃香水瓶" />,
  },
  {
    name: "数据分析",
    title: "读懂城市的骑行节奏。",
    prompt: "分析连续七天的骑行记录，把每天的里程做成一张对比图。",
    image: (
      <div className="product-chart">
        <strong>一周骑行里程 · km</strong>
        <div>
          {[12, 17, 14, 24, 20, 38, 32].map((km, index) => (
            <div key={km}>{km}<span style={{ height: `${km * 2}%` }} />周{"一二三四五六日"[index]}</div>
          ))}
        </div>
      </div>
    ),
  },
  {
    name: "深度研究",
    title: "从用户原话，找到设计方向。",
    prompt: "对照访谈和公开资料，写一份关于夜间通勤安全的研究简报。",
    image: (
      <div className="product-brief">
        <small>城市出行观察 / 研究简报</small>
        <strong>路口的盲区</strong>
        <p>骑行者提到，前灯照亮了路面，却很难让侧方来车注意到自己。下一轮原型测试可以重点比较不同角度的可见性。</p>
      </div>
    ),
  },
  {
    name: "办公创作",
    title: "把研究发现，讲给团队听。",
    prompt: "将骑行调研整理成演示文稿，用一张夜骑照片点出核心需求。",
    image: <div className="product-slide"><small>城市骑行 / 产品提案</small><p>夜骑，让侧面<br />也看得见。</p></div>,
  },
];

export function Showcase() {
  const [index, setIndex] = useState(0);
  const work = works[index];
  return (
    <>
      <section id="features" className="product-showcase" tabIndex={-1}>
        <div className="product-width">
          <h2>看看 Cute 能做什么。</h2>
          <div className="product-categories" role="group" aria-label="选择作品类型">
            {works.map(({ name }, position) => (
              <button key={name} onClick={() => setIndex(position)} aria-pressed={position === index}>{name}</button>
            ))}
          </div>
          <div className="product-gallery" aria-live="polite">
            <div key={index} className="product-art">{work.image}</div>
            <div className="product-description">
              {/* 图、标题、说明同批切换；翻页按钮不重挂、留原位保焦点。 */}
              <div key={index} className="product-description-text">
                <small>示例作品 / 0{index + 1}</small>
                <h3>{work.title}</h3>
                <p>“{work.prompt}”</p>
              </div>
              <div>
                <button aria-label="上一个作品" onClick={() => setIndex((index + works.length - 1) % works.length)}><ChevronLeft /></button>
                <button aria-label="下一个作品" onClick={() => setIndex((index + 1) % works.length)}><ChevronRight /></button>
              </div>
            </div>
          </div>
        </div>
      </section>
      <section id="cases" tabIndex={-1} className="product-width product-cases">
        <div>
          <h2>一份作品，<wbr />从头看到尾。</h2>
          <p>打开精选案例，从最初的提问开始，回看每一步和最终交付的文件。</p>
          <Link to={ROUTES.FEATURED_CONVERSATIONS}>浏览精选案例 <ArrowRight size={19} /></Link>
        </div>
        <Link to={ROUTES.FEATURED_CONVERSATIONS} className="product-stack" aria-label="查看精选任务回放">
          <img src="/images/night-ride.webp" loading="lazy" alt="" />
          <img src="/images/petal.webp" loading="lazy" alt="" />
          <ArrowUpRight />
        </Link>
      </section>
    </>
  );
}
