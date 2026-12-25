"""Export account histories to JSON in traces/ for independent replay.

The exporter observes objects, device state and actions through hooks on the model and its test drivers.
It does not populate the device view cache (Device._v). The model must make the same decisions with
or without the hooks. replay.py verifies that each trace contains all the information needed to replay it.

Run python3 -I -B export.py for every suite. To export one suite, append cex, run, mail, copies or private."""
import contextlib
import hashlib
import io
import json
import os
import sys
from collections import Counter
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import model as M
import gen
import check
import mail
import copies
import private

FORMAT = 1
SOURCES = ('model.py', 'gen.py', 'check.py', 'mail.py', 'copies.py', 'private.py', 'cex.py')
GIVER_BREAKS = frozenset({'no_bring'})       # breaks that change only what a giver hands over, which a trace records as
#                                              it happened; any other break or MODE ends the trace
SEEDS = {'run': (0, 1, 6), 'mail': (0, 1, 2, 3), 'copies': (0, 1, 2, 3, 4, 5), 'private': (0, 1)}
OUT = os.path.join(HERE, 'traces')


def source_hash():
    h = hashlib.sha256()
    for f in SOURCES:
        with open(os.path.join(HERE, f), 'rb') as fh:
            h.update(f.encode() + b'\0' + fh.read() + b'\0')
    return h.hexdigest()


# ---------------------------------------------------------------------------------------------------- encoding
def I(x):
    """An id (statement, entry, key, item) as fixed-width hexadecimal: the order of two ids is the order of the strings.
    A private part's key, -P in the model, is '-' and P's hexadecimal; it is never compared with another key."""
    if x is None:
        return None
    if type(x) is not int:
        raise TypeError('not an id: %r' % (x,))
    if x < 0:
        if -x >= 1 << 32:
            raise ValueError(x)
        return '-%08x' % -x
    if x >= 1 << 32:
        raise ValueError(x)
    return '%08x' % x


def D(s):
    """The inverse of I."""
    if s is None:
        return None
    return -int(s[1:], 16) if s[0] == '-' else int(s, 16)


def ids(xs):
    return [I(x) for x in sorted(xs)]


def K(*xs):
    """A compound key of a snapshot: ids and paths joined by '|', None as 'none'."""
    return '|'.join('none' if x is None else x if isinstance(x, str) else I(x) for x in xs)


def SIG(s):
    return None if s is None else [s[0], I(s[1])]


def CUTS(c):
    return [[I(d), I(a), ids(n)] for (d, a), n in sorted(c.items(), key=lambda kv: (kv[0][0], kv[0][1]))]


def KN(kn):
    return [[I(c), I(k), ids(a)] for c, k, a in kn]


def KB(kb):
    return [[I(p), ids(ks)] for p, ks in kb]


REAL_S = {'kind': str, 'type': str, 'level': str, 'lost': bool, 'n': int,
          'by': I, 'person': I, 'device': I, 'col': I, 'grant': I,
          'sig': SIG, 'cosig': SIG, 'prev': ids, 'last': ids, 'items': ids, 'cuts': CUTS, 'kn': KN, 'kb': KB}
REAL_E = {'dev': I, 'auth': I, 'prev': I, 'gen': I, 'item': I, 'time': int, 'sig': SIG,
          'set': sorted, 'dele': sorted, 'replaces': ids}
MODEL_S = {'dflt': bool, 'modded': bool, 'hst': lambda x: None if x is None else ids(x), 'overflow': ids, 'defer': bool}
MODEL_E = {'honest': bool, 'knew': ids, 'wst': lambda x: None if x is None else ids(x)}


def enc_obj(o, table):
    """An object as it is: {'id', 'o': the fields a real object carries, 'm': what the model keeps beside it}."""
    real, mod = (REAL_S, MODEL_S) if table == 's' else (REAL_E, MODEL_E)
    out, m = {}, {}
    for k, v in vars(o).items():
        if k == 'id':
            continue
        if k in real:
            out[k] = real[k](v) if v is not None or k in ('sig', 'cosig', 'prev') else None
        elif k in mod:
            m[k] = mod[k](v)
        else:
            raise KeyError('unknown field %s of %s' % (k, table))
    return {'t': table, 'id': I(o.id), 'o': out, 'm': m}


def dec_obj(x):
    """A trace's object back as a model object (only its real fields: a replay never reads the model's)."""
    t, o = x['t'], {}
    for k, v in x['o'].items():
        if k in ('kind', 'type', 'level', 'lost', 'n', 'time'):
            o[k] = v
        elif k in ('sig', 'cosig'):
            o[k] = None if v is None else (v[0], D(v[1]))
        elif k == 'prev' and t == 's':
            o[k] = frozenset(D(i) for i in v)
        elif k in ('last', 'items', 'replaces'):
            o[k] = frozenset(D(i) for i in v)
        elif k in ('set', 'dele'):
            o[k] = frozenset(v)
        elif k == 'cuts':
            o[k] = {(D(d), D(a)): frozenset(D(i) for i in n) for d, a, n in v}
        elif k == 'kn':
            o[k] = tuple((D(c), D(kk), frozenset(D(i) for i in a)) for c, kk, a in v)
        elif k == 'kb':
            o[k] = tuple((D(p), frozenset(D(i) for i in ks)) for p, ks in v)
        else:
            o[k] = D(v)
    return M.Obj(id=D(x['id']), **o)


