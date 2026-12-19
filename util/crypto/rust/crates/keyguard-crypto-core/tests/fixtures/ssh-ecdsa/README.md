# ECDSA SSH key fixtures

Test-only ECDSA keys on NIST P-256, P-384 and P-521, written by OpenSSH,
OpenSSL and PuTTY. They were generated for Keyguard on 2026-12-18 and hold no
real key material. The passphrase of every encrypted file is `keyguard-test`.
Never reuse these keys or the passphrase.

`src/ssh_ecdsa.rs` and `src/ssh_import.rs` test against them.

## Files

`NNN` is `256`, `384` or `521`. All files of one curve hold the same key,
except the `-short`, `-signshort` and `ecparam-` ones.

| File | Written by | Form |
| --- | --- | --- |
| `id_ecdsa_pNNN`, `id_ecdsa_pNNN.pub` | `ssh-keygen` | openssh-key-v1, unencrypted; public key line |
| `id_ecdsa_pNNN.aes256-ctr.enc` | `ssh-keygen -p` | openssh-key-v1, bcrypt KDF + AES-256-CTR |
| `id_ecdsa_pNNN-cert.pub` | `ssh-keygen -s` | user certificate signed by `ca.pub` |
| `sec1-pNNN-none.pem` | `openssl ec` | SEC1 `EC PRIVATE KEY`, named curve |
| `sec1-pNNN-aes128-cbc.pem` | `openssl ec` | SEC1 with legacy `Proc-Type`/`DEK-Info` AES-128-CBC |
| `pkcs8-pNNN-none.pem` | `openssl pkcs8` | PKCS#8 `PRIVATE KEY`, named curve |
| `pkcs8-pNNN-pbes2-aes256-cbc.pem` | `openssl pkcs8` | PBES2: PBKDF2-HMAC-SHA256, 2048 iterations, AES-256-CBC |
| `sec1-pNNN-explicit-none.pem` | `ssh-keygen -m PEM` | SEC1 with explicit curve parameters |
| `pkcs8-pNNN-explicit-none.pem` | `ssh-keygen -m PKCS8` | PKCS#8 with explicit curve parameters |
| `sec1-p256-explicit-tampered-b.pem` | `tamper-b.py` below | `sec1-p256-explicit-none.pem` with the last bit of `b` flipped |
| `sec1-pNNN-hybrid.pem` | `openssl ec -conv_form hybrid` | SEC1, named curve, with an X9.62 hybrid public key |
| `pkcs8-pNNN-hybrid.pem` | `openssl pkcs8` | PKCS#8 of `sec1-pNNN-hybrid.pem`; its `ECPrivateKey` keeps the hybrid public key |
| `sec1-pNNN-explicit-hybrid.pem` | `openssl ec -param_enc explicit -conv_form hybrid` | SEC1 with explicit curve parameters; the base point and the public key are hybrid |
| `pkcs8-pNNN-explicit-hybrid.pem` | `openssl pkcs8` | PKCS#8 of `sec1-pNNN-explicit-hybrid.pem`; the base point and the public key stay hybrid |
| `spki-pNNN.der` | `openssl ec -pubout` | RFC 5480 SubjectPublicKeyInfo, named curve |
| `ppk-v2-pNNN-none.ppk` | `puttygen` | PPK v2, unencrypted |
| `ppk-v2-pNNN-aes256-cbc.ppk` | `puttygen` | PPK v2, AES-256-CBC |
| `ppk-v3-pNNN-none.ppk` | `puttygen` | PPK v3, unencrypted |
| `ppk-v3-pNNN-argon2id-aes256-cbc.ppk` | `puttygen` | PPK v3, Argon2id (8 MiB, 8 passes, 1 lane) + AES-256-CBC |
| `id_ecdsa_pNNN-short`, `id_ecdsa_pNNN-short.pub` | `ssh-keygen` | another key, whose scalar is shorter than the curve's width |
| `id_ecdsa_p521-short.aes256-ctr.enc` | `ssh-keygen -p` | `id_ecdsa_p521-short`, bcrypt KDF + AES-256-CTR |
| `id_ecdsa_pNNN-signshort`, `id_ecdsa_pNNN-signshort.pub` | `ssh-keygen` | another key, whose scalar is shorter than the curve's width and starts with a sign byte |
| `ecparam-p256-genkey.pem` | `openssl ecparam -genkey` | another key: an `EC PARAMETERS` block, then SEC1 `EC PRIVATE KEY` |
| `ecparam-p256-genkey.pub` | `ssh-keygen -y` | the public key line of `ecparam-p256-genkey.pem` |
| `ca.pub` | `ssh-keygen` | the Ed25519 CA; its private key was deleted |
| `fingerprints.txt` | `ssh-keygen -l -E sha256` | fingerprints of the three public keys |

