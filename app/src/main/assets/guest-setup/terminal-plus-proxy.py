#!/usr/bin/python3
# Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0
"""AVF-owned vsock connection -> guest localhost TCP/UDP; no host AF_VSOCK permission."""
import os
import socket
import struct
import threading

TCP_VSOCK_PORT = 7682
UDP_VSOCK_PORT = 7685

HEADER_TIMEOUT = 10
CONNECT_TIMEOUT = 10
# Idle connections are what let a LAN client with slow sockets exhaust every slot, so both
# directions get a finite timeout. Override with an environment variable when tuning.
IDLE_TIMEOUT = float(os.environ.get('PLUS_PROXY_IDLE_TIMEOUT', '120'))
MAX_CONNECTIONS = int(os.environ.get('PLUS_PROXY_MAX_CONNECTIONS', '128'))
UDP_MAX_CONNECTIONS = int(os.environ.get('PLUS_PROXY_UDP_MAX_CONNECTIONS', '64'))

slots = threading.BoundedSemaphore(max(1, MAX_CONNECTIONS))
udp_slots = threading.BoundedSemaphore(max(1, UDP_MAX_CONNECTIONS))


def recv_exact(source, size):
    """Read exactly size bytes; returns None when the peer closes first."""
    if size == 0:
        return b''
    data = bytearray()
    while len(data) < size:
        chunk = source.recv(size - len(data))
        if not chunk:
            return None
        data.extend(chunk)
    return bytes(data)


def pump(source, destination):
    try:
        while data := source.recv(65536):
            destination.sendall(data)
    except OSError:
        pass
    finally:
        try:
            destination.shutdown(socket.SHUT_WR)
        except OSError:
            pass


def handle(client):
    try:
        with client:
            client.settimeout(HEADER_TIMEOUT)
            header = recv_exact(client, 2)
            if header is None:
                return
            port, = struct.unpack('!H', header)
            # Explicit mappings may target privileged guest ports (22/80/443/...); only 0 is invalid.
            if port < 1:
                return
            with socket.create_connection(('127.0.0.1', port), CONNECT_TIMEOUT) as target:
                client.settimeout(IDLE_TIMEOUT)
                target.settimeout(IDLE_TIMEOUT)
                thread = threading.Thread(target=pump, args=(client, target), daemon=True)
                thread.start()
                pump(target, client)
                # Bounded wait so one idle direction cannot hold a slot until its own timeout.
                thread.join(timeout=1)
    except OSError:
        pass
    finally:
        slots.release()


def handle_udp(client):
    """Framed UDP relay: 2-byte guest port, then 2-byte length + datagram in both directions."""
    target = None
    try:
        with client:
            client.settimeout(HEADER_TIMEOUT)
            header = recv_exact(client, 2)
            if header is None:
                return
            port, = struct.unpack('!H', header)
            if port < 1:
                return
            target = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            target.connect(('127.0.0.1', port))
            client.settimeout(IDLE_TIMEOUT)
            target.settimeout(IDLE_TIMEOUT)

            def upstream():
                try:
                    while True:
                        frame = recv_exact(client, 2)
                        if frame is None:
                            break
                        length, = struct.unpack('!H', frame)
                        data = recv_exact(client, length)
                        if data is None:
                            break
                        target.send(data)
                except OSError:
                    pass
                finally:
                    # Break the reply loop; closing the UDP socket is what unblocks its recv.
                    try:
                        target.close()
                    except OSError:
                        pass

            thread = threading.Thread(target=upstream, daemon=True)
            thread.start()
            try:
                while True:
                    data, _peer = target.recvfrom(65535)
                    client.sendall(struct.pack('!H', len(data)) + data)
            except OSError:
                pass
            finally:
                try:
                    target.close()
                except OSError:
                    pass
            thread.join(timeout=1)
    except OSError:
        pass
    finally:
        if target is not None:
            try:
                target.close()
            except OSError:
                pass
        udp_slots.release()


def _serve(port, accept_handler, semaphore, backlog):
    with socket.socket(socket.AF_VSOCK, socket.SOCK_STREAM) as server:
        server.bind((socket.VMADDR_CID_ANY, port))
        server.listen(backlog)
        while True:
            client, peer = server.accept()
            # Only the Android host (CID 2), never other guests.
            if peer[0] != 2 or not semaphore.acquire(blocking=False):
                client.close()
                continue
            threading.Thread(target=accept_handler, args=(client,), daemon=True).start()


def serve_udp():
    _serve(UDP_VSOCK_PORT, handle_udp, udp_slots, 16)


def main():
    threading.Thread(target=serve_udp, daemon=True).start()
    _serve(TCP_VSOCK_PORT, handle, slots, 32)


if __name__ == '__main__':
    main()