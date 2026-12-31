"""vectors.py - writes vectors.json: bytes and derived values of format 1, for an implementation to compare with.

Run: python3 -I -B vectors.py
It builds each object with the builders of sizes.py, filled from a fixed stream instead of random bytes, so the file is
the same on every run. Signatures, public keys and ciphertexts are filler of the right length, as in sizes.py: these
vectors check the encoding, the layouts, the ids and the key derivations. They say nothing about signatures or seals.
The hash and the key derivation are real (SHA-256, HKDF-SHA256), and so is X25519 (RFC 7748, written out below) for
the names the relay is given. `session` covers frames, a session's messages, a bundle in parts, ends,
the relay's names, the pairing code, the prologues, the digits and the person's keys, and what each must refuse.

In the file a value is JSON: an integer, true or false as they are; bytes as {"b": hex}; text as {"t": text}; a list as
a list; a map as {"m": [[key, value], ...]} in ascending keys.

`mailbox` holds delivery items, made last so that nothing above changes. Their signatures are real: Ed25519 (RFC
8032, written out below) and ML-DSA-65 with device seeds. An item's seal is not a vector (`seal` below holds those): an
item gives its signed object, its padding and its context, and the test seals with the native library. One item,
`sealed`, is sealed independently with fixed randomness and is given as its bytes: it must open with the receiver's session
secret to the signed object it gives, so that a seal's label or context that is wrong on both sides does not pass.

A bundle carries each `deviceAdd` once in `deviceAdds` (key 14). Headers in the session and mailbox vectors refer
to their writers by `dev`. Keep the deterministic stream positions fixed so the reference bytes are reproducible.

`pq` covers ML-DSA-65 public keys derived from person and device seeds, the kit's
commitment over its two keys, and signed `genesis`, `personAdd` and `deviceAdd` statements. Both signatures of a
`deviceAdd` use PSign. Each case includes examples that must be refused or fail verification. OpenSSL 3.5 or later
(`OPENSSL` names it) derives the ML-DSA-65 keys and signs deterministically, including the join signature. Elsewhere a
`pqSignKey` and the ML-DSA-65 half of a signature are filler drawn from nothing (`sizes.pq_filler`), to keep the stream
positions fixed.
`session.pairing.handshake` holds the pairing's Noise protocol, its suite byte and its message lengths.

`seal` holds seals to a receiver whose keys come from fixed seeds, with the ephemeral X25519 key
and ML-KEM-1024's encapsulation randomness `m` fixed too. X25519, the hash, the key derivation and XChaCha20-Poly1305
are written out here; OpenSSL 3.5 or later encapsulates (FIPS 203 `Encaps_internal` with the given `m`). Opening one
checks interoperability with an independent implementation.
"""
import base64
import hashlib
import json
import os
import subprocess
import sys
import tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # python3 -I leaves it out
import cbor
import sizes

_count = [0]


def fill(n):
    """n bytes of a fixed stream: SHA-256 of a counter, joined."""
    out = b''
    while len(out) < n:
        out += hashlib.sha256(b'vectors' + _count[0].to_bytes(8, 'big')).digest()
        _count[0] += 1
    return out[:n]


sizes.rnd = fill
H, kdf = sizes.H, sizes.kdf


def tree(x):
    if isinstance(x, bool) or isinstance(x, int):
        return x
    if isinstance(x, (bytes, bytearray)):
        return {'b': bytes(x).hex()}
    if isinstance(x, str):
        return {'t': x}
    if isinstance(x, list):
        return [tree(y) for y in x]
    return {'m': [[k, tree(x[k])] for k in sorted(x)]}


def signed_object(name, b, label):
    """A signed object: the list [body, sig, ...]; the body decoded; its id."""
    outer = cbor.decode(b)
    return {'name': name, 'hex': b.hex(), 'id': H(label, b).hex(), 'idLabel': label,
            'body': tree(cbor.decode(outer[0])), 'signatures': [s.hex() for s in outer[1:]]}


def key_id(collection, commit, after):
    """When collection is None, return the key a `create` declares."""
    tag = b'\x01' + collection if collection is not None else b'\x00'
    return H('id/key', tag + commit + H('key-after', b''.join(sorted(set(after)))))


def pad(m):
    return (len(m).to_bytes(4, 'big') + m).ljust(sizes.padded(len(m)), b'\x00')


def kit_paper(code):
    raw = b'\x01' + code + H('kit/check', b'\x01' + code)[:2]
    text = base64.b32encode(raw).decode().rstrip('=')
    return '-'.join(text[i:i + 4] for i in range(0, len(text), 4))


def derived():
    out = []

    def add(name, value, **inputs):
        out.append({'name': name, 'value': value.hex() if isinstance(value, bytes) else value,
                    'inputs': {k: (v.hex() if isinstance(v, bytes) else
                                   [x.hex() for x in v] if isinstance(v, list) else v) for k, v in inputs.items()}})

    add('H("id/statement", 010203)', H('id/statement', bytes([1, 2, 3])), data=bytes([1, 2, 3]))
    add('KDF(32 x 0b, "key/header", "ctx", 32)', kdf(b'\x0b' * 32, 'key/header', b'ctx', 32),
        key=b'\x0b' * 32, context=b'ctx')
    add('KDF(32 x 0b, "key/header", "ctx", 80)', kdf(b'\x0b' * 32, 'key/header', b'ctx', 80),
        key=b'\x0b' * 32, context=b'ctx')

    secret, collection, acct, person = fill(32), fill(32), fill(32), fill(32)
    after = [fill(32), fill(32), fill(32)]
    commit = H('key-commit', secret)
    add('key commitment', commit, secret=secret)
    add('key-after hash', H('key-after', b''.join(sorted(after))), after=after)
    kid = key_id(collection, commit, after)
    add('key id, of a collection', kid, collection=collection, commit=commit, after=after)
    add('key id, the same ids of after written in another order and one twice',
        key_id(collection, commit, [after[2], after[0], after[1], after[0]]),
        collection=collection, commit=commit, after=[after[2], after[0], after[1], after[0]])
    add('key id, no after', key_id(collection, commit, []), collection=collection, commit=commit, after=[])
    created = key_id(None, commit, after)
    add('key id, declared by a create', created, commit=commit, after=after)
    add('header key', kdf(secret, 'key/header', collection + kid, 32), secret=secret, collection=collection, keyId=kid)
    add('payload key', kdf(secret, 'key/payload', collection + kid, 32), secret=secret, collection=collection, keyId=kid)

    sealing = fill(32)
    add('sealing secret: X25519 secret', kdf(sealing, 'person/seal-x25519', b'', 32), secret=sealing)
    add('sealing secret: ML-KEM seed, d then z', kdf(sealing, 'person/seal-mlkem', b'', 64), secret=sealing)
    private = kdf(sealing, 'private-part', acct + person, 32)
    add('private part: secret', private, secret=sealing, acct=acct, person=person)
    pid = H('id/key', b'\x02' + person)
    add('private part: key id', pid, person=person)
    add('private part: header key', kdf(private, 'key/header', person + pid, 32), secret=private, person=person, keyId=pid)
    add('private part: payload key', kdf(private, 'key/payload', person + pid, 32), secret=private, person=person, keyId=pid)

    holds = [kid, created]
    add('keybox context', acct + person + H('keybox-holds', b''.join(holds)), acct=acct, person=person, holds=holds)

    code = fill(32)
    add('kit: check', H('kit/check', b'\x01' + code)[:2], code=code)
    add('kit: on paper', kit_paper(code), code=code)
    add('kit: signing seed', kdf(code, 'kit/sign', b'', 32), code=code)
    add('kit: ML-DSA seed', kdf(code, 'kit/sign-mldsa', b'', 32), code=code)
    add('kit: box key', kdf(code, 'kit/box', b'', 32), code=code)

    record = cbor.encode({1: fill(16), 2: 'Grandmother'})
    add('name record: id', H('name', record), record=record)

    for n in (0, 1, 251, 252, 253, 316, 317, 1000, 5000, 70000):
        m = fill(n)
        add('pad, %d bytes' % n, hashlib.sha256(pad(m)).digest(), message=hashlib.sha256(m).digest().hex(),
            length=n, paddedLength=len(pad(m)), note='value and message are SHA-256 of the bytes; the message is the '
            'next %d bytes of the stream' % n)
    for i, last in ((0, False), (1, False), (1599, True), (0, True)):
        add('blob nonce, piece %d%s' % (i, ', the last' if last else ''),
            b'\x00' * 15 + i.to_bytes(8, 'big') + (b'\x01' if last else b'\x00'), piece=i, last=last)
    payload = cbor.encode({1: [['/login/password', '"correct horse battery staple"']]})
    add('hash of a payload', H('hash/payload', payload), bytes=payload)
    return out


def kit_box():
    """Reserve two stream blocks on either side of the box to preserve the v1 reference bytes."""
    fill(64)
    box = sizes.kit_box()
    fill(64)
    return box