The certificates have key ID `keyguard-ecdsa-pNNN-user`, principal
`test-user`, serial 0, no validity limit and the default `permit-*`
extensions. The CA fingerprint is
`SHA256:iquM2JH8Ea31rYkc7/2bpMjgV7iP+CAYC7X+9wGomUg`.

`pkcs8-pNNN-none.pem` is also the canonical form that Keyguard exports to CXF,
and `spki-pNNN.der` is the form of `SshPublicKeyDecode`.

## Scalar widths and curve parameters

- **Scalar widths.** OpenSSH writes the private scalar as a minimal mpint.
  The main keys have full-width scalars: 32, 49 (with a sign byte) and 66
  bytes. The `-short` keys have 31-, 47- and 65-byte scalars, about one key
  in 512, 512 and 4. The `-signshort` keys have 31-, 47- and 65-byte scalars
  that start with a `0x00` sign byte, about one key in 131072, 131072 and
  1024; the P-256 and P-384 ones have chosen scalars. Every shape must import
  and sign, and Keyguard stores the scalar as OpenSSH wrote it.
- **Explicit parameters.** The macOS `ssh-keygen` (LibreSSL) writes explicit
  curve parameters for `-m PEM` and `-m PKCS8`. Keyguard accepts them when
  they equal P-256, P-384 or P-521. OpenSSL re-encodes them with the
  named-curve OID for the other PEM files. The tampered file names no
  supported curve. `openssl ec -param_enc explicit -conv_form hybrid` writes
  the base point in the hybrid form too; OpenSSH loads those files.

## Tools

- OpenSSH_10.6p1, LibreSSL 3.3.6: `/usr/bin/ssh-keygen` on macOS.
- OpenSSL 4.1.0, 23 Oct 2026: Homebrew `/opt/homebrew/bin/openssl`.
- PuTTY `puttygen` Release 0.85: Homebrew `putty`.

## Regeneration

Run the script in an empty directory, with `MPLEN` pointing at the helper
below. New keys get new fingerprints, so the tests' expected fingerprints
change too.

```sh
#!/bin/sh
# Generates the ECDSA SSH fixtures into the current directory.
set -eu
OPENSSL=/opt/homebrew/bin/openssl
PASS=keyguard-test
printf '%s\n' "$PASS" > passphrase.tmp
: > empty.tmp

# Throwaway Ed25519 CA. Only its public key is kept.
ssh-keygen -q -t ed25519 -N '' -C keyguard-ecdsa-test-ca -f ca

for bits in 256 384 521; do
  case $bits in 256) size=32;; 384) size=48;; 521) size=66;; esac
  key=id_ecdsa_p$bits
  # Keep a key whose OpenSSH scalar mpint is full width (see README).
  while :; do
    rm -f $key $key.pub
    ssh-keygen -q -t ecdsa -b $bits -N '' -C keyguard-ecdsa-p$bits -f $key
    len=$(python3 -I "$MPLEN" $key)
    [ "$len" -ge $size ] && break
  done

  cp $key $key.aes256-ctr.enc
  ssh-keygen -q -p -P '' -N "$PASS" -Z aes256-ctr -f $key.aes256-ctr.enc

  # macOS ssh-keygen (LibreSSL) writes explicit curve parameters.
  cp $key sec1-p$bits-explicit-none.pem
  ssh-keygen -q -p -P '' -N '' -m PEM -f sec1-p$bits-explicit-none.pem
  cp $key pkcs8-p$bits-explicit-none.pem
  ssh-keygen -q -p -P '' -N '' -m PKCS8 -f pkcs8-p$bits-explicit-none.pem

  # OpenSSL re-encodes them with the named-curve OID.
  $OPENSSL ec -in sec1-p$bits-explicit-none.pem -param_enc named_curve \
    -out sec1-p$bits-none.pem
  $OPENSSL ec -in sec1-p$bits-none.pem -aes-128-cbc -passout pass:"$PASS" \
    -out sec1-p$bits-aes128-cbc.pem
  $OPENSSL pkcs8 -topk8 -nocrypt -in sec1-p$bits-none.pem -out pkcs8-p$bits-none.pem
  $OPENSSL pkcs8 -topk8 -v2 aes-256-cbc -v2prf hmacWithSHA256 -iter 2048 \
    -passout pass:"$PASS" -in sec1-p$bits-none.pem -out pkcs8-p$bits-pbes2-aes256-cbc.pem
  $OPENSSL ec -in sec1-p$bits-none.pem -pubout -outform DER -out spki-p$bits.der

  puttygen $key --old-passphrase empty.tmp --new-passphrase empty.tmp \
    --ppk-param version=2 -O private -o ppk-v2-p$bits-none.ppk
  puttygen $key --old-passphrase empty.tmp --new-passphrase passphrase.tmp \
    --ppk-param version=2 -O private -o ppk-v2-p$bits-aes256-cbc.ppk
  puttygen $key --old-passphrase empty.tmp --new-passphrase empty.tmp \
    --ppk-param version=3 -O private -o ppk-v3-p$bits-none.ppk
  puttygen $key --old-passphrase empty.tmp --new-passphrase passphrase.tmp \
    --ppk-param version=3,kdf=argon2id,memory=8192,passes=8,parallelism=1 \
    -O private -o ppk-v3-p$bits-argon2id-aes256-cbc.ppk

  ssh-keygen -q -s ca -I keyguard-ecdsa-p$bits-user -n test-user $key.pub
  ssh-keygen -l -E sha256 -f $key.pub >> fingerprints.txt
done
rm -f ca passphrase.tmp empty.tmp
```

