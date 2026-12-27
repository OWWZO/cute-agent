import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { Chart } from "./chart";

const component = (Chart as unknown as {
  component: (input: { props: unknown }) => React.ReactElement;
}).component;

const render = (props: unknown) => renderToStaticMarkup(component({ props }));

describe("Chart renderer smoke", () => {
  const data = [
    { 月份: "1月", 营收: "1,234", 成本: 80 },
    { 月份: "2月", 营收: "12.4万", 成本: 90 },
  ];

  it.each(["bar", "line", "area", "pie", "donut"])("mounts %s", (type) => {
    const html = render({ type, data, x: "月份", series: ["营收", "成本"], height: 240 });
    expect(html).toContain("iui-chart");
  });

  it.each(["horizontalBar", "radial", "singleStackedBar"])("mounts %s from the shared row data", (type) => {
    const html = render({ type, data, x: "月份", series: ["营收"], height: 240 });
    expect(html).toContain("iui-chart");
  });

  it("mounts scatter", () => {
    const html = render({
      type: "scatter",
      data: [{ 身高: 170, 体重: 60 }],
      x: "身高",
      series: ["体重"],
    });
    expect(html).toContain("iui-chart");
  });

  it("shows the error box instead of an empty chart", () => {
    const html = render({ type: "bar", data: [{ "?": 180 }], x: "阶段", series: ["预算"] });
    expect(html).toContain("字段无法识别");
  });
});
