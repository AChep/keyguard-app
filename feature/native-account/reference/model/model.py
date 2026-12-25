"""Reference model for a native account.

compute() derives a device's view from its statements (st), entry headers (hd) and the void
deviceAdd statements kept beside their signed headers (kept). It reads sealed fields only
for headers whose keys the device holds. IDs are random tokens and signatures identify keys.
An entry can count (COUNT), await evidence or a complete chain (NOTYET), or be void (VOID)."""
from collections import defaultdict

COUNT, NOTYET, VOID = 2, 1, 0
HOSTK = frozenset(('cutPage', 'personAdd', 'personRemove', 'create', 'grant', 'revoke', 'purge', 'collectionDelete', 'deviceCut',
                   'settings', 'rename', 'rekey'))     # settings and rename are the host's too (their effects are
#                                                   not modelled); rekey carries only keys
REMOVALS = frozenset(('personRemove', 'deviceRemove', 'deviceCut', 'revoke', 'purge', 'collectionDelete'))
SHUTS = frozenset(('personRemove', 'deviceRemove', 'deviceCut', 'revoke'))    # the removals that shut someone out
CUTTERS = ('revoke', 'deviceCut', 'personRemove')
OWN_KINDS = ('genesis', 'personAdd')    # the statements that make a person; as an `auth`, of a private part
KEY_KINDS = frozenset(('create', 'grant', 'revoke', 'personRemove', 'rekey'))   # the kinds whose keys part
#                                  is read; a create declares only its own collection's first key
PRIVATE_REFUSED = frozenset(('personAdd', 'personRemove', 'rename', 'grant', 'revoke', 'rekey'))   # the
#                                  kinds a private account refuses, whoever signs them
BREAK = set()                    # deliberate breaks that are switched on (check.BREAKS lists them)
MODE = set()                    # keys_off uses one permanent key per collection.
#                                 taking_off admits entries regardless of the receiver's holdings.


class Obj:
    person = device = col = grant = level = cosig = prev = None
    pages = None                 # (tail id, count) of the optional cut evidence
    last = items = frozenset()
    cuts = {}
    dflt = False
    knew = frozenset()           # an entry: the removals that shut someone out (SHUTS), of the host and of its writer's
    #                              person, that the writer held (law 10)
    kn = kb = ()                 # a host statement's keys: new ((collection, key, after)), boxes ((person, keys))
    gen = wst = hst = None       # an entry's key; the host statements its writer held (KY1, KY2, the table); a host
    honest = False               # statement's signer's (KY2's premise); an entry written by a device that follows the rules
    overflow = frozenset()       # collections whose key a personRemove that did not fit leaves to rekey statements
    defer = False                # a removal that did not fit leaves other readers' keyboxes to a rekey

    def __init__(self, **kw):
        self.__dict__.update(kw)


class World:
    def __init__(self, rng):
        self.rng, self.S, self.E, self.used, self.host, self.clock, self.order = rng, {}, {}, set(), None, 0, {}
        self.type = 'shareable'          # the account's type, from its genesis; fixed for its life

    def newid(self):
        while True:
            i = self.rng.getrandbits(32)
            if i not in self.used:
                self.used.add(i)
                return i

    def add(self, table, **kw):
        o = Obj(id=kw.pop('id', None) or self.newid(), **kw)
        table[o.id] = o
        self.order[o.id] = len(self.order)
        return o


def evidence(W, st, removal):
    """Resolve a cut from held statements. None is pending, (empty, empty) is a complete cut."""
    if removal.pages is None:
        return removal.last, removal.cuts
    target = {'personRemove': removal.person, 'deviceCut': removal.device, 'revoke': removal.grant}[removal.kind]
    link, remaining = removal.pages
    reverse = []
    while link is not None:
        if link not in st or remaining <= 0:
            return None
        page = W.S[link]
        remaining -= 1
        if (page.kind != 'cutPage' or page.by != W.host or page.sig != ('P', W.host)
                or (page.scope, page.target, page.index) != (removal.kind, target, remaining)):
            return None
        reverse.append(page)
        link = page.previous
    if remaining or not reverse:
        return None
    devices, records = [], []
    for page in reversed(reverse):
        if not (page.devices or page.records) or page.devices and (records or page.scope != 'personRemove'):
            return None
        devices.extend(page.devices)
        records.extend(page.records)
    if devices != sorted(set(devices)) or records != sorted(set(records)):
        return None
    cuts = defaultdict(set)
    for dev, auth, end in records:
        cuts[dev, auth].add(end)
    return frozenset(devices), {ch: frozenset(ids) for ch, ids in cuts.items()}


def void_by_lists(W, s, st):
    """The `last` of every personRemove that names the signer lists it."""
    if s.by == W.host or 'removed_can_sign' in BREAK:
        return False
    if 'removed_remove_counts' in BREAK and s.kind == 'deviceRemove':     # break: a removed person's deviceRemove acts
        return False
    listed = s.kind == 'deviceAdd' or 'last_any_kind' in BREAK     # `last` lists deviceAdd statements and
    #                                                                nothing else (break last_any_kind: any listed one)
    lists = (evidence(W, st, W.S[i]) for i in st if W.S[i].kind == 'personRemove' and W.S[i].person == s.by)
    rs = [listed and (data is None or s.id in data[0]) for data in lists]
    return bool(rs) and (not any(rs) if 'last_any' in BREAK else not all(rs))


