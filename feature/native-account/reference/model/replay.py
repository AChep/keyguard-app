"""Replay JSON traces and compare each answer and snapshot with the reference model.

Reconstruct the world from the objects and events in each trace, without the generator or its random state.
For honest writes and signatures, derive the required fields from the device's holdings and the recorded intent.

Run python3 -I -B replay.py for every trace or append specific paths. Use --strict for strict replay,
--audit to inspect rule inputs and iteration order, or --check-corpus alone to check the index and source hash."""
import json
import os
import sys
from collections import Counter, defaultdict
from pathlib import Path
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import model as M
import gen
import check
import mail
import copies
import export as X
from export import I, D

MAILPARTS = ('waits', 'items', 'took')


class Mismatch(Exception):
    pass


class Draws:
    """The world's source of ids. A replay never draws one, except the new keys of a statement it works out again,
    which it takes, in order, from that statement."""
    def __init__(self):
        self.q = []

    def getrandbits(self, n):
        if not self.q:
            raise Mismatch('the rules drew an id the trace does not give')
        return self.q.pop(0)

    def random(self):
        raise Mismatch('the rules drew a random number')

    def choice(self, xs):
        raise Mismatch('the rules made a random choice')


class Shim:
    """What the rules of check.Run, gen.Sim and mail.MailRun read of `self`: the world, and the devices in the history's
    order (from the trace's `devs` events)."""
    OWN = check.Run.OWN
    part, ispart, need, writer, has, f2 = (check.Run.part, check.Run.ispart, check.Run.need, check.Run.writer,
                                           check.Run.has, check.Run.f2)
    may_give, comes, state_of, ask = check.Run.may_give, check.Run.comes, check.Run.state_of, check.Run.ask
    ckeys, keyparts, cuts, keycare = gen.Sim.ckeys, gen.Sim.keyparts, gen.Sim.cuts, gen.Sim.keycare
    found, missing = mail.MailRun.found, mail.MailRun.missing

    def __init__(self, W, rng):
        self.W, self.rng, self._need, self.devs, self.cnt = W, rng, {}, [], Counter()

    def before_sign(self, X):
        pass

    def sign(self, X, kind, by=None, **f):
        return M.Obj(kind=kind, **f)

    def law(self, *a, **k):
        raise Mismatch('a law was asked for in a replay')


def norm(st):
    return {k: v for k, v in st.items() if not (v is None or v == frozenset() or v == {} or v == [])}


def apply_hold(d, dl):
    """A direct change: what the device holds, set as the trace says."""
    for a in X.SETS:
        if a in dl:
            s = getattr(d, a)
            s |= {D(x) for x in dl[a].get('+', ())}
            s -= {D(x) for x in dl[a].get('-', ())}
    if 'tip' in dl:
        for k, v in dl['tip'].get('+', {}).items():
            d.tip[D(k)] = D(v)
        for k in dl['tip'].get('-', ()):
            del d.tip[D(k)]
    if 'var' in dl:
        for k, v in dl['var'].get('+', {}).items():
            d.var[D(k)] = (v[0], D(v[1]))
        for k in dl['var'].get('-', ()):
            del d.var[D(k)]
    for a in ('id', 'person'):
        if a in dl:
            setattr(d, a, D(dl[a]['=']))
    if 'bad' in dl:
        d.bad = dl['bad']['=']


class Item:
    def __init__(self, e, devs):
        self.G, self.X = devs.get(e['G']), devs.get(e['X'])
        self.s = D(e['s'])
        self.es, self.hs, self.kv = [D(i) for i in e['es']], [D(i) for i in e['hs']], [D(i) for i in e['kv']]
        self.names = frozenset((D(p), D(j)) for p, j in e['names'])
        self.pl = frozenset(D(i) for i in e['pl'])


