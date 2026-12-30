# Naqil protocol, version 1

Both apps speak this. Change it in both at once, bump the version, and run `scripts/interop.sh`.

**Discovery.** Bonjour/mDNS, type `_naqil._tcp`. Instance name: `<device name>~<8 hex id>~<i|a>` (at most 63 bytes, the device name is cut to fit). No TXT record. Default TCP port 47821, any free port if it is taken.

**Handshake** (fixed-size, plain). `S` sends the files, `R` receives them. Keys are ephemeral P-256, public keys in X9.63 form (65 bytes).

1. S → R: `NAQL` + version `01` + SHA-256(pubS)
2. R → S: `NAQL` + version `01` + pubR
3. S → R: pubS. R checks it against step 1.

`Z` = ECDH x-coordinate, `salt` = SHA-256(pubS ‖ pubR), HKDF-SHA256:
`naqil s2r` (32 bytes), `naqil r2s` (32 bytes), `naqil code` (4 bytes, big endian, mod 1,000,000 = the six-digit code shown on both screens).
The commitment in step 1 stops a middleman from searching for keys that give the same code.

**Frames** (after the handshake). Length (4 bytes, big endian) of what follows, then AES-256-GCM ciphertext + 16-byte tag. Nonce: 4 zero bytes + 8-byte counter from 0, one per direction. At most 1 MiB. The first plaintext byte is the kind: `1` JSON, `2` file bytes.

**Messages**

| Direction | JSON | Meaning |
|---|---|---|
| S → R | `{"t":"offer","device":"…","platform":"ios","files":[{"name":"…","size":1}]}` | up to 2000 files |
| R → S | `{"t":"accept"}` / `{"t":"reject"}` / `{"t":"busy"}` | |
| S → R | kind `2` frames | files in order, a frame never spans two files, empty files have none |
| S → R | `{"t":"end"}` | everything was sent |
| R → S | `{"t":"done"}` | everything was saved |
| both | `{"t":"cancel"}` | |

File names are untrusted: the receiver drops any path and leading dots.
