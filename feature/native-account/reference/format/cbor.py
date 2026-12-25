"""cbor.py - the subset of CBOR that format 1 allows, encoded one way only.

Allowed: unsigned integers, byte strings, text strings (UTF-8), arrays, maps whose keys are unsigned integers in
ascending order with no key twice, false and true. Every length and integer in its shortest form, no indefinite
lengths, no negative integers, no floats, no tags, no null. `decode` refuses anything else, and trailing bytes.
Python values: int, bytes, str, list, dict (int keys), bool.
"""


class Malformed(ValueError):
    pass


def _head(major, n):
    if n < 24:
        return bytes([major << 5 | n])
    for extra, size in ((24, 1), (25, 2), (26, 4), (27, 8)):
        if n < 1 << (8 * size):
            return bytes([major << 5 | extra]) + n.to_bytes(size, 'big')
    raise Malformed('integer too large')


def encode(x):
    if x is True:
        return b'\xf5'
    if x is False:
        return b'\xf4'
    if isinstance(x, int):
        if x < 0:
            raise Malformed('negative integer')
        return _head(0, x)
    if isinstance(x, (bytes, bytearray)):
        return _head(2, len(x)) + bytes(x)
    if isinstance(x, str):
        b = x.encode('utf-8')
        return _head(3, len(b)) + b
    if isinstance(x, (list, tuple)):
        return _head(4, len(x)) + b''.join(encode(y) for y in x)
    if isinstance(x, dict):
        out = [_head(5, len(x))]
        for k in sorted(x):
            if isinstance(k, bool) or not isinstance(k, int) or k < 0:
                raise Malformed('map key is not an unsigned integer')
            out.append(_head(0, k) + encode(x[k]))
        return b''.join(out)
    raise Malformed('type not allowed: %r' % type(x))


def _item(b, i, depth):
    if depth > 16:
        raise Malformed('nested too deep')
    if i >= len(b):
        raise Malformed('truncated')
    major, info = b[i] >> 5, b[i] & 31
    i += 1
    if major == 7:
        if info == 20:
            return False, i
        if info == 21:
            return True, i
        raise Malformed('simple value or float not allowed')
    if major in (1, 6):
        raise Malformed('negative integer or tag not allowed')
    if info < 24:
        n = info
    elif info in (24, 25, 26, 27):
        size = 1 << (info - 24)
        if i + size > len(b):
            raise Malformed('truncated')
        n = int.from_bytes(b[i:i + size], 'big')
        i += size
        if n < 24 or (size > 1 and n < 1 << (8 * (size // 2))):
            raise Malformed('not the shortest form')
    else:
        raise Malformed('indefinite length or reserved')
    if major == 0:
        return n, i
    if major in (2, 3):
        if i + n > len(b):
            raise Malformed('truncated')
        raw = bytes(b[i:i + n])
        if major == 2:
            return raw, i + n
        try:
            return raw.decode('utf-8'), i + n
        except UnicodeDecodeError:
            raise Malformed('text is not UTF-8')
    if major == 4:
        out = []
        for _ in range(n):
            y, i = _item(b, i, depth + 1)
            out.append(y)
        return out, i
    out, last = {}, -1
    for _ in range(n):
        if i >= len(b) or b[i] >> 5 != 0:
            raise Malformed('map key is not an unsigned integer')
        k, i = _item(b, i, depth + 1)
        if k <= last:
            raise Malformed('map keys not ascending')
        last = k
        out[k], i = _item(b, i, depth + 1)
    return out, i


def decode(b):
    x, i = _item(b, 0, 0)
    if i != len(b):
        raise Malformed('trailing bytes')
    return x