class Replay:
    def __init__(self, T, strict=False, audit=None):
        h = T['head']
        if h['format'] != X.FORMAT:
            raise Mismatch('format %s' % h['format'])
        self.T, self.strict, self.audit = T, strict, audit
        self.rng = Draws()
        self.W = W = M.World(self.rng)
        W.type, W.host, W.ckey, W.kat = h['account'], D(h['host']), {}, {}
        self.sh = Shim(W, self.rng)
        self.devs, self.exp, self.items, self.copies = {}, {}, {}, {}
        self.n, self.cnt, self.notes, self.seen, self.where = 0, Counter(), Counter(), set(), {}

    def note(self, what):
        self.notes[what] += 1
        self.where.setdefault(what, []).append(self.n)

    def fail(self, what):
        raise Mismatch('event %d (%s): %s' % (self.n, self.T['events'][self.n]['ev'], what))

    def same(self, what, got, want):
        if got != want:
            self.fail('%s: replay %s, trace %s' % (what, got, want))

    # -- snapshots
    def actual(self, h):
        d = self.devs[h]
        mp = None
        e = self.exp[h]
        if any(k in e for k in MAILPARTS):
            mp = {'waits': e.get('waits', frozenset()), 'took': e.get('took', {}),
                  'items': {k: sorted('%s|%s' % (I(p), I(j)) for p, j in self.sh.missing(d, self.items[int(k)]))
                            for k in e.get('items', {})}}
        return X.full(self.W, d, d.view(), mp)

    def check(self, h):
        a, b = norm(self.actual(h)), norm(self.exp[h])
        if a != b:
            ks = sorted(k for k in set(a) | set(b) if a.get(k) != b.get(k))
            k = ks[0]
            x, y = a.get(k), b.get(k)
            if isinstance(x, dict) or isinstance(y, dict):
                x, y = x or {}, y or {}
                kk = sorted(j for j in set(x) | set(y) if x.get(j) != y.get(j))[:3]
                det = {j: (x.get(j), y.get(j)) for j in kk}
            else:
                det = (sorted(set(x or ()) - set(y or ()))[:5], sorted(set(y or ()) - set(x or ()))[:5]) \
                    if isinstance(x or y, frozenset) else (x, y)
            self.fail('device %s differs in %s (%s); %s: replay/trace %s' % (h, ', '.join(ks[:6]), len(ks), k, det))

    def after(self, e):
        for hk, dl in (e.get('after') or {}).items():
            h = int(hk)
            self.exp[h] = X.apply(self.exp[h], dl)
            self.seen.add(h)
            self.check(h)
        if self.strict:              # every device the trace has shown, after every event
            for h in self.seen:
                self.check(h)

    # -- events
    def run(self):
        for self.n, e in enumerate(self.T['events']):
            e = dict(X.DEFAULTS, **e)
            ev = e['ev']
            self.cnt[ev] += 1
            getattr(self, 'ev_' + ev)(e)
            if ev != 'end':
                self.after(e)
        return self.cnt

    def ev_obj(self, e):
        o = X.dec_obj(e)
        if o.id in self.W.S or o.id in self.W.E:
            self.fail('an id made twice')
        (self.W.S if e['t'] == 's' else self.W.E)[o.id] = o
        self.W.order[o.id] = len(self.W.order)
        self.W.used.add(o.id)

    def ev_amend(self, e):
        o = (self.W.S if e['t'] == 's' else self.W.E)[D(e['id'])]
        new = X.dec_obj(e)
        o.__dict__.clear()
        o.__dict__.update(new.__dict__)

    def new_device(self, e):
        d = M.Device(self.W, D(e['person']))
        self.devs[e['d']] = d
        self.exp[e['d']] = {}

    ev_device = ev_restore = ev_clone = new_device

    def ev_devs(self, e):
        self.sh.devs = [self.devs[h] for h in e['devs']]

    def ev_hold(self, e):
        h = e['d']
        d = self.devs[h]
        if e['stale']:
            d.view()                 # the device keeps the view it had before the change
        apply_hold(d, (e.get('after') or {}).get(str(h), {}))
        if not e['stale']:
            d._v = None

    def ev_sign(self, e):
        d, s = self.devs[e['d']], self.W.S[D(e['id'])]
        W, rules = self.W, e['rules']
        self.cnt['sign: rules checked'] += bool(rules)
        if 'by' in rules:
            self.same('by', s.by, d.person)
        if 'sig' in rules:
            self.same('sig', s.sig, ('P', d.person))
        mine = [W.S[j] for j in d.st if W.S[j].by == s.by]
        named = {j for m in mine for j in m.prev}
        if 'n' in rules:
            self.same('n', s.n, 1 + max((m.n for m in mine), default=0))
        if 'prev' in rules:
            self.same('prev', s.prev, frozenset(m.id for m in mine if m.id not in named))
        if 'cosig' in rules:
            self.same('cosig', s.cosig, ('D', s.id))
        it = e.get('intent', {})
        if 'keys' in rules:
            tmp = M.Obj(id=s.id, kind=s.kind, by=s.by, person=s.person, col=s.col, grant=s.grant, level=s.level,
                        overflow=frozenset(D(c) for c in it.get('overflow', ())), defer=it.get('defer', False))
            self.rng.q = [k for _, k, _ in s.kn]
            self.sh.keyparts(d, tmp)
            self.same('keys left undrawn', self.rng.q, [])
            self.same('keys (kn)', X.KN(tmp.kn), X.KN(s.kn))
            self.same('keyboxes (kb)', X.KB(tmp.kb), X.KB(s.kb))
        if 'keycare' in rules:
            self.rng.q = [k for _, k, _ in s.kn]
            out = self.sh.keycare(d)
            self.same('keys left undrawn', self.rng.q, [])
            if out is None:
                self.fail('the password signs nothing here')
            self.same('rekey keys (kn)', X.KN(out.kn), X.KN(s.kn))
            self.same('rekey keyboxes (kb)', X.KB(out.kb), X.KB(s.kb))
        if 'cuts' in rules:
            self.same('cuts', X.CUTS(self.sh.cuts(d, X.std(W, s), 'default')), X.CUTS(s.cuts))
        if 'last' in rules:
            self.same('last', s.last, frozenset(j for j in d.st if W.S[j].by == s.person and W.S[j].kind == 'deviceAdd'))

    def key_for(self, d, v, c):
        """The key an honest device writes under: of a private part, its one key; of a collection, the smallest id
        among the open keys it holds. None: it writes nothing."""
        if M.own_part(self.W, c) is not None:
            ok = (c, M.okey(c)) in v.okeys and v.devs.get(d.id, (0, False))[1]
            return M.okey(c) if ok else None
        ks = sorted(k for c2, k in v.held if c2 == c and (c, k) not in v.kclosed)
        return ks[0] if ks else None

    def ev_write(self, e):
        d, W, given = self.devs[e['d']], self.W, e['given']
        v = d.view()
        if e['id'] is None:
            if e['honest'] and e['auth'] is not None:
                a = W.S[D(e['auth'])]
                c = a.id if a.kind in ('create',) + M.OWN_KINDS else a.col
                self.same('a key to write under', self.key_for(d, v, c), None)
                self.cnt['write: none made, checked'] += 1
            return
        en = W.E[D(e['id'])]
        if e['honest']:
            a = W.S[en.auth]
            c = a.id if a.kind in ('create',) + M.OWN_KINDS else a.col
            self.same('dev', en.dev, d.id)
            self.same('sig', en.sig, ('D', d.id))
            if 'key' not in given:
                self.same('gen', en.gen, self.key_for(d, v, c))
            if 'replaces' not in given:
                rep = set()
                for f in en.set | en.dele:
                    rep |= v.names.get((c, en.item, f), frozenset())
                self.same('replaces', en.replaces, frozenset(rep))
            if 'prev' not in given:
                self.same('prev', en.prev, d.tip.get(en.auth))
            self.cnt['write: rules checked'] += 1
        d.hd.add(en.id)
        if en.set:
            d.pl.add(en.id)
        d.tip[en.auth] = en.id
        d._v = None

    def ev_offer(self, e):
        d, i = self.devs[e['d']], D(e['id'])
        self.called = False
        if e['what'] == 's':
            self.called = True
            s = self.W.S[i]
            if e['r'] == 'refuse' and s.kind in ('deviceAdd', 'deviceRemove') and s.by not in d.st and \
                    s.sig == ('P', s.by) and (s.kind != 'deviceAdd' or s.cosig == ('D', s.id)):
                self.note('a guest statement refused because its signer is no person anywhere in the world '
                          '(model.stmt_take, line 92); by what it holds the device would wait')
            self.same('answer', d.take_stmt(i), e['r'])
            return
        sh, W = self.sh, self.W
        it = self.items.get(e['item']) if e['item'] is not None else None
        byid = e['byid']
        v0 = d.view()
        hold = [self.devs[h] for h in e['cands']] if 'cands' in e else [self.devs[e['giver']]]
        for g in hold:
            if i not in g.hd:        # check.Run.step takes an explicit giver as it is
                self.note('an offer from a giver that does not hold the entry')
        if e['routed'] and it is None:
            hold = [g for g in hold if i in g.hd and sh.may_give(g, d, i)]
        own, notown = sh.part(i), False
        if own is not None:
            if it is None:
                hold = [g for g in hold if g.bad or sh.may_give(g, d, i)]
            if not d.bad:
                h0 = hold
                hold = [g for g in hold if M.own_giver(v0, d.person, g.id)]
                notown = bool(h0) and not hold
        sh._need = {}
        ok = hold if it is not None else [g for g in hold if sh.f2(d, g, i)]
        if not ok:
            r = 'notown' if notown else 'wait' if hold else 'none'
        else:
            src = self.devs.get(e.get('src'))
            pay = e['pay']
            withpl = [g for g in ok if i in (g.pl if it is None else it.pl)]
            if pay and not withpl:
                self.fail('a payload offered by no giver that holds it')
            if src is not None and src not in (withpl if pay else ok):
                self.fail('a giver the rules do not let give')
            if byid:
                comes = ()
            elif it is not None:
                comes = sh.comes(set(it.hs), d, i)
            elif src is not None:
                comes = sh.comes(src.hd, d, i)
            else:
                self.fail('the giver is not in the trace')
            self.same('headers that come with it', X.ids(comes), e['comes'])     # a set
            r = d.take_entry(i, pay, byid, comes)
            self.called = True
            en = W.E[i]
            if r == 'refuse' and not byid and (en.dev not in d.st | d.kept or en.auth not in d.st):
                self.note('an entry refused by rule 1 or 2 read off a deviceAdd or auth the device does not hold '
                          '(model.allowed via entry_takeable, line 692); by what it holds the device would wait')
        self.same('answer', r, e['r'])

    def ev_take(self, e):
        d, i = self.devs[e['d']], D(e['id'])
        if e['what'] == 's':
            r = d.take_stmt(i)
        else:
            r = d.take_entry(i, e['pay'], e['byid'], tuple(D(x) for x in e['comes']))
        self.same('answer', r, e['r'])

    def ev_erase(self, e):
        self.same('erased', sorted(I(x) for x in self.devs[e['d']].erase()), e['gone'])

    def ev_drop_void(self, e):
        self.same('dropped', sorted(I(x) for x in self.devs[e['d']].drop_void()), e['gone'])

    def ev_ask(self, e):
        d = self.devs[e['d']]
        whom = self.sh.ask(d, {D(c) for c in e['cols']}, count=False)
        inv = {id(x): h for h, x in self.devs.items()}
        self.same('whom it asks', [inv[id(x)] for x in whom], e['whom'])

    def ev_leave(self, e):
        self.items[e['item']] = Item(e, self.devs)

    def ev_arrive(self, e):
        pass

    def ev_state(self, e):
        pass

    def ev_backup(self, e):
        pass

    def ev_copy(self, e):
        d = self.devs[e['d']]
        cp = copies.Copy(self.W, d, D(e['c']))
        self.copies[e['copy']] = cp
        for a in ('st', 'hd', 'pl', 'kept'):
            self.same('copy ' + a, X.ids(getattr(cp, a)), e[a])
        self.same('the copy read', X.enc_read(cp.at_stop), e['read'])

    def ev_merge(self, e):
        self.same('local copies', True, e['one_device'])
        m = copies.merged(self.W, [self.copies[n] for n in e['copies']])
        self.same('the merged copy', X.enc_merged(m), e['merged'])

    def ev_end(self, e):
        for hk, dl in (e.get('after') or {}).items():
            self.exp[int(hk)] = X.apply(self.exp[int(hk)], dl)
        for h in self.devs:
            self.check(h)


