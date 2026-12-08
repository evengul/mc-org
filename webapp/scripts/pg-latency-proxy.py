"""A TCP proxy in front of PostgreSQL that adds latency and counts round trips (MCO-635).

    python3 -I webapp/scripts/pg-latency-proxy.py LISTEN_PORT TARGET_PORT DELAY_MS COUNT_FILE [WAKE_MS]

Every chunk the server sends is held for DELAY_MS before it reaches the client, so each
request/response exchange costs one extra DELAY_MS, which is the round trip being simulated. Order
is kept. The proxy also counts the server's ReadyForQuery ('Z') messages: one per Sync, so one per
round trip the client makes. The running total is rewritten to COUNT_FILE on every change, so a
driver can read it before and after one HTTP request.

WAKE_MS (optional, MCO-820) simulates Neon's scale-to-zero. `kill -USR1 <pid>` "suspends" the
database: every open connection is dropped, and the next new connection waits WAKE_MS before it
reaches PostgreSQL, as the first connection after Neon's 300 s idle does (about 900 ms in
production). Connections that arrive during the wake wait for the same wake; after it, new
connections are immediate until the next USR1. Without WAKE_MS, USR1 does nothing.

Point the app at it with `sslmode=disable`: the parser reads the plain protocol from the first byte.
How it is used, and what the count includes that the app's own does not, is in
documentation/request-cost.md.
"""
import asyncio
import signal
import sys
import time

LISTEN, TARGET, DELAY_MS, COUNT_FILE = int(sys.argv[1]), int(sys.argv[2]), float(sys.argv[3]), sys.argv[4]
WAKE_MS = float(sys.argv[5]) if len(sys.argv) > 5 else 0.0
total = 0
# Bumped by every USR1. A wake clears only the suspension it slept for, so a second signal during a
# wake starts another one instead of being undone by the first.
generation = 0
awake_generation = 0
waking: "asyncio.Future | None" = None
open_writers: set = set()


def count(n: int) -> None:
    global total
    total += n
    with open(COUNT_FILE, "w") as f:
        f.write(str(total))


async def client_to_server(reader, writer):
    try:
        while data := await reader.read(65536):
            writer.write(data)
            await writer.drain()
    finally:
        writer.close()


async def server_to_client(reader, writer):
    queue: asyncio.Queue = asyncio.Queue()
    buf = b""

    async def send():
        while True:
            due, data = await queue.get()
            if data is None:
                writer.close()
                return
            wait = due - time.monotonic()
            if wait > 0:
                await asyncio.sleep(wait)
            writer.write(data)
            await writer.drain()

    sender = asyncio.create_task(send())
    try:
        while data := await reader.read(65536):
            buf += data
            ready = 0
            # Backend messages: one type byte, then a length that counts itself but not the type.
            while len(buf) >= 5:
                length = int.from_bytes(buf[1:5], "big")
                if len(buf) < 1 + length:
                    break
                if buf[0:1] == b"Z":
                    ready += 1
                buf = buf[1 + length:]
            if ready:
                count(ready)
            await queue.put((time.monotonic() + DELAY_MS / 1000.0, data))
    finally:
        await queue.put((0, None))
        await sender


def suspend() -> None:
    global generation
    generation += 1
    for writer in list(open_writers):
        writer.close()
    open_writers.clear()


async def wake() -> None:
    """Wait until the latest suspension has been slept off. Every waiter shares one wake."""
    global awake_generation, waking
    while awake_generation != generation:
        if waking is None:
            async def sleep_off(target: int) -> None:
                global awake_generation, waking
                await asyncio.sleep(WAKE_MS / 1000.0)
                awake_generation = max(awake_generation, target)
                waking = None
            waking = asyncio.ensure_future(sleep_off(generation))
        await asyncio.shield(waking)


async def handle(client_reader, client_writer):
    # Registered before the wait, so a USR1 that lands while this one is waking drops it too.
    open_writers.add(client_writer)
    await wake()
    if client_writer.is_closing():
        return
    server_reader, server_writer = await asyncio.open_connection("127.0.0.1", TARGET)
    open_writers.add(server_writer)
    await asyncio.gather(
        client_to_server(client_reader, server_writer),
        server_to_client(server_reader, client_writer),
        return_exceptions=True,
    )
    open_writers.difference_update((client_writer, server_writer))


async def main():
    count(0)
    if WAKE_MS > 0:
        asyncio.get_running_loop().add_signal_handler(signal.SIGUSR1, suspend)
    server = await asyncio.start_server(handle, "127.0.0.1", LISTEN)
    async with server:
        await server.serve_forever()


asyncio.run(main())
