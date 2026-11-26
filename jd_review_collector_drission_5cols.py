import csv
import random
import re
import time
from datetime import datetime
from io import BytesIO
from pathlib import Path

import pandas as pd
import requests
from DrissionPage import ChromiumOptions, ChromiumPage
from PIL import Image


INPUT_FILE = Path("商品链接清单.csv")
OUTPUT_DIR = Path("京东评论CSV输出")
COMMENTS_PER_PRODUCT = 600
MAX_IDLE_SCROLLS = 10
SAVE_EVERY = 30
CHROME_PORT = 8890
CSV_COLUMNS = ["用户id", "评价时间", "评价内容", "评价评分", "是否追评"]

ENTITY = {
    "amp": "&", "lt": "<", "gt": ">", "quot": '"', "apos": "'", "nbsp": " ",
    "hellip": "…", "mdash": "—", "ndash": "–", "omega": "ω",
    "ograve": "ò", "oacute": "ó", "forall": "∀",
}


def human_wait(min_seconds=1.2, max_seconds=2.8):
    time.sleep(random.uniform(min_seconds, max_seconds))


def clean_text(value):
    def entity(match):
        code = match.group(1).lower()
        if code.startswith("#x"):
            return chr(int(code[2:], 16))
        if code.startswith("#"):
            return chr(int(code[1:]))
        return ENTITY.get(code, match.group(0))

    value = re.sub(r"&(#x[0-9a-f]+|#\d+|[a-zA-Z]+);", entity, value or "", flags=re.I)
    value = re.sub(r"\s+", " ", value.replace("\ufffc", ""))
    return re.sub(r"(?:展开|收起)$", "", value).strip()


def normalize_date(value):
    value = clean_text(value)
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}", value):
        return value
    match = re.search(r"(\d{1,2})-(\d{1,2})", value)
    if not match:
        return value
    month, day = map(int, match.groups())
    now = datetime.now()
    year = now.year - 1 if month > now.month else now.year
    return f"{year:04d}-{month:02d}-{day:02d}"


def extract_sku(url):
    match = re.search(r"item\.jd\.com/(\d+)\.html", url or "")
    return match.group(1) if match else ""


def read_input(path):
    frame = pd.read_excel(path) if path.suffix.lower() in {".xlsx", ".xls"} else pd.read_csv(path, encoding="utf-8-sig")
    missing = {"编号", "商品链接"} - set(frame.columns)
    if missing:
        raise ValueError(f"输入表缺少列：{', '.join(sorted(missing))}")
    return [
        {
            "number": str(row["编号"]).strip(),
            "name": str(row.get("商品名称", "")).strip(),
            "url": str(row["商品链接"]).strip(),
            "sku": extract_sku(str(row["商品链接"]).strip()),
        }
        for _, row in frame.iterrows()
    ]


def save_records(records, output_file):
    unique = {}
    for row in records:
        unique.setdefault((row["用户id"], row["评价时间"], row["评价内容"]), row)
    with output_file.open("w", encoding="utf-8-sig", newline="") as fp:
        writer = csv.DictWriter(fp, fieldnames=CSV_COLUMNS, quoting=csv.QUOTE_ALL, lineterminator="\n")
        writer.writeheader()
        writer.writerows(unique.values())
    return len(unique)


def open_review_panel(tab):
    button = tab.ele("text:全部评价", timeout=15)
    if not button:
        raise RuntimeError("没有找到“全部评价”按钮")
    button.scroll.to_see()
    human_wait()
    button.click()
    human_wait(2.0, 3.5)
    if not tab.ele("#rateList", timeout=15):
        raise RuntimeError("评价弹窗未加载")


def find_scroll_box(tab):
    box = tab.ele('x://*[@id="rateList"]//*[contains(@class, "_rateListContainer_")]', timeout=10)
    if not box:
        raise RuntimeError("没有找到评论滚动容器")
    return box


def score_from_star_image(source, cache):
    if not source:
        return ""
    if source not in cache:
        cache[source] = ""
        try:
            response = requests.get(source, timeout=10)
            response.raise_for_status()
            image = Image.open(BytesIO(response.content)).convert("RGB")
            red_columns = []
            for x in range(image.width):
                red = any(
                    image.getpixel((x, y))[0] > 180
                    and image.getpixel((x, y))[1] < 140
                    and image.getpixel((x, y))[2] < 140
                    for y in range(image.height)
                )
                red_columns.append(red)
            groups = sum(1 for index, red in enumerate(red_columns) if red and not (index and red_columns[index - 1]))
            if 1 <= groups <= 5:
                cache[source] = str(groups)
        except Exception:
            pass
    return cache[source]


