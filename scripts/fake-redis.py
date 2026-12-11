#!/usr/bin/env python3
"""
极简假 Redis（仅用于本机验证 `RedisCacheStore` 的 RESP 协议，不是项目依赖）。

为什么需要它：本机没有 Redis、也没有外网装不了，但"多实例共享缓存"这件事必须验证——
光写代码不看线上报文，等于没测。这个脚本实现到够用为止：
PING / GET / SET(key,val,[PX ms],[NX]) / DEL / INCR / PEXPIRE / AUTH / SELECT。

用法：
    python scripts/fake-redis.py 6390
然后用 CACHE_MODE=redis REDIS_PORT=6390 起后端即可；命令会打到 stdout 便于对照。
"""
import socket
import sys
import threading
import time

store = {}      # key -> [value, expire_at_ms or 0]
lock = threading.Lock()


def now_ms():
    return int(time.time() * 1000)


def purge(key):
    item = store.get(key)
    if item and item[1] and item[1] < now_ms():
        del store[key]
        return None
    return item


def handle(conn):
    reader = conn.makefile('rb')

    def read_command():
        line = reader.readline()
        if not line:
            return None
        if not line.startswith(b'*'):
            return None
        count = int(line[1:-2])
        args = []
        for _ in range(count):
            header = reader.readline()
            if not header.startswith(b'$'):
                return None
            length = int(header[1:-2])
            data = reader.read(length)
            reader.read(2)  # CRLF
            args.append(data.decode('utf-8'))
        return args

    try:
        while True:
            args = read_command()
            if not args:
                break
            cmd = args[0].upper()
            with lock:
                if cmd == 'PING':
                    reply = b'+PONG\r\n'
                elif cmd in ('AUTH', 'SELECT'):
                    reply = b'+OK\r\n'
                elif cmd == 'GET':
                    item = purge(args[1])
                    if item is None:
                        reply = b'$-1\r\n'
                    else:
                        payload = item[0].encode('utf-8')
                        reply = b'$%d\r\n%s\r\n' % (len(payload), payload)
                elif cmd == 'SET':
                    key, value = args[1], args[2]
                    ttl = 0
                    nx = False
                    rest = [a.upper() for a in args[3:]]
                    i = 0
                    while i < len(rest):
                        if rest[i] == 'PX':
                            ttl = int(args[3 + i + 1])
                            i += 2
                        elif rest[i] == 'NX':
                            nx = True
                            i += 1
                        else:
                            i += 1
                    if nx and purge(key) is not None:
                        reply = b'$-1\r\n'
                    else:
                        store[key] = [value, now_ms() + ttl if ttl else 0]
                        reply = b'+OK\r\n'
                elif cmd == 'DEL':
                    existed = 1 if purge(args[1]) is not None else 0
                    store.pop(args[1], None)
                    reply = b':%d\r\n' % existed
                elif cmd == 'INCR':
                    item = purge(args[1])
                    value = int(item[0]) + 1 if item else 1
                    expire = item[1] if item else 0
                    store[args[1]] = [str(value), expire]
                    reply = b':%d\r\n' % value
                elif cmd == 'PEXPIRE':
                    item = purge(args[1])
                    if item is None:
                        reply = b':0\r\n'
                    else:
                        item[1] = now_ms() + int(args[2])
                        reply = b':1\r\n'
                else:
                    reply = b'-ERR unknown command %s\r\n' % cmd.encode()
            print(' '.join(args), flush=True)
            conn.sendall(reply)
    except Exception as e:  # 连接异常就算了，验证脚本不需要健壮性
        print('conn error:', e, flush=True)
    finally:
        try:
            conn.close()
        except OSError:
            pass


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 6390
    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(('127.0.0.1', port))
    server.listen(64)
    print('fake-redis listening on %d' % port, flush=True)
    while True:
        conn, _ = server.accept()
        threading.Thread(target=handle, args=(conn,), daemon=True).start()


if __name__ == '__main__':
    main()