# ---------------------------------------------------------------------------------------------------- the audit
MODEL_FILES = ('model.py', 'check.py', 'gen.py', 'mail.py', 'copies.py')


class WorldDict(dict):
    """World.S or World.E that notes a read of an id the device being judged does not hold (Audit)."""
    def __init__(self, kind, data):
        dict.__init__(self, data)
        self.kind = kind

    def _chk(self, k):
        if Audit.stack and Audit.stack[-1] is not None:
            Audit.read(self.kind, k)

    def __getitem__(self, k):
        self._chk(k)
        return dict.__getitem__(self, k)

    def get(self, k, d=None):
        self._chk(k)
        return dict.get(self, k, d)

    def __contains__(self, k):
        self._chk(k)
        return dict.__contains__(self, k)


class OrdSet(frozenset):
    """A set walked in a fixed order, ascending or descending (Audit: does an answer depend on the order?)."""
    def __new__(cls, xs, desc):
        o = frozenset.__new__(cls, xs)
        o.desc = desc
        return o

    def __iter__(self):
        return iter(sorted(frozenset.__iter__(self), reverse=self.desc))


class OrdMut(set):
    def __iter__(self):
        return iter(sorted(set.__iter__(self), reverse=self.desc))


class Audit:
    """--audit: (1) every read of World.S or World.E, by a rule judging one device, of an id that device does not hold
    (statements: `st` or `kept`; entries: `hd`, the entry offered, the headers that come with it), by the rule's line;
    (2) every answer worked out again with each device's statements and headers walked in ascending and in descending
    order, and every erasing with its payloads so walked; an answer that differs depends on the order."""
    stack, reads, ex, order, where, R = [], Counter(), {}, Counter(), '', None
    patched = False

    @classmethod
    def on(cls, R, name):
        cls.R, cls.where = R, name
        R.W.S, R.W.E = WorldDict('statement', R.W.S), WorldDict('entry', R.W.E)
        R.audit = cls
        if not cls.patched:
            cls.patch()

    @classmethod
    def ctx(cls, st, hd, void=frozenset()):
        return (frozenset(st), frozenset(hd), frozenset(void))

    @classmethod
    def read(cls, kind, k):
        known_s, known_e, void = cls.stack[-1]
        if k in (known_s if kind == 'statement' else known_e):
            return
        f, sites = sys._getframe(3), []
        while f is not None and len(sites) < 2:
            b = os.path.basename(f.f_code.co_filename)
            if b in MODEL_FILES:
                sites.append('%s:%s:%d' % (b, f.f_code.co_name, f.f_lineno))
            elif sites:
                break
            f = f.f_back
        if not sites:
            return
        exists = dict.__contains__(cls.R.W.S if kind == 'statement' else cls.R.W.E, k)
        what = 'a %s it does not hold%s' % (kind, ' (it found it void)' if k in void else '' if exists
                                            else ' (that exists nowhere yet)')
        key = (sites[0], what, ' <- '.join(sites[1:]))
        cls.reads[key] += 1
        cls.ex.setdefault(key, '%s, event %d' % (cls.where, cls.R.n))

    @classmethod
    def patch(cls):
        cls.patched = True

        def around(owner, name, ctxf):
            orig = owner.__dict__[name]

            def f(*a, **k):
                if Audit.R is None:
                    return orig(*a, **k)
                Audit.stack.append(ctxf(*a, **k))
                try:
                    return orig(*a, **k)
                finally:
                    Audit.stack.pop()
            setattr(owner, name, f)
        dv = lambda d, extra_e=(): cls.ctx(d.st | d.kept, d.hd | set(extra_e), d.voided)
        around(M, 'compute', lambda W, st, hd, early=frozenset(), var=None, kept=frozenset(), person=None:
               cls.ctx(set(st) | set(kept), hd))
        around(M.Device, 'take_stmt', lambda self, i: cls.ctx(self.st | self.kept | {i}, self.hd, self.voided))
        around(M.Device, 'take_entry', lambda self, i, payload=True, byid=False, comes=():
               dv(self, {i} | set(comes)))
        for n in ('erase', 'drop_void', 'stopped'):
            around(M.Device, n, lambda self: dv(self))
        around(M.Device, 'refetch', lambda self, i: dv(self, {i}))
        around(M.Device, 'byid_takeable', lambda self, e: dv(self, {e.id}))
        around(M.Device, 'entry_takeable', lambda self, e, comes=(): dv(self, {e.id} | set(comes)))
        around(check.Run, 'f2', lambda self, X, D, i: cls.ctx(X.st | X.kept | D.st | D.kept, X.hd | {i}, X.voided))
        around(check.Run, 'may_give', lambda self, D, X, j: dv(D, {j}))
        around(check.Run, 'ask', lambda self, X, cols, count=True: dv(X))
        around(gen.Sim, 'keyparts', lambda self, X, s: cls.ctx(X.st | X.kept | {s.id}, X.hd, X.voided))
        around(gen.Sim, 'keycare', lambda self, X: dv(X))
        around(gen.Sim, 'cuts', lambda self, X, pred, mode='default': dv(X))
        around(mail.MailRun, 'missing', lambda self, X, it: dv(X))
        Shim.f2, Shim.may_give, Shim.comes, Shim.ask = check.Run.f2, check.Run.may_give, check.Run.comes, check.Run.ask
        Shim.keyparts, Shim.keycare, Shim.cuts, Shim.missing = (gen.Sim.keyparts, gen.Sim.keycare, gen.Sim.cuts,
                                                                mail.MailRun.missing)
        r_check, r_erase, r_offer = Replay.check, Replay.ev_erase, Replay.ev_offer

        def check_(self, h):
            d = self.devs[h]
            Audit.stack.append(dv(d))
            try:
                r_check(self, h)
                Audit.order_view(self, h)
            finally:
                Audit.stack.pop()

        def offer_(self, e):
            d = self.devs[e['d']]
            gs = [self.devs[x] for x in (e.get('cands') or ([e['giver']] if e.get('giver') is not None else []))]
            st, hd = set(d.st | d.kept), set(d.hd) | {D(e['id'])}
            for g in gs:
                st |= g.st | g.kept
                hd |= g.hd
            i = D(e['id'])
            if e['what'] == 's':
                Wl, c = cls.local(self, d, st={i})
            else:
                Wl, c = cls.local(self, d, hd={i} | {D(x) for x in e.get('comes') or ()})
            Audit.stack.append(cls.ctx(st, hd, d.voided))
            try:
                r_offer(self, e)
            finally:
                Audit.stack.pop()
            if self.called:
                Audit.stack.append(None)
                try:
                    r = c.take_stmt(i) if e['what'] == 's' else c.take_entry(
                        i, e.get('pay', False), e.get('byid', False), tuple(D(x) for x in e.get('comes') or ()))
                finally:
                    Audit.stack.pop()
                cls.differs(self, 'offer of a %s' % ('statement' if e['what'] == 's' else 'header by id' if e.get('byid')
                                                     else 'entry'), r, e['r'])

        def erase_(self, e):
            Audit.order_erase(self, e)
            r_erase(self, e)
        Replay.check, Replay.ev_erase, Replay.ev_offer = check_, erase_, offer_

    @classmethod
    def local(cls, R, d, st=(), hd=()):
        """A world that holds only what device d holds (its statements, kept ones and headers), and st, hd; and d in it."""
        W = M.World(Draws())
        W.type, W.host = R.W.type, R.W.host
        S, E = dict.__getitem__, dict.__getitem__
        W.S = {i: S(R.W.S, i) for i in set(d.st) | set(d.kept) | set(st) if dict.__contains__(R.W.S, i)}
        W.E = {i: E(R.W.E, i) for i in set(d.hd) | set(hd) if dict.__contains__(R.W.E, i)}
        c = M.Device(W, d.person)
        for a in X.SETS:
            setattr(c, a, set(getattr(d, a)))
        c.id, c.var, c.tip, c.bad = d.id, dict(d.var), dict(d.tip), d.bad
        return W, c

    @classmethod
    def differs(cls, R, what, got, want, h=None):
        cls.order['(local: %s worked out)' % what] += 1
        if got != want:
            if isinstance(got, dict):
                ks = sorted(k for k in set(got) | set(want) if got.get(k) != want.get(k))
                key = ('LOCAL %s: %s' % (what, ', '.join(ks)),)
            else:
                key = ('LOCAL %s: %s by what it holds, %s by the world' % (what, got, want),)
            cls.order[key] += 1
            cls.ex.setdefault(key, '%s, event %d%s' % (cls.where, R.n, '' if h is None else ', device %d' % h))

    @classmethod
    def order_view(cls, R, h):
        d0 = R.devs[h]
        Wl, c = cls.local(R, d0)
        Audit.stack.append(None)
        try:
            fresh = M.compute(R.W, d0.st, d0.hd, d0.early, d0.var, d0.kept, person=d0.person)
            cls.differs(R, 'answers', X.answers(Wl, c, c.view()), X.answers(R.W, d0, fresh), h)
        finally:
            Audit.stack.pop()
        d, W = R.devs[h], R.W
        outs = []
        for desc in (False, True):
            v = M.compute(W, OrdSet(d.st, desc), OrdSet(d.hd, desc), d.early, d.var, OrdSet(d.kept, desc),
                          person=d.person)
            outs.append(X.answers(W, d, v))
        cls.order['(order: answers worked out in both orders)'] += 1
        if outs[0] != outs[1]:
            ks = sorted(k for k in outs[0] if outs[0][k] != outs[1][k])
            key = ('model.compute: ' + ', '.join(ks),)
            cls.order[key] += 1
            cls.ex.setdefault(key, '%s, event %d, device %d' % (cls.where, R.n, h))

    @classmethod
    def order_erase(cls, R, e):
        d = R.devs[e['d']]
        gone = []
        for desc in (False, True):
            c = M.Device(R.W, d.person)
            for a in X.SETS:
                setattr(c, a, set(getattr(d, a)))
            c.id, c.var, c.tip = d.id, dict(d.var), dict(d.tip)
            c.pl = OrdMut(d.pl)
            c.pl.desc = desc
            gone.append(sorted(c.erase()))
        cls.order['(order: erasings worked out in both orders)'] += 1
        Wl, c = cls.local(R, d)
        Audit.stack.append(None)
        try:
            cls.differs(R, 'erase', sorted(c.erase()), gone[0])
        finally:
            Audit.stack.pop()
        if gone[0] != gone[1]:
            key = ('model.Device.erase: the payloads erased',)
            cls.order[key] += 1
            cls.ex.setdefault(key, '%s, event %d' % (cls.where, R.n))

    @classmethod
    def report(cls):
        print('== audit: reads of an object the device judged does not hold, by the rule\'s line')
        for k in sorted(cls.reads, key=lambda k: (-cls.reads[k], k)):
            print('  %7d  %s  %s%s   e.g. %s' % (cls.reads[k], k[0], k[1], ('  (from %s)' % k[2]) if k[2] else '',
                                              cls.ex[k]))
        print('== audit: answers that change with the order in which a set is walked (order), or that a device holding only '
              'its own objects would give otherwise (LOCAL)')
        for k in sorted(cls.order, key=lambda k: k if isinstance(k, str) else k[0]):
            print('  %7d  %s%s' % (cls.order[k], k if isinstance(k, str) else k[0],
                                   '   e.g. ' + cls.ex[k] if k in cls.ex else ''))


