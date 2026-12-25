"""sizes.py - encodes each object of format 1 as the specification lays it out, and prints its size.

Run: python3 -I -B sizes.py
Signatures, public keys and ciphertexts are random bytes of the right length: this checks the layouts, the sizes and
the limits that follow from them, not the cryptography. The hash and the key derivation are real (SHA-256, HKDF).
"""
import hashlib
import hmac
import os
import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # python3 -I leaves it out
import cbor

ID, SIG, SIGN_PUB, X_PUB, KEM_PUB, KEM_CT, TAG, NONCE = 32, 64, 32, 32, 1568, 1568, 16, 24
PQ_SIG, PQ_PUB = 3309, 1952                 # ML-DSA-65: a signature and a public key
PERSON_SIG = SIG + PQ_SIG                   # PSign: Ed25519, then ML-DSA-65
SEAL_PUB = X_PUB + KEM_PUB                  # a person's sealKey and a device's sessionKey
SEAL_OVERHEAD = X_PUB + KEM_CT + TAG        # what sealing to such a key adds to a plaintext
LIMIT = 256 * 1024
P = 'kg-native/v1/'

GENESIS, SETTINGS, PERSON_ADD, PERSON_REMOVE, RENAME, CREATE, GRANT, REVOKE, REKEY, PURGE, COLLECTION_DELETE, \
    DEVICE_ADD, DEVICE_REMOVE, DEVICE_CUT = range(1, 15)


def rnd(n):
    return os.urandom(n)


def H(label, data):
    return hashlib.sha256((P + label).encode() + b'\x00' + data).digest()


def kdf(key, label, context, length):
    """HKDF-SHA256 with an empty salt; info = label, 0x00, context."""
    prk = hmac.new(b'\x00' * 32, key, hashlib.sha256).digest()
    info, out, t, i = (P + label).encode() + b'\x00' + context, b'', b'', 1
    while len(out) < length:
        t = hmac.new(prk, t + info + bytes([i]), hashlib.sha256).digest()
        out, i = out + t, i + 1
    return out[:length]


def pq_filler(data, n):
    """n bytes of filler for an ML-DSA-65 value, from data and nothing drawn, so that rnd's stream stays as it was."""
    return hashlib.shake_256(b'pq-filler' + data).digest(n)


def signed(body, sigs=1, person=True):
    """[body, sig, ...]: every signature an Ed25519 one of 64 bytes; with `person`, each is PSign's, the Ed25519 one
    followed by ML-DSA-65 filler of the body: a statement's `sig`, and a `deviceAdd`'s `deviceSig` too."""
    b = cbor.encode(body)
    out = [rnd(SIG) for _ in range(sigs)]
    if person:
        out[-1] += pq_filler(b, PQ_SIG)
        if sigs == 2:
            out[0] += pq_filler(b'device' + b, PQ_SIG)
    return cbor.encode([b] + out)


def common(kind, n=7, prev=1, genesis=False):
    b = {1: 1, 2: kind, 5: n}
    if not genesis:
        b.update({3: rnd(ID), 4: rnd(ID), 6: [rnd(ID) for _ in range(prev)]})
    return b


def bucket(size):
    """The shipped message padding: 32 bytes, steps of 32 up to 256, then four sizes for each doubling."""
    if size <= 32:
        return 32
    nxt = 1 << (size - 1).bit_length()
    step = 32 if nxt <= 256 else nxt // 8
    return (size - 1) // step * step + step


def padded(n):
    return max(256, bucket(4 + n))


def sealed(n):
    return rnd(SEAL_OVERHEAD + n)


def aead(n):
    return rnd(NONCE + n + TAG)


def keys_part(after=0, new=(), boxes=()):
    """new: (collection?, revokes named) per key; boxes: keys held, per person."""
    k = {}
    if after:
        k[1] = [rnd(ID) for _ in range(after)]
    if new:
        k[2] = [dict(([(1, rnd(ID))] if col else []) + [(2, rnd(ID))] +
                     ([(3, [rnd(ID) for _ in range(rev)])] if rev else [])) for col, rev in new]
    if boxes:
        k[3] = [{1: rnd(ID), 2: [rnd(ID) for _ in range(held)], 3: sealed(32 * held)} for held in boxes]
    return k