# ---------------------------------------------------------------------------------------------------- snapshots
SETS = ('st', 'hd', 'pl', 'erased', 'early', 'kept', 'voided', 'contacts')


def holdings(d):
    """What a device holds that a rule reads, encoded."""
    out = {a: frozenset(I(x) for x in getattr(d, a)) for a in SETS}
    out['tip'] = {I(a): I(e) for a, e in d.tip.items()}
    out['var'] = {I(i): SIG(s) for i, s in d.var.items()}
    out['id'], out['person'], out['bad'] = I(d.id), I(d.person), bool(d.bad)
    return out


def shown(s):
    return [s[0]] + ([I(s[1])] if len(s) > 1 else [])


def answers(W, d, v):
    """What the device answers, from its view v (model.compute): the parts of a snapshot after its holdings."""
    A = {'cnt': frozenset(I(i) for i in v.cnt),
         'people': {I(p): bool(a) for p, a in v.people.items()},
         'devs': {I(x): [I(p), bool(a)] for x, (p, a) in v.devs.items()},
         'access': {K(p, c): a for (p, c), a in v.access.items()},
         'colls': frozenset(I(c) for c in v.colls), 'created': frozenset(I(c) for c in v.created),
         'deleted': frozenset(I(c) for c in v.deleted), 'revoked': frozenset(I(g) for g in v.revoked),
         'purged': frozenset(K(c, it) for c, it in v.purged),
         'keys': frozenset(K(c, k) for c, k in v.keyc),
         'kafter': {K(c, k): ids(a) for (c, k), a in v.kafter.items()},
         'kdecl': {K(c, k): ids(s) for (c, k), s in v.kdecl.items()},
         'sealed': {I(k): ids(ps) for k, ps in v.sealed.items() if ps},
         'held': frozenset(K(c, k) for c, k in v.held), 'closed': frozenset(K(c, k) for c, k in v.kclosed),
         'okeys': frozenset(K(p, k) for p, k in v.okeys),
         'est': {I(i): x for i, x in v.est.items()},
         'unread': frozenset(I(i) for i in v.unread), 'whole': frozenset(I(i) for i in v.wh),
         'fails': frozenset(I(i) for i in v.bad),
         'lack': {K(c, it): ids(js) for (c, it), js in v.lack.items() if js},
         'stopped': not v.devs.get(d.id, (None, False))[1]}
    f = {}
    for key in set(v.names) | set(v.win):
        w, also = v.win.get(key, (None, frozenset()))
        f[K(*key)] = {'w': I(w), 'also': ids(also), 'shown': shown(M.shown(W, v, d.pl, key)),
                      'names': ids(v.names.get(key, ()))}
    A['fields'] = f
    return A


def mailpart(run, d, item_idx, missing):
    """The mailbox's state of a device: statements waiting for their personAdd, items waiting and for which removals, what
    it took of each item."""
    pend = run.pend.get(id(d), [])
    out = {'waits': frozenset(I(j) for j in run.spend.get(id(d), {})),
           'items': {str(item_idx(it)): sorted('%s|%s' % (I(p), I(j)) for p, j in missing(d, it)) for it in pend},
           'took': {str(item_idx(it)): [ids(a), bool(b)] for it, (a, b) in run.dn.get(id(d), {}).items()}}
    return out


def delta(old, new):
    """What changed from old to new, part by part: a set {'+': [...], '-': [...]}, a map {'+': {k: v}, '-': [k]}, a single
    value {'=': v}."""
    out = {}
    for k in sorted(set(old) | set(new)):
        a, b = old.get(k), new.get(k)
        if a == b:
            continue
        x = b if b is not None else a
        if isinstance(x, frozenset):
            a, b = a or frozenset(), b or frozenset()
            dd = {}
            if b - a:
                dd['+'] = sorted(b - a)
            if a - b:
                dd['-'] = sorted(a - b)
        elif isinstance(x, dict):
            a, b = a or {}, b or {}
            dd = {}
            ch = {kk: vv for kk, vv in b.items() if a.get(kk, None) != vv or kk not in a}
            if ch:
                dd['+'] = {kk: ch[kk] for kk in sorted(ch)}
            gone = sorted(set(a) - set(b))
            if gone:
                dd['-'] = gone
        else:
            dd = {'=': b}
        if dd:
            out[k] = dd
    return out


def apply(state, dl):
    """The inverse of delta: state after dl."""
    st = dict(state)
    for k, dd in dl.items():
        if '=' in dd:
            st[k] = dd['=']
            continue
        old = st.get(k)
        if isinstance(dd.get('+'), dict) or (isinstance(old, dict)):
            m = dict(old or {})
            for kk, vv in dd.get('+', {}).items():
                m[kk] = vv
            for kk in dd.get('-', ()):
                m.pop(kk, None)
            st[k] = m
        else:
            s = set(old or ())
            s |= set(dd.get('+', ()))
            s -= set(dd.get('-', ()))
            st[k] = frozenset(s)
    return st


def full(W, d, v, mp=None):
    out = holdings(d)
    out.update(answers(W, d, v))
    if mp is not None:
        out.update(mp)
    return out


def view_of(d):
    """The device's answers as the model gives them: its cached view if it has one (a direct change that did not
    reset it leaves it as it was), otherwise computed afresh, never stored in its cache."""
    v = d.__dict__.get('_v')
    if v is not None:
        return v, True
    return M.compute(d.W, d.st, d.hd, d.early, d.var, d.kept, person=d.person), False