def files(args):
    if args:
        return args
    out = []
    for r, _, fs in os.walk(os.path.join(HERE, 'traces')):
        out += [os.path.join(r, f) for f in fs if f.endswith('.json') and f != 'index.json']
    return sorted(out)


def check_corpus(root, source):
    """Check the complete export without replaying histories or changing files."""
    def read(path):
        try:
            raw = (root / path).read_bytes()
            return json.loads(raw.decode('utf-8')), len(raw)
        except (OSError, ValueError) as error:
            raise ValueError(f'{path}: {error}') from error

    def field(path, obj, key, expected):
        if not isinstance(obj, dict) or key not in obj:
            raise ValueError(f'{path}: missing {key}, expected {expected!r}')
        if type(obj[key]) is not type(expected) or obj[key] != expected:
            raise ValueError(f'{path}: {key} expected {expected!r}, got {obj[key]!r}')

    index, _ = read('index.json')
    field('index.json', index, 'source', source)
    rows = index.get('traces')
    if not isinstance(rows, list) or not rows:
        raise ValueError('index.json: expected a nonempty traces list')
    available = {p.relative_to(root).as_posix() for p in root.rglob('*.json')}
    available.discard('index.json')
    seen = set()
    for i, row in enumerate(rows):
        path = row.get('path') if isinstance(row, dict) else None
        if not isinstance(path, str):
            raise ValueError(f'index.json: traces[{i}] expected a path')
        if path in seen:
            raise ValueError(f'index.json: duplicate path {path}')
        seen.add(path)
        if path not in available:
            raise ValueError(f'index.json: missing trace {path}')
        trace, size = read(path)
        if not isinstance(trace, dict) or not isinstance(trace.get('events'), list):
            raise ValueError(f'{path}: expected an events list')
        field(path, trace.get('head'), 'source', source)
        field(path, row, 'bytes', size)
        field(path, row, 'events', len(trace['events']))
        if 'cut' not in trace['head']:
            raise ValueError(f'{path}: missing head.cut')
        field(path, row, 'cut', trace['head']['cut'])
    if available - seen:
        raise ValueError(f'index.json: unindexed traces {sorted(available - seen)}')
    return len(seen)