def cuts(chains, named=1):
    return [{1: rnd(ID), 2: rnd(ID), 3: [rnd(ID) for _ in range(named)]} for _ in range(chains)]


def genesis():
    b = common(GENESIS, n=1, genesis=True)
    b.update({10: 2, 11: rnd(SIGN_PUB), 12: rnd(SEAL_PUB), 13: rnd(ID), 14: 1, 15: rnd(ID)})
    b[30] = pq_filler(b[11], PQ_PUB)
    return signed(b)


def person_add():
    b = common(PERSON_ADD)
    b.update({11: rnd(SIGN_PUB), 12: rnd(SEAL_PUB), 13: rnd(ID), 15: rnd(ID)})
    b[30] = pq_filler(b[11], PQ_PUB)
    return signed(b)


LABEL = 'é' * 128       # the largest label: 256 bytes as UTF-8, as a name record's name
PLATFORM = 'x' * 32     # the largest platform: 32 bytes


def device_add(label=True):
    # The label and the platform are fixed text, and the device's pqSignKey filler: vectors.py draws its filler from a
    # counter, and what it draws after a deviceAdd, the mailbox's sealed item among it, must stay the same.
    b = common(DEVICE_ADD)
    b.update({11: rnd(SIGN_PUB), 26: rnd(SEAL_PUB)})
    if label:
        b.update({27: LABEL, 29: PLATFORM})
    b[30] = pq_filler(b[11], PQ_PUB)
    return signed(b, sigs=2)


def create(after=0):
    b = common(CREATE)
    b[19] = keys_part(after=after, new=[(False, 0)], boxes=[1])
    return signed(b)


def grant(keys_sealed=1):
    b = common(GRANT)
    b.update({20: rnd(ID), 16: rnd(ID), 21: 2, 19: keys_part(boxes=[keys_sealed])})
    return signed(b)


def revoke(chains=3, readers=4, after=2, revokes=1):
    b = common(REVOKE)
    b.update({22: rnd(ID), 18: cuts(chains), 19: keys_part(after=after, new=[(True, revokes)], boxes=[1] * readers)})
    return signed(b)


def person_remove(devices=3, collections=10, people_left=5, after=2, revokes=1):
    b = common(PERSON_REMOVE)
    b.update({16: rnd(ID), 17: [rnd(ID) for _ in range(devices)], 18: cuts(devices * collections),
              19: keys_part(after=after, new=[(True, revokes)] * collections, boxes=[collections] * people_left)})
    return signed(b)


def device_cut(chains=10):
    b = common(DEVICE_CUT)
    b.update({24: rnd(ID), 18: cuts(chains)})
    return signed(b)


def device_remove():
    b = common(DEVICE_REMOVE)
    b.update({24: rnd(ID), 25: True})
    return signed(b)


def purge(items=1):
    b = common(PURGE)
    b.update({20: rnd(ID), 23: [rnd(16) for _ in range(items)]})
    return signed(b)


def name_record(name='Grandmother'):
    return cbor.encode({1: rnd(16), 2: name})


PATHS = ['/login/password', '/login/passwordRevisionDate', '/login/username', '/login/totp']
UUID = '019a9f3e-1c52-7d77-9c1e-5b2a6f0d9e41'                # an element's id: a UUID of version 7
ELEMENT = ['/login/uris/' + UUID]                             # one element of a list
ELEMENT_AND_ORDER = ['/login/uris/' + UUID, '/login/uris']    # a new element in the middle of a list


def what(paths=1, replaces=1, deletes=0, names=None):
    w = {1: rnd(16), 2: 1794816000000, 3: names or PATHS[:paths]}     # a path is a JSON pointer into the item's body
    if deletes:
        w[4] = ['/login/totp'] * deletes
    if replaces:
        w[5] = [rnd(ID) for _ in range(replaces)]
    return cbor.encode(w)


def header(paths=1, replaces=1, first=False, payload=True, names=None):
    b = {1: 1, 2: rnd(ID), 3: rnd(ID), 4: rnd(ID), 6: rnd(ID), 7: aead(len(what(paths, replaces, names=names)))}
    if not first:
        b[5] = rnd(ID)
    if payload:
        b[9] = rnd(ID)
    return signed(b, person=False)


