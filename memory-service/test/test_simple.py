import requests
import json

try:
    r = requests.post(
        'http://localhost:8080/api/v2/memory/search',
        json={
            'user_id': 'pronoun_v2',
            'query': '张三是谁',
            'limit': 3,
            'enable_smart_search': True
        },
        timeout=30
    )
    
    data = r.json()
    print("✅ Success!")
    print("Response keys:", list(data.keys()))
    if 'intent' in data:
        print("Intent:", json.dumps(data['intent'], ensure_ascii=False))
    else:
        print("❌ No intent field!")
        print("Full response:", json.dumps(data, indent=2, ensure_ascii=False)[:300])
except Exception as e:
    print(f"❌ Error: {e}")
