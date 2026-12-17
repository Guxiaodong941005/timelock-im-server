#!/usr/bin/env python3
import asyncio
import json
import requests
import sys

with open('/tmp/test_tokens.json') as f:
    tokens = json.load(f)

u1 = tokens['u1']
token1 = tokens['token1']
u2 = tokens['u2']
token2 = tokens['token2']

import websockets

async def test_websocket_channel(port_name, ws_url):
    print(f"\n==========================================")
    print(f"Testing {port_name} on {ws_url}")
    print(f"==========================================")

    async with websockets.connect(ws_url) as ws1, websockets.connect(ws_url) as ws2:
        # 1. AUTH User 1
        auth_pkt1 = {
            "cmd": 1001,
            "seq": "auth-seq-1",
            "code": 0,
            "msg": "",
            "data": {"userId": u1, "token": token1}
        }
        await ws1.send(json.dumps(auth_pkt1))
        res1 = json.loads(await ws1.recv())
        print(f"[{port_name}] User 1 AUTH Response:", res1)
        assert res1['cmd'] == 1002, f"Expected 1002 AUTH_ACK, got {res1['cmd']}"
        assert res1['code'] == 0, f"AUTH failed: {res1}"
        assert res1['seq'] == "auth-seq-1", "seq must match client seq string"

        # 2. AUTH User 2
        auth_pkt2 = {
            "cmd": 1001,
            "seq": "auth-seq-2",
            "code": 0,
            "msg": "",
            "data": {"userId": u2, "token": token2}
        }
        await ws2.send(json.dumps(auth_pkt2))
        res2 = json.loads(await ws2.recv())
        print(f"[{port_name}] User 2 AUTH Response:", res2)
        assert res2['cmd'] == 1002
        assert res2['code'] == 0

        # 3. HEARTBEAT User 1
        hb_pkt = {
            "cmd": 1003,
            "seq": "hb-seq-1",
            "code": 0,
            "msg": "",
            "data": {}
        }
        await ws1.send(json.dumps(hb_pkt))
        hb_res = json.loads(await ws1.recv())
        print(f"[{port_name}] User 1 HEARTBEAT Response:", hb_res)
        assert hb_res['cmd'] == 1004
        assert hb_res['seq'] == "hb-seq-1"

        # 4. User 1 sends MSG_SEND 2001 to User 2
        import time
        client_msg_id = f"client-msg-{port_name}-{int(time.time()*1000)}"
        send_msg_pkt = {
            "cmd": 2001,
            "seq": "msg-send-seq-100",
            "code": 0,
            "msg": "",
            "data": {
                "clientMsgId": client_msg_id,
                "receiverId": u2,
                "msgType": 1,
                "content": f"Hello from {port_name} test!",
                "timestamp": int(time.time()*1000)
            }
        }
        await ws1.send(json.dumps(send_msg_pkt))

        # User 1 should receive 2002 MSG_SEND_ACK
        send_ack = json.loads(await ws1.recv())
        print(f"[{port_name}] User 1 MSG_SEND_ACK:", send_ack)
        assert send_ack['cmd'] == 2002
        assert send_ack['code'] == 0
        assert send_ack['seq'] == "msg-send-seq-100"
        assert send_ack['data']['clientMsgId'] == client_msg_id
        assert 'serverSeq' in send_ack['data']

        # User 2 should receive 2003 MSG_PUSH
        push_msg = json.loads(await ws2.recv())
        print(f"[{port_name}] User 2 received MSG_PUSH:", push_msg)
        assert push_msg['cmd'] == 2003
        assert push_msg['data']['content'] == f"Hello from {port_name} test!"
        assert push_msg['data']['senderId'] == u1
        assert push_msg['data']['receiverId'] == u2

        print(f">>> {port_name} WebSocket IM full flow PASS! <<<")


def test_rest_api():
    print(f"\n==========================================")
    print("Testing IM REST APIs on http://127.0.0.1:8091")
    print(f"==========================================")

    # 1. User 2 get conversation list
    headers = {
        "token": token2,
        "sysVersion": "6.0.0"
    }

    resp = requests.get("http://127.0.0.1:8091/server/im-manage/conversations", headers=headers)
    print("REST Conversations HTTP status:", resp.status_code)
    conv_data = resp.json()
    print("REST Conversations Data:", json.dumps(conv_data, ensure_ascii=False, indent=2))
    assert conv_data['code'] == 10000, f"Expected 10000, got {conv_data}"
    assert len(conv_data['data']) > 0
    assert 'peerUserId' in conv_data['data'][0]
    conv_id = conv_data['data'][0]['conversationId']

    # 2. User 2 get history
    history_payload = {
        "conversationId": conv_id,
        "limit": 10
    }
    resp_hist = requests.post("http://127.0.0.1:8091/server/im-manage/history", headers=headers, json=history_payload)
    print("REST History HTTP status:", resp_hist.status_code)
    hist_data = resp_hist.json()
    print("REST History Data:", json.dumps(hist_data, ensure_ascii=False, indent=2))
    assert hist_data['code'] == 10000
    assert len(hist_data['data']) > 0

    # 3. User 2 mark read
    read_payload = {
        "conversationId": conv_id
    }
    resp_read = requests.post("http://127.0.0.1:8091/server/im-manage/read", headers=headers, json=read_payload)
    print("REST Read HTTP status:", resp_read.status_code)
    read_res = resp_read.json()
    print("REST Read Response:", read_res)
    assert read_res['code'] == 10000

    print(">>> IM REST APIs full flow PASS! <<<")


if __name__ == "__main__":
    asyncio.run(test_websocket_channel("Netty WS (8092)", "ws://127.0.0.1:8092/server/im-ws"))
    asyncio.run(test_websocket_channel("Spring WS (8091 Tomcat/HTTP Same Port)", "ws://127.0.0.1:8091/server/im-ws"))
    test_rest_api()
    print("\nALL IM TESTS SUCCEEDED PERFECTLY!")
EOF
