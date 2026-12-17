#!/usr/bin/env python3
import asyncio
import json
import time
import websockets

with open('/tmp/ios_test_tokens.json') as f:
    tokens = json.load(f)

u1 = tokens['u1']
token1 = tokens['token1']
u2 = tokens['u2']
token2 = tokens['token2']

async def simulate_ios_ws(url_name, ws_url):
    print(f"\n==================================================================")
    print(f"🚀 [iOS Terminal Simulation] Connecting to {url_name}: {ws_url}")
    print(f"==================================================================")

    async with websockets.connect(ws_url) as ws_a, websockets.connect(ws_url) as ws_b:
        # -------------------------------------------------------------
        # Step 1: User A AUTH (1001)
        # -------------------------------------------------------------
        auth_a_tx = {
            "cmd": 1001,
            "seq": "ios_seq_auth_101",
            "code": 0,
            "msg": "",
            "data": {
                "userId": u1,
                "token": token1,
                "deviceToken": "device_token_sample_a_64bytes_hex_string_1234567890abcdef"
            }
        }
        print(f"[Client A -> Server] TX AUTH 1001:\n{json.dumps(auth_a_tx, ensure_ascii=False, indent=2)}")
        await ws_a.send(json.dumps(auth_a_tx))
        auth_a_rx = json.loads(await ws_a.recv())
        print(f"[Server -> Client A] RX AUTH_ACK 1002:\n{json.dumps(auth_a_rx, ensure_ascii=False, indent=2)}")
        assert auth_a_rx["cmd"] == 1002
        assert auth_a_rx["code"] == 0
        assert auth_a_rx["seq"] == "ios_seq_auth_101"

        # -------------------------------------------------------------
        # Step 2: User B AUTH (1001)
        # -------------------------------------------------------------
        auth_b_tx = {
            "cmd": 1001,
            "seq": "ios_seq_auth_102",
            "code": 0,
            "msg": "",
            "data": {
                "userId": u2,
                "token": token2
            }
        }
        print(f"\n[Client B -> Server] TX AUTH 1001:\n{json.dumps(auth_b_tx, ensure_ascii=False, indent=2)}")
        await ws_b.send(json.dumps(auth_b_tx))
        auth_b_rx = json.loads(await ws_b.recv())
        print(f"[Server -> Client B] RX AUTH_ACK 1002:\n{json.dumps(auth_b_rx, ensure_ascii=False, indent=2)}")
        assert auth_b_rx["cmd"] == 1002
        assert auth_b_rx["code"] == 0

        # -------------------------------------------------------------
        # Step 3: HEARTBEAT (1003)
        # -------------------------------------------------------------
        hb_tx = {
            "cmd": 1003,
            "seq": "ios_seq_hb_201",
            "code": 0,
            "msg": "",
            "data": {}
        }
        print(f"\n[Client A -> Server] TX HEARTBEAT 1003:\n{json.dumps(hb_tx, ensure_ascii=False, indent=2)}")
        await ws_a.send(json.dumps(hb_tx))
        hb_rx = json.loads(await ws_a.recv())
        print(f"[Server -> Client A] RX HEARTBEAT_ACK 1004:\n{json.dumps(hb_rx, ensure_ascii=False, indent=2)}")
        assert hb_rx["cmd"] == 1004
        assert hb_rx["seq"] == "ios_seq_hb_201"

        # -------------------------------------------------------------
        # Step 4: User A sends MSG_SEND 2001 (TLIMManager.sendPacketForMessage)
        # -------------------------------------------------------------
        now_ms = int(time.time() * 1000)
        c_msg_id = f"ios_msg_{now_ms}"
        msg_send_tx = {
            "cmd": 2001,
            "seq": "ios_seq_send_301",
            "code": 0,
            "msg": "",
            "data": {
                "clientMsgId": c_msg_id,
                "receiverId": u2,
                "senderId": u1,
                "msgType": 1,
                "content": f"你好，这是来自 iOS 客户端的即时文本消息 ({url_name})",
                "timestamp": now_ms,
                "mediaUrl": "",
                "mediaDuration": 0,
                "mediaWidth": 0,
                "mediaHeight": 0,
                "planId": "",
                "planTitle": "",
                "planType": "",
                "planStatusDesc": ""
            }
        }
        print(f"\n[Client A -> Server] TX MSG_SEND 2001:\n{json.dumps(msg_send_tx, ensure_ascii=False, indent=2)}")
        await ws_a.send(json.dumps(msg_send_tx))

        # A receives 2002 MSG_SEND_ACK
        send_ack_rx = json.loads(await ws_a.recv())
        print(f"\n[Server -> Client A] RX MSG_SEND_ACK 2002:\n{json.dumps(send_ack_rx, ensure_ascii=False, indent=2)}")
        assert send_ack_rx["cmd"] == 2002
        assert send_ack_rx["code"] == 0
        assert send_ack_rx["seq"] == "ios_seq_send_301"
        assert send_ack_rx["data"]["clientMsgId"] == c_msg_id

        # B receives 2003 MSG_PUSH
        push_rx = json.loads(await ws_b.recv())
        print(f"\n[Server -> Client B] RX MSG_PUSH 2003:\n{json.dumps(push_rx, ensure_ascii=False, indent=2)}")
        assert push_rx["cmd"] == 2003
        assert push_rx["code"] == 0
        assert push_rx["data"]["clientMsgId"] == c_msg_id
        assert push_rx["data"]["senderId"] == u1
        assert push_rx["data"]["receiverId"] == u2
        assert push_rx["data"]["content"] == msg_send_tx["data"]["content"]

        # -------------------------------------------------------------
        # Step 5: User B sends MSG_PUSH_ACK (2004)
        # -------------------------------------------------------------
        push_ack_tx = {
            "cmd": 2004,
            "seq": "ios_seq_ack_401",
            "code": 0,
            "msg": "",
            "data": {
                "msgId": push_rx["data"]["msgId"]
            }
        }
        print(f"\n[Client B -> Server] TX MSG_PUSH_ACK 2004:\n{json.dumps(push_ack_tx, ensure_ascii=False, indent=2)}")
        await ws_b.send(json.dumps(push_ack_tx))

        print(f"\n✅ SUCCESS: {url_name} Full iOS Protocol Test Passed!")

async def main():
    # 优先测试与 HTTP 同端口 (8091) 的 /server/im-ws (iOS 客户端标准拼接方式)
    await simulate_ios_ws("Spring WS (8091 同端口模式，iOS标准无感连接)", "ws://127.0.0.1:8091/server/im-ws")
    # 对照测试 Netty 8092 独立端口
    await simulate_ios_ws("Netty WS (8092 独立长连接端口模式)", "ws://127.0.0.1:8092/server/im-ws")

if __name__ == "__main__":
    asyncio.run(main())