def extract_cards(tab, star_cache):
    cards = tab.eles("css:.jdc-pc-rate-card")
    result = []
    for card in cards:
        user = card.ele("css:.jdc-pc-rate-card-nick", timeout=0.2)
        date = card.ele("css:.date.list", timeout=0.2)
        content = card.ele("css:.jdc-pc-rate-card-main-desc", timeout=0.2)
        if not user or not date or not content:
            continue
        star = card.ele("css:img[alt=star]", timeout=0.2)
        star_source = star.attr("src") if star else ""
        score = score_from_star_image(star_source, star_cache)
        card_text = clean_text(card.text)
        has_followup = bool(
            re.search(r"购后\s*\d+\s*天追评", card_text)
            or re.search(r"(?:\d{4}[-年]\d{1,2}[-月]\d{1,2}日?\s*)?追评[:：]", card_text)
        )
        row = {
            "用户id": clean_text(user.text),
            "评价时间": normalize_date(date.text),
            "评价内容": clean_text(content.text),
            "评价评分": score,
            "是否追评": "是" if has_followup else "否",
        }
        if not row["用户id"] or not re.fullmatch(r"\d{4}-\d{2}-\d{2}", row["评价时间"]):
            continue
        if len(row["评价内容"]) < 2 or "此用户未" in row["评价内容"]:
            continue
        if row["评价评分"] not in {"1", "2", "3", "4", "5"}:
            continue
        result.append(row)
    return result


def collect_product(tab, product, output_file):
    print(f"\n开始采集：{product['number']} {product['name']} {product['url']}")
    tab.get(product["url"])
    human_wait(2.5, 4.0)
    tab.scroll(random.randint(350, 650))
    human_wait(1.5, 2.5)
    open_review_panel(tab)
    scroll_box = find_scroll_box(tab)
    scroll_box.scroll.to_top()
    human_wait(1.5, 2.5)

    records, keys, idle_scrolls, last_saved = [], set(), 0, 0
    star_cache = {}
    while len(records) < COMMENTS_PER_PRODUCT and idle_scrolls < MAX_IDLE_SCROLLS:
        before = len(records)
        for row in extract_cards(tab, star_cache):
            key = (row["用户id"], row["评价时间"], row["评价内容"])
            if key in keys:
                continue
            keys.add(key)
            records.append(row)
            if len(records) >= COMMENTS_PER_PRODUCT:
                break
        added = len(records) - before
        if added and len(records) - last_saved >= SAVE_EVERY:
            save_records(records, output_file)
            last_saved = len(records)
        if len(records) >= COMMENTS_PER_PRODUCT:
            break
        idle_scrolls = 0 if added else idle_scrolls + 1
        scroll_box.scroll.down(random.randint(430, 760))
        human_wait(1.4, 2.8)

    count = save_records(records, output_file)
    print(f"完成：{product['number']}，有效数据 {count} 条 -> {output_file}")
    return records[:COMMENTS_PER_PRODUCT]


def main():
    if not INPUT_FILE.exists():
        raise FileNotFoundError(f"未找到输入文件：{INPUT_FILE.resolve()}")
    products = read_input(INPUT_FILE)
    OUTPUT_DIR.mkdir(parents=True, exist_ok=True)
    timestamp = datetime.now().strftime("%Y%m%d_%H%M%S")

    options = ChromiumOptions()
    options.set_local_port(CHROME_PORT)
    page = ChromiumPage(options)
    tab = page.latest_tab
    tab.get("https://www.jd.com/")
    human_wait(1.5, 2.5)

    for product in products:
        filename = f"{product['number'].zfill(2)}_{product['sku']}_{product['name']}_{timestamp}.csv"
        try:
            collect_product(tab, product, OUTPUT_DIR / filename)
        except Exception as error:
            print(f"采集失败：{product['number']}，原因：{error}")
        human_wait(2.0, 4.0)


if __name__ == "__main__":
    main()