def stmt_take(W, s, st):
    """Rules 1-3 (refuse), the wait for a guest's personAdd, rule 4 (void)."""
    k, H = s.kind, W.host
    if W.type == 'private' and k in PRIVATE_REFUSED and 'private_takes_guest' not in BREAK:
        return 'refuse'           # rule 1: the account's type does not have the kind (break: rule A2 off)
    if k == 'cutPage' and W.type == 'private' and s.scope != 'deviceCut':
        return 'refuse'
    if k == 'genesis':
        return 'take' if s.id == H and s.sig == ('P', H) else 'refuse'
    if k in HOSTK:
        ok = s.by == H and s.sig == ('P', H) and not (k == 'purge' and 'refuse_purge' in BREAK)   # break: refuse purges
        if 'guest_can_grant' in BREAK and k == 'grant' and s.sig == ('P', s.by) and s.by in st:
            ok = True
        if 'guest_can_purge' in BREAK and k == 'purge' and s.sig == ('P', s.by) and s.by in st:   # break: H14
            ok = True
        if not ok or (k == 'personRemove' and s.person == H):
            return 'refuse'
        return 'take'
    if k not in ('deviceAdd', 'deviceRemove') or s.sig != ('P', s.by) or (k == 'deviceAdd' and s.cosig != ('D', s.id)):
        return 'refuse'
    if s.by not in st:               # only a statement the device holds shows who `by` is. It cannot tell a
        return 'wait'                # signer that exists nowhere from one it lacks, so it waits ("A device
    if W.S[s.by].kind not in ('personAdd', 'genesis'):       # takes one only once it holds that")
        return 'refuse'
    if 'refuse_guest' in BREAK and s.by != H:    # break: every guest statement is refused
        return 'refuse'
    return 'void' if void_by_lists(W, s, st) else 'take'


def pos(E, i):
    """Only for the break cut_by_seq: an entry's place, counted along `prev`."""
    n = 0
    while i is not None and i in E:
        n, i = n + 1, E[i].prev
    return n


def valid(W, e, var=None, kn=None):
    """Rules 1 and 2, of a header as this device holds it (var: break id_without_sig only). kn: the device can
    judge the header, by the statements it holds (its deviceAdd and its auth); otherwise it is not valid there
    yet."""
    if kn is not None and not kn(e):
        return False
    return allowed(W, Obj(**(vars(e) | {'sig': var[e.id]})) if var and e.id in var else e)


def inside_set(W, named, ch, hd, var=None, kn=None):
    """Entries of chain `ch` shown inside by the held named entries, backwards: a named entry, or one that an
    inside entry of the same chain names as `prev`; and whether the device holds whole every named entry (then
    the rest of the chain is outside this cut-off). whole needs every entry it leads back to signed and allowed."""
    E, ins, comp = W.E, set(), True
    if 'cut_by_seq' in BREAK:
        top = max((pos(E, i) for i in named if i in hd and (E[i].dev, E[i].auth) == ch), default=0)
        return {i for i in hd if (E[i].dev, E[i].auth) == ch and pos(E, i) <= top}, all(i in hd for i in named)
    for i in named:
        if i not in hd:
            comp = False
            continue
        e = E[i]
        while (e.dev, e.auth) == ch and e.id not in ins:     # "of the same chain"
            if not valid(W, e, var, kn) and 'cut_unsigned_tip' not in BREAK:   # a header that fails rule 1 or 2
                comp = False                                 # shows nothing inside, at the named entry as on the way
                break                                        # back (break cut_unsigned_tip: its `prev` is followed)
            ins.add(e.id)
            if e.prev is None:
                break
            if e.prev not in hd:
                comp = False
                break
            nx = E[e.prev]
            if (nx.dev, nx.auth) == ch and not valid(W, nx, var, kn) and 'invalid_prev_whole' not in BREAK:
                comp = False                                 # an invalid predecessor makes nothing whole
            e = nx
        else:
            if (e.dev, e.auth) != ch and e.id != i:          # a prev of another chain leads nowhere: not whole
                comp = False
            elif e.id == i and (e.dev, e.auth) != ch and 'foreign_named_whole' in BREAK and not whole1(W, e, hd, var, kn):
                comp = False     # A foreign tip cannot determine completeness of this chain.
    return ins, comp


def whole1(W, e, hd, var=None, kn=None):
    """One entry is whole: its chain back to its start is held, of its chain, each predecessor signed and allowed."""
    E = W.E
    while e.prev is not None:
        p = E.get(e.prev)
        if e.prev not in hd or (p.dev, p.auth) != (e.dev, e.auth) or not valid(W, p, var, kn):
            return False
        e = p
    return True


def whole(W, hd, var=None, kn=None):
    """An entry is whole on a device when the device holds every entry it leads back to through `prev`, to the
    first entry of its chain, and each of those is signed and allowed (break invalid_prev_whole: holding the entry is enough). A `prev` of another chain leads nowhere."""
    E, ok, bad = W.E, set(), set()
    for i in hd:
        path, j = [], i
        while True:
            if j in ok or j in bad:
                res = j in ok
                break
            path.append(j)
            p = E[j].prev
            if p is None:
                res = True
                break
            if p not in hd or (E[p].dev, E[p].auth) != (E[j].dev, E[j].auth) or (
                    'invalid_prev_whole' not in BREAK and not valid(W, E[p], var, kn)):
                res = False
                break
            j = p
        (ok if res else bad).update(path)
    return ok