def objects():
    S, E = 'id/statement', 'id/entry'
    rows = [
        ('genesis', sizes.genesis(), S), ('personAdd', sizes.person_add(), S), ('deviceAdd', sizes.device_add(), S),
        ('deviceRemove', sizes.device_remove(), S), ('deviceCut, 2 chains', sizes.device_cut(2), S),
        ('create', sizes.create(), S), ('create, after 2', sizes.create(after=2), S),
        ('grant, one key sealed', sizes.grant(), S), ('grant, 3 keys sealed', sizes.grant(3), S),
        ('revoke, 2 chains, 2 readers', sizes.revoke(chains=2, readers=2), S),
        ('personRemove: 2 devices, 2 collections, 2 people left',
         sizes.person_remove(devices=2, collections=2, people_left=2), S),
        ('purge, 2 items', sizes.purge(2), S),
        ('recovery box', kit_box(), None),
        ('header, first of a chain, one field', sizes.header(first=True, replaces=0), E),
        ('header, one field, replaces one', sizes.header(), E),
        ('header, delete only', sizes.header(payload=False), E),
    ]
    out = [signed_object(name, b, label or 'id/statement') for name, b, label in rows]
    out[12].pop('id'), out[12].pop('idLabel')                 # a recovery box has no id
    # Independent fixed inputs leave the stream for all existing objects unchanged.
    acct, person, device, grant = (bytes([i]) * 32 for i in range(1, 5))
    prev = None
    for index in range(2):
        cut = {1: device, 2: grant, 3: [bytes([5 + index]) * 32]}
        body = {1: 1, 2: 16, 3: acct, 4: acct, 5: 8 + index, 18: [cut],
                36: sizes.PERSON_REMOVE, 38: person, 40: index}
        if prev is None:
            body[17] = [device]
        else:
            body[42] = prev
        encoded = cbor.encode(body)
        b = cbor.encode([encoded, sizes.pq_filler(encoded, sizes.SIG + sizes.PQ_SIG)])
        out.append(signed_object('cutPage %d, same fork' % index, b, S))
        prev = H(S, b)
    body = {1: 1, 2: sizes.PERSON_REMOVE, 3: acct, 4: acct, 5: 10, 16: person, 32: prev, 34: 2}
    encoded = cbor.encode(body)
    b = cbor.encode([encoded, sizes.pq_filler(encoded, sizes.SIG + sizes.PQ_SIG)])
    out.append(signed_object('personRemove, two linked pages', b, S))
    return out


def plain():
    """Objects that are one map, not signed: what, payload, name record."""
    rows = [('what, one path, replaces one', sizes.what()), ('what, 3 paths, replaces 3', sizes.what(3, 3)),
            ('what, one path and one delete', sizes.what(1, 0, deletes=1)),
            ('what, an element and its order', sizes.what(names=sizes.ELEMENT_AND_ORDER)),
            ('payload, one value', cbor.encode({1: [['/login/password', '"correct horse battery staple"']]})),
            ('payload, a value and a blob',
             cbor.encode({1: [['/attachments/' + sizes.UUID, '{"fileName":"a.pdf"}']], 2: [[fill(32), 65552]]})),
            ('name record', sizes.name_record())]
    return [{'name': name, 'hex': b.hex(), 'value': tree(cbor.decode(b))} for name, b in rows]


def encoding():
    good = [0, 23, 24, 255, 256, 65535, 65536, (1 << 32) - 1, 1 << 32, (1 << 64) - 1, b'', b'\x00' * 300, 'häuser', '',
            [1, [2, b'x']], {1: 1, 2: [True, False], 300: {5: b'k'}}, True, False]
    nested = 0
    for _ in range(16):
        nested = [nested]
    bad = {
        'an integer in a longer form': '1817', 'an integer in two bytes that fits one': '1900ff',
        'an integer in four bytes that fits two': '1a0000ffff', 'an integer in eight bytes that fits four': '1b00000000ffffffff',
        'a length in a longer form': '5800', 'map keys out of order': 'a202000100', 'a map key twice': 'a201000100',
        'a text key': 'a1616100', 'a byte string key': 'a1416100', 'a negative integer': '20', 'null': 'f6',
        'undefined': 'f7', 'a simple value': 'f0', 'a half float': 'f93c00', 'a double': 'fb3ff0000000000000',
        'a tag': 'c100', 'an indefinite array': '9fff', 'an indefinite byte string': '5f4100ff',
        'an indefinite map': 'bfff', 'trailing bytes': '0000', 'text that is not UTF-8': '61ff',
        'a truncated byte string': '4201', 'a truncated array': '8201', 'nothing': '',
        'seventeen arrays around an item': (cbor.encode([nested])).hex(),
    }
    for why, h in bad.items():
        try:
            cbor.decode(bytes.fromhex(h))
        except cbor.Malformed:
            continue
        raise AssertionError('accepted ' + why)
    return {'accepted': [{'value': tree(x), 'hex': cbor.encode(x).hex()} for x in good + [nested]],
            'refused': [{'why': why, 'hex': h} for why, h in bad.items()]}


# ---------------------------------------------------------------- pairing, sessions, the relay

FRAME_LIMIT, FRAME_HEADER, MESSAGE_LIMIT = 32768, 6, 1 << 20
LAST, MORE = 1, 2
X_P = 2 ** 255 - 19


def x25519(k, u):
    """RFC 7748, section 5: the Montgomery ladder, with the scalar clamped."""
    k = bytearray(k)
    k[0] &= 248
    k[31] &= 127
    k[31] |= 64
    k = int.from_bytes(k, 'little')
    x1 = int.from_bytes(u, 'little') & ((1 << 255) - 1)
    x2, z2, x3, z3, swap = 1, 0, x1, 1, 0
    for t in reversed(range(255)):
        bit = (k >> t) & 1
        if swap ^ bit:
            x2, x3, z2, z3 = x3, x2, z3, z2
        swap = bit
        a, b, c, d = x2 + z2, x2 - z2, x3 + z3, x3 - z3
        aa, bb = a * a % X_P, b * b % X_P
        e = aa - bb
        da, cb = d * a % X_P, c * b % X_P
        x3, z3 = (da + cb) ** 2 % X_P, x1 * (da - cb) ** 2 % X_P
        x2, z2 = aa * bb % X_P, e * (aa + 121665 * e) % X_P
    if swap:
        x2, z2 = x3, z3
    return (x2 * pow(z2, X_P - 2, X_P) % X_P).to_bytes(32, 'little')


def hkdf_salted(key, salt, info, length):
    """HKDF-SHA256 with a salt: the digits of a pairing."""
    import hmac
    prk = hmac.new(salt, key, hashlib.sha256).digest()
    out, t, i = b'', b'', 1
    while len(out) < length:
        t = hmac.new(prk, t + info + bytes([i]), hashlib.sha256).digest()
        out, i = out + t, i + 1
    return out[:length]


def label(name):
    return (sizes.P + name).encode() + b'\x00'


def pad_message(m):
    """Pad messages in 32-byte steps through 256 bytes, then use the regular padding sizes."""
    return (len(m).to_bytes(4, 'big') + m).ljust(sizes.bucket(4 + len(m)), b'\x00')


def frame(kind, flags, number, data):
    return bytes([kind, flags]) + number.to_bytes(4, 'big') + data


def frames_of(kind, number, message, room=FRAME_LIMIT - FRAME_HEADER):
    padded = pad_message(message)
    out = []
    for start in range(0, len(padded), room):
        end = min(start + room, len(padded))
        out.append(frame(kind, LAST if end == len(padded) else MORE, number, padded[start:end]))
    return out


def counted(n):
    """A message of n bytes that the test makes the same way: byte i is (31 i + 7) mod 256."""
    return bytes((31 * i + 7) % 256 for i in range(n))


def person_digest(held):
    """A person's digest in ends: H("person-statements", the ids of that person's statements the device
    holds, sorted, joined)."""
    return H('person-statements', b''.join(sorted(set(held))))


def statement_row(person, value):
    """A person's row [person, [id], count, digest]. `value` is the tips, or (tips, held) where the device holds more of
    that person's statements than its tips: held are their ids, the tips among them."""
    tips, held = value if isinstance(value, tuple) else (value, value)
    return [person, sorted(set(tips)), len(set(held)), person_digest(held)]


def ends_rows(statements, chains):
    """Canonical order of ends: persons by id, chains by dev then auth, ids sorted, each once."""
    rows = [statement_row(p, v) for p, v in sorted(statements.items()) if (v[0] if isinstance(v, tuple) else v)]
    chain_rows = [[d, a, sorted(set(ids))] for (d, a), ids in sorted(chains.items()) if ids]
    return rows, chain_rows


def behind(n):
    """n ids of statements that lie behind a person's tips, from a stream of their own, so that the fixed stream (`fill`)
    does not move."""
    return [hashlib.sha256(b'vectors/behind' + i.to_bytes(8, 'big')).digest() for i in range(n)]


def ends_map(statements, chains, more=False):
    rows, chain_rows = ends_rows(statements, chains)
    m = {}
    if rows:
        m[1] = rows
    if chain_rows:
        m[2] = chain_rows
    if more:
        m[3] = True
    return m


def session_frames():
    small = counted(3)
    big = counted(40000)
    whole = [{'name': 'a message of 3 bytes in one frame', 'type': 7, 'number': 1, 'length': 3,
              'frames': [f.hex() for f in frames_of(7, 1, small)]}]
    cut = frames_of(3, 2, big)
    whole.append({'name': 'a message of 40,000 bytes in two frames', 'type': 3, 'number': 2, 'length': 40000,
                  'frames': [{'size': len(f), 'head': f[:FRAME_HEADER].hex(), 'sha256': hashlib.sha256(f).hexdigest()}
                             for f in cut]})
    # Two messages interleaved, the first cut by hand into frames of 64 bytes.
    one, two = counted(100), counted(10)
    p1 = pad_message(one)
    sequence = [frame(3, MORE, 1, p1[:64]), frame(2, LAST, 2, pad_message(two)), frame(3, LAST, 1, p1[64:])]
    # The second message ends first. A receiver hands messages on in the order of their numbers,
    # so it keeps the second until the first is whole.
    interleaved = {'name': 'two messages interleaved', 'frames': [f.hex() for f in sequence],
                   'messages': [{'type': 3, 'hex': one.hex()}, {'type': 2, 'hex': two.hex()}]}
    lone = pad_message(counted(5))
    nonzero = bytearray(lone)
    nonzero[-1] = 1
    short = lone[:4] + lone[4:9] + b'\x00' * 31                # 36 bytes: not the size for 5 bytes
    refused = [
        ('a frame out of turn: the first message numbered 2', [frame(1, LAST, 2, lone)]),
        ('a frame out of turn: a message number met again', [frame(1, LAST, 1, lone), frame(1, LAST, 1, lone)]),
        ('a frame out of turn: a number skipped', [frame(1, LAST, 1, lone), frame(1, LAST, 3, lone)]),
        ('a frame out of turn: its message changed its type', [frame(3, MORE, 1, p1[:64]), frame(4, LAST, 1, p1[64:])]),
        ('padding that is not zeros', [frame(1, LAST, 1, bytes(nonzero))]),
        ('padding of another size than the length declares', [frame(1, LAST, 1, short)]),
        ('flags 3', [frame(1, 3, 1, lone)]),
        ('flags 0', [frame(1, 0, 1, lone)]),
        ('a frame shorter than its header', [b'\x01\x01\x00\x00\x00']),
        ('a frame that is not the last and carries no bytes', [frame(1, MORE, 1, b'')]),
        ('five messages under way', [frame(1, MORE, n, lone[:8]) for n in range(1, 6)]),
    ]
    return {'whole': whole, 'interleaved': interleaved,
            'refused': [{'why': why, 'frames': [f.hex() for f in fs], 'refusedAt': len(fs) - 1} for why, fs in refused]}