# ---------------------------------------------------------------------------------------------------- tracked sets
class TSet(set):
    """A device's set that marks its device dirty when it changes."""
    __slots__ = ('_own',)

    def _m(self):
        o = self._own
        if o is not None:
            o.__dict__['_dirty'] = True


def _mk(name):
    base = getattr(set, name)

    def f(self, *a):
        r = base(self, *a)
        self._m()
        return self if name.startswith('__i') else r
    f.__name__ = name
    return f


for _n in ('add', 'discard', 'remove', 'update', 'difference_update', 'intersection_update',
           'symmetric_difference_update', 'clear', 'pop', '__ior__', '__isub__', '__iand__', '__ixor__'):
    setattr(TSet, _n, _mk(_n))


class TDict(dict):
    __slots__ = ('_own',)

    def _m(self):
        o = self._own
        if o is not None:
            o.__dict__['_dirty'] = True


def _mkd(name):
    base = getattr(dict, name)

    def f(self, *a, **k):
        r = base(self, *a, **k)
        self._m()
        return r
    f.__name__ = name
    return f


for _n in ('__setitem__', '__delitem__', 'pop', 'popitem', 'clear', 'update', 'setdefault'):
    setattr(TDict, _n, _mkd(_n))

TRACKED = frozenset(SETS) | {'tip', 'var', 'id', 'person', 'bad'}


# ---------------------------------------------------------------------------------------------------- the recorder
CREATED = []                     # recorders made since the driver last looked
OBJREC = {}                      # id(object) -> the recorder that wrote it out (Obj.__setattr__ finds it so)


class Rec:
    def __init__(self, W):
        self.W, self.run, self.on, self.cut = W, None, True, None
        self.events, self.newobjs, self.emitted, self.changed = [], [], {}, set()
        self.devices, self.handles, self.shadow, self.last, self.lastv, self.devlist = [], {}, {}, {}, {}, None
        self.items, self.itemobjs, self.backups, self.copyidx = {}, [], {}, {}
        self.steps, self.signs, self.ops, self.bundles, self.prmode, self.kc = [], [], [], [], [], []
        self.lastcuts, self.nb, self.in_rule, self.gb = {}, 0, 0, set()
        CREATED.append(self)

    # -- state of the recorder
    def ok(self):
        if not self.on:
            return False
        bad = (M.BREAK - GIVER_BREAKS) | M.MODE
        if bad:
            self.stop('a break or mode that changes a rule: %s' % ' '.join(sorted(bad)))
            return False
        self.gb |= M.BREAK & GIVER_BREAKS
        return True

    def stop(self, why):
        if self.on:
            self.on, self.cut = False, {'at': len(self.events), 'why': why}

    def handle(self, d):
        return self.handles.get(id(d))

    def register(self, d, ev=None):
        h = len(self.devices)
        self.devices.append(d)
        self.handles[id(d)] = h
        self.shadow[h] = holdings_empty(d.person)
        self.last[h] = {}
        d.__dict__['_dirty'] = True
        self.emit(dict(ev or {'ev': 'device'}, d=h, person=I(d.person)))
        return h

    def emit(self, e):
        self.events.append(e)
        return e

    def compact(self):
        """Fields at their default are left out."""
        for e in self.events:
            for k in [k for k, v in e.items() if k in DEFAULTS and v == DEFAULTS[k]]:
                del e[k]

    def after(self, e, ds, vs=None):
        dl = self.snap(ds, vs)
        if dl:
            e['after'] = dl

    def why(self):
        return '/'.join(self.ops) or 'script'

    def item_idx(self, it):
        k = id(it)
        if k not in self.items:
            self.items[k] = len(self.itemobjs)
            self.itemobjs.append(it)
        return self.items[k]

    # -- what changed outside the rules
    def flush(self, skip=None, incoming=None):
        if self.in_rule or not self.on:
            return
        for o, t in self.newobjs:
            x = enc_obj(o, t)
            self.emitted[o.id] = (o, t, x)
            OBJREC[id(o)] = self
            self.emit(dict(ev='obj', **x))
        self.newobjs.clear()
        if self.changed:
            for oid in sorted(self.changed, key=self.W.order.get):
                o, t, x0 = self.emitted[oid]
                x = enc_obj(o, t)
                if x != x0:
                    self.emitted[oid] = (o, t, x)
                    self.emit({'ev': 'amend', 't': t, 'id': x['id'], 'o': x['o'], 'm': x['m'], 'why': self.why()})
            self.changed.clear()
        if self.run is not None:
            for d in self.run.devs:
                if id(d) not in self.handles:
                    self.register(d)
            dl = [self.handles[id(d)] for d in self.run.devs]
            if dl != self.devlist:
                self.devlist = dl
                self.emit({'ev': 'devs', 'devs': dl})
        for h, d in enumerate(self.devices):
            if d is not skip and d.__dict__.get('_dirty'):
                self.hold(d, incoming.get(id(d)) if incoming else None)

    def hold(self, d, v=None):
        h = self.handle(d)
        stale = d.__dict__.get('_v') is not None
        e = self.emit({'ev': 'hold', 'd': h, 'why': self.why(), 'stale': stale})
        self.after(e, [d], {id(d): v} if v is not None else None)

    def snap(self, ds, vs=None):
        """After an event: per device, what changed since its last snapshot (holdings and answers)."""
        out = {}
        for d in ds:
            h = self.handle(d)
            if h is None:
                continue
            d.__dict__['_dirty'] = False
            v, cached = (vs[id(d)], True) if vs and id(d) in vs else view_of(d)
            mp = mailpart(self.run, d, self.item_idx, self.run.missing) if isinstance(self.run, mail.MailRun) else None
            now = holdings(d)
            if cached and self.lastv.get(h) is v and now == self.shadow[h] and mp == self.last[h].get('_mp'):
                continue
            new = full(self.W, d, v, mp)
            dl = delta(self.last[h].get('_full', {}), new)
            self.last[h] = {'_full': new, '_mp': mp}
            self.lastv[h] = v if cached else None
            self.shadow[h] = now
            if dl:
                out[str(h)] = dl
        return out

    def after_rule(self, d, what, i, r, args):
        h = self.handle(d)
        ctx = self.steps[-1] if self.steps else None
        if ctx is not None and not ctx['used'] and ctx['d'] is d and ctx['i'] == i and ctx['kind'] == what:
            ctx['used'] = True
            e = self.offer(ctx, r, args)
        else:
            e = {'ev': 'take', 'd': h, 'what': what, 'id': I(i), 'r': r}
            e.update(args)
            self.emit(e)
        self.after(e, [d])

    def offer(self, ctx, r, args):
        h = self.handle
        e = {'ev': 'offer', 'd': h(ctx['d']), 'what': ctx['kind'], 'id': I(ctx['i']), 'r': r,
             'giver': None if ctx['giver'] is None else h(ctx['giver']),
             'item': None if ctx['mail'] is None else self.item_idx(ctx['mail']),
             'b': self.bundles[0] if self.bundles else None}
        if ctx['kind'] == 'e':
            src = ctx['src']
            if src is None and ctx['mail'] is not None:
                src = ctx['mail'].G
            elif src is None and ctx['byid'] and len(ctx['cands']) == 1:
                src = ctx['cands'][0]
            e.update(byid=ctx['byid'], full=ctx['full'], routed=ctx['routed'], src=None if src is None else h(src))
            if ctx['giver'] is None:
                e['cands'] = [h(x) for x in ctx['cands']]
            e.update(args)
        return self.emit(e)