def col_of(W, e):
    """The collection an entry is of, by its `auth`. An `auth` that is the statement that made a person (`genesis`,
    `personAdd`) is of that person's private part, a collection of its own, named by that statement."""
    a = W.S.get(e.auth)          # None: an `auth` that names no statement (a modified app's header, kept by id)
    if a is None or a.kind in ('create',) + OWN_KINDS:
        return None if a is None else a.id
    t = W.S.get(a.col)           # only a `create` makes a collection. A grant that names the statement that made
    if t is not None and t.kind in OWN_KINDS and 'own_grant_col' not in BREAK:   # a person names none, and gives nothing
        return None              # in that person's private part (break own_grant_col: it names the private part)
    return a.col


def names_col(W, c):
    """Only a `create` makes a collection. A `purge` or a `collectionDelete` whose collection is another statement,
    the statement that made a person included, names none (break own_target: it names it). An id that names no
    statement is left as it was."""
    t = W.S.get(c)
    return t is None or t.kind == 'create' or 'own_target' in BREAK


def own_part(W, c):
    """The person whose private part c is (c is the statement that made them), or None for a collection."""
    s = W.S.get(c) if c is not None else None
    return c if s is not None and s.kind in OWN_KINDS else None


def own_signed(W, e):
    """An entry of a private part is signed once its person's key signed the deviceAdd of its `dev`, whether or not
    a personRemove lists it in `last` (break own_last_voids: as for a collection, it must count)."""
    d = W.S.get(e.dev)
    return 'own_last_voids' not in BREAK and own_part(W, col_of(W, e)) is not None and d is not None and \
        d.kind == 'deviceAdd' and d.by == col_of(W, e)


def okey(P):
    """The one key of person P's private part, derived from P's sealing key; no statement declares it. Named here
    by -P (ids are positive), so it is never a collection's key."""
    return -P


def reads(W, v, person, c):
    """The device's person may read c: a collection by its access; a private part once the device holds its key,
    which only that person's devices do."""
    if own_part(W, c) is not None:
        return (c, okey(c)) in v.okeys
    return v.access.get((person, c), 0) >= 1


def own_giver(v, person, gid):
    """The taking side: a device takes a header or a payload of a private part only from a giver that is, by its
    own state v, an active device of its own person (break own_from_removed: from any giver)."""
    if 'own_from_removed' in BREAK:
        return True
    d = v.devs.get(gid)
    return d is not None and d[1] and d[0] == person


def own_hand(v, part, xid):
    """The giving side: a device hands a header or a payload of private part `part` only to an active device of the
    same person, by its own state v (break own_to_readers: to any active device)."""
    d = v.devs.get(xid)
    return d is not None and d[1] and (d[0] == part or 'own_to_readers' in BREAK)


def allowed(W, e):
    """With the signature of rule 1."""
    da, au = W.S.get(e.dev), W.S.get(e.auth)
    if da is None or au is None or da.kind != 'deviceAdd' or (e.sig != ('D', e.dev) and 'no_sig' not in BREAK):
        return False                 # break no_sig: the entry's signature is not checked
    if au.kind == 'create':
        return da.by == W.host
    if au.kind in OWN_KINDS:         # rule 2: a private part, written only by its person's devices (break
        return da.by == au.id or 'own_any_writer' in BREAK     # own_any_writer: by anyone's)
    return au.kind == 'grant' and au.person == da.by and (au.level == 'edit' or 'viewer_ok' in BREAK)


def touches(e, f):
    return f in e.set or f in e.dele


def ask_whom(W, st, c):
    """The people whose devices a device asks for a named header it lacks, by the statements it holds (st): the
    host, and every person whom a `grant` for the naming entry's collection c names, whether or not they still
    read it. Break ask_readers_only: only people who may read c by the asker's state. Break ask_any_giver:
    anyone."""
    S = W.S
    if 'ask_any_giver' in BREAK:
        return None
    if own_part(W, c) is not None:      # nobody is asked for a header of a private part but its person's devices
        return {c}
    if 'ask_readers_only' in BREAK:
        a = state(W, st).access
        return {p for (p, c2), x in a.items() if c2 == c and x >= 1}
    return {W.host} | {S[i].person for i in st if S[i].kind == 'grant' and S[i].col == c}


class View:
    pass