def main(argv):
    if '--check-corpus' in argv:
        if argv != ['--check-corpus']:
            sys.exit('Use --check-corpus alone to verify the whole export.')
        try:
            count = check_corpus(Path(X.OUT), X.source_hash())
        except (ValueError, OSError) as error:
            sys.exit(f'{error}\nSee feature/native-account/README.md#tests to regenerate and review the traces.')
        print(f'{count} traces match the model sources and index')
        return
    audit = '--audit' in argv
    strict = '--strict' in argv
    argv = [a for a in argv if not a.startswith('--')]
    src = X.source_hash()
    bad, tot = 0, Counter()
    for p in files(argv):
        with open(p, encoding='utf-8') as fh:
            T = json.load(fh)
        stale = ' (made by other model sources)' if T['head']['source'] != src else ''
        R = Replay(T, strict=strict)
        if audit:
            Audit.on(R, os.path.relpath(p, HERE))
        try:
            c = R.run()
            tot.update(c)
            tot['traces'] += 1
            print('ok    %-45s %6d events%s%s' % (os.path.relpath(p, HERE), len(T['events']), stale, ''.join(
                '; note: %s (%d: events %s)' % (k, n, ' '.join(map(str, R.where[k][:5]))) for k, n in sorted(R.notes.items()))))
        except Mismatch as m:
            bad += 1
            print('FAIL  %-45s %s%s' % (os.path.relpath(p, HERE), m, stale))
    print('== %d traces replayed, %d failed; events: %s' % (tot['traces'] + bad, bad,
                                                           ', '.join('%s %d' % kv for kv in sorted(tot.items()))))
    if audit:
        Audit.report()
    sys.exit(1 if bad else 0)


if __name__ == '__main__':
    main(sys.argv[1:])