def payload(values=(('correct horse battery staple'),)):
    plain = cbor.encode({1: [['/login/password', '"%s"' % v] for v in values]})    # a value is that member's JSON
    return aead(padded(len(plain)))


def payload_element(others=4):
    # one address of a login, and the order of a list of `others` + 1 addresses
    element = '{"uri":"https://accounts.example.com/login","match":"Domain"}'
    order = '[' + ','.join('"%s"' % UUID for _ in range(others + 1)) + ']'
    plain = cbor.encode({1: [[ELEMENT_AND_ORDER[0], element], [ELEMENT_AND_ORDER[1], order]]})
    return aead(padded(len(plain)))


def kit_box():
    inner = cbor.encode({3: rnd(32), 4: rnd(32)})
    return signed({1: 1, 2: rnd(ID), 3: rnd(ID), 4: aead(len(inner))})


def person_keys():
    return sealed(len(cbor.encode({1: rnd(32), 2: rnd(32)})))


def mailbox_item(removals=20, statements=(), entries=(), device_adds=()):
    body = {1: 1, 2: rnd(ID), 3: rnd(ID), 4: rnd(ID)}
    if removals:                                            # a row with no removal, and an empty list, are left out
        body[5] = [[rnd(ID), [rnd(ID) for _ in range(removals)]]]
    if statements:
        body[6] = list(statements)
    if entries:
        body[7] = [{1: h, 2: p} for h, p in entries]
    if device_adds:                                         # each deviceAdd once in the bundle, not once per row
        body[14] = list(device_adds)
    return b'\x01' + sealed(padded(len(signed(body))))      # the format's byte, in the clear, then the seal


