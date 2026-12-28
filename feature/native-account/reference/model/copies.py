"""A guest device freezes its view on each loss of access. Only successive copies of one collection on that device
are read together. Laws K1 to K6 and check KD."""
from collections import defaultdict
import model as M
from model import VOID, col_of
from check import Run

BREAKS = ('merge_skip_cut', 'merge_purge_union', 'merge_drop_shadowed', 'copy_live', 'rejoin_replaces', 'show_seen',
          'merge_purge_common', 'also_seen')


class Copy:
    """What one device holds when it stops reading collection c: statements, headers, payloads, kept deviceAdds."""
    def __init__(self, W, D, c):
        self.W, self.D, self.dev, self.c = W, D, D.id, c
        self.st, self.hd, self.pl, self.kept = (frozenset(x) for x in (D.st, D.hd, D.pl, D.kept))
        self.at_stop = self.read()

    def read(self):
        """The copy alone: items present (it holds a header of the item and no purge that names it), the purges it
        holds, the current value of each field, and each entry's answer."""
        W, c = self.W, self.c
        v = M.compute(W, self.D.st if 'copy_live' in M.BREAK else self.st, self.hd, kept=self.kept,
                      person=self.D.person)
        its = {(c, W.E[i].item) for i in self.hd if col_of(W, W.E[i]) == c}                            # device's st now
        cur = frozenset((k, w) for k, (w, _) in v.win.items()
                        if k[0] == c and w is not None and k[:2] not in v.purged)
        return frozenset(its - v.purged), frozenset(i for i in v.cnt if W.S[i].kind == 'purge'), cur, v.est


def merged(W, cps):
    """The merged copy: items, and per field (current, also there, shows with the item, what it shows, what the current
    entry has seen)."""
    cps = list(dict.fromkeys(cps))
    if len({(cp.D, cp.c) for cp in cps}) != 1:
        raise ValueError('expected copies of one collection on one device')
    c, rs = cps[0].c, [cp.read() for cp in cps]
    st, hd, pl, kept = (frozenset().union(*(getattr(cp, a) for cp in cps)) for a in ('st', 'hd', 'pl', 'kept'))
    # Keep an add made void by a later loss beside its headers, as on the device.
    kept |= {j for j in st if W.S[j].kind == 'deviceAdd' and M.void_by_lists(W, W.S[j], st)
             and any(W.E[h].dev == j for h in hd)}
    held = {(c, W.E[i].item) for i in hd if col_of(W, W.E[i]) == c}
    items = frozenset().union(*(r[0] for r in rs))          # the items that some copy has
    if 'merge_purge_union' in M.BREAK:        # break: the purges of every copy apply
        items = frozenset(held) - {(W.S[p].col, it) for p in frozenset.union(*(r[1] for r in rs)) for it in W.S[p].items}
    elif 'merge_purge_common' in M.BREAK:     # break: an item stays if another copy stopped without the purge
        items = frozenset(held) - {(W.S[p].col, it) for p in frozenset.intersection(*(r[1] for r in rs))
                                   for it in W.S[p].items}
    if 'merge_skip_cut' in M.BREAK:
        st = frozenset(i for i in st if W.S[i].kind != 'deviceCut')
    v = M.compute(W, frozenset(i for i in st if W.S[i].kind != 'purge'), hd, kept=kept, person=cps[0].D.person)
    was = defaultdict(set)
    for r in rs:
        for k, w in r[2]:
            was[k].add(w)
    show = {}
    for k in set(was) | {k for k in v.win if k[0] == c}:
        if k[:2] in items:
            now, also = v.win.get(k, (None, frozenset()))
            what = M.shown(W, v, pl, k)[0]     # a field shown as not received has no current value: nothing hides
            hid = frozenset(was[k] & v.seen(now)) if what in ('value', 'deleted') else frozenset()
            sh = frozenset(was[k] - {now} - also - (frozenset() if 'show_seen' in M.BREAK else hid))
            if 'also_seen' in M.BREAK:         # break: a value the current entry has seen is also there
                also = also | hid
            show[k] = (now, also, frozenset() if 'merge_drop_shadowed' in M.BREAK else sh, what, hid)
    return items, show, hd, kept