def state(W, st):
    """Off the statements that count."""
    S, H, v = W.S, W.host, View()
    ck = defaultdict(list)
    for i in st:
        s = S[i]
        if not void_by_lists(W, s, st):
            ck[s.kind].append(s)
    if 'host_dep' in BREAK:      # a host removal counts only once the device holds what it names
        for k, f in (('revoke', 'grant'), ('deviceCut', 'device'), ('personRemove', 'person')):
            ck[k] = [s for s in ck[k] if getattr(s, f) in st]
    v.ck = ck
    v.cnt = {s.id for ss in ck.values() for s in ss}
    removed = {s.person for s in ck['personRemove']}
    people = {H: True} if H in st else {}
    for s in ck['personAdd']:
        people[s.id] = s.id not in removed
    dead = {s.device for s in ck['deviceCut']}
    for s in ck['deviceRemove']:     # "a deviceRemove acts only on a device that its own signer's deviceAdd made"
        if 'ignore_remove' in BREAK and s.by != H:      # break: a guest's deviceRemove does nothing
            continue
        if 'remove_any' in BREAK or (s.device in S and S[s.device].by == s.by):
            dead.add(s.device)
    v.devs = {s.id: (s.by, s.id not in dead and people.get(s.by, False)) for s in ck['deviceAdd']}
    deleted = {s.col for s in ck['collectionDelete'] if names_col(W, s.col)}
    created = {s.id for s in ck['create']}
    revoked = {s.grant for s in ck['revoke']}
    access = {(H, c): 3 for c in created - deleted} if H in st else {}
    for s in ck['grant']:
        if s.id not in revoked and people.get(s.person) and s.col in created and s.col not in deleted and s.person != H:
            access[(s.person, s.col)] = max(access.get((s.person, s.col), 0), 2 if s.level == 'edit' else 1)
    if 'deny_access' in BREAK:                   # break: no guest gets access
        access = {k: a for k, a in access.items() if k[0] == H}
    purged = {(s.col, it) for s in ck['purge'] if names_col(W, s.col) for it in s.items}
    v.people, v.access, v.purged, v.colls, v.revoked = people, access, purged, created - deleted, revoked
    v.deleted, v.created = deleted, created
    return v


def removals(W, st, c):
    """The removals of collection c among the statements st: every personRemove, and a revoke that declares a key
    for c (break revoke_no_key: a revoke that declares none is no removal)."""
    S = W.S
    return {i for i in st if S[i].by == W.host and (S[i].kind == 'personRemove' or (
        S[i].kind == 'revoke' and any(c2 == c for c2, _, _ in S[i].kn)))}


def keys(W, v, st, person):
    """Read the keys declared in the host statements this device holds. A key belongs to one collection, named by the collection and the
    hash of its record, (c, k); two `create` statements that carry the same first key record make two keys.
    `keyc`: (c, k) -> c, only for a collection a held `create` made; the statements that declare each (`kdecl`)
    and the removals it follows (`kafter`); who each hash is sealed to (`sealed`, by hash: a keybox names its
    keys by hash); the closed ones (a removal of its collection that the device holds is neither named in
    `after` nor a statement that declares it); and the keys this device holds (a keybox for its person, in a
    statement it holds, of a key a held statement declares). Break open_by_access: closed if sealed to a person
    who has no access. Under MODE keys_off every key is held and none is closed."""
    S, H = W.S, W.host
    keyc, kdecl, kafter, sealed = {}, defaultdict(set), {}, defaultdict(set)
    for i in st:
        s = S[i]
        if s.by != H or not (s.kn or s.kb):     # D1: only the host's statements carry keys
            continue
        if s.kind not in KEY_KINDS and 'keys_anywhere' not in BREAK:   # only the listed kinds (break
            continue                                                   # keys_anywhere: any kind)
        kn, kb = s.kn, s.kb
        if s.kind == 'create' and 'keys_anywhere' not in BREAK:     # a create carries one key record, the
            kn = tuple(x for x in s.kn if x[0] == s.id)[:1]          # first key of its own collection, and the host's
            kb = tuple((p, ks & {kn[0][1]}) for p, ks in s.kb if p == H) if kn else ()   # keybox for it; nothing else
        for c, k, after in kn:
            if c in v.created:                  # the statements that declare a key are a set (a host's
                q = (c, k)                      # modified app can repeat a declaration; break decl_last: the last
                keyc[q], kafter[q] = c, after   # one visited)
                if 'decl_last' in BREAK:
                    kdecl[q] = {i}
                else:
                    kdecl[q].add(i)
        for p, ks in kb:
            for k in ks:
                sealed[k].add(p)
    v.keyc, v.kdecl, v.kafter, v.sealed = keyc, kdecl, kafter, sealed
    rem = {c: removals(W, st, c) for c in set(keyc.values())}
    v.krem = rem
    if 'open_by_access' in BREAK:
        v.kclosed = {q for q in keyc if any(v.access.get((p, q[0]), 0) < 1 for p in sealed[q[1]])}
    else:
        v.kclosed = {q for q in keyc if any(R not in kafter[q] and R not in kdecl[q] for R in rem[q[0]])}
    v.held = {q for q in keyc if person in sealed[q[1]]}
    if 'own_key_all' in BREAK:        # the key of a private part, held by every device of its person from the
        v.okeys = {(p, okey(p)) for p in st if S[p].kind in OWN_KINDS}     # moment the person exists, by nobody else
    else:                             # (break own_key_all: every device holds every person's)
        v.okeys = {(person, okey(person))} if person is not None and person in st else set()
    v.keysoff = 'keys_off' in MODE
    return v


def mayseal(v, st, q):
    """The sealing rule: a host device seals a key (q: its collection and hash) only if it holds every removal the key
    names in `after` (break seal_unheld: whatever it holds)."""
    return 'seal_unheld' in BREAK or all(R in st for R in v.kafter[q])


def keyok(W, v, e):
    """The device holds the key the entry's `gen` names, as a key of the entry's collection. The collection is read
    off the entry's `auth` only where the device holds that statement."""
    c = col_of(W, e)
    if own_part(W, c) is not None:   # a private part's key, whatever MODE says of collections' keys
        return (c, e.gen) in v.okeys and (e.auth in v.cnt or 'auth_global' in BREAK)
    return v.keysoff or ((c, e.gen) in v.held and (e.auth in v.cnt or 'auth_global' in BREAK))