DEFAULTS = {'b': None, 'giver': None, 'item': None, 'full': False, 'routed': False, 'byid': False, 'comes': [],
            'gone': [], 'given': [], 'rules': [], 'intent': {}, 'auth': None, 'stale': False, 'src': None, 'pay': False}


def holdings_empty(person):
    out = {a: frozenset() for a in SETS}
    out.update(tip={}, var={}, id=None, person=I(person), bad=False)
    return out


def rec_of(W):
    return W.__dict__.get('_rec')


# ---------------------------------------------------------------------------------------------------- the hooks
def _wrap(cls, name, make):
    orig = cls.__dict__[name]
    setattr(cls, name, make(orig))


INSTALLED = []


def install():
    if INSTALLED:
        return
    INSTALLED.append(1)

    # -- the world and its objects
    w_init = M.World.__init__

    def world_init(self, rng):
        w_init(self, rng)
        self.__dict__['_rec'] = Rec(self)
    M.World.__init__ = world_init
    w_add = M.World.add

    def world_add(self, table, **kw):
        o = w_add(self, table, **kw)
        rec = rec_of(self)
        if rec is not None and rec.on:
            rec.newobjs.append((o, 's' if table is self.S else 'e'))
        return o
    M.World.add = world_add

    def obj_setattr(self, name, value):
        object.__setattr__(self, name, value)
        rec = OBJREC.get(id(self))
        oid = self.__dict__.get('id')
        if rec is not None and rec.on and oid in rec.emitted and rec.emitted[oid][0] is self:
            rec.changed.add(oid)
    M.Obj.__setattr__ = obj_setattr

    # -- devices
    def dev_setattr(self, name, value):
        if name in TRACKED:
            if isinstance(value, (set, frozenset)) and name in SETS:
                if isinstance(value, TSet) and value._own is not None and value._own is not self:
                    raise RuntimeError('a set shared by two devices')
                if not isinstance(value, TSet):
                    value = TSet(value)
                value._own = self
            elif name in ('tip', 'var'):
                if not isinstance(value, TDict):
                    value = TDict(value)
                value._own = self
            object.__setattr__(self, name, value)
            self.__dict__['_dirty'] = True
            return
        if name == '_v' and value is not None:
            W = self.__dict__.get('W')
            rec = rec_of(W) if W is not None else None
            if rec is not None and rec.on:
                if (M.BREAK - GIVER_BREAKS) or M.MODE:
                    rec.stop('a view computed under a break or mode: %s' % ' '.join(sorted((M.BREAK - GIVER_BREAKS) | M.MODE)))
                elif self.__dict__.get('_dirty') and not rec.in_rule and rec.handle(self) is not None:
                    rec.flush(incoming={id(self): value})
        object.__setattr__(self, name, value)
    M.Device.__setattr__ = dev_setattr

    def rule(name, what):
        def make(orig):
            def f(self, *a, **k):
                rec = rec_of(self.W)
                if rec is None or not rec.ok():
                    return orig(self, *a, **k)
                rec.flush()
                if rec.handle(self) is None:          # a device of a law's own (copies.one_device): not of the history
                    return orig(self, *a, **k)
                rec.in_rule += 1
                try:
                    r = orig(self, *a, **k)
                finally:
                    rec.in_rule -= 1
                if not rec.on:
                    return r
                if name in ('take_stmt', 'take_entry'):
                    i = a[0]
                    args = {}
                    if name == 'take_entry':
                        pay = a[1] if len(a) > 1 else k.get('payload', True)
                        byid = a[2] if len(a) > 2 else k.get('byid', False)
                        comes = a[3] if len(a) > 3 else k.get('comes', ())
                        args = {'pay': bool(pay), 'byid': bool(byid), 'comes': ids(comes)}   # a set
                    rec.after_rule(self, what, i, r, args)
                else:
                    e = rec.emit({'ev': name, 'd': rec.handle(self), 'gone': ids(r)})
                    rec.after(e, [self])
                return r
            return f
        return make
    _wrap(M.Device, 'take_stmt', rule('take_stmt', 's'))
    _wrap(M.Device, 'take_entry', rule('take_entry', 'e'))
    _wrap(M.Device, 'erase', rule('erase', None))
    _wrap(M.Device, 'drop_void', rule('drop_void', None))

    # -- operation labels, for the `why` of a direct change
    def label(cls, name):
        if name not in cls.__dict__:
            return

        def make(orig):
            def f(self, *a, **k):
                rec = rec_of(self.W)
                if rec is None:
                    return orig(self, *a, **k)
                rec.ops.append(name)
                try:
                    return orig(self, *a, **k)
                finally:
                    rec.ops.pop()
            return f
        _wrap(cls, name, make)
    for n in ('enrol', 'new_device', 'new_person', 'rogue', 'own_write', 'raw'):
        label(gen.Sim, n)
    for n in [n for n in check.Run.__dict__ if n.startswith('a_')] + ['after', 'settle', 'converge', 'retry',
                                                                       'flood', 'deliver']:
        label(check.Run, n)
    for n in ('leave', 'releave', 'finish', 'relay_some', 'drain', 'flush', 'leave_entries'):
        label(mail.MailRun, n)
    for n in [n for n in private.PrivRun.__dict__ if n.startswith('p_')]:
        label(private.PrivRun, n)

    # -- devices made by the generator
    def make_device(orig):
        def f(self, person):
            d = orig(self, person)
            rec = rec_of(self.W)
            if rec is not None:
                rec.run = self
                if rec.ok():
                    rec.flush()
            return d
        return f
    _wrap(gen.Sim, 'device', make_device)

    # -- signing
    def make_sign(orig):
        def f(self, X, kind, by=None, **fk):
            rec = rec_of(self.W)
            if rec is None or not rec.ok():
                return orig(self, X, kind, by, **fk)
            rec.run = self
            rec.flush()
            ctx = dict(X=X, kind=kind, by=by, f=dict(fk), done=False,
                       cuts=rec.lastcuts.get(id(X)), prm=rec.prmode[-1] if rec.prmode else None,
                       kc=bool(rec.kc) and rec.kc[-1] is X)
            rec.signs.append(ctx)
            try:
                s = orig(self, X, kind, by, **fk)
            finally:
                rec.signs.pop()
            if not ctx['done'] and rec.on:
                emit_sign(rec, self, ctx, s.id)
            return s
        return f
    _wrap(gen.Sim, 'sign', make_sign)

    def make_own(orig):
        def f(self, X, i):
            rec = rec_of(self.W)
            if rec is not None and rec.signs and rec.ok():
                ctx = rec.signs[-1]
                if not ctx['done'] and ctx['X'] is X:
                    emit_sign(rec, self, ctx, i)
            return orig(self, X, i)
        return f
    _wrap(gen.Sim, 'own', make_own)
    _wrap(check.Run, 'own', make_own)

    def make_cuts(orig):
        def f(self, Hd, pred, mode='default'):
            out = orig(self, Hd, pred, mode)
            rec = rec_of(self.W)
            if rec is not None and rec.on:
                rec.lastcuts[id(Hd)] = dict(pred=pred, mode=mode, out=out, copy=dict(out),
                                            fp=(frozenset(Hd.st), frozenset(Hd.hd), frozenset(Hd.kept)))
            return out
        return f
    _wrap(gen.Sim, 'cuts', make_cuts)

    def make_prm(orig):
        def f(self, Hd, P, mode='default', overflow=frozenset(), defer=False):
            rec = rec_of(self.W)
            if rec is None:
                return orig(self, Hd, P, mode, overflow, defer)
            rec.prmode.append((Hd, mode))
            try:
                return orig(self, Hd, P, mode, overflow, defer)
            finally:
                rec.prmode.pop()
        return f
    _wrap(gen.Sim, 'person_remove', make_prm)

    def make_kc(orig):
        def f(self, Hd):
            rec = rec_of(self.W)
            if rec is None:
                return orig(self, Hd)
            rec.kc.append(Hd)
            try:
                return orig(self, Hd)
            finally:
                rec.kc.pop()
        return f
    _wrap(gen.Sim, 'keycare', make_kc)

    def make_edit(orig):
        def f(self, X, auth=None, prev='tip', time=None, replaces=None, item=None, eid=None, fields=None, key=None,
              dele=None):
            rec = rec_of(self.W)
            call = lambda: orig(self, X, auth, prev, time, replaces, item, eid, fields, key, dele)
            if rec is None or not rec.ok():
                return call()
            rec.run = self
            rec.flush()
            e = call()
            if not rec.on:
                return e
            rec.flush(skip=X)
            given = [n for n, v in (('auth', auth is not None), ('prev', prev != 'tip'), ('replaces', replaces is not None),
                                    ('key', key is not None), ('time', time is not None), ('item', item is not None),
                                    ('fields', fields is not None), ('dele', dele is not None), ('eid', eid is not None))
                     if v]
            ev = rec.emit({'ev': 'write', 'd': rec.handle(X), 'id': None if e is None else I(e.id), 'honest': not X.bad,
                           'given': given, 'auth': I(auth) if auth is not None and e is None else None})
            rec.after(ev, [X])
            return e
        return f
    _wrap(gen.Sim, 'edit', make_edit)

    # -- delivery
    def make_step(orig):
        def f(self, X, kind, i, byid=False, full=False, giver=None, mail=None):
            rec = rec_of(self.W)
            if rec is None or not rec.ok():
                return orig(self, X, kind, i, byid=byid, full=full, giver=giver, mail=mail)
            rec.flush()
            ctx = dict(d=X, kind=kind, i=i, byid=byid, full=full, giver=giver, mail=mail, routed=self.routed, used=False,
                       src=None)
            if kind == 'e':
                ctx['cands'] = [d for d in self.devs if d is not X and i in d.hd] if giver is None else [giver]
            rec.steps.append(ctx)
            try:
                r = orig(self, X, kind, i, byid=byid, full=full, giver=giver, mail=mail)
            finally:
                rec.steps.pop()
            if not ctx['used'] and rec.on and r != 'none':     # no other device holds it: nothing was offered
                e = rec.offer(ctx, r, {})
                rec.after(e, [X])
            return r
        return f
    _wrap(check.Run, 'step', make_step)

    def make_comes(orig):
        def f(self, held, X, i):
            rec = rec_of(self.W)
            if rec is not None and rec.steps:
                ctx = rec.steps[-1]
                if ctx['d'] is X and ctx['i'] == i and ctx['src'] is None:
                    for d in ctx.get('cands', ()):
                        if d.hd is held:
                            ctx['src'] = d
            return orig(self, held, X, i)
        return f
    _wrap(check.Run, 'comes', make_comes)

    def bundle(cls, name):
        def make(orig):
            def f(self, *a, **k):
                rec = rec_of(self.W)
                if rec is None:
                    return orig(self, *a, **k)
                rec.nb += 1
                rec.bundles.append(rec.nb)
                rec.ops.append(name)
                try:
                    return orig(self, *a, **k)
                finally:
                    rec.bundles.pop()
                    rec.ops.pop()
            return f
        _wrap(cls, name, make)
    bundle(check.Run, 'give')
    bundle(check.Run, 'bring')
    bundle(mail.MailRun, 'session')

    def make_ask(orig):
        def f(self, X, cols, count=True):
            out = orig(self, X, cols, count)
            rec = rec_of(self.W)
            if rec is not None and count and rec.ok():
                rec.flush()
                rec.emit({'ev': 'ask', 'd': rec.handle(X), 'cols': [I(c) for c in sorted(cols, key=lambda c: (c is None, c or 0))],
                          'whom': [rec.handle(D) for D in out]})
            return out
        return f
    _wrap(check.Run, 'ask', make_ask)

    # -- the mailbox
    def make_put(orig):
        def f(self, it):
            rec = rec_of(self.W)
            out = orig(self, it)
            if rec is not None and rec.ok():
                rec.flush()
                n = rec.item_idx(it)
                rec.emit({'ev': 'leave', 'item': n, 'G': rec.handle(it.G), 'X': rec.handle(it.X), 's': I(it.s),
                          'es': [I(i) for i in it.es], 'hs': [I(i) for i in it.hs], 'kv': [I(i) for i in it.kv],
                          'names': sorted([I(p), I(j)] for p, j in it.names), 'pl': ids(it.pl),
                          'withheld': it in self.forever})
            return out
        return f
    _wrap(mail.MailRun, 'put', make_put)

    def make_arrive(orig):
        def f(self, it, X=None):
            rec = rec_of(self.W)
            if rec is None or not rec.ok():
                return orig(self, it, X)
            rec.flush()
            R = X or self.cur(it.X)
            new = id(it) not in rec.items
            n = rec.item_idx(it)
            if new:          # an item that only shows what its giver holds (finish): left and delivered at once
                rec.emit({'ev': 'leave', 'item': n, 'G': rec.handle(it.G), 'X': rec.handle(it.X), 's': None, 'es': [],
                          'hs': [], 'kv': [], 'names': [], 'pl': [], 'withheld': False})
            rec.emit({'ev': 'arrive', 'item': n, 'd': rec.handle(R)})
            rec.nb += 1
            rec.bundles.append(rec.nb)
            rec.ops.append('arrive')
            try:
                return orig(self, it, X)
            finally:
                rec.bundles.pop()
                rec.ops.pop()
                if rec.on:
                    rec.flush()
                    dl = rec.snap([R])
                    if dl:
                        rec.emit({'ev': 'state', 'why': 'arrive', 'after': dl})
        return f
    _wrap(mail.MailRun, 'arrive', make_arrive)

    def make_snapb(orig):
        def f(self, X):
            b = orig(self, X)
            rec = rec_of(self.W)
            if rec is not None and rec.ok():
                rec.flush()
                n = len(rec.backups)
                rec.backups[id(b)] = (n, b)
                rec.emit({'ev': 'backup', 'd': rec.handle(X), 'n': n})
            return b
        return f
    _wrap(mail.MailRun, 'snap', make_snapb)

    def make_revive(orig):
        def f(self, X, b, clone=False):
            rec = rec_of(self.W)
            if rec is None or not rec.ok():
                return orig(self, X, b, clone)
            rec.flush()
            rec.ops.append('clone' if clone else 'restore')
            try:
                Dv = orig(self, X, b, clone)
                rec.register(Dv, {'ev': 'clone' if clone else 'restore', 'of': rec.handle(X),
                                  'backup': rec.backups[id(b)][0]})
                rec.flush()
            finally:
                rec.ops.pop()
            return Dv
        return f
    _wrap(mail.MailRun, 'revive', make_revive)

    # -- kept copies
    c_init = copies.Copy.__init__

    def copy_init(self, W, Dv, c):
        c_init(self, W, Dv, c)
        rec = rec_of(W)
        if rec is not None and rec.ok() and rec.handle(Dv) is not None:
            rec.flush()
            n = len(rec.copyidx)
            rec.copyidx[id(self)] = (n, self)
            rec.emit({'ev': 'copy', 'copy': n, 'd': rec.handle(Dv), 'dev': I(self.dev), 'c': I(c),
                      'st': ids(self.st), 'hd': ids(self.hd), 'pl': ids(self.pl), 'kept': ids(self.kept),
                      'read': enc_read(self.at_stop)})
    copies.Copy.__init__ = copy_init

    def make_klaws(orig):
        def f(self):
            rec = rec_of(self.W)
            if rec is not None and rec.ok():
                rec.flush()
                for cps in self.copies.values():
                    for n in range(1, len(cps) + 1):
                        sub = cps[:n]
                        m = copies.merged(self.W, sub)
                        rec.emit({'ev': 'merge', 'copies': [rec.copyidx[id(cp)][0] for cp in sub],
                                  'one_device': True, 'merged': enc_merged(m)})
            return orig(self)
        return f
    _wrap(copies.CopyRun, 'klaws', make_klaws)