The `-short` keys and the tampered parameters were added later the same day,
with the same tools:

```sh
#!/bin/sh
# Generates the short-scalar OpenSSH ECDSA fixtures into the current directory.
set -eu
PASS=keyguard-test
for bits in 256 384 521; do
  case $bits in 256) size=32;; 384) size=48;; 521) size=66;; esac
  key=id_ecdsa_p$bits-short
  # Keep a key whose OpenSSH scalar mpint is shorter than the curve's width.
  while :; do
    rm -f $key $key.pub
    ssh-keygen -q -t ecdsa -b $bits -N '' -C keyguard-ecdsa-p$bits-short -f $key
    len=$(python3 -I "$MPLEN" $key)
    [ "$len" -lt $size ] && break
  done
done
cp id_ecdsa_p521-short id_ecdsa_p521-short.aes256-ctr.enc
ssh-keygen -q -p -P '' -N "$PASS" -Z aes256-ctr -f id_ecdsa_p521-short.aes256-ctr.enc

python3 -I tamper-b.py sec1-p256-explicit-none.pem sec1-p256-explicit-tampered-b.pem
```

`tamper-b.py`:

```python
import base64, sys, textwrap
# P-256 b, as `openssl ecparam -name prime256v1 -param_enc explicit -text` prints it.
B = bytes.fromhex('5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b')
lines = open(sys.argv[1]).read().strip().splitlines()
der = bytearray(base64.b64decode(''.join(lines[1:-1])))
offset = der.index(B)
der[offset + len(B) - 1] ^= 1  # The last byte of b.
body = '\n'.join(textwrap.wrap(base64.b64encode(bytes(der)).decode(), 64))
open(sys.argv[2], 'w').write(f'{lines[0]}\n{body}\n{lines[-1]}\n')
```

The `-signshort` keys and `ecparam-p256-genkey.pem` were added later the same
day, with the same tools. `MPSIGN` is the `MPLEN` helper below with the last
line `print(len(s), s[:1].hex())`.