def compute(W, st, hd, early=frozenset(), var=None, kept=frozenset(), person=None):
    """var: only under break id_without_sig, a header this device holds with another signature than the one signed
    (ids that leave out the signature let a forged copy sit under an honest id). person: the device's person,
    whose keyboxes give it its keys."""
    S, E, H = W.S, W.E, W.host
    var = var or {}
    v = keys(W, state(W, st), st, person)
    ck, deleted, created, purged = v.ck, v.deleted, v.created, v.purged
    v.unread = frozenset(i for i in hd if not keyok(W, v, E[i]))     # nothing below reads a header
    hd = frozenset(hd) - v.unread                                    # whose key the device does not hold (law 39)
    # ---- entry validity and cut-offs
    rv, dc, pr = defaultdict(list), defaultdict(list), defaultdict(list)
    for s in ck['revoke']:
        rv[s.grant].append(s)
    for s in ck['deviceCut']:
        dc[s.device].append(s)
    for s in ck['personRemove']:
        pr[s.person].append(s)
    cache = {}

    resolved = {s.id: evidence(W, st, s) for kind in CUTTERS for s in ck[kind]}
    pending = set()
    cvc = {}

    def covers(e):
        k = (e.dev, e.auth)
        if k not in cvc:
            if own_part(W, col_of(W, e)) is not None and 'own_cut' not in BREAK:
                cvc[k] = []          # no cut-off covers a chain of a private part (break own_cut)
                return cvc[k]
            cvc[k] = rv.get(e.auth, []) + dc.get(e.dev, []) + (pr.get(S[e.dev].by, []) if e.dev in v.cnt else [])
            #        whose device it is, the device learns only from a deviceAdd it holds
        return cvc[k]

    def per_cut(R, i, ch):
        """Three answers, per cut-off: inside (COUNT), outside (VOID), cannot tell (NOTYET)."""
        data = resolved[R.id]
        if data is None:
            pending.add(i)
            return NOTYET
        named = data[1].get(ch)
        if named is None:            # covered and not listed: nothing inside
            return COUNT if 'unlisted_inside' in BREAK else VOID
        if (named, ch) not in cache:
            cache[(named, ch)] = inside_set(W, named, ch, hd, var, kn)
        ins, comp = cache[(named, ch)]
        if R.pages is not None and i not in ins and not comp:
            pending.add(i)
        return COUNT if i in ins else (VOID if comp else NOTYET)
    forked = set()
    if 'fork_voids' in BREAK:
        sib = defaultdict(list)
        for i in hd:
            sib[(E[i].dev, E[i].auth, E[i].prev)].append(i)
        forked = {i for g in sib.values() if len(g) > 1 for i in g}
    kn = None if 'global_whole' in BREAK else (lambda e: (e.dev in v.cnt or (e.dev in kept and own_signed(W, e)))
                                               and e.auth in st)   # a predecessor
    #                                           whose deviceAdd is kept void beside it fails rule 1
    est, wh, held_only, bad = {}, whole(W, hd, var, kn), set(), set()     # predecessors by what it holds
    old = 'unheld_dev_void' in BREAK     # break: an unknown device means void
    for i in hd:
        e = E[i]
        known = old or ((e.dev in v.cnt or e.dev in kept) and e.auth in st)   # rules 1 and 2 only by what is held
        if known and (not valid(W, e, var) or i in forked):     # rules 1 and 2: refused if offered alone, kept by id
            est[i] = VOID
            bad.add(i)
            continue
        ch, c, x = (e.dev, e.auth), col_of(W, e), COUNT
        if e.dev not in v.cnt and not (e.dev in kept and own_signed(W, e)):   # while the device
            x = VOID if e.dev in kept or old else NOTYET   # does not hold the deviceAdd it cannot tell the header; one kept
            #   void beside it makes it void; not in a private part, where its person's key signing it is enough
        if c in deleted and 'delete_voids' in BREAK:       # break: a collectionDelete invalidates every entry
            x = VOID
        elif (c not in created and own_part(W, c) is None) or e.auth not in st:   # a deleted collection's entries keep
            #                                                their answer; a private part exists once its person does
            x = min(x, NOTYET)
        rs = [per_cut(R, i, ch) for R in covers(e)]
        if i not in wh:                                    # rule 3: whole
            if 'byid_held' in BREAK:                       # break: only an uncovered chain needs its start,
                if not rs and x == COUNT:                  # and such a header is held, not "cannot tell"
                    x = NOTYET
                    held_only.add(i)
            elif 'count_unwhole' not in BREAK:             # count_unwhole also admits incomplete chains
                x = min(x, NOTYET)
        if rs and not (i in early and 'order_dependent' in BREAK):
            x = min(x, max(rs) if 'cut_any' in BREAK else min(rs))     # rule 4: inside every cut-off
        if x == NOTYET and 'notyet_counts' in BREAK:
            x = COUNT
        est[i] = x
    if 'replaces_revives' in BREAK:     # break: a counting entry vouches for what it names
        for i in [i for i in hd if est[i] == COUNT]:
            for j in E[i].replaces:
                if j in hd and allowed(W, E[j]):
                    est[j] = COUNT
    # ---- items
    v.pending = {(col_of(W, E[i]), E[i].item, path)
                 for i in pending if est[i] != VOID and (col_of(W, E[i]), E[i].item) not in purged
                 for path in E[i].set | E[i].dele}
    cand, nyf = defaultdict(list), defaultdict(list)
    for i in hd:
        e = E[i]
        k = (col_of(W, e), e.item)
        if k in purged and 'purge_ignored' not in BREAK:     # break: a held purge is not applied
            continue
        if est[i] == COUNT:
            for f in e.set | e.dele:
                cand[k + (f,)].append(e)
        elif est[i] == NOTYET and i not in held_only:
            for f in e.set | e.dele:
                nyf[k + (f,)].append(i)
    lack = defaultdict(set)      # per item, what a held entry of it names in replaces and the device lacks
    for i in hd:                 # (the device asks for it; "has seen" needs it)
        k = (col_of(W, E[i]), E[i].item)
        for j in E[i].replaces:
            if j not in hd:
                lack[k].add(j)
    sc = {}

    def seen(i):
        """Entries of the same item that i names in replaces, and what those have seen, counting or not.
        A named id whose header is not here is in the set; it cannot be followed."""
        if i not in sc:
            e0, r, stack = E[i], set(), list(E[i].replaces)
            k0 = (col_of(W, e0), e0.item)
            while stack:
                j = stack.pop()
                if j in r:
                    continue
                if j not in hd:
                    r.add(j)
                elif (col_of(W, E[j]), E[j].item) == k0:
                    r.add(j)
                    if est[j] == COUNT or 'seen_counting_only' not in BREAK:
                        stack.extend(E[j].replaces)
            sc[i] = r
        return sc[i]
    win, names = {}, {}          # a field is its winner, the values also there, or not received;
    for key in set(cand) | set(nyf):     # consider every field, including those with missing entries
        if key in v.pending:
            continue
        es = cand.get(key, [])
        ids = {e.id for e in es}
        if es:                   # an entry it cannot tell yet is no candidate: a field with only such entries is absent
            out = set()
            for e in es:
                out |= (seen(e.id) & ids) - {e.id}
            rest = [e for e in es if e.id not in out]
            w = max(rest, key=lambda e: (e.time, e.id)) if rest else None      # no winner: a cycle
            win[key] = (w.id if w else None, frozenset(e.id for e in rest if e is not w))
        # every held entry for the field that no other has seen and that is not void,
        # the ones it cannot tell yet included; nothing it does not hold (break names_narrow: the winner and
        # the ones also there)
        ns = list(ids) + list(nyf.get(key, ()))
        w0 = win.get(key, (None, frozenset()))
        shown_ = frozenset(({w0[0]} if w0[0] else set()) | w0[1])      # the winner and the ones also there are
        names[key] = shown_ if 'names_narrow' in BREAK else shown_ | frozenset(   # named as they are shown, also where an
            j for j in ns if not any(j in seen(k) for k in ns if k != j))         # entry it cannot tell has seen them
        if 'names_frontier' in BREAK:      # break: one frontier over counting and undecided alike
            names[key] = frozenset(j for j in ns if not any(j in seen(k) for k in ns if k != j))
    if 'count_nothing' in BREAK:           # break: nothing counts, nothing wins
        est = {i: VOID for i in hd}
        cand, nyf, win, names = defaultdict(list), defaultdict(list), {}, {}
    if 'no_win' in BREAK:                  # break: compute no winner at all
        win, names = {}, {}
    if 'purge_ignored' in BREAK:
        v.purged = set()
    v.wh, v.bad, v.kept = wh, bad, kept      # bad: held headers that fail rule 1 or 2; the other VOID ones a removal made void
    v.est, v.win, v.cand, v.seen, v.covers, v.nyf, v.names = est, win, cand, seen, covers, nyf, names
    v.lack = lack
    return v


