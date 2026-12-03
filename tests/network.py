from ports import test_port
import json
import socket
import struct
import threading
import time
import uuid
import zlib

def varint(value):
    value &= 0xffffffff
    result = bytearray()
    while True:
        part = value & 127
        value >>= 7
        result.append(part | (128 if value else 0))
        if not value:
            return bytes(result)

def string(value):
    encoded = value.encode()
    return varint(len(encoded)) + encoded

def read_exact(connection, length):
    result = bytearray()
    while len(result) < length:
        value = connection.recv(length - len(result))
        if not value:
            raise EOFError('Connection closed')
        result.extend(value)
    return bytes(result)

def read_varint(connection):
    value = 0
    for index in range(5):
        byte = read_exact(connection, 1)[0]
        value |= (byte & 127) << (7 * index)
        if not byte & 128:
            return value
    raise ValueError('Invalid VarInt')

def decode_varint(data, offset=0):
    value = 0
    for index in range(5):
        byte = data[offset + index]
        value |= (byte & 127) << (7 * index)
        if not byte & 128:
            return value, offset + index + 1
    raise ValueError('Invalid VarInt')

def packet(connection, identifier, payload=b'', compression=False):
    body = varint(identifier) + payload
    if compression:
        body = b'\x00' + body
    connection.sendall(varint(len(body)) + body)

def receive(connection, compression=False):
    size = read_varint(connection)
    if size > 8388608:
        raise ValueError('Packet too large')
    body = read_exact(connection, size)
    if compression:
        raw_size, offset = decode_varint(body)
        body = zlib.decompress(body[offset:]) if raw_size else body[offset:]
    identifier, offset = decode_varint(body)
    return identifier, body[offset:]

def handshake(connection, port, state):
    packet(connection, 0, varint(47) + string('localhost') + struct.pack('>H', port) + varint(state))

def status(port):
    with socket.create_connection(('127.0.0.1', port), 2) as connection:
        connection.settimeout(3)
        handshake(connection, port, 1)
        packet(connection, 0)
        identifier, payload = receive(connection)
        if identifier != 0:
            raise ValueError('Unexpected status packet')
        length, offset = decode_varint(payload)
        return json.loads(payload[offset:offset + length])

class Backend:
    def __init__(self):
        self.socket = socket.socket()
        self.socket.bind(('127.0.0.1', test_port(26999)))
        self.socket.listen()
        self.socket.settimeout(0.5)
        self.closed = threading.Event()
        self.errors = []
        self.thread = threading.Thread(target=self.run, daemon=True)
        self.thread.start()
    def run(self):
        while not self.closed.is_set():
            try:
                client, _ = self.socket.accept()
                threading.Thread(target=self.handle, args=(client,), daemon=True).start()
            except socket.timeout:
                continue
            except OSError:
                return
    def handle(self, client):
        try:
            client.settimeout(0.5)
            receive(client)
            _, login = receive(client)
            length, offset = decode_varint(login)
            name = login[offset:offset + length].decode()
            packet(client, 2, string(str(uuid.uuid3(uuid.NAMESPACE_DNS, name))) + string(name))
            packet(client, 1, struct.pack('>iBbBB', 1, 0, 0, 1, 100) + string('default') + b'\x00')
            packet(client, 5, struct.pack('>q', 0))
            packet(client, 8, struct.pack('>dddffB', 0, 64, 0, 0, 0, 0))
            last = 0
            while not self.closed.is_set():
                if time.time() - last > 1:
                    packet(client, 0, varint(1234))
                    last = time.time()
                try:
                    receive(client)
                except socket.timeout:
                    continue
        except (OSError, EOFError):
            pass
        except BaseException as error:
            self.errors.append(repr(error))
        finally:
            client.close()
    def close(self):
        self.closed.set()
        self.socket.close()
        self.thread.join(2)

class Bot:
    def __init__(self, port):
        self.socket = socket.create_connection(('127.0.0.1', port), 3)
        self.socket.settimeout(1)
        handshake(self.socket, port, 2)
        packet(self.socket, 0, string('ProxyCtlBot'))
        self.closed = threading.Event()
        self.joined = threading.Event()
        self.errors = []
        self.thread = threading.Thread(target=self.run, daemon=True)
        self.thread.start()
        if not self.joined.wait(10):
            self.close()
            raise RuntimeError('Bot failed to join: ' + str(self.errors))
    def run(self):
        compression = False
        play = False
        try:
            while not self.closed.is_set():
                try:
                    identifier, payload = receive(self.socket, compression)
                except socket.timeout:
                    continue
                if not play:
                    if identifier == 3:
                        compression = True
                    elif identifier == 2:
                        play = True
                    elif identifier == 0:
                        raise RuntimeError('Login disconnected: ' + repr(payload))
                elif identifier == 1:
                    self.joined.set()
                elif identifier == 0:
                    packet(self.socket, 0, payload, compression)
                elif identifier == 64:
                    raise RuntimeError('Play disconnected: ' + repr(payload))
        except BaseException as error:
            if not self.closed.is_set():
                self.errors.append(repr(error))
    def close(self):
        self.closed.set()
        self.socket.close()
        self.thread.join(2)

class StatusLoad:
    def __init__(self, port, workers=2):
        self.closed = threading.Event()
        self.successes = 0
        self.errors = []
        self.latencies = []
        self.threads = [threading.Thread(target=self.run, args=(port,), daemon=True) for _ in range(workers)]
        for thread in self.threads:
            thread.start()
    def run(self, port):
        while not self.closed.is_set():
            start = time.perf_counter()
            try:
                status(port)
                self.successes += 1
                self.latencies.append((time.perf_counter() - start) * 1000)
            except BaseException as error:
                if not self.closed.is_set():
                    self.errors.append(repr(error))
            self.closed.wait(0.04)
    def close(self):
        self.closed.set()
        for thread in self.threads:
            thread.join(4)
