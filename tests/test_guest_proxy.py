import importlib.util
from pathlib import Path
import socket
import struct
import threading
import unittest

spec = importlib.util.spec_from_file_location('proxy', Path(__file__).resolve().parents[1] / 'guest/root_files/usr/local/bin/terminal-plus-proxy.py')
proxy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(proxy)

class GuestProxyTest(unittest.TestCase):
    def connect(self):
        client, server = socket.socketpair()
        client.settimeout(3)
        proxy.slots.acquire()
        worker = threading.Thread(target=proxy.handle, args=(server,), daemon=True)
        worker.start()
        return client, worker

    def test_fragmented_header_large_payload_and_half_close(self):
        with socket.socket() as target:
            target.bind(('127.0.0.1', 0)); target.listen(1)
            port = target.getsockname()[1]
            payload = b'VM terminal proxy test\n' * 10000
            def serve():
                with target.accept()[0] as connection:
                    data = bytearray()
                    while chunk := connection.recv(8192): data.extend(chunk)
                    connection.sendall(bytes(data)[::-1])
            server_thread = threading.Thread(target=serve, daemon=True); server_thread.start()
            client, worker = self.connect()
            with client:
                header = struct.pack('!H', port)
                client.sendall(header[:1]); client.sendall(header[1:])
                client.sendall(payload); client.shutdown(socket.SHUT_WR)
                received = bytearray()
                while chunk := client.recv(8192): received.extend(chunk)
                self.assertEqual(received, payload[::-1])
            worker.join(3); server_thread.join(3)
            self.assertFalse(worker.is_alive())

    def test_zero_port_rejected(self):
        client, worker = self.connect()
        with client:
            client.sendall(struct.pack('!H', 0))
            self.assertEqual(client.recv(1), b'')
        worker.join(3); self.assertFalse(worker.is_alive())

    def test_privileged_guest_port_is_forwarded(self):
        # Explicit mappings such as 2222 -> 22 must be able to reach privileged guest services.
        calls = []
        def fake_create_connection(address, timeout):
            calls.append(address)
            raise OSError('refused')
        from unittest import mock
        with mock.patch.object(proxy.socket, 'create_connection', side_effect=fake_create_connection):
            client, worker = self.connect()
            with client:
                client.sendall(struct.pack('!H', 22))
                self.assertEqual(client.recv(1), b'')
            worker.join(3)
            self.assertFalse(worker.is_alive())
        self.assertEqual(calls, [('127.0.0.1', 22)])

    def test_incomplete_header_disconnect(self):
        client, worker = self.connect()
        client.sendall(b'\x10'); client.close()
        worker.join(3); self.assertFalse(worker.is_alive())

    def test_idle_connection_times_out_and_releases_slot(self):
        with socket.socket() as target:
            target.bind(('127.0.0.1', 0)); target.listen(1)
            port = target.getsockname()[1]
            accepted = []
            server_thread = threading.Thread(target=lambda: accepted.append(target.accept()[0]), daemon=True)
            server_thread.start()
            old_timeout = proxy.IDLE_TIMEOUT
            proxy.IDLE_TIMEOUT = 0.3
            try:
                client, worker = self.connect()
                with client:
                    client.sendall(struct.pack('!H', port))
                    self.assertEqual(client.recv(1), b'')
                worker.join(4)
                self.assertFalse(worker.is_alive())
                # The slot taken by connect() was released when the idle connection was reaped.
                self.assertTrue(proxy.slots.acquire(blocking=False))
                proxy.slots.release()
            finally:
                proxy.IDLE_TIMEOUT = old_timeout
                for connection in accepted:
                    connection.close()

    def test_udp_relay_forwards_datagrams_both_ways(self):
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as target:
            target.bind(('127.0.0.1', 0)); target.settimeout(3)
            port = target.getsockname()[1]
            received = []
            def echo():
                for _ in range(2):
                    data, peer = target.recvfrom(65535)
                    received.append(data)
                    target.sendto(data[::-1], peer)
            echo_thread = threading.Thread(target=echo, daemon=True); echo_thread.start()
            client, server = socket.socketpair()
            client.settimeout(3)
            self.assertTrue(proxy.udp_slots.acquire(blocking=False))
            worker = threading.Thread(target=proxy.handle_udp, args=(server,), daemon=True)
            worker.start()
            with client:
                client.sendall(struct.pack('!H', port))
                for payload in (b'first datagram', b'x' * 40000):
                    client.sendall(struct.pack('!H', len(payload)) + payload)
                    header = proxy.recv_exact(client, 2)
                    length, = struct.unpack('!H', header)
                    reply = proxy.recv_exact(client, length)
                    self.assertEqual(reply, payload[::-1])
            worker.join(4)
            echo_thread.join(3)
            self.assertFalse(worker.is_alive())
            self.assertTrue(proxy.udp_slots.acquire(blocking=False))
            proxy.udp_slots.release()
            self.assertEqual(received[0], b'first datagram')

    def test_udp_rejects_zero_port(self):
        client, server = socket.socketpair()
        client.settimeout(3)
        self.assertTrue(proxy.udp_slots.acquire(blocking=False))
        worker = threading.Thread(target=proxy.handle_udp, args=(server,), daemon=True)
        worker.start()
        with client:
            client.sendall(struct.pack('!H', 0))
            self.assertEqual(client.recv(1), b'')
        worker.join(3); self.assertFalse(worker.is_alive())

if __name__ == '__main__': unittest.main()