def shown(W, v, pl, key):
    """What a field shows. ('absent',) ('deleted', w) ('value', w) ('not received', w)."""
    if key[:2] in v.purged or key not in v.win:
        return ('absent',)
    w = v.win[key][0]
    if w is None:
        return ('absent',)
    if key[2] in W.E[w].dele:
        return ('deleted', w)
    return ('value', w) if w in pl else ('not received', w)


def digest(v):
    return (frozenset(v.cnt), frozenset(v.people.items()), frozenset(v.devs.items()), frozenset(v.access.items()),
            frozenset(v.purged), frozenset(v.colls), frozenset(v.est.items()), frozenset(v.win.items()))


class Device:
    def __init__(self, W, person):
        self.W, self.person, self.id = W, person, None
        self.st, self.hd, self.pl, self.erased, self.early, self.voided = set(), set(), set(), set(), set(), set()
        self.kept = set()                # void deviceAdd statements kept as bytes beside a header of their device
        self.contacts = set()            # reading keep_contacts only: void deviceAdds kept to ask their device
        self.var = {}                    # break id_without_sig: id -> the signature of the copy this device holds
        self.tip, self._v, self.bad, self.l6, self.flip, self.er_at, self.nrem = {}, None, False, {}, {}, {}, 0
        self.l20 = []                    # removals this device signed with default cut-offs: (id, headers held then)

    def view(self):
        if self._v is None:
            self._v = compute(self.W, self.st, self.hd, self.early, self.var, self.kept, person=self.person)
        return self._v

    def beside(self, j):
        """A void deviceAdd is kept as bytes beside a header its device signed. Break unheld_dev_waits: it is not
        kept (and not handed over), so the header stays "cannot tell"."""
        return self.W.S[j].kind == 'deviceAdd' and 'unheld_dev_waits' not in BREAK and any(
            self.W.E[h].dev == j for h in self.hd)

    def take_stmt(self, i):
        """Reading keep_contacts (a test variant): a deviceAdd that a personRemove makes void is kept as an inert
        record of whom to ask for a named header (`contacts`); it counts for nothing else."""
        W, s = self.W, self.W.S[i]
        if i in self.st or i in self.kept:
            return 'have'
        r = stmt_take(W, s, self.st)
        if r == 'void':
            self.voided.add(i)
            if self.beside(i):
                self.kept.add(i)
                self._v = None
                return 'keep'
        if r == 'take':
            self.st.add(i)
            if s.kind == 'personRemove' or s.kind == 'cutPage' and s.scope == 'personRemove':
                person = s.person if s.kind == 'personRemove' else s.target
                for j in [j for j in self.st if W.S[j].by == person and void_by_lists(W, W.S[j], self.st)]:
                    self.st.discard(j)            # exception: a deviceAdd beside a header of its device
                    self.voided.add(j)
                    if 'keep_contacts' in BREAK and W.S[j].kind == 'deviceAdd':
                        self.contacts.add(j)
                    if self.beside(j):
                        self.kept.add(j)
            self._v = None
        return r

    def stopped(self):
        """A device that holds its own deviceRemove or deviceCut, or a personRemove of its person (its deviceAdd
        then is void or its person removed), takes nothing more of the account's collections."""
        return not self.view().devs.get(self.id, (None, False))[1] and 'removed_takes' not in BREAK

    def take_entry(self, i, payload=True, byid=False, comes=()):
        """Only if 1 and 2 hold; an uncovered chain forwards, a covered one from the named entries backwards. byid:
        a header handed over with an entry that names it in replaces, void ones too, of a collection this device
        reads."""
        W, e = self.W, self.W.E[i]
        if self.stopped():
            return 'stopped'
        if i in self.hd:
            if payload and e.set and i not in self.pl and (i not in self.erased or self.refetch(i)) and (
                    e.dev in self.st or e.dev in self.kept):     # no payload for a header whose deviceAdd it lacks
                if not reads(W, self.view(), self.person, col_of(W, e)) and 'stopped_payload' not in BREAK:
                    return 'stopped'              # a device that has stopped takes nothing more
                self.pl.add(i)
                if i in self.erased:
                    self.erased.discard(i)
                    return 'refetch'
                return 'payload'
            return 'have'
        r = self.byid_takeable(e) if byid else self.entry_takeable(e, comes)
        if r == 'take':
            v = self.view()
            if not byid and not v.covers(e):
                self.early.add(i)
            self.hd.add(i)
            if payload and e.set and not byid:
                self.pl.add(i)
            self._v = None
        return r

    def refetch(self, i):
        """A payload this device erased is asked for again once its entry wins a field it sets, or is also there
        (break refetch_winner_only: only if it wins)."""
        v, e = self.view(), self.W.E[i]
        k = (col_of(self.W, e), e.item)
        return 'no_refetch' not in BREAK and any(v.win.get(k + (f,), (None,))[0] == i or (
            'refetch_winner_only' not in BREAK and i in v.win.get(k + (f,), (None, ()))[1]) for f in e.set)

    def byid_takeable(self, e):
        """A header that comes with an entry that names it in replaces is kept by its id alone, void ones too, by a
        reader of its collection. Break byid_checked: only if rules 1 and 2 hold."""
        v = self.view()
        if own_part(self.W, col_of(self.W, e)) is not None:
            return 'refuse'       # a header of a private part is held only as an entry of its chain
        if not v.keysoff and not keyok(self.W, v, e) and 'take_without_key' not in BREAK:
            return 'nokey'        # no header is held without its key
        if e.auth not in v.cnt:
            return 'take'         # an auth this device does not hold, or that names nothing
        if 'byid_checked' in BREAK:
            if not allowed(self.W, e):
                return 'refuse'
            if e.dev not in v.cnt:
                return 'wait'
        return 'take' if reads(self.W, v, self.person, col_of(self.W, e)) else 'refuse'

    def entry_takeable(self, e, comes=()):
        """comes: the headers that come with the entry. An entry is taken with its own key; a header that comes
        with it and whose key the device lacks is not kept, and is a header the device lacks (break
        wait_header_key: the entry waits for the key of each of them)."""
        W, E = self.W, self.W.E
        held = self.st | self.kept       # rules 1 and 2 are judged by statements the device holds; while it
        if e.dev in held and e.auth in held and not allowed(W, e):    # lacks one, it waits (below), as required for authorization
            return 'refuse'
        v = self.view()
        own = own_part(W, col_of(W, e)) is not None
        if (e.dev not in v.cnt and not (own and e.dev in self.kept and own_signed(W, e))) or e.auth not in v.cnt or (
                not own and v.access.get((self.person, col_of(W, e)), 0) < 1):
            return 'wait'                         # rules 1 and 2 need those statements; only readers hold a chain
        if own:                                   # a private part, only with its key
            if (col_of(W, e), e.gen) not in v.okeys and 'take_without_key' not in BREAK:
                return 'nokey'
        elif not v.keysoff:                       # only once it holds the key `gen` names, a key of the
            if e.gen not in {q[1] for q in v.held} and 'take_without_key' not in BREAK:   # entry's collection
                return 'nokey'                                      # (breaks: taken without the key; with a key of
            if (col_of(W, e), e.gen) not in v.held and 'foreign_gen_taken' not in BREAK:   # another collection)
                return 'nokey'
            if 'wait_header_key' in BREAK and not all(keyok(W, v, E[h]) for h in comes if h not in self.hd):
                return 'nokey'
        if own and 'own_take_unwhole' not in BREAK:   # an entry of a private part is taken only once
            p = E.get(e.prev) if e.prev is not None else None   # it is whole there: the first of its chain, or behind an
            if e.prev is not None and (p is None or e.prev not in self.hd or (p.dev, p.auth) != (e.dev, e.auth)
                                       or v.est.get(e.prev) != COUNT):   # entry of the same chain that the device holds
                return 'wait'                     # whole (break own_take_unwhole: any held `prev`)
            return 'take'
        cv, ch = v.covers(e), (e.dev, e.auth)
        if not cv:                                # an uncovered chain is taken in order; break no_prev_gate: any order
            return 'take' if 'no_prev_gate' in BREAK or e.prev is None or e.prev in self.hd else 'wait'
        res, pending = [], False
        for R in cv:
            data = evidence(W, self.st, R)
            pending |= data is None
            named = None if data is None else data[1].get(ch)
            if named is None:
                res.append('unlisted_inside' in BREAK)
            else:
                ins = inside_set(W, named, ch, self.hd | {e.id})[0]
                res.append(e.id in ins if 'cut_by_seq' in BREAK else
                           e.id in named or any(E[j].prev == e.id for j in ins if j != e.id))
        return 'take' if (all(res) if 'take_all' in BREAK else any(res)) else ('wait' if pending else 'outside')

    def drop_void(self):
        """Break drop_void: drop the header of a void entry unless an entry that wins
        or is also there has seen it, or a cut-off this device holds names it. Normally a held header is retained."""
        W, v = self.W, self.view()
        keep = set()
        for w, also in v.win.values():
            for k in ([w] if w else []) + list(also):
                keep |= v.seen(k)
        for j in self.st:
            if W.S[j].kind in CUTTERS:
                for named in W.S[j].cuts.values():
                    keep |= named
        gone = {i for i in self.hd if v.est.get(i) == VOID and i not in keep}
        if gone:
            self.hd -= gone
            self.pl -= gone
            self._v = None
        return gone

    def erase(self):
        """Erase payloads and return the affected entry ids. The model skips the 30-day retention period.
        On an active host device, erase payloads of deleted collections first. The erase_kept break does
        this on stopped devices too. Elsewhere, preserve a payload if a device reported lost with no
        covering cut-off supplied its replacement (erase_lost), or if a held entry from such a device
        names it in replaces, even when that entry itself has been replaced (erase_lost_seen)."""
        W, v, gone = self.W, self.view(), []
        stop = not v.devs.get(self.id, (0, False))[1] and 'erase_stopped' not in BREAK
        if stop and 'erase_kept' not in BREAK:   # Stopped devices normally erase nothing.
            return gone                          # erase_kept applies to deleted collections only.
        tie = 'erase_tie_loser' in BREAK
        host = self.person == W.host and (v.devs.get(self.id, (0, False))[1] or 'erase_kept' in BREAK)
        lost = {s.device for s in v.ck['deviceRemove'] if getattr(s, 'lost', False) and s.device in W.S
                and W.S[s.device].by == s.by} if 'erase_lost' not in BREAK else set()
        for i in list(self.pl):
            e = W.E[i]
            k = (col_of(W, e), e.item)
            if k[0] in v.deleted and (own_part(W, k[0]) is None or 'own_target' in BREAK):
                # Deletion takes precedence even for entries written by the host or a lost device.
                if host:
                    self.pl.discard(i)
                    self.erased.add(i)
                    gone.append(i)
                continue
            if stop or own_part(W, k[0]) is None and v.access.get((self.person, k[0]), 0) < 1 and \
                    'erase_stopped' not in BREAK:
                continue                         # a collection it no longer reads is a kept copy
            if any(key[:2] == k for key in v.pending):
                continue
            ok = True
            lst = lost if own_part(W, k[0]) is None else ()   # The lost-device exception applies only to collections.
            for f in e.set:
                zs = [z for z in v.cand.get(k + (f,), ()) if z.id != i and (i in v.seen(z.id) or tie)
                      and not (z.dev in lst and not v.covers(z))]
                if not any(f in z.dele or z.id in self.pl for z in zs):
                    ok = False
            if 'erase_lost_seen' not in BREAK and any(
                    z.dev in lst and not v.covers(z) and z.item == e.item and i in z.replaces
                    and col_of(W, z) == k[0] for z in (W.E[j] for j in self.hd)):
                ok = False                       # what a device reported lost replaced: the host can still put it back
            if ok and e.set:
                self.pl.discard(i)
                self.erased.add(i)
                gone.append(i)
        return gone