def enc_read(r):
    items, purges, cur, est = r
    return {'items': sorted(K(c, it) for c, it in items), 'purges': ids(purges),
            'cur': {K(*k): I(w) for k, w in sorted(cur, key=lambda kw: K(*kw[0]))},
            'est': {I(i): x for i, x in sorted(est.items())}}


def enc_merged(m):
    items, show, hd, kept = m
    return {'items': sorted(K(c, it) for c, it in items), 'kept': ids(kept),
            'show': {K(*k): {'now': I(now), 'also': ids(also), 'with': ids(sh), 'what': what, 'seen': ids(hid)}
                     for k, (now, also, sh, what, hid) in show.items()}}


def emit_sign(rec, sim, ctx, sid):
    """Before the signer takes its own statement: what an honest device was asked to sign, and which fields the rules fix
    (replay.py works those out again from what the device held)."""
    ctx['done'] = True
    rec.flush()
    W, X, s = sim.W, ctx['X'], sim.W.S[sid]
    P = ctx['by'] or X.person
    honest = not X.bad and P == X.person
    rules = []
    if honest:
        rules = ['by', 'sig', 'n', 'prev'] + (['cosig'] if s.kind == 'deviceAdd' else [])
        if P == W.host and X.person == W.host and s.kind in ('create', 'grant', 'revoke', 'personRemove'):
            rules.append('keys')
        elif s.kind == 'rekey' and ctx['kc']:
            rules.append('keycare')
        lc = ctx['cuts']
        if 'cuts' in ctx['f'] and lc is not None and ctx['f']['cuts'] is lc['out'] and lc['mode'] == 'default' and \
                ctx['f']['cuts'] == lc['copy'] and lc['fp'] == (frozenset(X.st), frozenset(X.hd), frozenset(X.kept)) and \
                std_pred(W, s, lc['pred'], X):
            rules.append('cuts')
        if s.kind == 'personRemove' and ctx['prm'] is not None and ctx['prm'][0] is X and ctx['prm'][1] == 'default':
            rules.append('last')
    intent = {}
    if s.overflow:
        intent['overflow'] = ids(s.overflow)
    if s.defer:
        intent['defer'] = True
    rec.emit({'ev': 'sign', 'd': rec.handle(X), 'id': I(sid), 'kind': s.kind, 'honest': honest,
              'given': sorted(ctx['f']), 'rules': rules, 'intent': intent})