class CopyRun(Run):
    def __init__(self, seed, moves=()):
        self.copies, self.allc = defaultdict(list), defaultdict(list)
        super().__init__(seed, moves)

    def step(self, X, kind, i, **kw):
        """A guest's device stops reading c when a statement takes its access away: it makes a copy."""
        v0 = X.view() if kind == 's' and X.person != self.W.host and X.id is not None else None
        r = super().step(X, kind, i, **kw)
        if v0 is not None and r == 'take':
            v1 = X.view()
            on = lambda v, c: v.devs.get(X.id, (0, False))[1] and v.access.get((X.person, c), 0) >= 1
            for c in sorted(c for (p, c) in v0.access if p == X.person and on(v0, c) and not on(v1, c)):
                cp, key = Copy(self.W, X, c), (X, c)
                if 'rejoin_replaces' in M.BREAK:         # break: a later loss replaces the device's earlier copy
                    self.copies[key].clear()
                self.copies[key].append(cp)
                self.allc[key].append(cp)
                self.cnt['kept copies made'] += 1
        return r

    def one_device(self, sub, m):
        """KD: the merged reading's answers are those of one device that took every statement and header of the
        copies (statements by a void deviceAdd kept beside its headers), purges aside."""
        W = self.W
        D = M.Device(W, sub[0].D.person)
        D.hd = set(m[2])
        for cp in sub:
            for j in sorted(cp.st | cp.kept, key=W.order.get):
                if W.S[j].kind != 'purge':
                    D.take_stmt(j)
        mine = M.compute(W, frozenset(D.st), frozenset(m[2]), kept=frozenset(D.kept), person=D.person)
        st = frozenset().union(*(cp.st for cp in sub))
        v = M.compute(W, frozenset(i for i in st if W.S[i].kind != 'purge'), m[2], kept=m[3], person=D.person)
        now = {k: w for k, (w, _) in mine.win.items()}   # and the join's
        return mine.est == v.est and all(f[0] == now.get(k) for k, f in m[1].items())   # own answers, not a recomputing

    def klaws(self):
        W = self.W
        for key, cps in self.copies.items():
            for n in range(1, len(cps) + 1):
                sub = cps[:n]
                items, show, hd, kept = m = merged(W, sub)
                k = self.rng.randint(0, n - 1)               # K1: order, meeting again, and a merged set met again
                for other in (sub[::-1], self.rng.sample(sub, n), sub + sub[:1], sub[k:] + sub[:k + 1]):
                    self.law('K1', merged(W, other) == m, sub[0].dev)
                self.law('K6', items <= frozenset().union(*(cp.read()[0] for cp in sub)), sub[0].dev)   # no item that
                self.law('KD', self.one_device(sub, m), sub[0].dev)                                    # no copy has
                for cp in sub:                               # K2: nothing current is void under one copy's statements
                    off = 'keys_off' not in M.MODE           # its cut-offs judged against the
                    M.MODE.add('keys_off')                   # joined headers, every one readable, not filtered by
                    vi = M.compute(W, cp.st, hd, kept=kept, person=cp.D.person)   # that copy's own keys
                    if off:
                        M.MODE.discard('keys_off')
                    self.law('K2', not any(f[0] is not None and vi.est.get(f[0]) == VOID for f in show.values()), cp.dev)
                    pr, _, cur, _ = cp.read()                # K3: loses no item and no current value
                    self.law('K3', pr <= items and all(k in show and (w == show[k][0] or w in show[k][1] | show[k][2]
                                                                      | show[k][4]) for k, w in cur)
                             and not any((f[1] | f[2]) & f[4] for f in show.values()), cp.dev)   # nor also there
                self.cnt['K: merged copies read'] += 1
                self.cnt['K: fields that show a value with the item'] += sum(bool(f[2]) for f in show.values())
            self.law('K4', merged(W, cps) == merged(W, self.allc[key]), cps[0].dev)  # a later loss joins like any copy
        for cps in self.allc.values():
            for cp in cps:
                self.law('K5', cp.read()[:3] == cp.at_stop[:3], cp.dev)            # fixed when the device stopped

    def play(self):
        r, W = self.rng, self.W
        H1 = self.devs[0]
        self.hs = [H1, self.new_device(H1)]
        K = self.new_person(H1)
        Wr = self.new_person(self.hs[1])
        ws = [Wr, self.new_device(Wr)]
        c = self.sign(H1, 'create').id
        self.cs, gk = [c], self.sign(H1, 'grant', col=c, person=K.person, level='edit').id
        self.sign(r.choice(self.hs), 'grant', col=c, person=Wr.person, level='edit')
        for X in self.devs:
            for kind, i in list(self.pool):
                self.step(X, kind, i)

        def burst():
            for X in r.sample(self.devs, 3):
                for _ in range(r.randint(1, 3)):
                    self.edit(X)
            for X in r.sample(self.devs, 3):
                self.deliver(X, r.randint(3, 15))
            if r.random() < .3:                        # D4 e and f, now and then
                self.keycare(r.choice(self.hs))
            if r.random() < .3:                        # the host cuts a writer's device, or purges an item
                Hd, D = r.choice(self.hs), r.choice(ws)
                self.sign(Hd, 'deviceCut', device=D.id, cuts=self.cuts(Hd, lambda e: e.dev == D.id), dflt=True)
            elif r.random() < .2 and self.items[c]:
                self.sign(r.choice(self.hs), 'purge', col=c, items=frozenset({r.choice(self.items[c])}))
        for _ in range(4):
            burst()
        # Lose access, regain it on the same device and lose it again, possibly for good.
        Hd = r.choice(self.hs)
        self.step(K, 's', self.sign(Hd, 'revoke', grant=gk, cuts=self.cuts(Hd, lambda e: e.auth == gk), dflt=True).id)
        burst()
        g2 = self.sign(Hd, 'grant', col=c, person=K.person, level='edit').id
        self.step(K, 's', g2)
        self.deliver(K, 20)
        self.edit(K, auth=g2)
        burst()
        how = r.choice(('revoke', 'personRemove', 'collectionDelete'))
        if how == 'revoke':
            s = self.sign(Hd, 'revoke', grant=g2, cuts=self.cuts(Hd, lambda e: e.auth == g2), dflt=True)
        elif how == 'personRemove':
            s = self.person_remove(Hd, K.person)
        else:
            s = self.sign(Hd, 'collectionDelete', col=c)
        self.step(K, 's', s.id)
        self.klaws()