def bundle_body(more=False, **fields):
    keys = {'removals': 5, 'statements': 6, 'entries': 7, 'payloads': 8, 'asks': 9, 'names': 10, 'boxes': 11, 'ends': 12,
            'deviceAdds': 14}
    body = {keys[k]: v for k, v in fields.items() if v}
    if more:
        body[13] = True
    return body


def statement_id(b):
    return H('id/statement', b)


def with_dev(header, device_add):
    """The filler header with `dev` (key 3 of its body) set to the id of device_add; its filler signature is kept."""
    body, sig = cbor.decode(header)
    fields = cbor.decode(body)
    fields[3] = statement_id(device_add)
    return cbor.encode([cbor.encode(fields), sig])


def by_id(device_adds):
    """`deviceAdds` as a bundle holds them: each once, in ascending order of their ids."""
    return sorted(set(device_adds), key=statement_id)


def entry_with_named():
    """Build an entry and a named header. Return both writers separately for the bundle's deviceAdds."""
    header, payload, writer, named, named_writer = (sizes.header(), sizes.payload(), sizes.device_add(), sizes.header(),
                                                   sizes.device_add())
    header, named = with_dev(header, writer), with_dev(named, named_writer)
    return {1: header, 2: payload, 4: [named]}, writer, named_writer


def session_messages():
    digest = fill(32)
    transfer = fill(16)
    persons = sorted([fill(32), fill(32)])
    chain = (fill(32), fill(32))
    ends = ends_map({persons[0]: [fill(32), fill(32)], persons[1]: [fill(32)]}, {chain: [fill(32)]})
    entry_full, writer, named_writer = entry_with_named()
    device_adds = by_id([writer, named_writer])
    # The second row's header names no deviceAdd of the bundle: it reads as a row without its deviceAdd.
    everything = bundle_body(
        removals=[[persons[0], [fill(32), fill(32)]]], statements=[sizes.device_add()],
        entries=[entry_full, {1: sizes.header(payload=False)}], payloads=[sizes.payload()],
        asks=[[1, fill(32)], [2, fill(32)]], names=[sizes.name_record()], boxes=[kit_box()],
        ends=ends_map({persons[1]: [fill(32)]}, {}), deviceAdds=device_adds)
    header, named = entry_full[1], entry_full[4][0]
    row = ends[1][0]   # the first person's row: two tips, held alone
    rows = [
        ('Hello', 1, {1: [1], 2: [1], 3: digest}),
        ('Hello, two transports', 1, {1: [1, 2], 2: [1], 3: digest}),
        ('Ends, a part with more', 2, {**ends, 3: True}),
        ('Ends, the last part', 2, ends),
        ('Bundle, every field', 3, everything),
        ('Bundle, two rows by one device: its deviceAdd once', 3,
         bundle_body(entries=[{1: header}, {1: with_dev(named, writer)}], deviceAdds=[writer])),
        ('Bundle, statements alone, more', 3, bundle_body(more=True, statements=[sizes.genesis()])),
        ('Bundle, removals alone', 3, bundle_body(removals=[[persons[1], [fill(32)]]])),
        ('Bundle, entries alone', 3, bundle_body(entries=[{1: sizes.header(), 2: sizes.payload()}])),
        ('Bundle, payloads alone', 3, bundle_body(payloads=[sizes.payload()])),
        ('Bundle, asks alone', 3, bundle_body(asks=[[2, fill(32)]])),
        # An ask of kind 3, a statement by its id. Made of a value drawn above, so that the stream does not move.
        ('Bundle, a statement ask beside a payload ask', 3, bundle_body(asks=[[2, digest], [3, digest]])),
        ('Bundle, names alone', 3, bundle_body(names=[sizes.name_record()])),
        ('Bundle, boxes alone', 3, bundle_body(boxes=[kit_box()])),
        ('Bundle, ends alone', 3, bundle_body(ends=ends)),
        ('Bundle, empty', 3, {}),
        ('Blob ask', 4, {1: fill(32), 2: transfer, 3: 65552, 4: 65552}),
        ('Blob data', 5, {1: transfer, 2: 65552, 3: fill(100)}),
        ('Blob none', 6, {1: transfer}),
        ('Bye', 7, {1: 0}),
    ]
    out = [{'name': name, 'type': kind, 'hex': cbor.encode(body).hex(), 'value': tree(body)} for name, kind, body in rows]
    refused = [
        ('Hello without a digest', 1, {1: [1], 2: [1]}),
        ('Hello with a digest of 31 bytes', 1, {1: [1], 2: [1], 3: fill(31)}),
        ('Hello with an even key no build knows', 1, {1: [1], 2: [1], 3: digest, 4: 1}),
        ('Ends with more false', 2, {**ends, 3: False}),
        ('Ends with a row of no ids', 2, {1: [[persons[0], [], 1, row[3]]]}),
        ('Ends with a row of three elements', 2, {1: [[persons[0], [fill(32)], 1]]}),
        ('Ends with a row of two elements, without count and digest', 2, {1: [row[:2]]}),
        ('Ends with a digest of 31 bytes', 2, {1: [row[:3] + [row[3][:31]]]}),
        ('Ends with a count below the ids of its row', 2, {1: [[row[0], row[1], len(row[1]) - 1, row[3]]]}),
        ('Ends with a count that is not an integer', 2, {1: [[row[0], row[1], str(row[2]), row[3]]]}),
        ('Ends with two rows of one person whose counts differ', 2,
         {1: [[row[0], row[1][:1], row[2], row[3]], [row[0], row[1][1:], row[2] + 1, row[3]]]}),
        ('Bundle with an empty list of statements', 3, {6: []}),
        ('Bundle with acct, which has no place in a session', 3, {2: fill(32), 6: [sizes.genesis()]}),
        ('Bundle with an unknown ask whose id is 31 bytes', 3, {9: [[4, fill(31)]]}),
        ('Bundle with a statement ask whose id is 31 bytes', 3, {9: [[3, digest[:31]]]}),
        ('Bundle with a statement ask of three elements', 3, {9: [[3, digest, 1]]}),
        ('Bundle with ends that name nothing', 3, {12: {}}),
        ('Bundle with an entry without its header', 3, {7: [{2: sizes.payload()}]}),
        ('Bundle with a named header whose deviceAdd it does not carry', 3,
         {7: [{1: sizes.header(), 4: [sizes.header()]}]}),
        ('Blob ask with a transfer of 15 bytes', 4, {1: fill(32), 2: fill(15), 3: 0, 4: 1}),
        ('Bye with no why', 7, {}),
        ('Bundle with a deviceAdd that no header names', 3, {7: [{1: header}], 14: device_adds}),
        ('Bundle with a deviceAdd twice', 3, {7: [entry_full], 14: device_adds[:1] + device_adds}),
        ('Bundle with deviceAdds out of the order of their ids', 3, {7: [entry_full], 14: device_adds[::-1]}),
        ('Bundle with an empty list of deviceAdds', 3, {7: [{1: header}], 14: []}),
    ]
    skipped = {'type': 8, 'hex': cbor.encode({1: 1}).hex()}
    return out, [{'why': why, 'type': kind, 'hex': cbor.encode(body).hex()} for why, kind, body in refused], skipped


def bundle_parts():
    p1, p2 = sorted([fill(32), fill(32)])
    r = [fill(32) for _ in range(4)]
    e = [fill(32), fill(32)]
    chain = (fill(32), fill(32))
    s1, h = sizes.genesis(), sizes.header()
    one = bundle_body(more=True, removals=[[p1, [r[0], r[1]]]], statements=[s1], asks=[[4, p2], [3, p1]],
                      ends=ends_map({p1: ([e[0]], e)}, {}))
    two = bundle_body(removals=[[p1, [r[2], r[0]]], [p2, [r[3]]]], entries=[{1: h}],
                      ends=ends_map({p1: ([e[1]], e)}, {chain: [e[0]]}))
    joined = bundle_body(removals=[[p1, [r[0], r[1], r[2]]], [p2, [r[3]]]], statements=[s1], entries=[{1: h}],
                         asks=[[3, p1]], ends=ends_map({p1: [e[0], e[1]]}, {chain: [e[0]]}))
    other = bundle_body(entries=[{1: h}], ends=ends_map({p1: ([e[1]], e + r[:1])}, {}))
    return {'parts': [cbor.encode(one).hex(), cbor.encode(two).hex()], 'joined': cbor.encode(joined).hex(),
            'note': 'a row of removals for one person in both parts is joined, a repeated removal and an unknown '
                    'ask skipped; ends joined '
                    'and in the one order, each part of a person\'s row with the row\'s count and digest',
            'disagreeing': {'parts': [cbor.encode(one).hex(), cbor.encode(other).hex()],
                            'note': 'each part reads, but the person\'s row has another count and digest in each: the '
                                    'second part is refused'}}


