import requests
import json

r = requests.post(
    'http://localhost:8080/api/v2/memory/search',
    json={
        'user_id': 'pronoun_v2',
        'query': '张三是谁',
        'limit': 3,
        'enable_smart_search': True
    }
)

data = r.json()
print("Response keys:", list(data.keys()))
print("\nFull response:")
print(json.dumps(data, indent=2, ensure_ascii=False))
