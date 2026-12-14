#!/usr/bin/env python3
"""Create a signed Protect blocklist manifest.

Usage:
  python3 tools/sign_blocklist_manifest.py \
    --version 2 \
    --blocklist-url https://example.com/protect/blocklist.txt \
    --blocklist-file ./data/blocklist.txt \
    --private-key-pem ./release-ed25519-private.pem \
    --out manifest.json

Manifest is signed over: "{version}\n{sha256}\n{url}" (UTF-8) using Ed25519.
The app verifies with the pinned X.509 SubjectPublicKeyInfo public key.
"""
import argparse, base64, hashlib, json
from pathlib import Path
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from cryptography.hazmat.primitives import serialization

ap = argparse.ArgumentParser()
ap.add_argument('--version', type=int, required=True)
ap.add_argument('--blocklist-url', required=True)
ap.add_argument('--blocklist-file', required=True)
ap.add_argument('--private-key-pem', required=True)
ap.add_argument('--out', required=True)
args = ap.parse_args()

block = Path(args.blocklist_file).read_bytes()
sha = hashlib.sha256(block).hexdigest()
msg = f"{args.version}\n{sha}\n{args.blocklist_url}".encode()
key = serialization.load_pem_private_key(Path(args.private_key_pem).read_bytes(), password=None)
if not isinstance(key, Ed25519PrivateKey):
    raise SystemExit('private key must be Ed25519')
sig = base64.b64encode(key.sign(msg)).decode()
manifest = {"version": args.version, "sha256": sha, "url": args.blocklist_url, "signature": sig}
Path(args.out).write_text(json.dumps(manifest, indent=2) + '\n')
print('wrote', args.out)
print('sha256', sha)