def blob(size):
    """A file of `size` bytes as a blob: pieces of 65,536 bytes, each with a tag of 16."""
    pieces = max(1, -(-size // 65536))
    return size + TAG * pieces


def fits(make, lo=1, hi=1 << 20):
    """The largest count for which make(count) stays within the limit."""
    while lo < hi:
        mid = (lo + hi + 1) // 2
        if len(make(mid)) <= LIMIT:
            lo = mid
        else:
            hi = mid - 1
    return lo


def selftest():
    for x in (0, 23, 24, 255, 256, 65535, 65536, 1 << 32, b'', b'\x00' * 300, 'häuser', [1, [2, b'x']],
              {1: 1, 2: [True, False], 300: {5: b'k'}}):
        assert cbor.decode(cbor.encode(x)) == x, x
    bad = {
        'an integer in a longer form': bytes.fromhex('1817'),
        'a length in a longer form': bytes.fromhex('5800'),
        'map keys out of order': bytes.fromhex('a202000100'),
        'a map key twice': bytes.fromhex('a201000100'),
        'a text key': bytes.fromhex('a1616100'),
        'a negative integer': bytes.fromhex('20'),
        'null': bytes.fromhex('f6'),
        'a float': bytes.fromhex('f93c00'),
        'a tag': bytes.fromhex('c100'),
        'an indefinite array': bytes.fromhex('9fff'),
        'trailing bytes': bytes.fromhex('0000'),
        'text that is not UTF-8': bytes.fromhex('61ff'),
    }
    for why, b in bad.items():
        try:
            cbor.decode(b)
        except cbor.Malformed:
            continue
        raise AssertionError('accepted ' + why)
    assert [padded(n) for n in (0, 200, 252, 253, 400, 1000, 5000)] == [256, 256, 256, 320, 448, 1024, 5120]
    assert blob(0) == 16 and blob(65536) == 65552 and blob(65537) == 65569
    assert blob(100 * 1024 * 1024) == 104883200
    return len(bad)


def main():
    refused = selftest()
    print('encoding: round trips, and %d malformed encodings refused' % refused)
    print()
    print('A value of the hash and of the key derivation, to compare an implementation against:')
    print('  H("id/statement", 0x01 0x02 0x03)      =', H('id/statement', bytes([1, 2, 3])).hex())
    print('  KDF(32 x 0x0b, "key/header", "ctx", 32) =', kdf(b'\x0b' * 32, 'key/header', b'ctx', 32).hex())
    print()
    rows = [
        ('genesis', genesis()),
        ('personAdd', person_add()),
        ('deviceAdd', device_add()),
        ('deviceAdd, no label or platform', device_add(label=False)),
        ('deviceRemove', device_remove()),
        ('deviceCut, 10 chains', device_cut()),
        ('create', create()),
        ('grant, one key sealed', grant()),
        ('grant, 10 keys sealed', grant(10)),
        ('revoke, 3 chains, 4 readers and the host', revoke(readers=5)),
        ('personRemove: 3 devices, 10 collections, 5 people left', person_remove()),
        ('purge, one item', purge()),
        ('name record', name_record()),
        ('recovery box', kit_box()),
        ('person keys, sealed to a new device', person_keys()),
        ('header, first of a chain, one field', header(first=True, replaces=0)),
        ('header, one field, replaces one', header()),
        ('header, 3 fields, replaces 3', header(paths=3, replaces=3)),
        ('header, delete only', header(payload=False)),
        ('header, one element of a list, replaces one', header(names=ELEMENT)),
        ('header, an element and its list\'s order, replaces 2', header(replaces=2, names=ELEMENT_AND_ORDER)),
        ('payload, an address and the order of 5', payload_element()),
        ('header of a favourite, in a private part', header(replaces=0)),
        ('payload, one short value', payload()),
        ('payload, a 2,000 byte note', payload(('x' * 2000,))),
        ('mailbox item: 20 removals named, one entry', mailbox_item(entries=[(header(), payload())])),
        ('mailbox item: 20 removals named, one entry and its deviceAdd',
         mailbox_item(entries=[(header(), payload())], device_adds=[device_add()])),
        ('mailbox item: 20 removals named, one deviceAdd', mailbox_item(statements=[device_add()])),
    ]
    for name, b in rows:
        assert len(b) <= LIMIT
        print('  %-58s %7d bytes' % (name, len(b)))
    print()
    print('Per unit, and what fits in 256 KiB:')
    per_key = (len(grant(101)) - len(grant(1))) / 100
    per_box = len(revoke(readers=2)) - len(revoke(readers=1))
    per_chain = (len(device_cut(110)) - len(device_cut(10))) / 100
    per_after = (len(revoke(after=102)) - len(revoke(after=2))) / 100
    per_named = (len(header(replaces=101)) - len(header(replaces=1))) / 100
    print('  a keybox, one person, one key                 %6d bytes' % per_box)
    print('  each further key in a keybox                  %6.1f bytes; %d keys fill a grant'
          % (per_key, fits(grant)))
    print('  a cut-off that names one entry                %6.1f bytes; %d chains fill a deviceCut'
          % (per_chain, fits(device_cut)))
    print('  a removal named in `after`                    %6.1f bytes; %d fill a statement'
          % (per_after, fits(lambda n: revoke(after=n))))
    print('  an entry named in `replaces`                  %6.1f bytes; %d fill a header'
          % (per_named, fits(lambda n: header(replaces=n))))
    print('  a removal named in a mailbox item             %6.1f bytes; %d fill an item'
          % ((len(mailbox_item(1100)) - len(mailbox_item(100))) / 1000, fits(mailbox_item)))
    inside = max(n for n in range(229000, 230000) if 1 + SEAL_OVERHEAD + padded(n) <= LIMIT)
    lone = fits(lambda n: mailbox_item(removals=0, statements=[rnd(n)]), lo=200000)
    print('  a mailbox item: the signed object inside is at most %d bytes; alone in an item, a statement of at most %d'
          % (inside, lone))
    print('  chains in a deviceCut of at most 225,500 bytes: %d'
          % fits(lambda n: device_cut(n) if len(device_cut(n)) <= 225500 else b'x' * (LIMIT + 1)))
    people, devices = 6, 3
    household = len(genesis()) + (people - 1) * len(person_add()) + people * devices * len(device_add()) \
        + 10 * len(create()) + 20 * len(grant())
    print()
    print('  a household of %d people with %d devices each, 10 collections, 20 grants: %d KiB of statements'
          % (people, devices, household // 1024))
    print('  40,000 entries: %.1f MiB of headers' % (40000 * len(header()) / 1048576))
    rows, per_bundle = 40000, 128
    print('  their deviceAdds handed over, one writer: %.1f MiB once per row; %.1f MiB once per bundle of %d rows'
          % (rows * len(device_add()) / 1048576, -(-rows // per_bundle) * len(device_add()) / 1048576, per_bundle))


if __name__ == '__main__':
    main()