def session_ends():
    p1, p2, d1, d2, a1, a2 = (fill(32) for _ in range(6))
    x, y, z = fill(32), fill(32), fill(32)
    statements = {p2: ([y, x, x], [x, y] + behind(2)), p1: [z]}
    chains = {(d2, a1): [x], (d1, a2): [z, y], (d1, a1): [x]}
    rows, chain_rows = ends_rows(statements, chains)
    encoding = cbor.encode([rows, chain_rows])
    empty = cbor.encode([[], []])

    def as_hex(d):
        return [[k.hex() if isinstance(k, bytes) else [k[0].hex(), k[1].hex()], [i.hex() for i in v]]
                for k, v in d.items()]

    def person_rows(d):
        """[person, [tip], [held]]: the device holds `held` of that person, the tips among them."""
        return [[k.hex(), [i.hex() for i in (v[0] if isinstance(v, tuple) else v)],
                 [i.hex() for i in (v[1] if isinstance(v, tuple) else v)]] for k, v in d.items()]
    return [{'name': 'ends of two persons and three chains, given out of order and an id twice; one person with two '
                     'statements behind its tips',
             'statements': person_rows(statements), 'chains': as_hex(chains),
             'encoding': encoding.hex(), 'digest': H('ends', encoding).hex(),
             'message': cbor.encode(ends_map(statements, chains)).hex()},
            {'name': 'no ends', 'statements': [], 'chains': [], 'encoding': empty.hex(), 'digest': H('ends', empty).hex()}]


def relay():
    session_a, session_b, acct = fill(32), fill(32), fill(32)
    xa, xb = kdf(session_a, 'person/seal-x25519', b'', 32), kdf(session_b, 'person/seal-x25519', b'', 32)
    base = (9).to_bytes(32, 'little')
    pa, pb = x25519(xa, base), x25519(xb, base)
    dh = x25519(xa, pb)
    assert dh == x25519(xb, pa)
    a, b = sorted([fill(32), fill(32)])
    pair = acct + a + b
    return {'sessionSecretA': session_a.hex(), 'sessionSecretB': session_b.hex(), 'x25519A': xa.hex(),
            'x25519B': xb.hex(), 'publicA': pa.hex(), 'publicB': pb.hex(), 'dh': dh.hex(), 'acct': acct.hex(),
            'deviceA': a.hex(), 'deviceB': b.hex(), 'room': kdf(dh, 'room', pair, 32).hex(),
            'signal': kdf(dh, 'signal', pair, 64).hex(),
            'slotAToB': kdf(dh, 'mailbox-id', acct + a + b, 32).hex(),
            'slotBToA': kdf(dh, 'mailbox-id', acct + b + a, 32).hex(), 'nameA': 0, 'nameB': 1,
            'note': 'device A has the lower id; the session secrets make the X25519 secrets as a person\'s sealing '
                    'secret does'}


def code_bytes(secret, key, expiry, relay_url=b'', ice=b'', flags=0x04, version=1, extensions=((0x81, b'\x01'),),
               magic=0x4B):
    out = bytes([magic, version, flags]) + secret + key + expiry.to_bytes(4, 'big')
    out += len(relay_url).to_bytes(2, 'big') + relay_url + len(ice).to_bytes(2, 'big') + ice
    for kind, value in extensions:
        out += bytes([kind]) + len(value).to_bytes(2, 'big') + value
    return out


def codes():
    secret, key = fill(32), fill(32)
    expiry = 1794816000

    def text(b):
        return 'KGP:' + base64.b32encode(b).decode().rstrip('=')
    accepted = []
    for name, purpose, relay_url, ice in (('a code to add a device, default URLs', 1, b'', b''),
                                          ('a code to invite, with both URLs', 2, b'wss://relay.example.com',
                                           'stun:stun.example.com'.encode()),
                                          ('a code to recover', 3, b'', b''),
                                          ('a code of a new device to be added', 4, b'', b'')):
        b = code_bytes(secret, key, expiry, relay_url, ice, extensions=((0x81, bytes([purpose])),))
        accepted.append({'name': name, 'hex': b.hex(), 'text': text(b), 'secret': secret.hex(), 'key': key.hex(),
                         'expiresAt': expiry, 'relay': relay_url.decode(), 'ice': ice.decode(), 'purpose': purpose})
    b = code_bytes(secret, key, expiry, extensions=((0x02, b'ab'), (0x81, b'\x01')))
    accepted.append({'name': 'a code with an extension a reader may skip', 'hex': b.hex(), 'text': text(b),
                     'secret': secret.hex(), 'key': key.hex(), 'expiresAt': expiry, 'relay': '', 'ice': '',
                     'purpose': 1})
    refused = [
        ('a code of another scope: linked devices', code_bytes(secret, key, expiry, flags=0x00), 'OtherScope'),
        ('a code of another scope: 3', code_bytes(secret, key, expiry, flags=0x06), 'OtherScope'),
        ('a code with two purposes', code_bytes(secret, key, expiry, extensions=((0x81, b'\x01'), (0x81, b'\x01'))),
         'TwoPurposes'),
        ('a code without a purpose', code_bytes(secret, key, expiry, extensions=()), 'NoPurpose'),
        ('a code whose purpose is 5', code_bytes(secret, key, expiry, extensions=((0x81, b'\x05'),)), 'UnknownPurpose'),
        ('a code whose purpose is two bytes', code_bytes(secret, key, expiry, extensions=((0x81, b'\x01\x00'),)),
         'UnknownPurpose'),
        ('a code with another extension a reader must know',
         code_bytes(secret, key, expiry, extensions=((0x81, b'\x01'), (0x82, b''))), 'NeededExtension'),
        ('a code with bit 0 of the flags set', code_bytes(secret, key, expiry, flags=0x05), 'Malformed'),
        ('a code of version 2', code_bytes(secret, key, expiry, version=2), 'NewerVersion'),
        ('a code that is not one', code_bytes(secret, key, expiry, magic=0x4C), 'Malformed'),
        ('a code cut short in an extension', code_bytes(secret, key, expiry)[:-1], 'Malformed'),
    ]
    return {'accepted': accepted, 'refused': [{'why': w, 'hex': b.hex(), 'refusal': r} for w, b, r in refused]}


# XXhfs+psk3. Tokens -> e, e1; <- e, ee, ekem1, s, es; -> s, se, psk. With a psk, `e` also mixes
# the key, so e1 travels encrypted, and every empty payload carries a tag.
PAIR_SUITE = 4
PAIR_PROTOCOL = 'Noise_XXhfs+psk3_25519+Kyber1024_ChaChaPoly_SHA256'
PAIR_MESSAGE_LENGTHS = [32 + 1568 + 16 + 16, 32 + 1568 + 16 + 32 + 16 + 16, 32 + 16 + 16]


def pairing():
    acct, initiator, responder = fill(32), fill(32), fill(32)
    prologues = [{'name': 'pairing, purpose %d' % p, 'purpose': p,
                  'hex': (label('pair') + bytes([p, PAIR_SUITE])).hex()} for p in (1, 2, 3, 4)]
    prologues.append({'name': 'session', 'acct': acct.hex(), 'initiator': initiator.hex(), 'responder': responder.hex(),
                      'hex': (label('session-hybrid') + acct + initiator + responder + b'\x02').hex()})
    secret, hh = fill(32), fill(32)
    reader_key, shower_key = fill(32), fill(32)
    reader_nonce, shower_nonce = fill(32), fill(32)
    lower, higher = sorted([reader_key, shower_key])

    def digits_of(purpose):
        info = label('sas') + bytes([purpose]) + lower + higher + reader_nonce + shower_nonce
        okm = hkdf_salted(secret, hh, info, 4)
        return {'codeSecret': secret.hex(), 'hh': hh.hex(), 'purpose': purpose, 'readerKey': reader_key.hex(),
                'showerKey': shower_key.hex(), 'readerNonce': reader_nonce.hex(), 'showerNonce': shower_nonce.hex(),
                'okm': okm.hex(), 'digits': '%06d' % (int.from_bytes(okm, 'big') % 1000000),
                'commitment': H('sas-commit', shower_nonce).hex()}
    # The same inputs with the purpose of a code the new device shows give other digits.
    digits, digits_join = digits_of(1), digits_of(4)
    other = fill(32)
    nonce_refused = {'why': 'a nonce that does not fit its commitment', 'commitment': digits['commitment'],
                     'revealed': other.hex()}
    seed, sealing, person, device_add, hh2 = fill(32), fill(32), fill(32), fill(32), fill(32)
    keys = {'signingSeed': seed.hex(), 'sealingSecret': sealing.hex(), 'acct': acct.hex(), 'person': person.hex(),
            'deviceAdd': device_add.hex(), 'hh': hh.hex(), 'otherHh': hh2.hex(),
            'plaintext': cbor.encode({1: seed, 2: sealing}).hex(),
            'context': (acct + person + device_add + hh).hex(), 'otherContext': (acct + person + device_add + hh2).hex(),
            'sealedSize': len(sizes.person_keys()),
            'note': 'the seal itself is not a vector: it needs ML-KEM-1024. The codec\'s test seals with the native '
                    'library under the context, and opens with the other context, which must fail'}
    n, prev = 7, sorted([fill(32), fill(32)])
    added = cbor.decode(sizes.device_add())[0]
    device_sig = fill(64) + sizes.pq_filler(b'device' + added, sizes.PQ_SIG)      # PSign: Ed25519, then ML-DSA-65
    flow = [
        {'name': 'flow 1, message 1', 'hex': cbor.encode([1, n, prev]).hex()},
        {'name': 'flow 1, message 1, no prev', 'hex': cbor.encode([1, 2, []]).hex()},
        {'name': 'flow 1, message 1, purpose 4', 'purpose': 4, 'relay': 'wss://relay.example.com',
         'ice': 'stun:stun.example.com', 'storage': False,
         'hex': cbor.encode([1, n, prev, 'wss://relay.example.com', 'stun:stun.example.com', False]).hex()},
        {'name': 'flow 1, message 1, purpose 4, default relay', 'purpose': 4, 'relay': '', 'ice': '', 'storage': True,
         'hex': cbor.encode([1, n, prev, '', '', True]).hex()},
        {'name': 'flow 1, message 2', 'hex': cbor.encode([2, added, device_sig]).hex()},
        {'name': 'flow 1, message 3', 'hex': cbor.encode([3, sizes.device_add(), sizes.person_keys()]).hex()},
        {'name': 'statements', 'type': 0x44, 'hex': cbor.encode([sizes.genesis(), sizes.device_add()]).hex()},
    ]
    handshake = {'protocolName': PAIR_PROTOCOL, 'suite': PAIR_SUITE, 'messageLengths': PAIR_MESSAGE_LENGTHS,
                 'note': 'the stream starts with the suite byte; with empty payloads the three handshake messages '
                         'have these lengths'}
    return {'prologues': prologues, 'digits': digits, 'digitsJoin': digits_join, 'nonceRefused': nonce_refused,
            'personKeys': keys, 'messages': flow, 'handshake': handshake}


