# -*- coding: utf-8 -*-
"""校验无念鬼相关的语言 key 与 JSON 资源是否齐全。"""
import json
import os
import re

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..'))
LANG = os.path.join(ROOT, 'src', 'main', 'resources', 'assets', 'existence_or_nothingness', 'lang')
SRC = os.path.join(ROOT, 'src', 'main', 'java')

keys = {}
for name in ('zh_cn.json', 'en_us.json'):
    with open(os.path.join(LANG, name), encoding='utf-8') as f:
        keys[name] = json.load(f)
    print(name, 'parsed,', len(keys[name]), 'keys')

needed = set()
for base, _, files in os.walk(SRC):
    for fn in files:
        if not fn.endswith('.java'):
            continue
        with open(os.path.join(base, fn), encoding='utf-8') as f:
            text = f.read()
        for m in re.finditer(r'"((?:item|entity|effect|ghost|msg)\.existence_or_nothingness\.[A-Za-z0-9_.]+)"', text):
            needed.add(m.group(1))
        # 拼接式 key："msg." + MOD_ID + ".wunian.xxx"
        for m in re.finditer(r'"(?:msg|item|entity|effect|ghost)\."\s*\+\s*ExistenceOrNothingness\.MOD_ID\s*\+\s*"\.([A-Za-z0-9_.]+)"', text):
            needed.add('msg.existence_or_nothingness.' + m.group(1))

missing = sorted(k for k in needed if k not in keys['zh_cn.json'])
print('referenced keys:', len(needed))
if missing:
    print('MISSING:')
    for k in missing:
        print('  ', k)
else:
    print('all referenced keys present')

for name in ('zh_cn.json', 'en_us.json'):
    extra = [k for k in keys[name] if 'wunian' in k]
    print(name, 'wunian keys:', len(extra))
    for k in sorted(extra):
        if k not in keys['zh_cn.json'] or k not in keys['en_us.json']:
            print('  asymmetric:', k)

# 数据文件 JSON 语法
for path in ('models/item/wunian_ghost.json', 'textures/item/wunian_ghost.png'):
    pass
for path in ('data/existence_or_nothingness/advancements/wunian_ghost.json',
             'assets/existence_or_nothingness/models/item/wunian_ghost.json'):
    full = os.path.join(ROOT, 'src', 'main', 'resources', path)
    with open(full, encoding='utf-8') as f:
        json.load(f)
    print('ok json:', path)

recipe = os.path.join(ROOT, 'src', 'main', 'resources',
                      'data', 'existence_or_nothingness', 'recipes', 'wunian_ghost.json')
print('recipe removed:', not os.path.exists(recipe))