```sh
#!/bin/sh
# Generates the sign-byte-short OpenSSH ECDSA fixtures and the
# `openssl ecparam -genkey` fixture into the current directory.
set -eu
OPENSSL=/opt/homebrew/bin/openssl
key=id_ecdsa_p521-signshort
# Keep a key whose scalar mpint is 65 bytes long and starts with a sign byte.
while :; do
  rm -f $key $key.pub
  ssh-keygen -q -t ecdsa -b 521 -N '' -C keyguard-ecdsa-p521-signshort -f $key
  [ "$(python3 -I "$MPSIGN" $key)" = "65 00" ] && break
done

# Too rare to wait for on P-256 and P-384: choose the scalar with
# `signshort.py` below, and let ssh-keygen write it.
for bits in 256 384; do
  case $bits in 256) curve=prime256v1;; 384) curve=secp384r1;; esac
  key=id_ecdsa_p$bits-signshort
  scalar=$(python3 -I signshort.py $bits keyguard-ecdsa-p$bits-signshort)
  printf 'asn1=SEQUENCE:key\n[key]\nversion=INTEGER:1\nscalar=FORMAT:HEX,OCTETSTRING:%s\ncurve=EXPLICIT:0,OID:%s\n' \
    "$scalar" "$curve" > $key.cnf
  $OPENSSL asn1parse -genconf $key.cnf -noout -out $key.der
  $OPENSSL ec -inform DER -in $key.der -out $key
  ssh-keygen -q -p -P '' -N '' -f $key
  ssh-keygen -q -c -C keyguard-ecdsa-p$bits-signshort -f $key
  ssh-keygen -y -f $key > $key.pub
  rm $key.cnf $key.der
done

$OPENSSL ecparam -name prime256v1 -genkey -out ecparam-p256-genkey.pem
chmod 600 ecparam-p256-genkey.pem
ssh-keygen -y -f ecparam-p256-genkey.pem > ecparam-p256-genkey.pub
```

`signshort.py`:

```python
import hashlib, sys
# SHA-256 or SHA-384 of the label, with the first two bytes cleared and the
# high bit of the third set: in [1, n - 1], and a 31- or 47-byte mpint.
bits, label = int(sys.argv[1]), sys.argv[2].encode()
s = bytearray(hashlib.new({256: 'sha256', 384: 'sha384'}[bits], label).digest())
s[0] = s[1] = 0
s[2] |= 0x80
print(s.hex())
```

The hybrid files were added later the same day, with the same tools:

```sh
#!/bin/sh
# Writes the SEC1 and PKCS#8 fixtures with hybrid public keys.
set -eu
OPENSSL=/opt/homebrew/bin/openssl
for bits in 256 384 521; do
  $OPENSSL ec -in sec1-p$bits-none.pem -conv_form hybrid -out sec1-p$bits-hybrid.pem
  $OPENSSL pkcs8 -topk8 -nocrypt -in sec1-p$bits-hybrid.pem -out pkcs8-p$bits-hybrid.pem
done
```

The explicit hybrid files were added later the same day, with the same tools.
`ssh-keygen -y` prints the public key of `id_ecdsa_pNNN.pub` for each:

```sh
#!/bin/sh
# Writes the SEC1 and PKCS#8 fixtures with explicit curve parameters whose
# base point, like the public key, is hybrid.
set -eu
OPENSSL=/opt/homebrew/bin/openssl
for bits in 256 384 521; do
  $OPENSSL ec -in sec1-p$bits-none.pem -param_enc explicit -conv_form hybrid \
    -out sec1-p$bits-explicit-hybrid.pem
  $OPENSSL pkcs8 -topk8 -nocrypt -in sec1-p$bits-explicit-hybrid.pem \
    -out pkcs8-p$bits-explicit-hybrid.pem
done
```

`id_ecdsa_p521-short` and `id_ecdsa_p521-signshort` are also the vendored
`ssh-key` fork's `tests/examples/id_ecdsa_p521_short` and
`tests/examples/id_ecdsa_p521_signshort`.

`MPLEN` is this helper. It prints the byte length of the scalar mpint in an
unencrypted openssh-key-v1 file:

```python
import sys, base64, struct
def rd(b, o):
    n = struct.unpack('>I', b[o:o+4])[0]; return b[o+4:o+4+n], o+4+n
t = open(sys.argv[1]).read().strip().splitlines()
d = base64.b64decode(''.join(l for l in t if not l.startswith('-----')))
o = len(b'openssh-key-v1\0')
_, o = rd(d,o); _, o = rd(d,o); _, o = rd(d,o); o += 4
_, o = rd(d,o)
priv, o = rd(d,o)
q = 8
_, q = rd(priv,q); _, q = rd(priv,q); _, q = rd(priv,q); s, q = rd(priv,q)
print(len(s))
```

## Checks

The fixtures agree with each other:

```sh
OPENSSL=/opt/homebrew/bin/openssl
for bits in 256 384 521; do
  ssh-keygen -l -E sha256 -f id_ecdsa_p$bits.pub
  ssh-keygen -L -f id_ecdsa_p$bits-cert.pub
  $OPENSSL pkey -in pkcs8-p$bits-none.pem -pubout -outform DER | cmp - spki-p$bits.der
  puttygen ppk-v3-p$bits-none.ppk -O public-openssh
done
```