def std(W, s):
    """The chains a removal covers, as the default cut-off's predicate."""
    if s.kind == 'revoke':
        return lambda e: e.auth == s.grant
    if s.kind == 'deviceCut':
        return lambda e: e.dev == s.device
    if s.kind == 'personRemove':
        return lambda e: W.S[e.dev].by == s.person
    return None


def std_pred(W, s, pred, X):
    f = std(W, s)
    if f is None:
        return False
    for i in X.hd:
        e = W.E[i]
        d = W.S.get(e.dev)
        if d is None or d.kind != 'deviceAdd':
            continue
        try:
            if bool(pred(e)) != bool(f(e)):
                return False
        except Exception:
            return False
    return True


# ---------------------------------------------------------------------------------------------------- writing
def finish(rec, suite, name, atype):
    if rec.on:
        rec.flush()
        e = rec.emit({'ev': 'end'})
        rec.after(e, rec.devices)
    rec.compact()
    head = {'format': FORMAT, 'suite': suite, 'history': name, 'account': atype, 'host': I(rec.W.host),
            'source': SRC, 'snapshots': 'delta', 'cut': rec.cut, 'giver_breaks': sorted(rec.gb)}
    return {'head': head, 'events': rec.events}


def write(tr, path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    s = json.dumps(tr, sort_keys=True, separators=(',', ':'), ensure_ascii=False)
    with open(path, 'wb') as fh:
        return fh.write((s + '\n').encode('utf-8'))


SRC = None


def run_cex():
    import cex
    out = []
    for name, f, ex in cex.entries():
        if ' ' in name:
            continue                 # a variant under a break or a reading
        M.BREAK.clear()
        M.MODE.clear()
        CREATED.clear()
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            f()
        M.BREAK.clear()
        M.MODE.clear()
        recs = list(CREATED)
        CREATED.clear()
        OBJREC.clear()
        k = 0
        for rec in recs:
            if not rec.events or (rec.cut and rec.cut['at'] < 3):
                continue             # a world that starts under a break: the variant with something switched on
            nm = name if k == 0 else '%s.%d' % (name, k)
            k += 1
            out.append(('cex', nm, finish(rec, 'cex', nm, rec.W.type)))
    return out


def run_suite(suite):
    cls = {'run': None, 'mail': mail.MailRun, 'copies': copies.CopyRun, 'private': private.PrivRun}[suite]
    out = []
    for seed in SEEDS[suite]:
        M.BREAK.clear()
        M.MODE.clear()
        CREATED.clear()
        R = check.Run(seed, gen.MOVES) if cls is None else cls(seed)
        R.play()
        CREATED.clear()
        OBJREC.clear()
        rec = rec_of(R.W)
        out.append((suite, 'seed-%d' % seed, finish(rec, suite, seed, R.W.type)))
    return out


def coverage(traces):
    c = Counter()
    for tr in traces:
        for e in tr['events']:
            e = dict(DEFAULTS, **e)
            ev = e['ev']
            c[ev] += 1
            if ev == 'offer':
                c['offer %s %s: %s' % (e['what'], 'by id' if e.get('byid') else 'in a mailbox item' if e['item'] is not None
                                       else 'chain', e['r'])] += 1
            elif ev == 'take':
                c['take %s: %s' % (e['what'], e['r'])] += 1
            elif ev in ('erase', 'drop_void'):
                c['%s, something gone' % ev] += bool(e['gone'])
            elif ev == 'sign':
                c['sign %s (%s)' % (e['kind'], 'honest' if e['honest'] else 'modified app')] += 1
                for r in e['rules']:
                    c['sign: rule-fixed %s' % r] += 1
            elif ev == 'write':
                c['write: %s' % ('none made' if e['id'] is None else 'honest' if e['honest'] else 'modified app')] += 1
            elif ev == 'hold':
                c['hold, stale view kept'] += e.get('stale', False)
            elif ev == 'merge':
                c['merge: one device'] += 1
            elif ev == 'leave':
                c['leave: %s' % ('statement' if e['s'] else 'entries' if e['es'] else 'shows only')] += 1
                c['leave: names removals'] += bool(e['names'])
            for h, dl in (e.get('after') or {}).items():
                for i, x in dl.get('est', {}).get('+', {}).items():
                    c['answer: entry %s' % {2: 'counts', 1: 'cannot tell', 0: 'void'}[x]] += 1
                for k, f in dl.get('fields', {}).get('+', {}).items():
                    c['answer: field shows %s' % f['shown'][0]] += 1
                if 'stopped' in dl and dl['stopped'].get('=') is True:
                    c['answer: device stopped'] += 1
                for k in ('unread', 'fails', 'kept', 'erased', 'closed'):
                    c['answer: %s +' % k] += len(dl.get(k, {}).get('+', ()))
    return c


def main(argv):
    global SRC
    SRC = source_hash()
    install()
    suites = argv or ['cex', 'run', 'mail', 'copies', 'private']
    allt, sizes = [], Counter()
    index = []
    for s in suites:
        got = run_cex() if s == 'cex' else run_suite(s)
        for suite, name, tr in got:
            path = os.path.join(OUT, suite, '%s.json' % name)
            n = write(tr, path)
            sizes[suite] += n
            allt.append(tr)
            index.append({'path': os.path.relpath(path, OUT).replace(os.sep, '/'), 'bytes': n, 'events': len(tr['events']),
                          'cut': tr['head']['cut']})
            print('%-40s %8d bytes %6d events%s' % (os.path.relpath(path, HERE), n, len(tr['events']),
                                                     '  cut: %s' % tr['head']['cut'] if tr['head']['cut'] else ''))
    cov = coverage(allt)
    for k in sorted(sizes):
        print('== %s: %d traces, %d bytes' % (k, sum(1 for t in allt if t['head']['suite'] == k), sizes[k]))
    print('== total %d bytes' % sum(sizes.values()))
    print('== coverage')
    for k in sorted(cov):
        print('  %7d  %s' % (cov[k], k))
    if not argv:
        with open(os.path.join(OUT, 'index.json'), 'w', encoding='utf-8', newline='\n') as fh:
            fh.write(json.dumps({'source': SRC, 'traces': index, 'coverage': dict(cov)}, sort_keys=True, indent=1) + '\n')


if __name__ == '__main__':
    main(sys.argv[1:])
