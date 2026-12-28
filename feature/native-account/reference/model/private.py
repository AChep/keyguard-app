"""private.py - a private account: one person, the host, and their devices. The account's type is in its genesis; a
private account refuses the six kinds of statement that concern another person (model.PRIVATE_REFUSED, rule A2),
and nothing else in the model differs. PrivRun: random histories of three or four devices of the host, two or
three collections, edits, devices paired, removed (lost or not) and cut (also one paired just now that the
cutting device has not heard of, two cuts of one device, writes after the cut), branches as a restore makes
them, purge, collectionDelete, a statement lost with its device, a device running a modified app or held
unlocked by a thief, and a modified app with the app password that signs a personAdd, a grant and a rekey. Every
law of check.py runs at every step; laws 43 and 44 are the private account's."""
from collections import Counter
import model as M
from model import col_of
from check import Run
from gen import MAXT

BREAKS = ('private_takes_guest', 'keys_anywhere')


class PrivRun(Run):
    def __init__(self, seed, moves=()):
        super().__init__(seed, moves, atype='private')

    def honest(self):
        return [d for d in self.hs if not d.bad and d.view().devs.get(d.id, (0, False))[1]]

    def p_pair(self):
        Y = self.rng.choice(self.honest() or self.hs[:1])
        X = self.new_device(Y)
        self.hs.append(X)
        for _ in range(2):
            self.edit(X)

    def p_remove(self):
        r = self.rng
        cand = [d for d in self.hs[1:] if not d.bad]
        if not cand:
            return
        Z = r.choice(cand)
        Y = r.choice(self.honest() or [Z])
        lost = Z is not Y
        self.sign(Y, 'deviceRemove', device=Z.id, lost=lost)
        if lost and r.random() < .5:           # a thief keeps writing on the lost device
            Z.bad = True
            self.after(Z)

    def p_cut(self):
        r = self.rng
        hon = self.honest()
        if len(hon) < 2:
            return
        Hd, Ho = r.sample(hon, 2)
        X = r.choice([d for d in self.hs[1:] if d is not Hd] or [Ho])
        if X is self.hs[0]:
            return
        if self.mv('race_add', .5):           # a device paired just now, that Hd has not heard of
            X = self.new_device(Ho)
            self.hs.append(X)
            for _ in range(2):
                self.edit(X)
        self.sign(Hd, 'deviceCut', device=X.id, cuts=self.cuts(Hd, lambda e: e.dev == X.id), dflt=True)
        if self.mv('multi_remove', .5):
            self.sign(Ho, 'deviceCut', device=X.id, cuts=self.cuts(Ho, lambda e: e.dev == X.id), dflt=True)
        if self.mv('after_cut', .6) and X.tip:
            X.bad = True
            self.after(X)

    def p_modded(self):
        """A device of the host running a modified app, or held unlocked by a thief: forged signatures, a prev or a
        replaces naming what nobody signed, a clock set ahead."""
        r, W = self.rng, self.W
        cand = [d for d in self.hs[1:] if not d.bad and d.view().devs.get(d.id, (0, False))[1]]
        if not cand or not self.auths(cand[0]):
            return
        X = r.choice(cand)
        a = r.choice(self.auths(X))
        t = X.tip.get(a)
        Y = r.choice([d for d in self.devs if d is not X])
        e = self.rogue(X, a)
        if e is not None:
            e.sig = ('D', Y.id)
            X.tip[a] = t
        self.rogue(X, a, replaces=[W.newid()])
        self.rogue(X, a, prev=W.newid())
        X.tip[a] = t
        self.rogue(X, a, time=MAXT)
        self.cnt['private: a device running a modified app'] += 1

    def p_forbidden(self):
        """A modified app that has the app password signs a personAdd, a grant and a rekey with the host's key."""
        Hm = self.new_device(self.hs[0])
        Hm.bad = True
        W = self.W
        p = self.sign(Hm, 'personAdd')
        self.sign(Hm, 'grant', col=self.cs[0], person=p.id, level='edit')
        k = W.newid()
        self.sign(Hm, 'rekey', kn=((self.cs[0], k, frozenset()),), kb=((W.host, frozenset({k})), (p.id, frozenset({k}))))
        k2 = W.newid()                          # a keys part on a settings statement, which nobody reads
        self.sign(Hm, 'settings', kn=((self.cs[0], k2, frozenset()),), kb=((W.host, frozenset({k2})),))
        self.cnt['private: the six kinds signed by a modified app'] += 1

    def play(self):
        r, W = self.rng, self.W
        H1 = self.devs[0]
        self.hs = [H1] + [self.new_device(H1) for _ in range(r.randint(2, 3))]
        self.guests, self.viewer, self.gr = [], None, {}
        self.cs = [self.sign(r.choice(self.hs), 'create').id for _ in range(r.randint(2, 3))]
        self.mix(4)
        acts = [self.a_keys, self.p_pair, self.p_remove, self.p_remove, self.p_cut, self.p_cut, self.p_modded,
                self.p_forbidden, self.a_purge, self.a_delete, self.a_branch, self.a_branch, self.a_lost]
        r.shuffle(acts)
        for a in acts:
            a()
            self.mix(2)
        self.settle()
        self.kyend()
        self.converge()
        self.counts()

    def counts(self):
        """What a private account does not carry, counted: keys made and by which statement, rekeys, closed keys,
        devices with no open key."""
        W, S, c = self.W, self.W.S, self.cnt
        for k in ('private: active devices with no open key of a collection they hold', 'private: keys closed, at the end, '
                  'per device', 'private: rekey statements a device holds', 'keys made because none was open',
                  'keyboxes that repair'):
            c[k] += 0
        held = set().union(*(d.st for d in self.good()))
        for s in S.values():
            if s.kn and s.id in held:
                c['private: keys declared, by statements a device took: %s' % s.kind] += len(s.kn)
        c['private: rekey statements a device holds'] += sum(
            1 for d in self.devs for j in d.st if S[j].kind == 'rekey')
        for d in self.good():
            v = d.view()
            c['private: keys closed, at the end, per device'] += len(v.kclosed)
            if v.devs.get(d.id, (0, False))[1]:
                for col in v.colls:
                    if col in d.st and not {q for q in v.held - v.kclosed if q[0] == col}:
                        c['private: active devices with no open key of a collection they hold'] += 1