def session():
    messages, refused, skipped = session_messages()
    return {'frames': session_frames(), 'messages': messages, 'refusedMessages': refused, 'skipped': skipped,
            'bundleParts': bundle_parts(), 'ends': session_ends(), 'relay': relay(), 'codes': codes(),
            'pairing': pairing()}


# ---------------------------------------------------------------------------- the mailbox

ED_Q = 2 ** 252 + 27742317777372353535851937790883648493
ED_D = -121665 * pow(121666, X_P - 2, X_P) % X_P
ED_I = pow(2, (X_P - 1) // 4, X_P)


def _ed_x(y):
    xx = (y * y - 1) * pow(ED_D * y * y + 1, X_P - 2, X_P) % X_P
    x = pow(xx, (X_P + 3) // 8, X_P)
    if (x * x - xx) % X_P:
        x = x * ED_I % X_P
    return X_P - x if x % 2 else x


_ED_BY = 4 * pow(5, X_P - 2, X_P) % X_P
_ED_B = (_ed_x(_ED_BY), _ED_BY, 1, _ed_x(_ED_BY) * _ED_BY % X_P)


def _ed_add(a, b):
    """Two points of edwards25519 in extended coordinates (RFC 8032, section 5.1.4)."""
    p, q = (a[1] - a[0]) * (b[1] - b[0]) % X_P, (a[1] + a[0]) * (b[1] + b[0]) % X_P
    r, s = 2 * a[3] * b[3] * ED_D % X_P, 2 * a[2] * b[2] % X_P
    e, f, g, h = q - p, s - r, s + r, q + p
    return e * f % X_P, g * h % X_P, f * g % X_P, e * h % X_P


def _ed_mul(k, point):
    out = (0, 1, 1, 0)
    while k:
        if k & 1:
            out = _ed_add(out, point)
        point, k = _ed_add(point, point), k >> 1
    return out


def _ed_encode(point):
    z = pow(point[2], X_P - 2, X_P)
    x, y = point[0] * z % X_P, point[1] * z % X_P
    return (y | (x & 1) << 255).to_bytes(32, 'little')


def _ed_expand(seed):
    h = hashlib.sha512(seed).digest()
    a = int.from_bytes(h[:32], 'little') & ((1 << 254) - 8) | (1 << 254)
    return a, h[32:]


def ed_public(seed):
    """The Ed25519 public key of a 32-byte seed (RFC 8032, section 5.1.5)."""
    return _ed_encode(_ed_mul(_ed_expand(seed)[0], _ED_B))


def ed_sign(seed, message, prefix=None):
    """The Ed25519 signature of message (RFC 8032, section 5.1.6): deterministic, so a vector. With another `prefix`
    than the seed's it is a second valid signature of the same message."""
    a, own = _ed_expand(seed)
    prefix = own if prefix is None else prefix
    public = _ed_encode(_ed_mul(a, _ED_B))
    r = int.from_bytes(hashlib.sha512(prefix + message).digest(), 'little') % ED_Q
    big_r = _ed_encode(_ed_mul(r, _ED_B))
    k = int.from_bytes(hashlib.sha512(big_r + public + message).digest(), 'little') % ED_Q
    return big_r + ((r + k * a) % ED_Q).to_bytes(32, 'little')


MAILBOX_SIGNED_LIMIT, OBJECT_LIMIT, SEAL_OVERHEAD = 229372, 262144, 1616


def item_body(acct, frm, to, **fields):
    return {1: 1, 2: acct, 3: frm, 4: to, **bundle_body(**fields)}


def item_signed(seed, body):
    """[body, sig]: sig = PSign(the giver's device signing key, "sig/mailbox", body)."""
    b = cbor.encode(body)
    return cbor.encode([b, p_sign(seed, 'sig/mailbox', b, device_pq_seed_of)])


def item_case(name, signed, acct, frm, to, **extra):
    padded_size = sizes.padded(len(signed))
    return {'name': name, 'signed': signed.hex(), 'signedSize': len(signed), 'paddedSize': padded_size,
            'sealedSize': 1 + SEAL_OVERHEAD + padded_size, 'context': (acct + frm + to).hex(), **extra}


def mailbox():
    seed, other_seed = fill(32), fill(32)
    receiver, other_receiver = fill(32), fill(32)
    acct, frm, to, stranger = fill(32), fill(32), fill(32), fill(32)
    p1, p2 = sorted([fill(32), fill(32)])
    chain = (fill(32), fill(32))
    keys = {'giverPqSignKey': openssl_public_key(device_pq_seed_of(seed)).hex(),
            'giverSeed': seed.hex(), 'giverSignKey': ed_public(seed).hex(), 'otherSeed': other_seed.hex(),
            'otherSignKey': ed_public(other_seed).hex(), 'receiverSessionSecret': receiver.hex(),
            'otherReceiverSessionSecret': other_receiver.hex(), 'acct': acct.hex(), 'from': frm.hex(),
            'to': to.hex(), 'note': 'a session secret makes the session keys as a person\'s sealing secret makes '
                                    'theirs; the device signs with Ed25519 and ML-DSA-65'}
    alone = item_body(acct, frm, to, statements=[sizes.genesis(), sizes.device_add()])
    entry, writer, named_writer = entry_with_named()
    device_adds = by_id([writer, named_writer])
    full = item_body(acct, frm, to, removals=[[p1, [fill(32), fill(32)]], [p2, [fill(32)]]],
                     statements=[sizes.device_remove()], entries=[entry],
                     ends=ends_map({p1: [fill(32)], p2: [fill(32)]}, {chain: [fill(32)]}), deviceAdds=device_adds)
    ends_alone = item_body(acct, frm, to, ends=ends_map({p1: [fill(32)]}, {chain: [fill(32), fill(32)]}))
    # Statement asks for two ids the ends do not show, with ends; made of values drawn
    # above, so that the stream does not move.
    asks = item_body(acct, frm, to, asks=[[3, chain[0]], [3, chain[1]]], ends=ends_map({p1: [p2]}, {}))
    items = [item_case(name, item_signed(seed, body), acct, frm, to, value=tree(body))
             for name, body in (('statements alone', alone),
                                ('an entry with its payload and a header it names, the deviceAdd of each once; '
                                 'removals; a statement; ends', full),
                                ('ends alone', ends_alone),
                                ('two statement asks, with ends', asks))]

    def largest(n):
        return item_signed(seed, item_body(acct, frm, to, statements=[counted(n)]))
    n = MAILBOX_SIGNED_LIMIT - sizes.PQ_SIG - 200
    while len(largest(n + 1)) <= MAILBOX_SIGNED_LIMIT:
        n += 1
    big, over = largest(n), largest(n + 1)
    assert len(big) == MAILBOX_SIGNED_LIMIT and len(over) == MAILBOX_SIGNED_LIMIT + 1
    assert 1 + SEAL_OVERHEAD + sizes.padded(len(big)) <= OBJECT_LIMIT < 1 + SEAL_OVERHEAD + sizes.padded(len(over))
    sized = [{'name': name, 'statementLength': length, 'signedSize': len(b), 'paddedSize': sizes.padded(len(b)),
              'sealedSize': 1 + SEAL_OVERHEAD + sizes.padded(len(b)), 'head': b[:64].hex(),
              'prefixSha256': hashlib.sha256(b[:-sizes.PQ_SIG]).hexdigest(), 'made': made}
             for name, length, b, made in (('the largest: one statement that fills it', n, big, True),
                                          ('one byte too large: the signed object pads to 262,144', n + 1, over,
                                           False))]
    small = item_body(acct, frm, to, names=[sizes.name_record()])   # what the refusals hold: a name record
    small_body, signature = cbor.decode(item_signed(seed, small))
    bad_padding = bytearray(pad(item_signed(seed, small)))
    bad_padding[-1] = 1
    refused = [
        {'why': 'a first byte of another format', 'refusal': 'OtherFormat', 'format': 2,
         'item': (b'\x02' + fill(SEAL_OVERHEAD + 256)).hex()},
        {'why': 'one byte too large', 'refusal': 'TooLarge', 'itemSize': OBJECT_LIMIT + 1,
         'note': 'the first byte 01, then zeros'},
        {'why': 'no bytes', 'refusal': 'Malformed', 'item': ''},
        item_case('a seal for another receiver', item_signed(seed, small), acct, frm, to, refusal='SealDoesNotOpen',
                  sealTo='otherReceiverSessionSecret'),
        item_case('a seal under the context of another giver', item_signed(seed, small), acct, stranger, to,
                  refusal='SealDoesNotOpen', note='sealed under acct ‖ another from ‖ to, opened as from the giver'),
        item_case('padding that is not zeros', item_signed(seed, small), acct, frm, to, refusal='Malformed',
                  padded=bytes(bad_padding).hex()),
        item_case('from that is not the seal\'s', item_signed(seed, item_body(acct, stranger, to,
                                                                           names=[sizes.name_record()])),
                  acct, frm, to, refusal='NotThisPair', field='from'),
        item_case('to that is not the seal\'s', item_signed(seed, item_body(acct, frm, stranger,
                                                                         names=[sizes.name_record()])),
                  acct, frm, to, refusal='NotThisPair', field='to'),
        item_case('acct that is not the seal\'s', item_signed(seed, item_body(stranger, frm, to,
                                                                           names=[sizes.name_record()])),
                  acct, frm, to, refusal='NotThisPair', field='acct'),
        item_case('Ed25519 alone', cbor.encode([small_body, signature[:64]]), acct, frm, to, refusal='Malformed'),
        item_case('wrong Ed25519 half', cbor.encode([small_body, bytes(64) + signature[64:]]),
                  acct, frm, to, refusal='BadSignature'),
        item_case('wrong ML-DSA half', cbor.encode([small_body, signature[:64] + bytes(sizes.PQ_SIG)]),
                  acct, frm, to, refusal='BadSignature'),
        item_case('a signature by another key', item_signed(other_seed, small), acct, frm, to, refusal='BadSignature'),
        item_case('an even key no build knows', item_signed(seed, {**small, 16: 1}), acct, frm, to,
                  refusal='Malformed'),
        item_case('v of 2 behind a first byte of 1', item_signed(seed, {**small, 1: 2}), acct, frm, to,
                  refusal='Malformed'),
        item_case('ends that name nothing', item_signed(seed, {**small, 12: {}}), acct, frm, to, refusal='Malformed'),
        item_case('an empty list of entries', item_signed(seed, {**small, 7: []}), acct, frm, to, refusal='Malformed'),
        item_case('a row of removals with no ids', item_signed(seed, {**small, 5: [[p1, []]]}), acct, frm, to,
                  refusal='Malformed'),
        item_case('a statement ask whose id is 31 bytes', item_signed(seed, {**small, 9: [[3, p1[:31]]]}), acct, frm,
                  to, refusal='Malformed'),
        item_case('an unknown ask with a short id', item_signed(seed, {**small, 9: [[4, p1[:31]]]}), acct, frm,
                  to, refusal='Malformed'),
        item_case('two signatures', cbor.encode(cbor.decode(item_signed(seed, small)) + [fill(64)]), acct, frm, to,
                  refusal='Malformed'),
        item_case('a deviceAdd that no header names', item_signed(seed, item_body(
            acct, frm, to, entries=[{1: entry[1]}], deviceAdds=device_adds)), acct, frm, to, refusal='Malformed'),
        item_case('a deviceAdd twice', item_signed(seed, item_body(
            acct, frm, to, entries=[entry], deviceAdds=device_adds[:1] + device_adds)), acct, frm, to,
            refusal='Malformed'),
        item_case('a named header whose deviceAdd the item does not carry', item_signed(seed, item_body(
            acct, frm, to, entries=[entry], deviceAdds=[writer])), acct, frm, to, refusal='Malformed'),
    ]
    refused = [{('why' if k == 'name' else k): v for k, v in case.items()} for case in refused]
    ignored = [item_case('an odd key no build knows: 13, which only a session\'s Bundle message has',
                         item_signed(seed, {**small, 13: True}), acct, frm, to, without=item_signed(seed, small).hex(),
                         note='an odd key is ignored: the item reads as `without`, the same body without '
                              'the key, and its signature still covers the key')]
    ignored.append(item_case('an unknown ask beside two statement asks',
                             item_signed(seed, {**asks, 9: [asks[9][0], [4, p1], asks[9][1]]}), acct, frm, to,
                             without=item_signed(seed, asks).hex(),
                             note='The signature covers all three rows. Only the two statement asks are read.'))
    small_signed = item_signed(seed, small)
    # Independently seal the item to the device keys derived from the vector's session secret.
    seal = seal_case('mailbox item', 'mailbox', acct + frm + to, pad(small_signed), receiver)
    sealed_item = '01' + seal['sealed']
    assert len(sealed_item) // 2 == 1 + SEAL_OVERHEAD + sizes.padded(len(small_signed)) and sealed_item[:2] == '01'
    sealed = [{'name': 'a name record\'s item, independently sealed', 'item': sealed_item,
               'signed': small_signed.hex(), 'context': (acct + frm + to).hex(),
               'note': 'opened with receiverSessionSecret under "mailbox" and the context, and unpadded, it is `signed`'}]
    return {'keys': keys, 'items': items, 'sized': sized, 'refused': refused, 'ignored': ignored, 'sealed': sealed}


# ---------------------------------------------------------------------------- flow 2's signature


def join():
    """Flow 2, message 2:
    sig = PSign(new signing key, "sig/join", acct || hh || signKey || sealKey || kit || pqSignKey).

    Made after the mailbox, so that nothing above changes. The signature is real: Ed25519 by the seed the file gives,
    then ML-DSA-65 by the key pair of that seed, deterministic (see `ml_dsa_65_sign`). `pqSignKey` is real too. The
    sealing key and the kit are filler of the right length: the signature covers them as bytes.
    """
    seed, acct, hh, kit = fill(32), fill(32), fill(32), fill(32)
    seal_key = fill(1600)
    sign_key, pq_sign_key = ed_public(seed), pq_sign_key_of(seed)
    signed = acct + hh + sign_key + seal_key + kit + pq_sign_key
    sig = p_sign(seed, 'sig/join', signed)
    other_hh = fill(32)
    return {'signingSeed': seed.hex(), 'acct': acct.hex(), 'hh': hh.hex(), 'signKey': sign_key.hex(),
            'sealKey': seal_key.hex(), 'kit': kit.hex(), 'pqSignKey': pq_sign_key.hex(), 'signed': signed.hex(),
            'sig': sig.hex(), 'message': cbor.encode([2, sign_key, seal_key, kit, pq_sign_key, sig]).hex(),
            'otherHh': other_hh.hex(),
            'note': 'the signature checks under signKey and pqSignKey over `signed`, and not over the same bytes with '
                    'otherHh'}


# ---------------------------------------------------------------------------- post-quantum

# OpenSSL derives the fixture keys independently of the native library's AWS-LC implementation.
# The values of this section come from a stream of their own, so that the native library's and the app's tests that
# quote them do not move when something above changes.

_pq_count = [0]


def pq_fill(n):
    """n bytes of the stream of this section: SHA-256 of a counter, joined."""
    out = b''
    while len(out) < n:
        out += hashlib.sha256(b'pq-vectors' + _pq_count[0].to_bytes(8, 'big')).digest()
        _pq_count[0] += 1
    return out[:n]


def pq_seed_of(seed):
    """xi = KDF(signing seed, "person/sign-mldsa", "", 32): the seed of the person's ML-DSA-65 key pair."""
    return kdf(seed, 'person/sign-mldsa', b'', 32)


def device_pq_seed_of(seed):
    """xi = KDF(device signing seed, "device/sign-mldsa", "", 32): the seed of a device's ML-DSA-65 key pair."""
    return kdf(seed, 'device/sign-mldsa', b'', 32)


def kit_pq_seed_of(code):
    """xi = KDF(code, "kit/sign-mldsa", "", 32): the seed of the kit's ML-DSA-65 key pair."""
    return kdf(code, 'kit/sign-mldsa', b'', 32)


def pq_sign_key_of(seed):
    """The person's `pqSignKey`, of their signing seed."""
    return openssl_public_key(pq_seed_of(seed))


OPENSSL = os.environ.get('OPENSSL', 'openssl')


def write_ml_dsa_key(xi, path):
    """Write the ML-DSA-65 fixture key for seed xi using OpenSSL."""
    assert len(xi) == 32
    subprocess.run([OPENSSL, 'genpkey', '-algorithm', 'ML-DSA-65', '-pkeyopt', 'hexseed:' + xi.hex(), '-out', path],
                   check=True, capture_output=True)


def openssl_public_key(xi):
    """ML-DSA-65 public key from the fixed 32-byte seed xi."""
    with tempfile.TemporaryDirectory() as directory:
        key, der = os.path.join(directory, 'key.pem'), os.path.join(directory, 'pub.der')
        write_ml_dsa_key(xi, key)
        subprocess.run([OPENSSL, 'pkey', '-in', key, '-pubout', '-outform', 'DER', '-out', der], check=True,
                       capture_output=True)
        with open(der, 'rb') as f:
            return f.read()[-sizes.PQ_PUB:]


def ml_dsa_65_sign(xi, message):
    """ML-DSA-65's deterministic signature of message (FIPS 204, Algorithm 2 with rnd of zeros, an empty context) by
    the key pair of xi. The app uses hedged signatures, so the bytes can differ and still verify."""
    with tempfile.TemporaryDirectory() as directory:
        key, data, sig = (os.path.join(directory, name) for name in ('key.pem', 'message', 'sig'))
        with open(data, 'wb') as f:
            f.write(message)
        write_ml_dsa_key(xi, key)
        subprocess.run([OPENSSL, 'pkeyutl', '-sign', '-inkey', key, '-rawin', '-in', data,
                        '-pkeyopt', 'deterministic:1', '-out', sig], check=True, capture_output=True)
        with open(sig, 'rb') as f:
            out = f.read()
    assert len(out) == sizes.PQ_SIG
    return out


def p_sign(seed, label_name, data, pq_seed=pq_seed_of):
    """PSign(key, label, data): the Ed25519 signature of label || 0x00 || data, then the ML-DSA-65 one of those bytes
    and the Ed25519 signature. A person's ML-DSA-65 key is of pq_seed_of(seed), a device's of
    device_pq_seed_of(seed)."""
    message = label(label_name) + data
    classical = ed_sign(seed, message)
    return classical + ml_dsa_65_sign(pq_seed(seed), message + classical)


def pq_keys():
    """Seeds to a person's ML-DSA-65 public keys. The first is a seed of zeros; the last gives xi directly, to check
    the key generation alone."""
    out = []
    for name, seed in (('zero seed', bytes(32)), ('seed 1', pq_fill(32)), ('seed 2', pq_fill(32))):
        xi = pq_seed_of(seed)
        pk = openssl_public_key(xi)
        out.append({'name': name, 'signingSeed': seed.hex(), 'xi': xi.hex(), 'publicKey': pk.hex(),
                    'publicKeySha256': hashlib.sha256(pk).hexdigest(), 'signKey': ed_public(seed).hex()})
    xi = bytes(range(32))
    pk = openssl_public_key(xi)
    out.append({'name': 'key generation alone', 'xi': xi.hex(), 'publicKey': pk.hex(),
                'publicKeySha256': hashlib.sha256(pk).hexdigest()})
    return out


def pq_statement(body, seed):
    b = cbor.encode(body)
    return cbor.encode([b, p_sign(seed, 'sig/statement', b)])


def pq_signed_case(name, b, **extra):
    case = signed_object(name, b, 'id/statement')
    case.update(extra)
    return case


def pq_statements():
    """A `genesis` and a `personAdd` with `pqSignKey` under key 30, both signed with PSign for real; what is
    refused; and statements that do not check: a half that is wrong, and halves that are each valid but do not belong
    together."""
    host_seed, guest_seed = pq_fill(32), pq_fill(32)
    host_pq, guest_pq = pq_sign_key_of(host_seed), pq_sign_key_of(guest_seed)
    genesis_body = {1: 1, 2: sizes.GENESIS, 5: 1, 10: 2, 11: ed_public(host_seed), 12: pq_fill(sizes.SEAL_PUB),
                    13: pq_fill(32), 14: 1, 15: pq_fill(32), 30: host_pq}
    genesis = pq_statement(genesis_body, host_seed)
    acct = H('id/statement', genesis)
    add_body = {1: 1, 2: sizes.PERSON_ADD, 3: acct, 4: acct, 5: 2, 6: [acct], 11: ed_public(guest_seed),
                12: pq_fill(sizes.SEAL_PUB), 13: pq_fill(32), 15: pq_fill(32), 30: guest_pq}
    person_add = pq_statement(add_body, host_seed)
    accepted = [
        pq_signed_case('genesis', genesis, signingSeed=host_seed.hex()),
        pq_signed_case('personAdd', person_add, signingSeed=host_seed.hex(), personSeed=guest_seed.hex()),
    ]
    without = dict(genesis_body)
    del without[30]
    short = {**genesis_body, 30: host_pq[:-1]}
    as_text = {**add_body, 30: host_pq[:32].hex()}
    body = cbor.decode(genesis)[0]
    ed_only = cbor.encode([body, ed_sign(host_seed, label('sig/statement') + body)])
    refused = [
        {'name': 'genesis without pqSignKey', 'why': 'malformed: a required field is missing',
         'hex': pq_statement(without, host_seed).hex()},
        {'name': 'genesis with a pqSignKey of 1,951 bytes', 'why': 'malformed: a field of the wrong type',
         'hex': pq_statement(short, host_seed).hex()},
        {'name': 'personAdd with pqSignKey as text', 'why': 'malformed: a field of the wrong type',
         'hex': pq_statement(as_text, host_seed).hex()},
        {'name': 'genesis signed with Ed25519 alone', 'why': 'malformed: sig is not 3,373 bytes',
         'hex': ed_only.hex()},
    ]
    sig = bytearray(cbor.decode(genesis)[1])
    sig[sizes.SIG + 100] ^= 1
    pq_broken = cbor.encode([body, bytes(sig)])
    sig = bytearray(cbor.decode(genesis)[1])
    sig[10] ^= 1
    ed_broken = cbor.encode([body, bytes(sig)])
    message = label('sig/statement') + body
    good = cbor.decode(genesis)[1]
    apart = ed_sign(host_seed, message) + ml_dsa_65_sign(pq_seed_of(host_seed), message)
    unchecked = [
        {'name': 'genesis whose ML-DSA-65 half does not check', 'hex': pq_broken.hex()},
        {'name': 'genesis whose Ed25519 half does not check', 'hex': ed_broken.hex()},
        {'name': 'genesis whose ML-DSA-65 half does not cover the Ed25519 one', 'hex': cbor.encode([body, apart]).hex()},
    ]
    # Whoever breaks Ed25519 can make a second valid Ed25519 half. Beside the ML-DSA-65 half of the first it must not
    # check, or the statement would come back under an id that no removal names.
    again = ed_sign(host_seed, message, hashlib.sha256(b'pq-vectors/another nonce').digest())
    assert again != good[:sizes.SIG]
    remade = cbor.encode([body, again + good[sizes.SIG:]])
    replaced = {'name': 'genesis whose Ed25519 half was made again', 'hex': remade.hex(),
                'id': H('id/statement', remade).hex(),
                'note': 'the Ed25519 half is valid, and the ML-DSA-65 half is that of the accepted genesis; the whole '
                        'must not check'}
    # Flow 1 and recovery: the seed handed over must give the statement's signKey and pqSignKey both.
    other = pq_fill(32)
    mismatch = {'name': 'a seed whose pqSignKey is another', 'statement': person_add.hex(),
                'signingSeed': guest_seed.hex(), 'otherSeed': other.hex(),
                'note': 'the person\'s seed gives the statement\'s signKey and pqSignKey; the other seed gives neither'}
    return {'accepted': accepted, 'refused': refused, 'unchecked': unchecked, 'replacedEd25519': replaced,
            'seedCheck': mismatch}


def pq_device_keys():
    """A device's `pqSignKey`, of its signing seed. The same seed as a person's would give another key: `personXi`
    is what the person's label makes of it."""
    out = []
    for name, seed in (('zero seed', bytes(32)), ('seed 1', pq_fill(32))):
        xi = device_pq_seed_of(seed)
        pk = openssl_public_key(xi)
        out.append({'name': name, 'signingSeed': seed.hex(), 'xi': xi.hex(), 'publicKey': pk.hex(),
                    'publicKeySha256': hashlib.sha256(pk).hexdigest(), 'signKey': ed_public(seed).hex(),
                    'personXi': pq_seed_of(seed).hex()})
    return out


def pq_kits():
    """The kit's commitment: kit = H("kit-key", the kit's Ed25519 public key || its ML-DSA-65 public
    key), both made of the code."""
    out = []
    for name, code in (('a code of zeros', bytes(32)), ('code 1', pq_fill(32))):
        seed, xi = kdf(code, 'kit/sign', b'', 32), kit_pq_seed_of(code)
        sign_key, pq_key = ed_public(seed), openssl_public_key(xi)
        out.append({'name': name, 'code': code.hex(), 'paper': kit_paper(code), 'signingSeed': seed.hex(),
                    'signKey': sign_key.hex(), 'xi': xi.hex(), 'pqSignKey': pq_key.hex(),
                    'kit': H('kit-key', sign_key + pq_key).hex()})
    return out


def device_add_statement(body, device_seed, person_seed, device_sig=None):
    """[body, deviceSig, sig]: deviceSig = PSign(device, "sig/device-add", body), with the device's own ML-DSA-65 key;
    sig = PSign(person, "sig/device-add-person", body || deviceSig)."""
    b = cbor.encode(body)
    if device_sig is None:
        device_sig = p_sign(device_seed, 'sig/device-add', b, device_pq_seed_of)
    return cbor.encode([b, device_sig, p_sign(person_seed, 'sig/device-add-person', b + device_sig)])


def pq_device_adds():
    """A `deviceAdd` of a host's device under a real `genesis`: `deviceSig` PSign by the device's Ed25519 key and
    its ML-DSA-65 key, `sig` PSign by the person's. What is refused, and what does not check. In `unchecked`, `device`
    and `person` say whether each signature checks."""
    host_seed, device_seed = pq_fill(32), pq_fill(32)
    genesis_body = {1: 1, 2: sizes.GENESIS, 5: 1, 10: 2, 11: ed_public(host_seed), 12: pq_fill(sizes.SEAL_PUB),
                    13: pq_fill(32), 14: 1, 15: pq_fill(32), 30: pq_sign_key_of(host_seed)}
    genesis = pq_statement(genesis_body, host_seed)
    acct = H('id/statement', genesis)
    device_xi = device_pq_seed_of(device_seed)
    device_pq = openssl_public_key(device_xi)
    body = {1: 1, 2: sizes.DEVICE_ADD, 3: acct, 4: acct, 5: 2, 6: [acct], 11: ed_public(device_seed),
            26: pq_fill(sizes.SEAL_PUB), 27: 'Laptop', 29: 'macOS', 30: device_pq}
    device_add = device_add_statement(body, device_seed, host_seed)
    accepted = [pq_signed_case('deviceAdd of the host\'s device', device_add, personSeed=host_seed.hex(),
                               deviceSeed=device_seed.hex(), deviceXi=device_xi.hex())]
    without = dict(body)
    del without[30]
    short = {**body, 30: device_pq[:-1]}
    b = cbor.encode(body)
    message = label('sig/device-add') + b
    ed_alone = ed_sign(device_seed, message)
    refused = [
        {'name': 'deviceAdd without pqSignKey', 'why': 'malformed: a required field is missing',
         'hex': device_add_statement(without, device_seed, host_seed).hex()},
        {'name': 'deviceAdd with a pqSignKey of 1,951 bytes', 'why': 'malformed: a field of the wrong type',
         'hex': device_add_statement(short, device_seed, host_seed).hex()},
        {'name': 'deviceAdd whose deviceSig is Ed25519 alone', 'why': 'malformed: deviceSig is not 3,373 bytes',
         'hex': device_add_statement(body, device_seed, host_seed, ed_alone).hex()},
    ]
    # Each ML-DSA-65 half covers the Ed25519 half beside it, so that only the wrong key is refused.
    host_ed = ed_sign(host_seed, message)
    other_pq = ed_alone + ml_dsa_65_sign(pq_seed_of(host_seed), message + ed_alone)
    other_ed = host_ed + ml_dsa_65_sign(device_xi, message + host_ed)
    good = cbor.decode(device_add)
    sig = bytearray(good[2])
    sig[sizes.SIG + 100] ^= 1
    unchecked = [
        {'name': 'deviceSig whose ML-DSA-65 half is by the person\'s key, not the device\'s', 'device': False,
         'person': True, 'hex': device_add_statement(body, device_seed, host_seed, other_pq).hex()},
        {'name': 'deviceSig whose Ed25519 half is by the person\'s key, not the device\'s', 'device': False,
         'person': True, 'hex': device_add_statement(body, device_seed, host_seed, other_ed).hex()},
        {'name': 'sig whose ML-DSA-65 half does not check', 'device': True, 'person': False,
         'hex': cbor.encode([good[0], good[1], bytes(sig)]).hex()},
    ]
    return {'genesis': genesis.hex(), 'acct': acct.hex(), 'accepted': accepted, 'refused': refused,
            'unchecked': unchecked}



# XChaCha20-Poly1305: RFC 8439 sections 2.1 to 2.8, and HChaCha20 of draft-irtf-cfrg-xchacha-03.

def _chacha_rounds(state):
    def rotl(v, c):
        return ((v << c) & 0xffffffff) | (v >> (32 - c))

    def quarter(x, a, b, c, d):
        x[a] = (x[a] + x[b]) & 0xffffffff
        x[d] = rotl(x[d] ^ x[a], 16)
        x[c] = (x[c] + x[d]) & 0xffffffff
        x[b] = rotl(x[b] ^ x[c], 12)
        x[a] = (x[a] + x[b]) & 0xffffffff
        x[d] = rotl(x[d] ^ x[a], 8)
        x[c] = (x[c] + x[d]) & 0xffffffff
        x[b] = rotl(x[b] ^ x[c], 7)

    x = list(state)
    for _ in range(10):
        quarter(x, 0, 4, 8, 12)
        quarter(x, 1, 5, 9, 13)
        quarter(x, 2, 6, 10, 14)
        quarter(x, 3, 7, 11, 15)
        quarter(x, 0, 5, 10, 15)
        quarter(x, 1, 6, 11, 12)
        quarter(x, 2, 7, 8, 13)
        quarter(x, 3, 4, 9, 14)
    return x


def _words(b):
    return [int.from_bytes(b[i:i + 4], 'little') for i in range(0, len(b), 4)]


_SIGMA = _words(b'expand 32-byte k')


def chacha20_block(key, counter, nonce):
    state = _SIGMA + _words(key) + [counter] + _words(nonce)
    out = _chacha_rounds(state)
    return b''.join(((a + b) & 0xffffffff).to_bytes(4, 'little') for a, b in zip(out, state))


def hchacha20(key, nonce16):
    out = _chacha_rounds(_SIGMA + _words(key) + _words(nonce16))
    return b''.join(w.to_bytes(4, 'little') for w in out[:4] + out[12:])


def chacha20_xor(key, counter, nonce, data):
    out = bytearray()
    for i in range(0, len(data), 64):
        block = chacha20_block(key, counter + i // 64, nonce)
        out += bytes(a ^ b for a, b in zip(data[i:i + 64], block))
    return bytes(out)


def poly1305(key, message):
    r = int.from_bytes(key[:16], 'little') & 0x0ffffffc0ffffffc0ffffffc0fffffff
    s, p, acc = int.from_bytes(key[16:], 'little'), (1 << 130) - 5, 0
    for i in range(0, len(message), 16):
        acc = (acc + int.from_bytes(message[i:i + 16] + b'\x01', 'little')) * r % p
    return ((acc + s) & ((1 << 128) - 1)).to_bytes(16, 'little')


def xchacha20_poly1305_seal(key, nonce, aad, plaintext):
    subkey, inner = hchacha20(key, nonce[:16]), b'\x00' * 4 + nonce[16:]
    one_time = chacha20_block(subkey, 0, inner)[:32]
    ciphertext = chacha20_xor(subkey, 1, inner, plaintext)

    def pad(b):
        return b + b'\x00' * (-len(b) % 16)

    mac = pad(aad) + pad(ciphertext) + len(aad).to_bytes(8, 'little') + len(ciphertext).to_bytes(8, 'little')
    return ciphertext + poly1305(one_time, mac)


def _check_xchacha20_poly1305():
    """draft-irtf-cfrg-xchacha-03, appendix A.3.1."""
    plaintext = (b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, "
                 b"sunscreen would be it.")
    sealed = xchacha20_poly1305_seal(bytes(range(0x80, 0xa0)), bytes(range(0x40, 0x58)),
                                     bytes.fromhex('50515253c0c1c2c3c4c5c6c7'), plaintext)
    assert sealed[:16].hex() == 'bd6d179d3e83d43b9576579493c0e939' and sealed[-16:].hex() == \
        'c0875924c1c7987947deafd8780acf49'


def ml_kem_1024_encaps(seed, m):
    """The encapsulation key of the ML-KEM-1024 key pair of seed (d || z), and Encaps_internal(ek, m): the ciphertext
    and the shared secret, from OpenSSL."""
    with tempfile.TemporaryDirectory() as directory:
        dk, ek, ek_der, ct, ss = (os.path.join(directory, name) for name in ('dk.pem', 'ek.pem', 'ek.der', 'ct', 'ss'))
        subprocess.run([OPENSSL, 'genpkey', '-algorithm', 'ML-KEM-1024', '-pkeyopt', 'hexseed:' + seed.hex(),
                        '-out', dk], check=True, capture_output=True)
        subprocess.run([OPENSSL, 'pkey', '-in', dk, '-pubout', '-out', ek], check=True, capture_output=True)
        subprocess.run([OPENSSL, 'pkey', '-in', dk, '-pubout', '-outform', 'DER', '-out', ek_der], check=True,
                       capture_output=True)
        subprocess.run([OPENSSL, 'pkeyutl', '-encap', '-pubin', '-inkey', ek, '-pkeyopt', 'hexikme:' + m.hex(),
                        '-out', ct, '-secret', ss], check=True, capture_output=True)
        with open(ek_der, 'rb') as f:
            public = f.read()[-sizes.KEM_PUB:]
        with open(ct, 'rb') as f:
            ciphertext = f.read()
        with open(ss, 'rb') as f:
            secret = f.read()
    assert (len(public), len(ciphertext), len(secret)) == (sizes.KEM_PUB, sizes.KEM_CT, 32)
    return public, ciphertext, secret


def seal_case(name, use, context, plaintext, receiver=None):
    """Seal(X || M, use, context, plaintext) with everything that would be random drawn from name."""
    def fixed(part, n):
        return hashlib.sha256(('seal vectors/' + name + '/' + part).encode()).digest()[:n]

    x, kem_seed, e, m = fixed('x', 32), fixed('d', 32) + fixed('z', 32), fixed('e', 32), fixed('m', 32)
    if receiver is not None:
        x = kdf(receiver, 'person/seal-x25519', b'', 32)
        kem_seed = kdf(receiver, 'person/seal-mlkem', b'', 64)
    base = (9).to_bytes(32, 'little')
    big_x, big_e = x25519(x, base), x25519(e, base)
    sx = x25519(e, big_x)
    assert sx != bytes(32)
    big_m, c, sm = ml_kem_1024_encaps(kem_seed, m)
    use_label = (sizes.P + use).encode()
    k = kdf(sm + sx, 'seal', H('seal/keys', big_e + c + big_x + big_m) + use_label + b'\x00' + context, 32)
    sealed = big_e + c + xchacha20_poly1305_seal(k, bytes(sizes.NONCE), use_label + b'\x00' + context, plaintext)
    assert len(sealed) == len(plaintext) + sizes.SEAL_OVERHEAD
    return {'name': name, 'x25519Private': x.hex(), 'mlKemSeed': kem_seed.hex(), 'publicKey': (big_x + big_m).hex(),
            'label': use_label.decode(), 'context': context.hex(), 'ephemeral': e.hex(), 'm': m.hex(),
            'plaintext': plaintext.hex(), 'sealed': sealed.hex()}


def seal_vectors():
    _check_xchacha20_poly1305()
    return [
        seal_case('a keybox', 'keybox', bytes(range(64)), bytes(range(32)) * 3),
        seal_case('an empty plaintext', 'mailbox', b'', b''),
    ]


def main():
    doc = {'format': 1, 'prefix': sizes.P, 'note': __doc__.split('\n\n')[1].replace('\n', ' '),
           'encoding': encoding(), 'derived': derived(), 'signed': objects(), 'plain': plain(), 'session': session()}
    doc['mailbox'] = mailbox()
    doc['session']['pairing']['join'] = join()
    seed = hashlib.sha256(b'session proof device').digest()
    hh = hashlib.sha256(b'session proof transcript').digest()
    doc['session']['proofs'] = {
        'seed': seed.hex(), 'hh': hh.hex(),
        'initiator': p_sign(seed, 'sig/session-initiator', hh, device_pq_seed_of).hex(),
        'responder': p_sign(seed, 'sig/session-responder', hh, device_pq_seed_of).hex(),
    }
    doc['pq'] = {'mldsa65Keys': pq_keys(), 'statements': pq_statements(), 'deviceKeys': pq_device_keys(),
                 'kits': pq_kits(), 'deviceAdds': pq_device_adds()}
    doc['seal'] = seal_vectors()
    path = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'vectors.json')
    with open(path, 'w', encoding='utf-8') as f:
        json.dump(doc, f, ensure_ascii=False, indent=1, sort_keys=True)
        f.write('\n')
    print('vectors.json: %d encodings accepted, %d refused, %d derived values, %d signed objects, %d plain objects, %d bytes'
          % (len(doc['encoding']['accepted']), len(doc['encoding']['refused']), len(doc['derived']), len(doc['signed']),
             len(doc['plain']), os.path.getsize(path)))
    ses = doc['session']
    print('session and pairing: %d framings, %d frame sequences refused, %d messages, %d messages refused, %d codes, '
          '%d codes refused, %d prologues'
          % (len(ses['frames']['whole']) + 1, len(ses['frames']['refused']), len(ses['messages']),
             len(ses['refusedMessages']), len(ses['codes']['accepted']), len(ses['codes']['refused']),
             len(ses['pairing']['prologues'])))
    mail = doc['mailbox']
    print('mailbox: %d items, %d sized, %d refused, %d sealed' % (len(mail['items']), len(mail['sized']),
                                                                 len(mail['refused']), len(mail['sealed'])))
    pq = doc['pq']
    print('pq: %d person keys, %d device keys, %d kits; statements %d accepted, %d refused, %d unchecked; deviceAdds %d '
          'accepted, %d refused, %d unchecked'
          % (len(pq['mldsa65Keys']), len(pq['deviceKeys']), len(pq['kits']), len(pq['statements']['accepted']),
             len(pq['statements']['refused']), len(pq['statements']['unchecked']), len(pq['deviceAdds']['accepted']),
             len(pq['deviceAdds']['refused']), len(pq['deviceAdds']['unchecked'])))


if __name__ == '__main__':
    main()
