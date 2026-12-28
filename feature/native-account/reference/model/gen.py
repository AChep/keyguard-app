"""Generate account histories with concurrent signing, removals and adversarial moves.

MOVES selects the available operations. Sim.pool contains everything ever signed. An honest
writer uses the open key with the smallest id and cannot write without one. Each revoke or
personRemove rotates keys. A host device seals a key only when it holds every removal named
in its `after` field. Entering the app password triggers keybox repair through keycare."""
import random
from collections import Counter, defaultdict
import model as M
from model import COUNT

MOVES = ('removed_signs', 'after_cut', 'bad_last', 'multi_remove', 'grant_race', 'viewer_writes',
         'bad_replaces', 'max_time', 'branch', 'remove_other', 'race_add', 'plant_cover',
         'foreign_prev', 'forge_sig', 'regrant', 'lost_stmt', 'forged_prev', 'void_add', 'foreign_gen', 'foreign_header',
         'own_removed', 'own_other_writer', 'own_foreign',    # modified apps and the private part
         'own_target')                                        # host statements that name a person's statement
MAXT = 10 ** 9


class Sim:
    def __init__(self, seed, moves=MOVES, atype='shareable'):
        self.rng = r = random.Random(seed)
        self.W = W = M.World(r)
        W.type = atype                       # genesis(type, ...): the account's type
        self.seed, self.moves, self.cnt, self.pool, self.devs = seed, set(moves), Counter(), [], []
        self.rogue_e = set()                 # entries a modified app signed
        self.W.ckey, self.W.kat = {}, {}     # a collection's first key; when a key was declared (W.order)
        self.items = defaultdict(list)
        g = W.add(W.S, kind='genesis', prev=frozenset(), n=1, type=atype)
        g.by, g.sig, W.host = g.id, ('P', g.id), g.id
        self.pool.append(('s', g.id))
        h = self.device(g.id)
        h.st.add(g.id)
        self.enrol(h)

    def device(self, person):
        d = M.Device(self.W, person)
        self.devs.append(d)
        return d

    def sign(self, X, kind, by=None, **f):
        W, P = self.W, by or X.person
        mine = [W.S[i] for i in X.st if W.S[i].by == P]
        named = {j for s in mine for j in s.prev}
        s = W.add(W.S, kind=kind, by=P, sig=('P', X.person), n=1 + max((s.n for s in mine), default=0),
                  prev=frozenset(s.id for s in mine if s.id not in named), **f)
        if kind == 'deviceAdd':
            s.cosig = ('D', s.id)
        s.modded = X.bad                     # signed by a device running a modified app (KY2's premise)
        if P == W.host:
            s.hst = frozenset(j for j in X.st if W.S[j].by == W.host)      # KY2's premise: what its signer held
            if X.person == W.host and 'keys_off' not in M.MODE and kind in ('create', 'grant', 'revoke', 'personRemove'):
                self.keyparts(X, s)
            for c, k, r in s.kn:
                W.kat.setdefault(k, W.order[s.id])
        self.pool.append(('s', s.id))
        self.cnt['sign ' + kind] += 1
        self.cnt['stmt with several prev (concurrent signing)'] += len(s.prev) > 1
        self.own(X, s.id)
        return s

    def before_sign(self, X):
        """What a host device does before it signs (check.Run: in a synced history, it takes every host statement)."""

    def own(self, X, i):
        """The signing device takes its own statement (check.Run routes this through its laws)."""
        X.take_stmt(i)

    def ckeys(self, v, c):
        """The keys of collection c that a device holds, by its view v."""
        return {k for c2, k in v.held if c2 == c}        # keys by collection and hash

    def keyparts(self, X, s):
        """The keys a host statement carries, by the signing device's state. A new key's `after` lists every
        removal of its collection the device holds. create: the first key, sealed to the host. grant: every key
        of the collection the device holds and may seal (it holds every removal the key names) and that no
        statement it holds seals to the person yet, if, once it counts, the person has access (breaks:
        grant_newest_only, the newest such key only; grant_any, also to a person without access). revoke: a new
        key for its grant's collection (breaks: revoke_no_key, none; revoke_keeps_key, none if the person keeps
        another grant), sealed to the host and everyone with access once it counts. personRemove: a new key for
        every collection that exists by the device's state (break remove_read_only: only those the person could
        read), one keybox per remaining person with the keys of what they read (break seal_removed: the removed
        person too). Sizes are not modelled: it always fits. A removal marked `defer` (one that did not fit)
        leaves the keyboxes of other readers to a rekey; the host's keybox always comes with the declaration
        (break defer_host_box: it is left too)."""
        W, S, v, H = self.W, self.W.S, X.view(), self.W.host
        if s.kind == 'create':
            k = W.newid()
            s.kn, s.kb = ((s.id, k, frozenset(M.removals(W, X.st, s.id))),), ((H, frozenset({k})),)
            W.ckey[s.id] = k
            return
        after = M.state(W, X.st | {s.id})
        if s.kind == 'grant':
            ok = after.access.get((s.person, s.col), 0) >= 1 or 'grant_any' in M.BREAK
            ks = {k for k in self.ckeys(v, s.col) if M.mayseal(v, X.st, (s.col, k)) and s.person not in v.sealed[k]} \
                if ok else set()
            if 'grant_newest_only' in M.BREAK and ks:
                ks = {max(ks, key=lambda k: W.kat.get(k, 0))}
            s.kb = ((s.person, frozenset(ks)),) if ks else ()
            return
        if s.kind == 'revoke':
            P, c = S[s.grant].person, S[s.grant].col
            cols = [c]
            if 'revoke_no_key' in M.BREAK or ('revoke_keeps_key' in M.BREAK and after.access.get((P, c), 0) >= 1):
                cols = []
        else:
            P = s.person
            cols = sorted(c for c in v.colls if ('remove_read_only' not in M.BREAK or v.access.get((P, c), 0) >= 1)
                          and c not in s.overflow)     # declarations left to rekey statements (did not fit)
        new = {c: W.newid() for c in cols}
        s.kn = tuple((c, new[c], frozenset(M.removals(W, X.st, c))) for c in cols)
        box = {H: set(new.values())} if new and not (s.defer and 'defer_host_box' in M.BREAK) else {}
        for (p, c), a in sorted(after.access.items()):
            if c in new and a >= 1 and not s.defer:
                box.setdefault(p, set()).add(new[c])
        if 'seal_removed' in M.BREAK and new:
            box.setdefault(P, set()).update(new.values())
        s.kb = tuple((p, frozenset(ks)) for p, ks in sorted(box.items()))

    def keycare(self, Hd):
        """The host enters the app password on host device Hd, which signs one `rekey` with what is needed: a key,
        where it holds no open key of a collection that exists (break no_open_key: not done): `after` is every
        removal of the collection it holds, sealed to the host and everyone with access; repair (break
        no_repair: not done): to a person with access, every key of the collection it holds, may seal and that
        no statement it holds seals to them. A move of the host, never done by a device by itself. Returns the
        rekey, or None."""
        W, H = self.W, self.W.host
        if Hd.person != H or Hd.bad or 'keys_off' in M.MODE or not Hd.view().devs.get(Hd.id, (0, False))[1]:
            return None
        self.before_sign(Hd)
        v = Hd.view()
        kn, box = [], {}
        for c in sorted(v.colls):
            held = self.ckeys(v, c)
            who = sorted(p for (p, c2), a in v.access.items() if c2 == c and a >= 1)
            if not {k for k in held if (c, k) not in v.kclosed} and 'no_open_key' not in M.BREAK:
                k = W.newid()
                kn.append((c, k, frozenset(M.removals(W, Hd.st, c))))
                for p in set(who) | {H}:
                    box.setdefault(p, set()).add(k)
                self.cnt['keys made because none was open'] += 1
            if 'no_repair' not in M.BREAK:
                for p in who:
                    miss = {k for k in held if p not in v.sealed[k] and M.mayseal(v, Hd.st, (c, k))}
                    if miss:
                        box.setdefault(p, set()).update(miss)
                        self.cnt['keyboxes that repair'] += 1
        if not kn and not box:
            return None
        return self.sign(Hd, 'rekey', kn=tuple(kn), kb=tuple((p, frozenset(ks)) for p, ks in sorted(box.items())))

    def enrol(self, d, via=None):
        s = self.sign(via or d, 'deviceAdd')
        d.id = s.id
        d.st.add(s.id)
        d._v = None

    def new_person(self, Hd):
        d = self.device(self.sign(Hd, 'personAdd').id)
        d.st = set(Hd.st)
        self.enrol(d)
        return d

    def new_device(self, X):
        d = self.device(X.person)
        d.st, d.hd, d.pl, d.erased, d.early = set(X.st), set(X.hd), set(X.pl), set(X.erased), set(X.early)
        d.er_at, d.nrem, d.var, d.kept = dict(X.er_at), X.nrem, dict(X.var), set(X.kept)
        self.enrol(d, via=X)
        return d

    def own_write(self, X, n=1):
        """An honest device writes to its person's private part (a few fields), while it is active by its own
        state."""
        W, v = self.W, X.view()
        if X.bad or X.id is None or not v.devs.get(X.id, (0, False))[1] or X.person not in X.st:
            return None
        e = None
        for _ in range(n):
            its = self.items[X.person]
            item = self.rng.choice(its) if its and (len(its) >= 3 or self.rng.random() < .6) else None
            x = self.edit(X, auth=X.person, item=item)
            self.cnt['private part: honest changes'] += x is not None
            e = x or e
        return e

    def auths(self, X):
        """What an honest device may write under, by its own state."""
        W, v = self.W, X.view()
        if not v.devs.get(X.id, (0, 0))[1]:
            return []
        if X.person == W.host:
            return sorted(v.colls)
        return sorted(g for g in v.cnt if W.S[g].kind == 'grant' and W.S[g].person == X.person and W.S[g].level == 'edit'
                      and g not in v.revoked and W.S[g].col in v.colls)

    def edit(self, X, auth=None, prev='tip', time=None, replaces=None, item=None, eid=None, fields=None, key=None,
             dele=None):
        W, r, v = self.W, self.rng, X.view()
        if auth is None:
            opts = self.auths(X)
            if not opts:
                return None
            auth = r.choice(opts)
        a = W.S[auth]
        c = a.id if a.kind in ('create',) + M.OWN_KINDS else a.col     # a private part is named by its auth
        own = M.own_part(W, c) is not None
        its = self.items[c]
        if item is None:
            if its and (len(its) >= 2 or r.random() < 0.7):
                item = r.choice(its)
            else:
                item = W.newid()
                its.append(item)
        fs = fields or r.sample('ab', r.randint(1, 2)) + (['t'] if r.random() < .1 and not own else []) + (
            r.choice((['r'], ['u.1'], ['u.2'], ['u.1', 'u.1.m'], ['u.2.m'])) if r.random() < .1 and not own else [])
        #   the trash, the password asked before filling, an address list's elements and their match rule: ordinary
        #   collection fields do not apply to a private part
        if dele is not None:                          # a write that deletes these paths (cex)
            fs = list(fs) + [f for f in dele if f not in fs]
        dele = frozenset(dele) if dele is not None else frozenset(f for f in fs if r.random() < 0.2 and not fields)
        if own:                                       # a private part's one key, held by its person's devices
            if X.bad:                                 # (a modified app names the part's key, its own or another's)
                gen = key if key is not None else M.okey(c)
            elif (c, M.okey(c)) in v.okeys and (v.devs.get(X.id, (0, False))[1] or 'own_stopped_writes' in M.BREAK):
                gen = M.okey(c)               # a device that has stopped writes nothing more there (
                #                               break own_stopped_writes: it does)
            else:
                self.cnt['private part: changes not made, no key'] += 1
                return None
        elif 'keys_off' in M.MODE:                    # D5: the key
            gen = None
        elif X.bad:                                   # a modified app: any key of the collection it holds, or the first,
            ks = sorted(self.ckeys(v, c))             # or one it names (move foreign_gen)
            gen = key if key is not None else ks[0] if ks else W.ckey.get(c)
        else:                                         # held and open by its own state; of several, the smallest id
            ks = sorted((k for k in self.ckeys(v, c) if (c, k) not in v.kclosed), reverse='larger_key' in M.BREAK)
            if not ks:                                # no open key: the collection is read-only there, nothing is queued
                self.cnt['changes not made: no open key, the collection read-only'] += 1
                return None
            gen = ks[0]
        rep = set()
        for f in fs:                                  # the entries it holds for the
            rep |= v.names.get((c, item, f), frozenset())    # field (nothing it does not hold)
        if time is None:
            W.clock += r.random() < 0.7
            time = W.clock + r.choice((0, 0, 0, 2, -2))
        p = X.tip.get(auth) if prev == 'tip' else prev
        e = W.add(W.E, id=eid, dev=X.id, auth=auth, prev=p, sig=('D', X.id), item=item, gen=gen, honest=not X.bad,
                  time=time, set=frozenset(fs) - dele, dele=dele, replaces=frozenset(rep if replaces is None else replaces))
        e.knew = frozenset(j for j in X.st if W.S[j].kind in M.SHUTS and W.S[j].by in (W.host, X.person))   # law 10
        e.wst = frozenset(j for j in X.st if W.S[j].by == W.host)
        X.hd.add(e.id)
        if e.set:
            X.pl.add(e.id)
        X.tip[auth], X._v = e.id, None
        self.pool.append(('e', e.id))
        self.cnt['entries'] += 1
        return e

    def cuts(self, Hd, pred, mode='default'):
        """Default: per chain, every entry that is signed, allowed and whole on the signing device (rules 1 and 2
        by the statements it holds; break cut_global: by every statement ever signed) and that no such
        entry of the same chain names as prev, counting or not, and earlier ones at growing distances. Break
        cut_counting: counting entries only. Break name_unwhole: include ends that are not whole too. Break
        foreign_prev_end: any held entry that names it as prev, of any chain, makes it no end.
        Mode 'tip' (a modified app): every held end."""
        self.before_sign(Hd)
        W, v, ch = self.W, Hd.view(), defaultdict(list)
        for i in Hd.hd - v.unread:             # a header held without its key (a break only) is not read
            e = W.E[i]
            if M.own_part(W, M.col_of(W, e)) is not None and 'own_cut' not in M.BREAK:
                continue                       # no cut-off covers a chain of a private part
            local = (e.dev in v.cnt and e.auth in v.cnt) or 'cut_global' in M.BREAK    # rules 1 and 2 on the signer
            if M.allowed(W, e) and local and pred(e) and (v.est[i] == COUNT or 'cut_counting' not in M.BREAK) and (
                    i in v.wh or 'name_unwhole' in M.BREAK or mode == 'tip'):
                ch[(e.dev, e.auth)].append(e)
        out = {}
        allp = {W.E[j].prev for j in Hd.hd}
        for k, es in sorted(ch.items()):
            prevs, named = allp if 'foreign_prev_end' in M.BREAK else {e.prev for e in es}, set()
            for t in es:
                if t.id in prevs:
                    continue
                d, e = 0, t
                while e is not None and e.id in Hd.hd:
                    if d in (0, 1, 2, 4, 8, 16, 32):
                        named.add(e.id)
                    d, e = d + 1, W.E.get(e.prev)
            if mode == 'tip':
                named = {t.id for t in es if t.id not in prevs}
            if mode == 'low' and len(named) > 1:
                named = {min(named, key=lambda i: M.pos(W.E, i))}
            if mode == 'empty':
                named = set()
            if mode == 'ghost':
                named.add(W.newid())
            out[k] = frozenset(named)
        if mode == 'omit' and out:
            del out[self.rng.choice(sorted(out))]
        return out

    def person_remove(self, Hd, P, mode='default', overflow=frozenset(), defer=False):
        """`last` lists the removed person's deviceAdd statements that count, nothing else."""
        W = self.W
        self.before_sign(Hd)
        last = {i for i in Hd.st if W.S[i].by == P and W.S[i].kind == 'deviceAdd'}
        if mode == 'omit' and last:
            last.discard(self.rng.choice(sorted(last)))
        if mode == 'empty':
            last = set()
        if mode == 'ghost':
            last.add(W.newid())
        if mode == 'stmts':                  # a modified host app lists every statement of the person it holds
            last |= {i for i in Hd.st if W.S[i].by == P}
        return self.sign(Hd, 'personRemove', person=P, last=frozenset(last), cuts=self.cuts(Hd, lambda e: W.S[e.dev].by == P, mode),
                         dflt=mode == 'default', overflow=frozenset(overflow), defer=defer)

    def raw(self, X, kind, by, **f):
        """A modified app on X signs anything with X's person key; it is offered to the others like the rest."""
        s = self.sign(X, kind, by=by, **f)
        self.cnt['sign ' + kind] -= 1
        return s

    def rogue(self, X, auth, **kw):
        """X's device key signs an entry whatever X's state says (after a removal, as a viewer, ...)."""
        X.bad = True
        e = self.edit(X, auth=auth, **kw)
        if e is not None:
            self.rogue_e.add(e.id)
        return e
