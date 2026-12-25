#!/usr/bin/env python3
"""Opens a password-protected NOIR backup on a computer, without NOIR.

    pip install "cryptography>=44"
    python3 open_backup.py NOIR_export.agora plain.agora

The result is an ordinary ZIP file. It is not encrypted, so delete it when you are done."""
import getpass
import hashlib
import hmac
import os
import struct
import sys
import unicodedata

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.argon2 import Argon2id

BLOCK = 64 * 1024 + 16


def open_backup(source, target, password):
    size = os.fstat(source.fileno()).st_size
    start, check = source.read(32), source.read(32)
    magic, kdf, passes, lanes, zero, memory, salt = struct.unpack(">8s4BI16s", start)
    if magic != b"NOIRENC1":
        raise SystemExit("This is not a password-protected NOIR backup. An ordinary one is a ZIP file.")
    if (kdf, lanes, zero) != (1, 1, 0) or not 1 <= passes <= 10 or not 8 <= memory <= 128 * 1024:
        raise SystemExit("This backup was made by a newer version of NOIR.")
    text = unicodedata.normalize("NFKC", password).encode()
    keys = Argon2id(salt=salt, length=64, iterations=passes, lanes=1, memory_cost=memory).derive(text)
    if not hmac.compare_digest(hmac.new(keys[32:], start, hashlib.sha256).digest(), check):
        raise SystemExit("Wrong password.")
    cipher, blocks = AESGCM(keys[:32]), (size - 64 + BLOCK - 1) // BLOCK
    for number in range(blocks):
        nonce = bytes(3) + struct.pack(">QB", number, number == blocks - 1)
        target.write(cipher.decrypt(nonce, source.read(BLOCK), None))
    if not blocks:
        raise InvalidTag


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    with open(sys.argv[1], "rb") as src, open(sys.argv[2], "xb") as dst:
        try:
            open_backup(src, dst, getpass.getpass("Password of the backup: "))
        except InvalidTag:
            raise SystemExit("The backup is damaged or incomplete. What could be read is in " + sys.argv[2]) from None
