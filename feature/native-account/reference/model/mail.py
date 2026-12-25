"""Model delivery through a relay that can delay, reorder, repeat or withhold items.

An item names the removals its giver holds for the host and for the writers of its entries
and accompanying headers. The receiver waits for each named removal or evidence it is void.
Statements have their own admission checks. Each header travels with its deviceAdd when
the giver holds it, including a void deviceAdd. An item retains the state it had when sent.

MailRun.play interleaves mailbox deliveries, sessions, restores and clones. Laws M1 to M4
and check MG cover these histories. M3 excludes items whose named removal no device holds
and checks each delivered entry at the end."""
from collections import defaultdict
import model as M
from model import col_of
from check import Run

BREAKS = ('names_nothing', 'names_host_only', 'memory_gate', 'releave_unheld', 'add_apart', 'item_live',
          'own_to_readers', 'own_from_removed')       # the mailbox's givers of a private part


class Item:
    """A statement (s), or entries with the headers that come with them (es, hs) and the deviceAdd of each of their
    devs that the giver holds, counting or kept void beside them (kv: one hand-over with the header),
    the removals it names (names: (signer, id)), and, for the checks, what its giver held of the host and of
    each entry's writer when it left the item (need, for M1) and the headers whose writer it could tell (tell,
    for L10). shows: what the giver held, which tells the receiver what the giver holds (Delivery). What a
    receiver took of an item is not here: it is the receiver's (MailRun.dn)."""
    s = None
    es = hs = kv = ()
    names = tell = pl = frozenset()

    def __init__(self, **kw):
        self.__dict__.update(kw)


