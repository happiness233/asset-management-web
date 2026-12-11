"""从 GB/T 2260 公开数据生成区划导入 CSV（v5.63）。

源数据 scripts/pcas-code.json：
  https://raw.githubusercontent.com/modood/Administrative-divisions-of-China/master/dist/pcas-code.json
省 / 市 / 区县分别是 2 / 4 / 6 位码，统一右补 0 到 6 位。

两个数据坑：
  1. 东莞 / 中山 / 儋州等「不设区的地级市」在区县级有一条与自身同码的占位，
     parent_code 指向自己 —— 会让区划树出现自环，必须跳过；
  2. 同一个 code 可能在多个层级重复出现，保留层级更靠近根的那条。

用法：python scripts/build-region-csv.py
输出：backend/src/main/resources/db/demo/region-full.csv（UTF-8 BOM，Excel 可直接打开）
"""
import io
import json
import os
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SOURCE = os.path.join(ROOT, 'scripts', 'pcas-code.json')
TARGET = os.path.join(ROOT, 'backend', 'src', 'main', 'resources', 'db', 'demo', 'region-full.csv')


def old_meta():
    """沿用演示子集里已有的拼音 / 简称 / 排序，避免导入后搜索体验倒退"""
    out = subprocess.run(
        ['mysql', '-uroot', '--default-character-set=utf8mb4', 'asset_platform',
         '-N', '-B', '-e', "SELECT code,IFNULL(pinyin,''),IFNULL(short_name,''),sort_no FROM sys_region"],
        capture_output=True, text=True, encoding='utf-8')
    meta = {}
    for line in (out.stdout or '').splitlines():
        parts = line.split('\t')
        if len(parts) >= 4:
            meta[parts[0]] = (parts[1], parts[2], parts[3])
    return meta


def main():
    data = json.load(io.open(SOURCE, encoding='utf-8'))
    meta = old_meta()
    rows = []
    seen = {}

    def add(code, parent, level, name, sort_no, line_no):
        code = code.strip().ljust(6, '0')
        if parent and parent == code:
            print('跳过自引用占位：第 %d 行 %s %s' % (line_no, code, name))
            return
        if code in seen:
            # 层级数字越小越靠近根，保留它
            if seen[code] <= level:
                print('跳过重复码：第 %d 行 %s %s' % (line_no, code, name))
                return
            rows[:] = [r for r in rows if r[0] != code]
        seen[code] = level
        pinyin, short, old_sort = meta.get(code, ('', '', ''))
        rows.append([code, parent or '', str(level), name, short, pinyin,
                     str(old_sort or sort_no), '1', ''])

    for i, p in enumerate(data):
        pc = p['code'].ljust(6, '0')
        add(pc, None, 1, p['name'], (i + 1) * 10, i + 1)
        for j, c in enumerate(p.get('children', [])):
            cc = c['code'].ljust(6, '0')
            add(cc, pc, 2, c['name'], (j + 1) * 10, i + 1)
            for k, d in enumerate(c.get('children', [])):
                add(d['code'], cc, 3, d['name'], (k + 1) * 10, i + 1)

    header = 'code,parent_code,level,name,short_name,pinyin,sort_no,enabled,merged_to'
    lines = [header] + [','.join(
        '"%s"' % v.replace('"', '""') if ',' in v or '"' in v else v for v in r)
        for r in rows]
    os.makedirs(os.path.dirname(TARGET), exist_ok=True)
    with io.open(TARGET, 'w', encoding='utf-8-sig', newline='') as f:
        f.write('\n'.join(lines) + '\n')
    print('生成 %s：%d 行（省 %d / 市 %d / 区县 %d）' % (
        TARGET, len(rows),
        sum(1 for r in rows if r[2] == '1'),
        sum(1 for r in rows if r[2] == '2'),
        sum(1 for r in rows if r[2] == '3')))


if __name__ == '__main__':
    main()
