import json
import urllib.request

env = {}
with open('.env', encoding='utf-8') as f:
    for line in f:
        line = line.strip()
        if '=' in line and not line.startswith('#'):
            k, v = line.split('=', 1)
            env[k.strip()] = v.strip().strip('"\'')

url = env['SUPABASE_URL']
key = env['SUPABASE_ANON_KEY']
req = urllib.request.Request(
    f"{url}/rest/v1/worker_status?id=eq.1",
    headers={'apikey': key, 'Authorization': f'Bearer {key}'}
)
with urllib.request.urlopen(req) as resp:
    data = json.loads(resp.read().decode())
    print("Worker Status:", data)