class MailRun(Run):
    def __init__(self, seed, moves=()):
        self.known, self.left, self.sentE = defaultdict(set), defaultdict(set), defaultdict(set)
        self.relay, self.forever, self.pend, self.spend, self.p_lost = [], [], defaultdict(list), defaultdict(dict), 0.
        self.moved = {}                      # a device restored onto itself: the old object -> the one it now is
        self.dn, self.got = defaultdict(dict), defaultdict(dict)   # per receiver: what it took of an item; items it got
        super().__init__(seed, moves)

    def cur(self, X):
        while X in self.moved:
            X = self.moved[X]
        return X

    # ---- giver: uses only what it holds (MG)
    @staticmethod
    def itemfp(it):
        return (it.s, tuple(it.es), tuple(it.hs), tuple(it.kv), it.names, it.pl)

    def put(self, it):
        it.fp0 = self.itemfp(it)                 # what an item holds is fixed when it is left (MI)
        self.cnt['mailbox items left'] += 1
        lost = self.rng.random() < self.p_lost
        self.cnt['mailbox items withheld for good (until the end)'] += lost
        (self.forever if lost else self.relay).append(it)
        return it

    def dstate(self, X, it):
        """What X took of item it: the entries, and whether the headers (the receiver's, not the item's,
        and restored with the receiver)."""
        return self.dn[id(X)].setdefault(it, [set(), False])

    def shows(self, G):
        return frozenset(G.st | G.voided)

    def leave_stmt(self, G, X, j):
        """A statement G holds (break releave_unheld: one it held once, looked up in World.S)."""
        self.law('MG', j in G.st or j in G.kept, j)
        self.left[(G.id, X.id)].add(j)
        return self.put(Item(G=G, X=X, s=j, shows=self.shows(G)))

    def may_stmt(self, G, X, j):
        """An inactive device gets only removals naming it or its person."""
        s = self.W.S[j]
        return G.view().devs.get(X.id, (0, False))[1] or (s.kind in M.REMOVALS and X.id is not None and (
            s.device == X.id or s.person == X.person))

    def readable(self, G, X, i):
        v, c = G.view(), col_of(self.W, self.W.E[i])
        P = self.part(i)
        if P is not None:            # a private part only to an active device of the same person (a modified
            return X.id in v.devs and (G.bad or M.own_hand(v, P, X.id))   # app leaves it for any device it knows: an item
            #                                                               is sealed to its receiver's key)
        return c is not None and v.devs.get(X.id, (0, False))[1] and v.access.get((X.person, c), 0) >= 1

    def takeable(self, X, it, i):
        """What X's rules say of entry i of item it: the admission checks in Device.entry_takeable, and, for a
        private part, whether the device that signed the item is, by X's state now, an active device of X's
        person."""
        if self.part(i) is not None and not X.bad and not M.own_giver(X.view(), X.person, it.G.id):
            return 'notown'
        return X.entry_takeable(self.W.E[i], self.comes(set(it.hs), X, i))

    def owed(self, G, X, who=None):
        """Delivery: what G leaves for X: the statements it holds that X may be given, and that neither a session nor an
        item of X showed X to hold, nor G already left."""
        return [j for j in sorted(G.st, key=self.W.order.get) if (who is None or self.W.S[j].by in who) and
                j not in self.known[(G.id, X.id)] and j not in self.left[(G.id, X.id)] and self.may_stmt(G, X, j)]

    def leave_entries(self, G, X, es):
        """With its entries an item names, by id, the removals G holds of the host and of each person whose device
        wrote one of the entries or one of the headers that come with them, as G can tell that person (from a
        deviceAdd it holds). Breaks: names_nothing, names_host_only, memory_gate (only removals G does not
        remember giving X: in a session, or left for it)."""
        W, E, S = self.W, self.W.E, self.W.S
        hs, todo = [], [i for i in es if self.part(i) is None]   # the headers that come with them;
        while todo:                                               # none with an entry of a private part, none of one
            for j in E[todo.pop()].replaces:
                if j in G.hd and j not in hs and j not in es and self.part(j) is None and self.may_give(G, X, j):
                    hs.append(j)
                    todo.append(j)
        who = {W.host} | {self.writer(i, G) for i in es + hs} - {None}
        for j in self.owed(G, X, who):                # Delivery: the statements first, as the giver holds them
            self.leave_stmt(G, X, j)
        names = {(S[j].by, j) for j in G.st if S[j].kind in M.SHUTS and S[j].by in who}
        if 'names_nothing' in M.BREAK or 'taking_off' in M.MODE:     # the table of four, taking rule off
            names = set()
        elif 'names_host_only' in M.BREAK:
            names = {n for n in names if n[0] == W.host}
        elif 'memory_gate' in M.BREAK:
            gave = self.known[(G.id, X.id)] | self.left[(G.id, X.id)]
            names = {n for n in names if n[1] not in gave}
        if 'add_apart' in M.BREAK:                    # add_apart: only a void deviceAdd comes in the item
            kv = sorted({E[h].dev for h in hs if E[h].dev in G.kept})
        else:                                         # every header with its deviceAdd, counting or void
            kv = sorted({E[h].dev for h in es + hs if E[h].dev in G.st or E[h].dev in G.kept}, key=W.order.get)
        self.law('MG', set(es) | set(hs) <= G.hd and set(kv) <= G.st | G.kept and {j for _, j in names} <= G.st, G.id)
        if not G.bad and any(self.part(h) is not None for h in es + hs):     # a private part, only to an
            self.law('MG', all(self.hands_ok(G, X, self.part(h)) for h in es + hs if self.part(h) is not None), G.id,
                     'a private part left for another device')               # active device of the same person
        self.sentE[(G.id, X.id)] |= set(es)
        tell = frozenset(h for h in es + hs if self.writer(h, G) is not None)
        pl = frozenset(i for i in es if i in G.pl)     # the payloads it holds, fixed when it is left
        self.law('MG', pl <= G.pl, G.id)
        return self.put(Item(G=G, X=X, es=list(es), hs=hs, kv=kv, names=frozenset(names), shows=self.shows(G), tell=tell,
                             pl=pl,
                             need={i: frozenset(j for j in self.need(G, self.writer(i))) for i in es}))

    def leave(self, G, X):
        """G leaves for X the entries it holds that X may read by G's state, in one to three items, then its statements.
        TEXT: Delivery's "that person's devices pass them on" is read as giving of their own."""
        es = [i for i in sorted(G.hd, key=self.W.order.get) if i not in self.sentE[(G.id, X.id)] and self.readable(G, X, i)]
        while es:
            n = self.rng.randint(1, 3)
            self.leave_entries(G, X, es[:n])
            es = es[n:]
        for j in self.owed(G, X):
            self.leave_stmt(G, X, j)

    def releave(self, G, X):
        """Delivery: a giver leaves a statement again until a session or an item of that device shows that the device
        holds it. Only what it holds now (break releave_unheld: also what it held once and dropped, retrieved from World.S, violating MG)."""
        once = self.left[(G.id, X.id)] if 'releave_unheld' in M.BREAK else set()
        for j in sorted((G.st | once) - self.known[(G.id, X.id)], key=self.W.order.get):
            if j in G.st and self.may_stmt(G, X, j) or j in once:
                self.leave_stmt(G, X, j)

    def session(self, A, B):
        """The exchange in a session: statements first (the host's, removals first), then entries, both ways; each side
        then knows what the other holds."""
        W, H = self.W, self.W.host
        if not (A.view().devs.get(B.id, (0, 0))[1] and B.view().devs.get(A.id, (0, 0))[1]):
            return
        self.cnt['sessions'] += 1
        for G, X in ((A, B), (B, A)):
            for j in sorted(G.st, key=lambda j: (W.S[j].by != H, W.S[j].kind not in M.REMOVALS, W.order[j])):
                if not self.has(X, j):
                    self.step(X, 's', j)
        for G, X in ((A, B), (B, A)):
            self.known[(G.id, X.id)] = set(X.st | X.voided)    # what the session shows the peer holds, now
            for i in sorted(G.hd, key=W.order.get):
                if i not in X.hd and self.readable(G, X, i):
                    self.give(X, i, G)
        self.drain(A)
        self.drain(B)

    # ---- receiver
    def found(self, X, P, j):
        """X holds removal j of P, or has found it void: it took it void, or it holds a personRemove of P (`last` lists
        only deviceAdd statements, so every removal P signed is void there, whatever its id: no bytes needed)."""
        S, H = self.W.S, self.W.host
        return j in X.st or j in X.voided or (P != H and any(
            S[q].kind == 'personRemove' and S[q].person == P for q in X.st))

    def missing(self, X, it):
        return {(P, j) for P, j in it.names if not self.found(X, P, j)}

    def due(self, X, j):
        """X can take statement j now (the condition of law 24)."""
        s, S, H = self.W.S[j], self.W.S, self.W.host
        return self.fits(s) and (s.by == H or s.by in X.st) and not (s.by != H and any(
            S[q].kind == 'personRemove' and S[q].person == s.by and (j not in S[q].last or s.kind != 'deviceAdd')
            for q in X.st))                              # `last` keeps deviceAdd statements only

    def arrive(self, it, X=None):
        X, G = X or self.cur(it.X), it.G
        self.cnt['mailbox items delivered'] += 1
        if hasattr(it, 'fp0'):
            self.law('MI', it.fp0 == self.itemfp(it), X.id)
        self.known[(X.id, G.id)] = set(it.shows)        # Delivery: an item shows what its giver holds
        if it.s is not None:
            r = self.step(X, 's', it.s)
            if r == 'wait':
                self.spend[id(X)][it.s] = True          # TEXT: kept until its personAdd is held
            self.law('M2', r != 'wait' or not self.due(X, it.s), it.s)
        elif it.es:
            self.got[id(X)][it] = True
            for d in it.kv:                             # the deviceAdds come with the headers (a statement
                if self.step(X, 's', d) == 'wait':      # waits for nothing there); a void one is kept once its header is
                    self.spend[id(X)][d] = True
            if it not in self.pend[id(X)]:
                self.pend[id(X)].append(it)
        self.drain(X)

    def drain(self, X):
        """Take what can be taken: waiting statements, then the entries of ready items (TEXT: an item is kept until
        its entries can be taken, by its names and by chain order), then the headers that come with them. M4: an
        item waits only for removals it names."""
        prog = True
        while prog:
            prog = False
            for j in sorted(self.spend[id(X)], key=self.W.order.get):
                if self.step(X, 's', j) != 'wait':
                    del self.spend[id(X)][j]
                    prog = True
            for it in [p for p in self.pend[id(X)] if not self.missing(X, p)]:
                dn = self.dstate(X, it)
                for i in it.es:
                    if i not in dn[0]:
                        r = self.step(X, 'e', i, giver=it.G, mail=it)
                        if i in X.hd:                   # done once its header is held; one
                            dn[0].add(i)                # refused as outside is looked at again in a later drain
                        prog |= r == 'take'
                if not dn[1]:                    # a header is taken only with its key, so
                    for h in it.hs:              # they are offered until all are held
                        if h not in X.hd:        # a header taken by id can be the prev another entry waits for
                            prog |= self.step(X, 'e', h, byid=True, giver=it.G, mail=it) == 'take'
                    for d in it.kv:
                        prog |= self.step(X, 's', d) == 'keep'
                    dn[1] = all(h in X.hd for h in it.hs)
                if dn[0] >= set(it.es):
                    self.pend[id(X)].remove(it)
        if self.spend[id(X)]:
            self.law('M2', not any(self.due(X, j) for j in self.spend[id(X)]), X.id)
        for p in self.pend[id(X)]:
            if not X.stopped():
                ms = self.missing(X, p)
                self.law('M4', ms <= p.names and (ms or all(self.takeable(X, p, i) != 'take'
                                                            for i in set(p.es) - self.dstate(X, p)[0])), X.id)

    def flush(self, items):
        xs = list(items) + self.rng.sample(items, len(items) // 4)       # some twice
        self.rng.shuffle(xs)
        for it in xs:
            self.arrive(it)

    def relay_some(self):
        if self.relay:
            xs = [self.rng.choice(self.relay) for _ in range(self.rng.randint(1, len(self.relay)))]
            for it in xs:
                self.arrive(it)
            for it in dict.fromkeys(xs):                 # in order: a set of objects would vary by address
                if self.rng.random() < .6 and it in self.relay:
                    self.relay.remove(it)

    def stuck(self):
        return [(X, it) for X in self.devs for it in self.pend[id(X)] if self.missing(X, it)]

    def gone(self, X, it):
        """Law 27's premise: the item names a removal that X lacks and that no device holds any more."""
        return any(not any(j in D.st for D in self.devs) for _, j in self.missing(X, it))

    def finish(self):
        """Every device that has an item waiting leaves its giver an item that shows what it holds; givers leave
        again what the device does not hold; the relay delivers everything, also what it withheld; and once more
        for an item that still waits, since a withheld item can reach a device restored onto itself after it
        showed. M3: no item waits for a named removal, and no entry of one is left that could be taken."""
        self.p_lost = 0.
        for X in list(self.devs):
            for G in dict.fromkeys(self.cur(it.G) for it in self.pend[id(X)]):
                if G in self.devs and G is not X:
                    self.arrive(Item(G=X, X=G, shows=self.shows(X)), G)
        for G, X in dict.fromkeys((self.cur(it.G), self.cur(it.X)) for it in self.relay + self.forever):
            if G in self.devs and X in self.devs:
                self.releave(G, X)
        for X in list(self.devs):
            for G in dict.fromkeys(self.cur(it.G) for it in self.pend[id(X)]):
                if G in self.devs and G is not X:
                    self.releave(G, X)
        self.flush(self.relay)
        self.flush(self.forever)
        for X in self.devs:
            self.drain(X)
        for _ in range(3):        # an item withheld until now can arrive at a device restored onto itself
            if not self.stuck():  # after it last showed its givers what it holds; law 27's premise has it show them
                break             # again, and they leave again what it lacks
            for X, it in self.stuck():
                G = self.cur(it.G)
                if G in self.devs and G is not X:
                    self.arrive(Item(G=X, X=G, shows=self.shows(X)), G)
                    self.releave(G, X)
            self.flush(self.relay)
            for X in self.devs:
                self.drain(X)
        out = {(id(X), it) for X in self.devs for it in self.pend[id(X)] if self.gone(X, it)}
        self.cnt['M3: an item waits for a removal that no device holds any more (law 27 leaves it out)'] += len(out)
        why = [('stopped' if X.stopped() else self.takeable(X, it, i)) for X in self.devs
               for it in self.pend[id(X)] if (id(X), it) not in out for i in set(it.es) - self.dstate(X, it)[0]]
        late = [1 for X in self.devs if not X.stopped() for it in self.got[id(X)] if not self.missing(X, it)
                for i in it.es if i not in X.hd and self.takeable(X, it, i) == 'take']
        self.law('M3', not [1 for X, it in self.stuck() if not X.stopped() and (id(X), it) not in out]
                 and 'take' not in why and not late,   # entry
                 self.W.host)                                                                 # delivered, by what X holds
        for w in why:
            self.cnt['M3: an entry of a delivered item not taken, ' + w] += 1

    # ---- a device restored from a backup onto itself, or cloned
    def snap(self, X):
        """X's store, as a backup has it: what it holds, and what it remembers about its peers."""
        return dict(st=set(X.st), hd=set(X.hd), pl=set(X.pl), erased=set(X.erased), early=set(X.early),
                    voided=set(X.voided), kept=set(X.kept), tip=dict(X.tip), er_at=dict(X.er_at), nrem=X.nrem,
                    var=dict(X.var), mem={(n, k): set(v) for n in ('known', 'left', 'sentE')
                                          for k, v in getattr(self, n).items() if k[0] == X.id},
                    pend=list(self.pend[id(X)]), spend=dict(self.spend[id(X)]), got=dict(self.got[id(X)]),
                    dn={it: [set(a), b] for it, (a, b) in self.dn[id(X)].items()})

    def revive(self, X, b, clone=False):
        """A device with X's identity (its id, person and keys) and the store b. Restored onto itself (clone False) it
        replaces X, and its memory of its peers rolls back too; cloned to a second machine it runs beside X."""
        D = M.Device(self.W, X.person)
        D.id = X.id
        for a in ('st', 'hd', 'pl', 'erased', 'early', 'voided', 'kept'):
            setattr(D, a, set(b[a]))
        D.tip, D.er_at, D.nrem, D.var = dict(b['tip']), dict(b['er_at']), b['nrem'], dict(b['var'])
        self.pend[id(D)], self.spend[id(D)] = [it for it in b['pend'] if it.es], dict(b['spend'])
        self.got[id(D)] = dict(b['got'])
        self.dn[id(D)] = {it: [set(a), h] for it, (a, h) in b['dn'].items()}
        if clone:
            self.devs.append(D)
            self.cnt['devices cloned'] += 1
            return D
        for d in (self.known, self.left, self.sentE):
            for k in [k for k in d if k[0] == X.id]:
                del d[k]
        for (n, k), v in b['mem'].items():
            getattr(self, n)[k] = set(v)
        self.devs[self.devs.index(X)] = D
        if X in getattr(self, 'hs', ()):
            self.hs[self.hs.index(X)] = D
        self.moved[X] = D
        self.cnt['devices restored onto themselves'] += 1
        return D

    # ---- histories
    def play(self):
        r = self.rng
        H1 = self.devs[0]
        self.hs = [H1, self.new_device(H1)]
        gs = [self.new_person(r.choice(self.hs)) for _ in range(3)]
        self.guests, self.viewer = [g.person for g in gs], gs[2]
        for g in gs[:2]:
            self.new_device(g)
        self.cs = [self.sign(r.choice(self.hs), 'create').id for _ in range(2)]
        self.gr = {(g.person, c): self.sign(r.choice(self.hs), 'grant', col=c, person=g.person,
                                            level='view' if g is gs[2] and c == self.cs[1] else 'edit').id
                   for g in gs for c in self.cs}
        self.p_lost = .08

        def write():
            for X in r.sample(self.good(), 3):
                for _ in range(r.randint(1, 2)):
                    self.edit(X)
                if r.random() < .5:                   # its person's private part
                    self.own_write(X)

        def remove():                 # a host device removes, then writes and leaves both; the relay may hold the
            n0 = len(self.W.order)    # removal back while a later statement of the host gets through
            r.choice((self.a_revoke, self.a_device_cut, self.a_person_remove, self.a_purge, self.a_delete))()
            Hd = r.choice(self.hs)
            self.edit(Hd)
            for X in r.sample(self.devs, 2):
                if X is not Hd:
                    k = len(self.relay)
                    self.leave(Hd, X)
                    if r.random() < .5:
                        held = [it for it in self.relay[k:] if it.s is not None and self.W.order[it.s] >= n0]
                        self.relay = [it for it in self.relay if it not in held]
                        self.forever += held
                        self.sign(Hd, 'create')
                        self.leave(Hd, X)

        def spam():                                   # a guest floods statements about its own devices
            X = self.of(self.guests[1])[0]
            for _ in range(8):
                self.sign(X, 'deviceAdd')
            self.cnt['guest floods'] += 1

        def own_remove():                             # a guest removes its own second device, then writes
            P = self.guests[r.randint(0, 1)]
            ds = [d for d in self.of(P) if d.view().devs.get(d.id, (0, False))[1]]
            if len(ds) >= 2:
                self.sign(ds[0], 'deviceRemove', device=ds[1].id, lost=True)   # not signed on itself
                self.edit(ds[0])
                if r.random() < .5:                   # the removed device, a modified app now, never takes the
                    D = ds[1]                         # removal, keeps writing to its private part and leaves it for the
                    D.bad = True                      # person's devices (and, now and then, for anyone)
                    for _ in range(2):
                        self.rogue(D, P)
                    for X in [d for d in self.devs if d is not D and (d.person == P or r.random() < .3)]:
                        self.leave(D, X)
                    self.cnt['mailbox: a removed device writes to its private part and leaves it'] += 1

        def leave():
            G, X = r.sample(self.devs, 2)
            self.leave(G, X)

        def restore():                                # a device is restored onto itself from a backup made at the
            X = r.choice([self.hs[1]] + self.of(self.guests[0]))      # start: the same identity, its store rolled back
            if X in bak:
                self.revive(X, bak[X])
        bak = {X: self.snap(X) for X in [self.hs[1]] + self.of(self.guests[0])}
        acts = (write, write, remove, spam, own_remove, leave, leave, leave, self.relay_some, self.relay_some,
                lambda: self.session(*r.sample(self.devs, 2)), lambda: self.deliver(r.choice(self.devs), r.randint(3, 12)))
        acts += (lambda: self.keycare(r.choice(self.hs)),)        # the host enters the password: keys
        for t in range(40):
            (restore if t in (15, 25) and r.random() < .5 else r.choice(acts))()
        self.finish()
        self.settle()
        self.kyend()
        self.converge()
