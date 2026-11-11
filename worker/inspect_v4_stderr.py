import json
import re
import sys

content = open('worker/exp_logs_v4/splislices-experiments.log', 'r', encoding='utf-8').read().strip()
cleaned = re.sub(r',\s*\]', ']', content if content.startswith('[') else '[' + content + ']')
data = json.loads(cleaned)

for entry in data:
    if 365.0 <= entry.get('time', 0) <= 375.0:
        d = entry.get('data', '').encode('ascii', errors='replace').decode('ascii')
        print(f"[{entry.get('stream_name')}] [{entry.get('time'):.2f}] {d}", end='')
