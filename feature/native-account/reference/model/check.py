"""Run randomized histories and check the model's invariants after each step.
Deliberate breaks exercise those checks under changes to individual protocol rules.
Run python3 -I -B check.py [histories]."""
import os
import sys
import time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))   # python3 -I leaves it out
from collections import Counter, defaultdict
import model as M
from model import COUNT, NOTYET, VOID, col_of, touches
from gen import Sim, MOVES, MAXT

BREAKS = ('cut_any', 'unlisted_inside', 'cut_by_seq', 'last_any', 'removed_can_sign', 'guest_can_grant', 'host_dep',
          'order_dependent', 'replaces_revives', 'viewer_ok', 'erase_tie_loser', 'seen_counting_only', 'fork_voids',
          'remove_any', 'take_all', 'notyet_counts',
          # Entry visibility, delivery and authorization.
          'no_bring', 'drop_void', 'delete_voids', 'removed_remove_counts',
          'byid_held', 'names_narrow', 'no_refetch', 'cut_counting',
          'refuse_purge', 'no_win',
          'count_unwhole', 'name_unwhole', 'no_prev_gate', 'byid_checked', 'no_f2', 'purge_ignored', 'guest_can_purge',
          'foreign_prev_end', 'stmt_walk', 'no_sig', 'id_without_sig',
          'invalid_prev_whole', 'stopped_payload', 'count_nothing',
          'foreign_named_whole', 'removed_takes',
          'refuse_guest', 'ignore_remove', 'deny_access', 'cut_global', 'unheld_dev_waits',
          'unheld_dev_void',
          'refetch_winner_only',
          'payload_ungated',
          # Key distribution and rotation.
          'revoke_no_key', 'seal_removed', 'grant_newest_only', 'no_repair', 'no_open_key', 'take_without_key',
          'foreign_gen_taken', 'grant_any',
          'seal_unheld', 'open_by_access', 'revoke_keeps_key', 'remove_read_only',
          'wait_header_key', 'larger_key', 'drop_header',
          'global_whole',
          'auth_global',
          'ask_readers_only', 'ask_any_giver', 'ask_purged', 'defer_host_box', 'decl_last',
          'ask_deleted', 'erase_kept', 'erase_lost',
          'keys_anywhere',
          'ky4_removals_only',
          'erase_lost_seen',
          # Private entries.
          'own_any_writer', 'own_key_all', 'own_cut', 'own_to_readers', 'own_from_removed', 'own_grant_col',
          'own_last_voids', 'own_names_lacking', 'own_target', 'erase_stopped', 'last_any_kind', 'ky2_any_signer',
          'own_take_unwhole', 'own_stopped_writes',
          'cut_unsigned_tip', 'names_frontier')
OTHER = ('keep_contacts',)                 # Compare retaining a removed device as a contact.


class Run(Sim):
    def __init__(self, seed, moves=MOVES, atype='shareable'):
        self.fail, self.steps, self.fp, self.nstep, self._gs, self._gn, self.race = defaultdict(list), Counter(), {}, 0, {}, -1, set()
        self._need, self.lost = {}, set()
        self.flipped = False
        self.routed = False                  # the baseline's last delivery hands a statement only along who gets what
        self.synced = False                  # A host device takes every host statement before signing.
        self._vic, self._op = {}, (-1, {}, {})
        self.nokeyhd = set()                 # (device, header) a header that came before its key, not kept
        self.ever = defaultdict(set)         # the keys each device has held at any time (the table of four)
        self.tabA, self.tabB = defaultdict(set), defaultdict(set)    # the table of four: (entry, removed person or device)
        self._sxc = {}                       # state_of a device's statements, while its view is unchanged
        super().__init__(seed, moves, atype)

    def good(self):
        return [d for d in self.devs if not d.bad]

    def of(self, P):
        return [d for d in self.devs if d.person == P]

    OWN = ('genesis', 'personAdd')       # check.py's own copy: the statements that make a person

    def ispart(self, c):
        """c names a private part (the statement that made its person), not a collection."""
        s = self.W.S.get(c) if c is not None else None
        return s is not None and s.kind in self.OWN

    def part(self, i):
        """The person whose private part entry i is of (its auth is the statement that made them), or None."""
        a = self.W.S.get(self.W.E[i].auth)
        return a.id if a is not None and a.kind in self.OWN else None

    def sx(self, d):
        """state_of(d.st), cached while d's view is unchanged."""
        v = d.view()
        c = self._sxc.get(id(d))
        if c is None or c[0] is not v:
            c = self._sxc[id(d)] = (v, self.state_of(d.st))
        return c[1]

    def hands_ok(self, G, X, P):
        """Computed here: by G's statements, X is an active device of person P (MG)."""
        dv = self.sx(G)[2].get(X.id)
        return dv is not None and dv[1] and dv[0] == P

    def law(self, name, ok, i, note=''):
        self.steps[name] += 1
        if not ok:
            o = self.W.S.get(i) or self.W.E.get(i)
            self.fail[name].append((self.seed, self.nstep, getattr(o, 'kind', 'entry'), note))

    def sign(self, X, kind, by=None, **f):
        W = self.W
        if (by or X.person) != W.host:
            return super().sign(X, kind, by, **f)
        self.before_sign(X)
        st0 = frozenset(X.st)
        s = super().sign(X, kind, by, **f)
        if X.person == W.host and not X.bad and 'keys_off' not in M.MODE:    # every statement of the host
            self.law('KY6', self.ky6(st0, s), s.id)
        return s

    def before_sign(self, X):
        """In a synced history a host device first takes every host statement signed so far."""
        W = self.W
        if self.synced and X.person == W.host and X.id is not None:
            for k, j in list(self.pool):
                if k == 's' and W.S[j].by == W.host and j not in X.st:
                    self.step(X, 's', j)

    # ---- keys, computed again here from the fields
    def acc(self, st):
        """Access from membership and grant statements, from the statements st (as state_of computes it)."""
        return self.state_of(st)[5]

    def rems(self, st, c):
        """The removals of collection c in st: every personRemove, and a revoke that declares a key for c."""
        S, H = self.W.S, self.W.host
        return {j for j in st if S[j].by == H and (S[j].kind == 'personRemove' or (
            S[j].kind == 'revoke' and any(c2 == c for c2, _, _ in S[j].kn)))}

    def kinfo(self, st, person):
        """From the host statements in st: key -> collection (a held create made it), the statement that declares
        it, its `after`, who it is sealed to, the open keys, and the keys person holds. A key is named by its
        collection and its hash, (c, k); keyboxes seal hashes."""
        S, H = self.W.S, self.W.host
        decl, dby, aft, seal = {}, defaultdict(set), {}, defaultdict(set)
        for j in st:
            s = S[j]
            if s.by == H and s.kind in ('create', 'grant', 'revoke', 'personRemove', 'rekey'):   # these only
                recs, boxes = list(s.kn), list(s.kb)
                if s.kind == 'create':           # its first record of its own collection, and the host's box
                    own = [r for r in recs if r[0] == j]                                             # for that key only
                    recs = own[:1]
                    boxes = [(H, frozenset(ks) & {own[0][1]}) for p, ks in boxes if p == H] if own else []
                for c, k, a in recs:
                    if c in st and S[c].kind == 'create':
                        decl[(c, k)], aft[(c, k)] = c, a     # every statement that declares it
                        dby[(c, k)].add(j)
                for p, ks in boxes:
                    for k in ks:
                        seal[k].add(p)
        rem = {c: self.rems(st, c) for c in set(decl.values())}
        opn = {q for q, c in decl.items() if all(R in aft[q] or R in dby[q] for R in rem[c])}
        return decl, aft, seal, opn, {q for q in decl if person in seal[q[1]]}

    def ky1(self, X, e):
        """KY1: an honest writer names a key of the entry's collection that it holds and that is open, by the statements
        it held when it wrote."""
        c = col_of(self.W, e)
        if self.ispart(c):                   # a private part has one key, its person's
            return c == X.person and e.gen == M.okey(c)
        decl, _, _, opn, held = self.kinfo(X.st, X.person)
        return (c, e.gen) in held and (c, e.gen) in opn and e.gen == min(   # the smallest
            q[1] for q in held & opn if q[0] == c)

    def ky6(self, st0, s):
        """KY6: the keys part of a statement an honest host device signs matches the key distribution rules,
        computed again from the signer's statements st0: which keys are new, their `after`, who gets a keybox
        and which keys it holds."""
        W, S, H = self.W, self.W.S, self.W.host
        decl, aft, seal, opn, held = self.kinfo(st0, H)
        after = self.acc(st0 | {s.id})
        new = {c: k for c, k, _ in s.kn}
        may = lambda q: all(R in st0 for R in aft[q])
        box = defaultdict(set)
        cols = []
        if s.kind == 'create':
            cols = [s.id]
        elif s.kind == 'revoke':
            cols = [S[s.grant].col]
        elif s.kind == 'personRemove':      # one that did not fit leaves declarations to rekey statements
            cols = sorted(set(self.state_of(st0)[3]) - s.overflow)
        elif s.kind == 'rekey':
            cols = sorted(c for c in self.state_of(st0)[3] if not {q for q in held & opn if q[0] == c})
        if set(new) != set(cols) or any(a != frozenset(self.rems(st0, c)) for c, _, a in s.kn):
            return False
        for c, k in new.items():
            box[H].add(k)                   # the host's keybox always comes with the declaration
            for (p, c2), a in after.items():
                if c2 == c and a >= 1 and not s.defer:     # a removal that did not fit leaves the others' to a rekey
                    box[p].add(k)
        if s.kind == 'grant':
            if after.get((s.person, s.col), 0) >= 1:
                box[s.person] |= {q[1] for q in held if q[0] == s.col and may(q) and s.person not in seal[q[1]]}
        if s.kind == 'rekey':
            for (p, c), a in after.items():
                if a >= 1:
                    box[p] |= {q[1] for q in held if q[0] == c and may(q) and p not in seal[q[1]]}
        return {p: frozenset(ks) for p, ks in s.kb} == {p: frozenset(ks) for p, ks in box.items() if ks}

    def keycare(self, Hd):
        """KY5 (law 41): a host device makes a key by `rekey` only when it holds no open key of the collection. No
        numerical bound: a host device restored from a backup can make another key for the same removals."""
        if Hd.person != self.W.host or Hd.bad:
            return super().keycare(Hd)
        self.before_sign(Hd)
        st0 = frozenset(Hd.st)
        rk = super().keycare(Hd)
        if rk is not None and rk.kn:
            decl, aft, _, opn, held = self.kinfo(st0, Hd.person)
            for c, k, _ in rk.kn:
                self.law('KY5', not any(decl[q] == c for q in held & opn), rk.id)
        return rk

    def opens(self, P, k, honest=False):
        """Can open, every byte: some keybox of any statement ever signed seals k to P. Under keys_off, a person
        opens every key of a collection they were ever granted: the one key. The honest flag (law 38's premise): only
        keyboxes of statements that a device not running a modified app signed (break ky2_any_signer: any)."""
        S = self.W.S
        if 'keys_off' in M.MODE:
            return True
        if self._op[0] != len(S):
            op, oh = defaultdict(set), defaultdict(set)
            for s in S.values():
                for p, ks in s.kb:
                    op[p] |= ks
                    if not getattr(s, 'modded', False):
                        oh[p] |= ks
            self._op = (len(S), op, oh)
        return k in self._op[2 if honest and 'ky2_any_signer' not in M.BREAK else 1][P]

    def victims(self, i):
        """Who an honest entry's writer held to be shut out, by the host statements it held (KY2): a person a
        personRemove removed (no exception); a person whose every grant on the collection that the writer held a
        revoke it held revoked, unless they have another grant on it of which the writer held neither the grant
        nor a revoke of it; and devices a deviceCut removed, of a person who keeps
        access by the writer's statements."""
        if i in self._vic:
            return self._vic[i]
        W, S, E, H = self.W, self.W.S, self.W.E, self.W.host
        e = E[i]
        out = ((), ())
        if e.honest and e.wst is not None and self.part(i) is None:     # a private part is no collection
            c, me = col_of(W, e), S[e.dev].by
            a = self.acc(e.wst)
            grants = defaultdict(list)
            for g in S.values():
                if g.kind == 'grant' and g.col == c and g.by == H:
                    grants[g.person].append(g.id)
            rem = []
            for P in sorted(set(grants) | {S[j].person for j in e.wst if S[j].kind == 'personRemove'}):
                if P in (H, me):                         # also a removed person who never had a grant on it
                    continue
                pr = [j for j in e.wst if S[j].kind == 'personRemove' and S[j].person == P]
                rv = [j for j in e.wst if S[j].kind == 'revoke' and S[j].grant in grants[P]]
                live = {g for g in grants[P] if g in e.wst} - {S[j].grant for j in rv}
                if pr:
                    rem.append((P, pr[0]))
                elif rv and not live:      # unless a grant of theirs on it of which the writer held neither the
                    revoked = {S[q].grant for q in e.wst if S[q].kind == 'revoke'}         # grant nor a revoke of it
                    if not any(g not in e.wst and g not in revoked for g in grants[P]):
                        rem.append((P, max(rv, key=W.order.get)))
            cut = []
            cs = [j for j in e.wst if S[j].kind == 'deviceCut' and S.get(S[j].device) is not None and S[S[j].device].kind == 'deviceAdd']
            if cs:
                cut = [(S[j].device, S[S[j].device].by, j) for j in cs if a.get((S[S[j].device].by, c), 0) >= 1
                       and S[j].device != e.dev]
            out = (tuple(rem), tuple(cut))
        self._vic[i] = out
        return out

    def reach(self, D, i):
        """The table of four, adversary A (honest hand-over): D, an honest device, holds entry i. Who-gets-what
        lets it hand i to a device that is active by D's state and whose person may read the collection there.
        Such a pair is kept; at the end it counts if that device can open i's key by the keyboxes its device
        holds. Evaluated when D takes the entry, and again when D takes a statement that can widen who it
        serves."""
        if D.bad:
            return
        rem, cut = self.victims(i)
        if not rem and not cut:
            return
        v, c = D.view(), col_of(self.W, self.W.E[i])
        for P, _ in rem:
            if v.access.get((P, c), 0) >= 1:
                for d, (p, act) in v.devs.items():
                    if act and p == P:
                        self.tabA['removed'].add((i, P, d))
        for d, Q, _ in cut:
            if v.access.get((Q, c), 0) >= 1 and v.devs.get(d, (0, False))[1]:
                self.tabA['cut'].add((i, d, d))

    def kyend(self):
        """KY2 (end, without a premise), KY4 (end), KY5's bound, and both adversaries of the table of four.
        KY4 (law 40) requires an active device of the host that holds every statement of the host that any device
        holds, and every removal a key names; the keys it ranges over are every key declared in a statement that
        some device holds, not the keys one reference device knows."""
        W, E, S, H = self.W, self.W.E, self.W.S, self.W.host
        dev = {d.id: d for d in self.devs}
        self.ky2end()
        A = {'removed': set(), 'cut': set()}
        for k, pairs in self.tabA.items():
            for i, who, d in pairs:
                D = dev.get(d)
                if D is not None and ('keys_off' in M.MODE or (col_of(W, W.E[i]), W.E[i].gen) in (
                        self.kinfo(D.st, D.person)[4] | self.ever.get(d, set()))):   # held at any time
                    A[k].add((i, who))
        for a, t in (('A', A), ('B', self.tabB)):
            for k, n in (('removed', 'removed people'), ('cut', 'cut-off devices')):
                self.cnt['table %s: %s, pairs' % (a, n)] += len(t[k])
                self.cnt['table %s: %s, histories' % (a, n)] += bool(t[k])
        if 'keys_off' in M.MODE:
            return
        bad = []
        decl = set().union(*(D.view().keyc for D in self.devs))   # the keys declared in a statement that some
        hst = {i for D in self.devs for i in D.st | D.kept if S[i].by == H}   # device holds; the host's statements held
        act = [D for D in self.devs if D.person == H and not D.bad and D.id is not None   # anywhere; the active devices
               and D.view().devs.get(D.id, (0, False))[1]]                                # of the host
        need = set().union(*(D.view().kafter[q] for D in self.devs for q in D.view().keyc))
        ok = [D for D in act if need <= D.st]   # At least one active host device holds all removals named by keys.
        if 'ky4_removals_only' not in M.BREAK:  # KY4 also needs all known host statements.
            ok = [D for D in ok if hst <= D.st | D.kept | D.voided]
        if not ok:
            self.cnt['KY4: not checked, no active device of the host holds every statement of the host that any device '
                     'holds or a key names'] += 1
            return                                               # (versions are not modelled: every build may serve)
        self.cnt['KY4 at the end: checked'] += 1
        ref = ok[0].view()
        for c in sorted(ref.colls):
            ks = {q for q in decl if q[0] == c}
            for X in self.good():
                if ref.devs.get(X.id, (0, False))[1] and ref.access.get((X.person, c), 0) >= 1:
                    _, _, _, opn, hk = self.kinfo(X.st, X.person)
                    if not ks <= hk:
                        bad.append('a reader lacks a key')
                    if ref.access.get((X.person, c), 0) >= 2 and not (hk & opn & ks):
                        bad.append('a device that may write holds no open key')
        self.law('KY4', not bad, ok[0].id, sorted(set(bad)))

    def ky2end(self):
        """KY2 (law 38, end, without a premise), and adversary B of the table of four. Recompute who is shut
        out from all statements signed so far."""
        E = self.W.E
        self._vic.clear()
        for i, e in E.items():
            rem, cut = self.victims(i)
            for P, R in rem:
                if self.opens(P, e.gen):
                    self.tabB['removed'].add((i, P))
                bad = self.opens(P, e.gen, honest=True)     # keyboxes a host device signed according to the key distribution rules
                if bad:
                    self.ky2shape(i, P, R)
                self.law('KY2', not bad, i)
            for d, Q, _ in cut:
                if self.opens(Q, e.gen):
                    self.tabB['cut'].add((i, d))

    def ky2shape(self, i, P, R):
        """The shape of a history in which KY2 fails: which statement seals the key to P, and whether its signer held
        the removal."""
        W, S, e = self.W, self.W.S, self.W.E[i]
        how = sorted({'%s by a host device that %s the removal' % (s.kind, 'held' if R in (s.hst or ()) else 'did not hold')
                      for s in S.values() if any(p == P and e.gen in ks for p, ks in s.kb)})
        self.cnt['KY2 fails, the key sealed to them by: ' + '; '.join(how)] += 1

    def asked(self, X):
        """Map the headers X requests to the collections of the entries that name them.
        Skip purged items (unless ask_purged is set). Only request headers named by entries of
        collections X can still read (ask_deleted also includes deleted or inaccessible collections)."""
        v, out = X.view(), defaultdict(set)
        for k, js in v.lack.items():
            if M.own_part(self.W, k[0]) is not None and 'own_names_lacking' not in M.BREAK:
                continue        # nobody asks for what an entry of a private part names
            if (k not in v.purged or 'ask_purged' in M.BREAK) and (
                    M.reads(self.W, v, X.person, k[0]) or 'ask_deleted' in M.BREAK):     # or its own part
                for j in js:
                    out[j].add(k[0])
        return out

    def ask_ok(self, X):
        """Law 40 (KY4), computed again here from what X holds: the headers X may ask for, named by a held entry it
        reads, of an item no held purge names, in a collection that exists and X's person has access to."""
        E, W = self.W.E, self.W
        _, _, _, cols, _, acc, purged = self.state_of(X.st)
        un, out = X.view().unread, set()
        for i in X.hd - un:
            k = (col_of(W, E[i]), E[i].item)
            if k[0] in cols and acc.get((X.person, k[0]), 0) >= 1 and k not in purged:   # never named by an
                out |= E[i].replaces                                                      # entry of a private part
        return out

    def ask(self, X, cols, count=True):
        """Whom X asks for a named header, by the statements X holds (model.ask_whom): the devices it knows (it
        holds their deviceAdd, counting or kept beside a header) of the host and of every person a held grant
        for a naming entry's collection names, whether or not they still read it; a device that is not active
        through the mailbox, which the model does not tell apart. Law 40 (KY4): no request goes to anyone else,
        computed again here from X's statements."""
        S, H, out = self.W.S, self.W.host, []
        who = set()
        for c in cols:
            w = M.ask_whom(self.W, X.st, c)
            who = None if w is None or who is None else who | w
        parts = {c for c in cols if self.ispart(c)}      # for a private part, only its person's active devices
        own = ({H} if cols - parts else set()) | {S[g].person for g in X.st if S[g].kind == 'grant' and S[g].by == H
                                                   and S[g].col in cols}
        sx = self.state_of(X.st)[2] if parts else {}
        for D in self.devs:
            if D is X or D.id is None or (who is not None and D.person not in who):
                continue
            if who is not None and D.person not in own and D.person in parts and not X.view().devs.get(D.id, (0, 0))[1]:
                continue                        # nobody is asked for a header of it but those devices
            if 'ask_any_giver' not in M.BREAK and D.id not in X.st and D.id not in X.kept and \
                    D.id not in X.contacts:     # A device can ask only peers it knows.
                continue                        # keep_contacts also allows contacts retained after removal.
            if count:
                self.law('KY4', D.person in own or (D.person in parts and sx.get(D.id, (0, False))[1]), D.id,
                         'a request to someone who never read the collection')
                self.cnt['named headers: requests'] += 1
            out.append(D)
        return out

    def retry(self, X):
        """A device asks, each time it syncs, for every header that an entry it holds names and that it lacks,
        until it holds it (whom it asks, `ask`; not for items deleted for good, `asked`). An honest giver hands
        over those it holds and may give (who gets what), its statements first, and a stopped one too. Returns
        how many it took."""
        W, n, prog = self.W, 0, True
        while prog and not X.stopped():
            prog = False
            want, memo, okj = self.asked(X), {}, self.ask_ok(X)
            for j in sorted(want, key=lambda j: W.order.get(j, 0)):
                if j in X.hd:
                    continue
                cs = frozenset(want[j])
                self.law('KY4', j in okj, j, 'asked for a deleted collection, one not read, or a purged item')
                if cs not in memo:
                    memo[cs] = self.ask(X, cs)
                for D in memo[cs]:
                    if D.bad or j not in W.E or j not in D.hd or not self.may_give(D, X, j):
                        continue
                    P = self.writer(j, D)
                    for q in sorted(self.need(D, P, True) | ({W.E[j].auth} & D.st), key=lambda q: W.order[q]):
                        if q in D.st and not self.has(X, q) and (not self.routed or self.may_hand(D, X, q)):
                            self.step(X, 's', q, giver=D if self.routed else None)
                    if self.step(X, 'e', j, byid=True, giver=D) == 'take':
                        n, prog = n + 1, True
                        self.cnt['named headers asked for again and taken'] += 1
                        dv = W.E[j].dev                            # with the deviceAdd of its dev, a void
                        if dv in D.kept and dv not in X.st | X.kept and (not self.routed or self.may_hand(D, X, dv)):
                            self.step(X, 's', dv, giver=D if self.routed else None)   # one kept beside it included
                        break
        return n

    def settle(self):
        """The end: everything is delivered, the host enters the password where a key or a keybox is needed (on each
        host device), and what that lets be taken is delivered, until nothing changes."""
        for n in range(12):
            self.flood()
            got = sum(self.retry(X) for X in self.good())
            if not any([self.keycare(Hd) for Hd in list(self.hs)]) and not got:
                return
        self.cnt['settle stopped after 12 passes'] += 1

    def own(self, X, i):
        """The signing device takes its own statement. L20, first half: a removal with the default cut-offs leaves
        counting, on the device that signs it, every entry that counted there. Then the device remembers what it held."""
        s = self.W.S[i]
        if s.kind not in M.CUTTERS or not s.dflt or X.bad:
            self.step(X, 's', i)
            return
        self.law('S5', self.ends_ok(X, s), i)
        before = {j for j, x in X.view().est.items() if x == COUNT}
        self.step(X, 's', i)
        v = X.view()
        self.law('L20', all(v.est.get(j) == COUNT for j in before), i, 'a counting entry stopped on the signer')
        X.l20.append((i, frozenset(X.hd)))

    def ends_ok(self, X, R):
        """S5: computed here from the fields, by the statements X holds. For every chain R covers, the cut-off
        names every end: an entry that is signed and allowed by rules 1 and 2 on X, and whole there, that no
        such entry of the same chain names as prev. It names nothing that is not such an entry."""
        W, S, E, H, v = self.W, self.W.S, self.W.E, self.W.host, X.view()
        chain = lambda k: (E[k].dev, E[k].auth)

        def ok12(k):
            e = E[k]
            da, au = S.get(e.dev), S.get(e.auth)
            if e.dev not in v.cnt or e.auth not in v.cnt or da.kind != 'deviceAdd':
                return False
            if X.var.get(k, e.sig) != ('D', e.dev):
                return False
            return (au.kind == 'create' and da.by == H) or (au.kind == 'grant' and au.level == 'edit' and au.person == da.by) \
                or (au.kind in self.OWN and da.by == au.id)      # a private part

        good = set()
        for k in X.hd:
            path, j, res = [], k, True
            while True:
                if not ok12(j):
                    res = False
                    break
                path.append(j)
                p = E[j].prev
                if p is None:
                    break
                if p not in X.hd or chain(p) != chain(j):
                    res = False
                    break
                j = p
            if res:
                good.add(k)

        def covered(e):
            if self.part(e.id) is not None:      # no cut-off covers a chain of a private part
                return False
            return (R.kind == 'revoke' and e.auth == R.grant) or (R.kind == 'deviceCut' and e.dev == R.device) or (
                R.kind == 'personRemove' and S[e.dev].by == R.person)
        want = defaultdict(set)
        for k in good:
            if covered(E[k]):
                want[chain(k)].add(k)
        for ch, ks in want.items():
            ends = {k for k in ks if not any(E[j].prev == k for j in ks)}
            if not ends <= R.cuts.get(ch, frozenset()):
                return False
        return all(named <= want.get(ch, set()) for ch, named in R.cuts.items())

    def need(self, D, P, every=False):
        """Removals D holds that exclude someone, issued by the host or person P. With every=True include all their
        statements, as sent first in a session. The stmt_walk break also follows every prev link, including
        statements unavailable to D."""
        S, H = self.W.S, self.W.host
        key = (id(D), P, every, (len(D.st), len(D.voided)))
        if self._need.get(key[:3], (None,))[0] != key[3]:
            out, stack = set(), [j for j in D.st if S[j].by in (H, P) and (every or S[j].kind in M.SHUTS or 'stmt_walk' in M.BREAK)]
            while stack:
                j = stack.pop()
                if j not in out and j in S:
                    out.add(j)
                    if 'stmt_walk' in M.BREAK:
                        stack.extend(S[j].prev)
            self._need[key[:3]] = (key[3], out)
        return self._need[key[:3]][1]

    def writer(self, i, D=None):
        """The person whose device wrote entry i, as giver D can tell it: from a deviceAdd D holds, counting or
        kept beside the header (a giver uses only what it holds). None if D holds neither, or (D None,
        omniscient, for the checks) for a `dev` nobody signed."""
        dv = self.W.E[i].dev
        if D is not None and dv not in D.st and dv not in D.kept:
            return None
        d = self.W.S.get(dv)
        return d.by if d is not None else None

    def has(self, X, j):
        """X holds statement j, or j is void on X (void ones aside: a device does not keep them)."""
        S = self.W.S
        return j in X.st or j in X.voided or (S[j].by != self.W.host and M.void_by_lists(self.W, S[j], X.st))

    def f2(self, X, D, i):
        """X takes entry i from D only once it holds every statement that D holds of the host and of the person
        whose device wrote i, and what those were built on. Break no_f2: X takes it whatever it holds."""
        if 'no_f2' in M.BREAK or 'taking_off' in M.MODE:
            return True
        miss = self.need(D, self.writer(i, D)) - X.st - X.voided
        return all(self.has(X, j) for j in miss)

    def give(self, X, i, D=None):
        """A session from D (by default the holder that X lacks fewest statements of): D's statements first, then the
        entry."""
        S = self.W.S
        hold = [d for d in self.devs if d is not X and i in d.hd] if D is None else [D]
        if not hold:
            return 'none'
        D = min(hold, key=lambda d: sum(not self.has(X, j) for j in self.need(d, self.writer(i, d), True)))
        P = self.writer(i, D)
        for j in sorted(self.need(D, P, True), key=lambda j: (S[j].by != self.W.host, self.W.order[j])):
            if j in D.st and not self.has(X, j):       # a giver hands over only what it holds
                self.step(X, 's', j)
        return self.step(X, 'e', i, giver=D)

    def edit(self, X, **kw):
        """W ("What a change names"; the change replaces what its writer was shown): right after an honest device
        writes a field, its change wins that field there (a purged item aside)."""
        v0 = X.view() if not X.bad and X.id is not None and kw.get('replaces') is None else None
        e = super().edit(X, **kw)
        if e is not None and v0 is not None and not X.bad:                # W, the change names the winner and the
            k0 = (col_of(self.W, e), e.item)                              # values also there, as its writer was shown them
            shown = set()
            for f in e.set | e.dele:
                w, also = v0.win.get(k0 + (f,), (None, frozenset()))
                shown |= ({w} if w is not None else set()) | set(also)
            self.law('W', shown <= set(e.replaces), e.id, 'a shown value not named')
        if e is not None and not X.bad and 'keys_off' not in M.MODE:      # KY1
            self.law('KY1', self.ky1(X, e), e.id)
        if e is not None and not X.bad and self.part(e.id) is not None:   # L48: a device that has
            dv = self.state_of(X.st)[2].get(X.id)                         # stopped writes nothing more in its private part
            self.law('L48', dv is not None and dv[1], e.id, 'a stopped device wrote to its private part')
        if e is not None and not X.bad and kw.get('replaces') is None:   # not a change whose names a history
            v, k = X.view(), (col_of(self.W, e), e.item)                 # gave by hand (one part of a save in several)
            if k not in v.purged:
                self.law('W', all(v.win.get(k + (f,), (None,))[0] == e.id for f in e.set | e.dele), e.id)
        return e

    def gseen(self, i):
        """Omniscient "has seen": over every entry ever signed, same item, whether or not it counts."""
        E = self.W.E
        if len(E) != self._gn:
            self._gs, self._gn = {}, len(E)
        if i not in self._gs:
            k0, r, stack = (col_of(self.W, E[i]), E[i].item), set(), list(E[i].replaces)
            while stack:
                j = stack.pop()
                if j not in r and j in E and (col_of(self.W, E[j]), E[j].item) == k0:
                    r.add(j)
                    stack.extend(E[j].replaces)
            self._gs[i] = r
        return self._gs[i]

    def fits(self, s):
        """Rules 1 to 3 (L19: a statement that does not fit them is not taken)."""
        S, H = self.W.S, self.W.host
        if self.W.type == 'private' and s.kind in self.PRIVATE:     # check.py's own copy of rule A2
            return False
        if s.kind == 'genesis':
            return s.id == H and s.sig == ('P', H)
        if s.kind in ('deviceAdd', 'deviceRemove'):
            p = S.get(s.by)
            return p is not None and p.kind in ('personAdd', 'genesis') and s.sig == ('P', s.by) and (
                s.kind != 'deviceAdd' or s.cosig == ('D', s.id))
        return s.kind in M.HOSTK and s.by == H and s.sig == ('P', H) and not (s.kind == 'personRemove' and s.person == H)

    def step(self, X, kind, i, byid=False, full=False, giver=None, mail=None):
        """mail: a mailbox item (mail.py) whose rule let the entry in; M1 checks it against the giver's statements then."""
        W, S = self.W, self.W.S
        self.nstep += 1
        v0 = X.view()
        X._pl0 = frozenset(X.pl)                         # the payloads held just before this step
        l8 = False
        if kind == 's' and S[i].kind != 'genesis' and S[i].sig[1] != W.host:      # law 8
            P = S[i].sig[1]
            l8 = any(S[j].kind == 'personRemove' and S[j].person == P and (i not in S[j].last or S[i].kind != 'deviceAdd')
                     for j in X.st)
        d0 = M.digest(v0) if l8 else None
        if kind == 's' and giver is not None and self.routed and not mail:     # in the last delivery a
            self.law('MG', i in giver.st | giver.kept and self.may_hand(giver, X, i), i,   # statement passes only from a
                     'a statement handed by a giver that may not')                      # holder that may hand it
        if kind == 's':
            s = S[i]                                     # law 24: every offered statement that fits rules 1-3, is
            due = self.fits(s) and (s.by == W.host or s.by in X.st) and not (   # not void there, and whose signer's
                s.by != W.host and any(S[j].kind == 'personRemove' and S[j].person == s.by and (i not in S[j].last
                                                                                    or s.kind != 'deviceAdd')
                                       for j in X.st))                         # personAdd is held, is taken
            r = X.take_stmt(i)
            # For a host statement due is exactly fits(s), covering design law 15.
            self.law('L24', r in ('take', 'have') or not due, i)
            if r == 'take':
                self.law('L19', self.fits(s), i)
                if s.kind in ('grant', 'personAdd', 'deviceAdd') and not X.bad:   # the table of four, A: a statement that
                    for j in X.hd:                                                # can widen whom X serves
                        self.reach(X, j)
        else:                                            # from a giver that holds it, and passes the intake rule
            hold = [d for d in self.devs if d is not X and i in d.hd] if giver is None else [giver]
            if self.routed and not mail:      # the last delivery hands an entry, a header or a payload only from
                hold = [d for d in hold if i in d.hd and self.may_give(d, X, i)]   # a holder that may give it (who gets
                #                                                                    what, by the giver's state)
            own, notown = self.part(i), False
            if own is not None:               # a private part
                if not mail:                  # an honest giver hands it only to an active device of the same person, by its
                    hold = [d for d in hold if d.bad or self.may_give(d, X, i)]     # own state (a mailbox item: when left)
                    for d in hold:            # MG, computed here: what an honest giver hands over
                        if not d.bad:
                            self.law('MG', self.hands_ok(d, X, own), i, 'a private part handed to another device')
                if not X.bad:                 # it takes one only from a giver that is, by its own state then, an active
                    h0 = hold                 # device of its own person
                    hold = [d for d in hold if M.own_giver(v0, X.person, d.id)]
                    notown = bool(h0) and not hold
            ok = hold if mail or (i in X.hd and 'payload_ungated' in M.BREAK) else [   # a payload too, under the
                d for d in hold if self.f2(X, d, i)]                                    # intake rule unless payload_ungated is enabled.
            if not ok:
                r = 'notown' if notown else 'wait' if hold else 'none'
                self.cnt['offer answered: wait for the giver\'s statements'] += bool(hold)
            else:
                live = not mail or 'item_live' in M.BREAK                      # an item's payloads are
                withpl = [d for d in ok if i in (d.pl if live else mail.pl)]   # fixed when left. item_live uses the current store.
                pl0 = i in X.pl
                pay = (full or self.rng.random() < 0.85) and bool(withpl)
                was = i in X.erased and v0.devs.get(X.id, (0, False))[1] and (
                    v0.access.get((X.person, col_of(W, W.E[i])), 0) >= 1 or own == X.person)
                src = self.rng.choice(withpl if pay else ok)          # the giver that hands it over
                comes = () if byid else self.comes(set(mail.hs) if mail else src.hd, X, i)
                r = X.take_entry(i, pay, byid, comes)
                if r == 'take':
                    self.reach(X, i)                                 # the table of four, adversary A
                if own is not None and not X.bad and r in ('take', 'payload', 'refetch'):    # L47 (law 47), computed here
                    dv = self.state_of(X.st)[2].get(src.id)          # from X's statements: the giver is an active device
                    self.law('L47', dv is not None and dv[1] and dv[0] == X.person, i)   # of X's own person
                    self.cnt['private part: headers and payloads taken (L47)'] += 1
                if was and pay:      # S8: an erased payload is taken again if and only if its entry wins a field
                    e = W.E[i]       # or is also there
                    k = (col_of(W, e), e.item)
                    wins = any(v0.win.get(k + (f,), (None,))[0] == i or i in v0.win.get(k + (f,), (None, ()))[1]
                               for f in e.set)
                    self.law('S8', (r == 'refetch') == wins, i)
                self.cnt['erased payloads fetched again'] += r == 'refetch'
                tell = i in mail.tell if mail else not byid or self.writer(i, giver) is not None   # an entry
                if mail:                                         # of an item too; MI: delivery uses what the item held
                    self.law('MI', pl0 or i not in X.pl or i in mail.pl, i)
                if r in ('take', 'payload', 'refetch') and tell:     # law 10 (payloads too; a header by id
                    self.law('L10', all(self.has(X, j) for j in W.E[i].knew), i)   # only from a giver that could tell
                elif r == 'take':                                                   # its writer)
                    self.cnt['header taken by id from a giver that could not tell its writer (law 10 leaves it out)'] += 1
                if r == 'take' and mail and not byid:    # M1: what the giver held when it left the item
                    self.law('M1', all(self.has(X, j) for j in mail.need[i]), i)
        if r in ('refuse', 'void', 'outside', 'stopped', 'nokey', 'notown'):
            self.cnt['offer answered: ' + r] += 1
        if byid and r == 'nokey':
            self.nokeyhd.add((X.id, i))
        if kind == 'e' and r in ('take', 'payload', 'refetch'):   # S7: a device that has stopped takes nothing
            c = col_of(W, W.E[i])                        # None: a by-id header whose auth names nothing
            self.law('S7', (c is None or (byid and W.E[i].auth not in v0.cnt) or v0.access.get((X.person, c), 0) >= 1
                      or self.part(i) == X.person)               # its own private part
                     and v0.devs.get(X.id, (0, False))[1], i)
        if l8:
            self.law('L8', M.digest(X.view()) == d0 or (r == 'keep' and self.only_told_void(X, v0, i)), i)
        if r in ('take', 'payload', 'refetch', 'keep'):     # a refetch is not progress for flood(): a break can loop on it
            if kind == 's' and S[i].kind in M.CUTTERS:
                self.count_cuts(X, S[i])
            self.check(X, kind, i, v0, X.view())
            if 'drop_void' in M.BREAK:
                self.cnt['break drop_void: headers dropped'] += len(X.drop_void())
        if kind == 'e' and r == 'take' and not byid and not mail:     # a mailbox item carries its headers
            self.bring(X, i, src)
        return r

    def may_give(self, D, X, j):
        """Who gets what of a collection (for the headers that come with an entry): by D's state, X is active and
        its person may read the header's collection."""
        v = D.view()
        P = self.part(j)
        if P is not None:                  # a private part only to an active device of the same person
            return M.own_hand(v, P, X.id)
        return v.devs.get(X.id, (0, False))[1] and v.access.get((X.person, col_of(self.W, self.W.E[j])), 0) >= 1

    def comes(self, held, X, i):
        """The headers that come with entry i from a giver that holds `held`: those it names in replaces that X
        lacks, and the ones those name (X takes i only once it holds the key of each)."""
        E, out, todo = self.W.E, [], [i]
        if self.part(i) is not None:            # no header comes with an entry of a private part
            return out
        while todo:
            for j in E[todo.pop()].replaces:
                if j in held and j not in X.hd and j not in out and j != i and self.part(j) is None:
                    out.append(j)
                    todo.append(j)
        return out

    def count_cuts(self, X, R):
        S = self.W.S
        others = [S[j] for j in X.st if S[j].kind in M.CUTTERS and j != R.id]
        for ch, named in R.cuts.items():
            if named - X.hd and any(ch in Q.cuts for Q in others):
                self.cnt['several cut-offs on one chain, the new one naming entries the receiver lacks'] += 1

    def check(self, X, kind, i, v0, v1):
        W, S, E, H = self.W, self.W.S, self.W.E, self.W.host
        o = S[i] if kind == 's' else E[i]
        d = M.digest(v1)
        fp = (frozenset(X.st), frozenset(X.hd), frozenset(X.kept))
        if fp in self.fp:
            self.law('L1', self.fp[fp] == d, i)
        self.fp[fp] = d
        if 'keys_off' not in M.MODE and max(Counter(k for j in X.st if S[j].by == H for _, k, _ in S[j].kn).values(),
                                            default=0) > 1:     # L1, a key declared twice; "open" is the same
            st = sorted(X.st)                                    # whatever order the statements are read in
            op = [M.keys(W, M.state(W, X.st), o, X.person).kclosed for o in (st, st[::-1])]
            self.law('L1', op[0] == op[1] == v1.kclosed, i, 'open depends on the order')
            self.cnt['steps holding a key declared in two statements'] += 1
        # L3: an entry a removal made void stays void; a header that fails rule 1 or 2 stays so, and void
        self.law('L3', not any(v0.est[j] == VOID and j not in v0.bad and v1.est.get(j, VOID) != VOID for j in v0.est)
                 and all(j in v1.bad and v1.est[j] == VOID for j in v0.bad) and not (X.st & X.voided)
                 and not (v1.cnt & X.voided), i)
        up = [j for j, x in v1.est.items() if x == COUNT and v0.est.get(j) != COUNT]
        if kind == 's' and o.kind in M.REMOVALS:
            X.nrem += 1
            self.law('L4', not up and not (v1.cnt - v0.cnt - {i}) and all(a <= v0.access.get(k, 0) for k, a in v1.access.items())
                     and all(not a or v0.devs.get(k, (0, False))[1] for k, (_, a) in v1.devs.items()), i)
        if not (kind == 's' and o.by == H and o.sig == ('P', H)):
            self.law('L5', v0.access == v1.access, i)
        if kind == 'e':                                  # law 7: an entry (device key) voids nothing
            stop = [j for j, x in v0.est.items() if x == COUNT and v1.est.get(j) != COUNT]
            self.law('L7', v0.cnt == v1.cnt and not stop, i)
        if kind == 's' and o.kind == 'collectionDelete':  # K, a deleted collection's entries keep their answer
            self.law('K', v0.est == v1.est and v0.win == v1.win, i)
        # law 6 (per removal): armed for a removal R once X has all of every chain R covers or lists: for every
        # cut-off X holds on such a chain, the named entries held whole, and the statements the inside entries need (none
        # of them is left "cannot tell")
        knx = None if 'global_whole' in M.BREAK else (     # predecessors judged by what X holds;
            lambda e: e.dev in v1.cnt and e.auth in X.st)    # rule 1, a deviceAdd that counts (not one kept void)
        cutters = [S[j] for j in X.st if S[j].kind in M.CUTTERS and j in v1.cnt]
        stgap = any(x == NOTYET for x in v1.est.values())     # then only a missing statement leaves it open
        held, clo = defaultdict(set), {}
        for k in X.hd:
            held[(E[k].dev, E[k].auth)].add(k)

        def closed(ch, R):
            """Every cut-off X holds on chain ch: those of the removals that cover it by what X holds, and R's own, also
            where X does not yet hold the deviceAdd that shows R covers ch."""
            if (ch, R.id) not in clo:
                clo[(ch, R.id)] = True
                for Q in set(v1.covers(M.Obj(dev=ch[0], auth=ch[1]))) | {R}:
                    named = Q.cuts.get(ch)
                    if named is not None:
                        s_, c_ = M.inside_set(W, named, ch, X.hd, kn=knx)
                        clo[(ch, R.id)] = clo[(ch, R.id)] and c_ and not any(v1.est.get(k) == NOTYET for k in s_)
            return clo[(ch, R.id)]
        for R in cutters:
            now = {k for k, x in v1.est.items() if x == COUNT and R in v1.covers(E[k])}
            h = X.l6.setdefault(R.id, {})
            if 'clo0' in h and 'clo1' in h:
                self.law('L6', now <= h['clo0'], i, R.kind)
                self.law('L6+', now <= h['clo1'], i, R.kind)
                continue
            mine = set(R.cuts) | {ch for ch, ks in held.items() if R in v1.covers(E[next(iter(ks))])}
            ok = all(closed(ch, R) for ch in mine)
            if 'clo0' in h:
                self.law('L6', now <= h['clo0'], i, R.kind)
            elif ok:
                h['clo0'] = now
            if 'clo1' in h:              # L6+: armed also only once no held entry is left that it cannot tell
                self.law('L6+', now <= h['clo1'], i, R.kind)
            elif ok and not stgap:
                h['clo1'] = now
        for j, x in v1.est.items():
            f = X.flip.get(j, 0)
            if x == COUNT:
                self.cnt['entry counted, then could not be told, then counted again'] += f == 2
                self.flipped |= f == 2
                X.flip[j] = 1
            elif f == 1 and x == NOTYET:
                X.flip[j] = 2
        # law 11: omniscient - the device's person is the host (under its create) or held an edit grant named
        bad11 = []
        for j, x in v1.est.items():
            if x != COUNT:
                continue
            e = E[j]
            da, au = S.get(e.dev), S.get(e.auth)
            ok = da is not None and da.kind == 'deviceAdd' and au is not None and (
                (au.kind == 'create' and da.by == H) or
                (au.kind == 'grant' and au.level == 'edit' and au.person == da.by and not self.ispart(au.col)) or
                (au.kind in self.OWN and da.by == au.id))        # its person's own private part; a grant
            #                                                      that names a person's statement is of no collection
            if not ok:
                bad11.append(j)
        self.law('L11', not bad11, i)
        # state_of counts every held host statement, covering design law 2.
        self.law('L23', self.state_ok(X, v1), i)
        if not v1.keysoff:
            self.ever[X.id] |= v1.held
        if W.type == 'private':          # laws 43 and 44, computed again here from what X holds
            sx = self.state_of(X.st)
            self.law('L43', not any(S[j].kind in self.PRIVATE for j in X.st | X.kept) and set(sx[1]) <= {H}
                     and not sx[4], i)
            if not v1.keysoff:
                decl, _, _, opn, held = self.kinfo(X.st, X.person)
                self.law('L44', opn == set(decl) and all(any(q[0] == j for q in held & opn) and   # exactly
                                                         len([q for q in decl if q[0] == j]) == 1          # one key
                                                         for j in X.st if S[j].kind == 'create'), i)
        if 'keys_off' not in M.MODE and not X.bad:      # KY3 (law 39): no header is held without its key, of its collection
            decl, _, _, _, hk = self.kinfo(X.st, X.person)
            self.law('KY3', all(((col_of(W, E[h]), E[h].gen) in hk or (self.part(h) == X.person and E[h].gen == M.okey(
                X.person))) and E[h].auth in X.st for h in X.hd), i)   # the collection read off an auth it holds;
            #                       16: keys by (c, k); or its own private part's key, which only its person holds
        if not X.bad:                   # L45 (law 45): no header or payload of another person's private part
            self.law('L45', not any(self.part(h) not in (None, X.person) for h in X.hd | X.pl), i)
        self.law('S4', self.s4(X, v1) and getattr(X, 'hd0', frozenset()) <= X.hd, i)   # no header dropped
        X.hd0 = frozenset(X.hd)
        b21, b22, b46 = self.bad2122(X, v1)
        self.law('L21', not b21, i)
        self.law('L22', not b22, i)
        if b46 is not None:
            self.law('L46', not b46, i)
        if not X.bad:                   # L46, a device that follows the rules holds an entry of a private part
            self.law('L46', all(v1.est.get(h) == COUNT for h in X.hd if self.part(h) is not None), i,   # only if it
                     'a private entry held and not counting')                                           # counts there
        # law 12: a counting change has seen all its named entries had seen
        ok12 = True
        for j, x in v1.est.items():
            if x == COUNT:
                sj = v1.seen(j)
                k0 = (col_of(W, E[j]), E[j].item)
                for n in E[j].replaces:          # a modified app's device can hold a header without its key
                    if n in X.hd and not (X.bad and n in v1.unread) and (col_of(W, E[n]), E[n].item) == k0 and \
                            not v1.seen(n) <= sj:
                        ok12 = False
        self.law('L12', ok12, i)
        if v1.unread and not X.bad:      # law 39: no honest device holds a header without its key (counted)
            self.cnt['steps after which an honest device holds a header without its key'] += 1
        # law 13: deviceRemoves naming another person's device change nothing about it
        if kind == 's':
            foreign = {j for j in X.st if S[j].kind == 'deviceRemove' and S.get(S[j].device) is not None
                       and S[S[j].device].kind == 'deviceAdd' and S[S[j].device].by != S[j].by}
            if foreign:
                self.cnt['steps holding a deviceRemove of another person\'s device'] += 1
                u = M.compute(W, X.st - foreign, X.hd, X.early, X.var, X.kept, person=X.person)
                self.law('L13', (u.devs, u.est, u.win, u.access) == (v1.devs, v1.est, v1.win, v1.access), i)
        # A field may show a value replaced by a counting entry when the device
        # lacks the evidence of that replacement. Count those cases using all signed entries.
        back = [key for key, (w, _) in v1.win.items() if w is not None and any(
            z.id != w and w in self.gseen(z.id) for z in v1.cand[key])]
        if back:
            self.cnt['steps after which a field shows a value a counting entry it holds replaced, %s' % (
                'private part' if all(self.ispart(k[0]) for k in back) else 'a collection')] += 1
        # law 16: the entry that wins a field is the latest (time, id) among the counting entries for it that no other
        # counting entry for it has seen; every field a counting entry touches has an answer, and no other field
        byf = defaultdict(list)
        for j, x in v1.est.items():
            if x == COUNT and (col_of(W, E[j]), E[j].item) not in v1.purged:
                for f in E[j].set | E[j].dele:
                    byf[(col_of(W, E[j]), E[j].item, f)].append(j)
        ok16 = set(v1.win) == set(byf)
        for key, js in byf.items():
            ww = v1.win.get(key)
            rest = [j for j in js if not any(j in v1.seen(k) for k in js if k != j)]
            exp = max(rest, key=lambda j: (E[j].time, j)) if rest else None
            ok16 &= ww is not None and ww[0] == exp
        self.law('L16', ok16, i)
        # law 17: an item that a held purge names is absent
        gone = {(S[j].col, it) for j in X.st if S[j].kind == 'purge' and j in v1.cnt and S.get(S[j].col) is not None
                and S[S[j].col].kind == 'create' for it in S[j].items}      # only a create makes a collection
        self.law('L17', not any(k[:2] in gone for k in v1.win), i)
        # law 20, second half: of a chain a removal covers, the device that signed it with the default cut-offs counts
        # nothing it did not hold when it signed
        for rid, held in X.l20:
            R = S[rid]
            self.law('L20', not any(x == COUNT and j not in held and R in v1.covers(E[j]) for j, x in v1.est.items()), i,
                     'counts what the signer did not hold')
        sx = self.state_of(X.st)                         # Recompute the state used to check erasure.
        lostd = {S[j].device for j in X.st if S[j].kind == 'deviceRemove' and getattr(S[j], 'lost', False) and
                 j in sx[0] and S.get(S[j].device) is not None and S[S[j].device].by == S[j].by}
        cut = lambda z: self.part(z.id) is None and any(S[j].kind == 'revoke' and S[j].grant == z.auth or S[j].kind == 'deviceCut' and
                            S[j].device == z.dev or S[j].kind == 'personRemove' and S[j].person == S[z.dev].by
                            for j in X.st if j in sx[0])
        lostx = lambda z: z.dev in lostd and self.part(z.id) is None and not cut(z)
        pl0 = set(X.pl)
        for g in X.erase():                              # law 9; with the entries that replaced it
            k = (col_of(W, E[g]), E[g].item)
            if k[0] not in sx[3] and not self.ispart(k[0]):   # Only collections can be deleted.
                self.law('L9', X.person == H and sx[2].get(X.id, (0, False))[1], g, 'deleted collection erased outside an active host device')
                self.cnt['payloads of a deleted collection erased on a host device'] += 1
                continue
            self.law('L9', all(any(g in v1.seen(z.id) and (f in z.dele or z.id in pl0) and not lostx(z)
                                   for z in v1.cand.get(k + (f,), ())) for f in E[g].set), g,
                'replaced only by a device reported lost that no cut-off covers')
            self.law('L9', not any(lostx(E[j]) and E[j].item == E[g].item and g in E[j].replaces
                                   and col_of(W, E[j]) == k[0] for j in X.hd), g,
                     'what a device reported lost replaced, erased while no cut-off covers that device')
            X.er_at[g] = (X.nrem, frozenset(z.id for f in E[g].set for z in v1.cand.get(k + (f,), ())
                                            if g in v1.seen(z.id)))
            self.cnt['payloads erased'] += 1
        for key, (w, _) in v1.win.items():
            if w in X.erased and key[2] in E[w].set and (key[0] in v1.colls or self.ispart(key[0])):   # in a
                #                                              collection that exists; or a private part
                n0, reps = X.er_at[w]                       # excused only by a later removal that made one
                if n0 == X.nrem or all(v1.est.get(z) == COUNT for z in reps):   # of its replacements stop counting
                    self.law('L9', False, i)
                else:
                    self.cnt['erased value wins again after a later removal'] += 1
        self.steps['L9'] += 1
        # KP: a device that has stopped, or a collection it no longer reads (a kept copy),
        # loses no payload it held just before: neither case permits erasure, except for deleted collections on an active host device.
        pl0 = getattr(X, '_pl0', frozenset())
        if not sx[2].get(X.id, (0, False))[1]:
            self.law('KP', pl0 <= X.pl, i, 'a stopped device lost a payload')
        else:
            gone = {j for j in pl0 - X.pl if (lambda c: not self.ispart(c) and sx[5].get((X.person, c), 0) < 1 and not (
                X.person == H and c not in sx[3]))(col_of(W, E[j]))}
            self.law('KP', not gone, i, 'a kept copy lost a payload')
        # L48 (law 48): what counts in a private part, and which entry wins each field there, changes only when
        # the device takes or writes an entry of that part; nothing there stops counting (honest devices)
        if not X.bad:
            pc = lambda v: ({j for j, x in v.est.items() if x == COUNT and self.part(j) is not None},
                            {k: w for k, w in v.win.items() if self.ispart(k[0])})
            (c0, w0), (c1, w1) = pc(v0), pc(v1)
            if kind == 'e' and self.part(i) is not None:
                self.law('L48', c0 <= c1, i, 'an entry of a private part stopped counting')
            elif c0 or c1:
                self.law('L48', c0 == c1 and w0 == w1, i, 'a private part changed without an entry of it')

    PRIVATE = ('personAdd', 'personRemove', 'rename', 'grant', 'revoke', 'rekey')   # what a private
    #                                                                                 account refuses (laws 43, 19)
    def s4(self, X, v):
        """S4, from the fields: a held header whose deviceAdd the device does not hold, in `st` or kept beside it,
        cannot be told (void only where a held revoke or deviceCut covers its chain, which it reads off the
        header), and is never one that fails rule 1 or 2; one whose deviceAdd is kept is void; a kept deviceAdd
        is void there (a held personRemove of its person leaves it out of last)."""
        S, E = self.W.S, self.W.E
        rd = {(S[k].grant if S[k].kind == 'revoke' else S[k].device) for k in X.st if S[k].kind in ('revoke', 'deviceCut')}
        for j in X.hd - v.unread:                # a modified app's own header under a key it does not hold
            e, x = E[j], v.est[j]
            if e.dev in X.kept:
                if self.part(j) is not None and S[e.dev].by == self.part(j):
                    continue                         # in a private part a deviceAdd kept beside still signs
                if x != VOID:
                    return False
            elif e.dev not in X.st and (j in v.bad or not (x == NOTYET or (x == VOID and self.part(j) is None and (
                    e.auth in rd or e.dev in rd)))):         # no cut-off covers a private part
                return False
        return all(any(S[k].kind == 'personRemove' and S[k].person == S[d].by and d not in S[k].last for k in X.st)
                   for d in X.kept)

    def only_told_void(self, X, v0, d):
        """Law 8: keeping a removed person's void deviceAdd beside a header changes nothing but that headers of
        that device it could not tell are now void."""
        v1, E = X.view(), self.W.E
        if (v0.cnt, v0.people, v0.devs, v0.access, v0.purged, v0.colls) != (v1.cnt, v1.people, v1.devs, v1.access,
                                                                              v1.purged, v1.colls):
            return False
        for j, x in v1.est.items():
            if x != v0.est.get(j) and not (E[j].dev == d and v0.est.get(j) == NOTYET and x == VOID):
                return False
        return all(v0.win.get(k, w) == w for k, w in v1.win.items()
                   if k in v0.win) and set(v1.win) <= set(v0.win)

    def state_of(self, st):
        """Account state, computed here from the statements st: what counts, people, devices, collections, live
        grants, access, purges."""
        S, H = self.W.S, self.W.host
        rem = [S[j] for j in st if S[j].kind == 'personRemove']
        cnt = {j for j in st if S[j].by == H or not any(R.person == S[j].by and (j not in R.last or S[j].kind !=
                                                                              'deviceAdd') for R in rem)}
        #      `last` keeps deviceAdd statements and nothing else
        mk = lambda c: c not in S or S[c].kind == 'create'     # only a create makes a collection
        ss = [S[j] for j in cnt]
        of = lambda k: [s for s in ss if s.kind == k]
        gone = {s.person for s in of('personRemove')}
        people = ({H: True} if H in st else {}) | {s.id: s.id not in gone for s in of('personAdd')}
        cut = {s.device for s in of('deviceCut')} | {s.device for s in of('deviceRemove')
                                                      if s.device in cnt and S[s.device].by == s.by}
        devs = {s.id: (s.by, s.id not in cut and people.get(s.by, False)) for s in of('deviceAdd')}
        cols = {s.id for s in of('create')} - {s.col for s in of('collectionDelete') if mk(s.col)}
        live = {s.id for s in of('grant')} - {s.grant for s in of('revoke')}
        acc = {(H, c): 3 for c in cols} if H in st else {}
        for s in of('grant'):
            if s.id in live and s.col in cols and people.get(s.person) and s.person != H:
                acc[(s.person, s.col)] = max(acc.get((s.person, s.col), 0), 2 if s.level == 'edit' else 1)
        purged = {(s.col, it) for s in of('purge') if mk(s.col) for it in s.items}
        return cnt, people, devs, cols, live, acc, purged

    def state_ok(self, X, v):
        """L23: account state, computed here from the statements X holds: what counts, who is active, which device
        is active, which collection exists, which grant is live, access, what is purged."""
        S = self.W.S
        mlive = {j for j in v.cnt if S[j].kind == 'grant'} - v.revoked
        if (v.cnt, v.people, v.devs, v.colls, mlive, v.access, v.purged) != self.state_of(X.st):
            return False
        if v.keysoff or 'open_by_access' in M.BREAK:      # the key rows of the state too
            return True
        decl, _, _, opn, held = self.kinfo(X.st, X.person)
        return (v.keyc, set(v.keyc) - v.kclosed, v.held) == (decl, opn, held)

    def bad2122(self, X, v):
        """L21 and L22, computed here from the fields, not with model.py's functions. L21: every counting entry is
        signed, allowed, whole (its predecessors held, of its chain, signed), inside every held cut-off
        that covers its chain, and leads back within its chain to no void entry. L22: an entry that is signed
        and allowed (its deviceAdd, its auth and its collection's create count there) and whole counts if it is
        inside every held cut-off that covers its chain; it is void if some such cut-off has all it names held
        whole and leaves it outside; otherwise it cannot be told."""
        W, S, E, H, b21, b22, b46 = self.W, self.W.S, self.W.E, self.W.host, [], [], None
        hd = X.hd - v.unread             # a modified app's own header under a key it lacks is not read
        held = [S[j] for j in X.st if S[j].kind in M.CUTTERS and j in v.cnt]
        sigok = lambda k: X.var.get(k, E[k].sig) == ('D', E[k].dev)

        chain = lambda k: (E[k].dev, E[k].auth)
        wh, cut = {}, {}

        def devok(k):                  # rule 1; of a private part, a deviceAdd its person signed, kept beside
            P = self.part(k)           # the header, signs too (a personRemove's `last` changes nothing there)
            return E[k].dev in v.cnt or (P is not None and E[k].dev in X.kept and S[E[k].dev].by == P)

        def whole(j):
            path, k = [], j
            while True:
                if k in wh:
                    res = wh[k]
                    break
                path.append(k)
                p = E[k].prev
                if p is None:
                    res = True
                    break
                if p not in hd or chain(p) != chain(k) or not sigok(p) or not (       # its deviceAdd
                        devok(p) and E[p].auth in X.st):   # and auth held (the deviceAdd counting)
                    res = False
                    break
                k = p
            for q in path:
                wh[q] = res
            return res

        def judged(k):                 # rules 1 and 2 of a header as X holds it, computed here
            da, au = S.get(E[k].dev), S.get(E[k].auth)
            return sigok(k) and da is not None and da.kind == 'deviceAdd' and devok(k) and au is not None and \
                E[k].auth in X.st and ((au.kind == 'create' and da.by == H) or (
                    au.kind == 'grant' and au.level == 'edit' and au.person == da.by) or (
                    au.kind in self.OWN and da.by == au.id))

        def ruling(R, ch):
            if (R.id, ch) not in cut:
                named, ins = R.cuts.get(ch, frozenset()), set()
                for n in named:
                    k = n
                    while k in hd and chain(k) == ch and k not in ins and judged(k):   # a header that fails
                        ins.add(k)                                                       # rule 1 or 2 shows nothing inside
                        k = E[k].prev
                cut[(R.id, ch)] = ins, all(n in hd and (chain(n) != ch and 'foreign_named_whole' not in M.BREAK
                                                        or (judged(n) and whole(n))) for n in named)   # another chain's
                #                                                                        named entry, held, is ignored
            return cut[(R.id, ch)]
        for j, x in v.est.items():
            e = E[j]
            ch, da, au = chain(j), S.get(e.dev), S.get(e.auth)
            P = da.by if da is not None else None
            own = au is not None and au.kind in self.OWN          # a private part
            sa = sigok(j) and da is not None and da.kind == 'deviceAdd' and devok(j) and au is not None and (
                (au.kind == 'create' and da.by == H) or (au.kind == 'grant' and au.level == 'edit' and au.person == da.by)
                or (own and da.by == au.id))
            if x != COUNT and not sa:
                continue
            vs = []
            for R in ([] if own else held):    # no cut-off covers a chain of a private part
                if (R.kind == 'revoke' and R.grant == e.auth) or (R.kind == 'deviceCut' and R.device == e.dev) or (
                        R.kind == 'personRemove' and R.person == P):
                    ins, comp = ruling(R, ch)
                    vs.append('in' if j in ins else 'out' if comp else 'unk')
            w = whole(j)
            if x == COUNT:
                ok = sa and w and all(a == 'in' for a in vs)
                k = j
                while ok and E[k].prev is not None:      # no counting entry leads back, within its chain, to a void one
                    k = E[k].prev
                    ok = v.est.get(k) == COUNT
                if not ok:
                    b21.append(j)
            if sa and w and e.auth in v.cnt and col_of(W, e) in v.cnt:
                exp = COUNT if all(a == 'in' for a in vs) else VOID if 'out' in vs else NOTYET

                if x != exp:
                    b22.append(j)
            if own:                            # L46 (law 46): signed, allowed and whole counts, whatever
                b46 = b46 or []                # removals X holds (also where `last` leaves its deviceAdd out)
                if sa and w and e.auth in X.st and x != COUNT:
                    b46.append(j)
        return b21, b22, b46

    # ---- delivery
    def deliver(self, X, k):
        for kind, i in self.rng.sample(self.pool, min(k, len(self.pool))):
            self.step(X, kind, i)

    def mix(self, n):
        for _ in range(n):
            for X in self.rng.sample(self.devs, 3):
                for _ in range(self.rng.randint(1, 3) * (not X.bad)):
                    self.edit(X)
                if self.rng.random() < .4:     # now and then a change to its person's private part
                    self.own_write(X)
            for X in self.rng.sample(self.devs, 3):
                if not X.bad:
                    self.deliver(X, self.rng.randint(5, 40))


    def flood(self):
        any_prog, prog, n = False, True, 0
        while prog:
            prog, n = False, n + 1
            if n > 30:                    # a break can loop (drop_void drops what it takes again)
                self.cnt['flood stopped after 30 passes'] += 1
                break
            for X in self.good():
                for kind, i in self.rng.sample(self.pool, len(self.pool)):
                    gv = None
                    if kind == 's' and self.routed and i not in X.st:
                        gv = next((G for G in self.devs if G is not X and (i in G.st or i in G.kept)
                                   and self.may_hand(G, X, i)), None)
                        if gv is None:
                            self.cnt['last delivery: a statement no holder may hand to the device'] += 1
                            continue
                    prog |= self.step(X, kind, i, full=True, giver=gv) in ('take', 'payload', 'keep')
            any_prog |= prog
        return any_prog

    def may_hand(self, G, X, j):
        """Who gets what for a statement, by G's state: a device active there; one that is not gets only removals
        naming it or its person."""
        s = self.W.S[j]
        return G.view().devs.get(X.id, (0, False))[1] or (s.kind in M.REMOVALS and (
            getattr(s, 'device', None) == X.id or getattr(s, 'person', None) == X.person))

    def bring(self, X, i, D=None):
        """With an entry, the sender hands over the headers that entry names in replaces and that X lacks, and the
        ones those name, void ones included. The same sender must deliver the entry and its headers, sending the statement each header needs first."""
        W = self.W
        holders = [d for d in self.devs if d is not X and i in d.hd]
        if not holders or 'no_bring' in M.BREAK or self.part(i) is not None:   # no header comes with an entry
            return                                                             # of a private part
        D, todo, done = D if D is not None and i in D.hd else self.rng.choice(holders), [i], {i}
        while todo:
            for j in W.E[todo.pop()].replaces:
                if j in D.hd and j not in X.hd and j not in done and self.part(j) is None and (   # nothing of a
                        #                                    private part by id; each header once (drop_void drops it
                        (col_of(W, W.E[j]) == col_of(W, W.E[i]) and not self.routed) or self.may_give(D, X, j)):   # one
                    done.add(j)                    # of another collection only where who gets what lets D give it to
                    if 'drop_header' in M.BREAK and len(done) == 2:   # X (sessions do not model who gets what for the
                        continue                                       # entry's own collection: README)
                    a, dv = W.E[j].auth, W.E[j].dev               # send the statements first
                    P = self.writer(j, D)                           # as the giver can tell it
                    for s in sorted(self.need(D, P, True) | ({a} if a in D.st else set()),
                                    key=lambda s: (W.S[s].by != W.host, W.order[s])):
                        if s in D.st and not self.has(X, s) and (not self.routed or self.may_hand(D, X, s)):
                            self.step(X, 's', s, giver=D)     # routed, only what D may hand X
                    if self.step(X, 'e', j, byid=True, giver=D) == 'take':
                        self.cnt['headers handed over with an entry'] += 1
                        todo.append(j)
                        if dv in D.kept and dv not in X.st | X.kept and (not self.routed or self.may_hand(D, X, dv)):
                            if self.step(X, 's', dv, giver=D if self.routed else None) == 'keep':   # beside it
                                self.cnt['void deviceAdd kept beside a header that came by id'] += 1

    def refdev(self):
        """Use the first honest host device active by its own state. Fall back to hs[0] if none qualifies."""
        return next((d for d in self.hs if not d.bad and d.view().devs.get(d.id, (0, False))[1]), self.hs[0])

    def readers(self, c):
        ref = self.refdev().view()
        return [X for X in self.good() if ref.devs.get(X.id, (0, False))[1] and ref.access.get((X.person, c), 0) >= 1]

    def converge(self):
        """At the end, once every device took all it can: C1 the readers of a collection that are active hold the
        same counting statements and entries; C2 none is left "cannot tell" unless a modified app caused it; C3
        (scope) readers that hold the same statements pick the same winner, and the same values also there, for
        every field, unless they hold different headers of that item and the one that lacks one can be handed it
        by no device (counted by why); C5 a winning value that a reader lacks is held by no device (an erased
        one is fetched again)."""
        W, E, S = self.W, self.W.E, self.W.S
        for X in self.good():                            # the retry of once more
            self.retry(X)
        ref = self.refdev().view()
        notes = defaultdict(set)
        for X in self.good():
            v = X.view()
            if ref.devs.get(X.id, (0, False))[1] and (v.cnt != ref.cnt or v.access != ref.access):
                notes['C1'].add('statements apart')
        for c in sorted(ref.colls):
            rs = self.readers(c)
            views = [X.view() for X in rs]
            cn = [frozenset(j for j, x in v.est.items() if x == COUNT and col_of(W, E[j]) == c) for v in views]
            if len(set(cn)) > 1:
                notes['C1'].add('counting entries apart')
            for X, v in zip(rs, views):
                for j, x in v.est.items():
                    if x == NOTYET and col_of(W, E[j]) == c:
                        why = self.why_notyet(v, j)
                        self.cnt['C2: entry cannot be told at the end, ' + why] += 1
                        if why.startswith('UNEXPLAINED'):
                            notes['C2'].add('stuck cannot tell')
                for k, (w, also) in v.win.items():
                    if k[0] == c and w is not None and k[2] in E[w].set and w not in X.pl and \
                            any(w in d.pl for d in self.devs):
                        notes['C5'].add('a winning value some device holds was not fetched')
            for A, va in zip(rs[:1], views[:1]):          # C3: every reader against the first
                for B, vb in zip(rs[1:], views[1:]):
                    if va.cnt != vb.cnt:
                        continue                          # C1 speaks of that
                    for k in sorted({k for k in va.win if k[0] == c} | {k for k in vb.win if k[0] == c}):
                        if va.win.get(k) == vb.win.get(k):
                            continue
                        why = self.why_apart(A, B, k)
                        self.cnt['C3: a field apart on two readers at the end, ' + why] += 1
                        if why.startswith('UNEXPLAINED'):
                            notes['C3'].add(why)
        for k in ('C1', 'C2', 'C3', 'C5'):
            self.law(k, not notes[k], self.hs[0].id, sorted(notes[k]))
        self.own_end(ref)

    def own_end(self, ref):
        """PPE (end): the active devices of one person that follow the rules (active by the reference host device's
        state, and not stopped by their own) hold the same headers of that person's private part, and show the
        same values there. C1 to C5 range over collections only."""
        W = self.W
        for P in sorted({d.person for d in self.devs}):
            ds = [X for X in self.good() if X.person == P and X.id is not None and ref.devs.get(X.id, (0, False))[1]
                  and not X.stopped()]
            if len(ds) < 2:
                continue
            hs = [frozenset(h for h in X.hd if self.part(h) == P) for X in ds]
            keys = sorted(set().union(*({k for k in X.view().win if k[0] == P} for X in ds)))
            shows = [tuple(M.shown(W, X.view(), X.pl, k) for k in keys) for X in ds]
            self.cnt['PPE: private headers compared at the end'] += sum(len(h) for h in hs)
            self.cnt['PPE: private fields compared at the end'] += len(keys) * len(ds)
            ok = len(set(hs)) == 1 and len(set(shows)) == 1
            if not ok:
                self.cnt['PPE fails: ' + ('headers apart' if len(set(hs)) > 1 else 'values apart')] += 1
            self.law('PPE', ok, ds[0].id, 'headers apart' if len(set(hs)) > 1 else 'values apart')

    def why_apart(self, A, B, k):
        """C3: why readers A and B, holding the same statements, show field k apart: the headers of its item that
        one holds and the other lacks, and whether some honest device that holds such a header may hand it to
        the one that lacks it, which would take it. If one can, the difference is UNEXPLAINED."""
        W, E = self.W, self.W.E
        item = lambda X: {h for h in X.hd - X.view().unread if (col_of(W, E[h]), E[h].item) == k[:2]}
        ha, hb = item(A), item(B)
        if ha == hb and A.kept == B.kept:
            return 'UNEXPLAINED: the same headers'
        why = set()
        for X, h in [(B, h) for h in ha - hb] + [(A, h) for h in hb - ha]:
            gs = [G for G in self.devs if G is not X and not G.bad and h in G.hd and self.may_give(G, X, h)]
            r = X.byid_takeable(E[h]) if h not in X.hd else 'have'
            if gs and r == 'take':
                return 'UNEXPLAINED: a header an honest device may hand over'
            why.add('a header no honest device may hand it' if not gs else 'a header it would not take (%s)' % r)
        return ', '.join(sorted(why)) or 'kept deviceAdds apart'

    def unsigned_prev(self, j):
        """j's chain back through prev reaches an id nobody signed, an entry of another chain, or one that fails
        rule 1 or 2: only a modified app writes that."""
        E = self.W.E
        while j in E and E[j].prev is not None:
            p = E[j].prev
            if p in E and ((E[p].dev, E[p].auth) != (E[j].dev, E[j].auth) or not M.allowed(self.W, E[p])):
                return True
            j = p
        return j not in E

    def why_notyet(self, v, j):
        """Why an entry cannot be told at the end: a cut-off that names an id nobody signed, or a chain that leads back to
        an id nobody signed (it never becomes whole)."""
        E = self.W.E
        if E[j].dev not in self.W.S:
            return 'a modified app wrote a dev nobody signed'
        named = [n for R in v.covers(E[j]) for n in R.cuts.get((E[j].dev, E[j].auth), ())]
        if any(n not in E for n in named):
            return 'a modified host app named an id nobody signed'
        if any(not M.allowed(self.W, E[n]) for n in named):       # such a header shows nothing inside
            return 'a modified host app named a header that fails rule 1 or 2'
        if self.unsigned_prev(j) or any(self.unsigned_prev(n) for n in named):
            return 'a modified app wrote a prev nobody signed, of another chain, or failing rule 1 or 2'
        k = j                                                    # an honest cause too (accepted risks): a
        while k in E and E[k].prev is not None:                  # predecessor that no device holds any more
            k = E[k].prev
            if not any(k in d.hd for d in self.devs):
                return 'a predecessor that no device holds any more'
        return 'UNEXPLAINED'

    # ---- scenarios
    def mv(self, m, p=1.0):
        if m in self.moves and self.rng.random() < p:
            self.cnt['move ' + m] += 1
            return True
        return False

    def mode(self):
        if self.mv('bad_last', .4):
            return self.rng.choice(('low', 'empty', 'omit', 'ghost', 'tip', 'tip', 'stmts'))   # 'stmts'
        return 'default'

    def after(self, X):
        """X's device key keeps signing: on from its newest entry, and on a branch from before it."""
        for a in list(X.tip):
            p = self.W.E[X.tip[a]].prev
            self.rogue(X, a, time=MAXT if self.mv('max_time', .5) else None)
            self.rogue(X, a, prev=p)
            self.rogue(X, a)

    def a_revoke(self):
        r, W = self.rng, self.W
        Hd, Ho = r.sample(self.hs, 2)
        (P, c), g = r.choice(sorted(self.gr.items()))
        if W.S[g].level != 'edit' or g in Hd.view().revoked:
            return
        self.sign(Hd, 'grant', col=c, person=P, level='view')            # the new grant first, then the revoke
        m = self.mode()
        self.sign(Hd, 'revoke', grant=g, cuts=self.cuts(Hd, lambda e: e.auth == g, m), dflt=m == 'default',
                  defer=r.random() < .15)        # now and then one that does not fit leaves keyboxes to a rekey
        if self.mv('grant_race'):
            g2 = self.gr[(P, c)] = self.sign(Ho, 'grant', col=c, person=P, level='edit').id
            self.race.add(g2)
            self.mix(1)
            for X in self.of(P)[:1]:
                if g2 in self.auths(X) and not X.bad:      # an honest device writes only while active
                    self.edit(X, auth=g2)
            self.rogue(self.of(P)[-1], g)
            self.rogue(self.of(P)[-1], g2)

    def a_foreign_header(self):
        """A guest's modified app names, in replaces, a header of another collection it reads; a host device writes
        over that entry and goes on; B reads only the first collection. Early, before any removal covers the
        guest's chain."""
        W, X = self.W, self.of(self.guests[0])[0]
        au = [a for a in self.auths(X) if W.S[a].kind == 'grant']
        if len(au) < 2 or X.bad or not self.mv('foreign_header'):
            return
        c, Hd = W.S[au[0]].col, self.hs[0]
        B = self.new_person(Hd)
        self.sign(Hd, 'grant', col=c, person=B.person, level='view')
        p = self.rogue(X, au[1])
        t = self.rogue(X, au[0], replaces=[p.id])
        r = self.give(Hd, t.id, X) if t is not None else None
        self.cnt['move foreign_header: the host takes the entry: %s' % r] += 1
        if r == 'take' and c in self.auths(Hd):
            self.edit(Hd, auth=c, item=t.item, fields=sorted(t.set | t.dele)[:1])
            self.edit(Hd, auth=c)

    def a_own(self):
        """Modified apps and the private part. own_removed: a guest pairs D, which writes to its private part and
        hands a change to a sibling; another sibling removes D (reported lost); D, now a modified app, never
        takes that removal, keeps writing there, and offers it to its person's devices. own_other_writer: a
        modified app on a new device Z of another person writes into that private part (naming its key) and
        offers it to the person's devices; D keeps it as it is and offers it on. own_foreign: D offers its
        private headers and payloads to devices of other people, and a host device running a modified app, Hm,
        keeps their bytes and offers them to the host's other devices."""
        W, r = self.W, self.rng
        act = lambda P: [d for d in self.of(P) if not d.bad and d.id is not None and d.view().devs.get(d.id, (0, False))[1]]
        ps = [P for P in self.guests if act(P)]
        if not ps or not any(self.mv(m) for m in ('own_removed', 'own_other_writer', 'own_foreign', 'own_target')):
            return
        P = r.choice(ps)
        ys = act(P)
        if len(ys) < 2:                         # a second device of that person, which hears of D's removal late
            ys.append(self.new_device(ys[0]))
        D = None
        mine = lambda d: sorted((i for i in d.hd if self.part(i) == P), key=W.order.get)
        if self.mv('own_removed', .6):
            Y = ys[0]
            D = self.new_device(Y)
            self.own_write(D, 2)
            for d in ys[1:2]:
                for i in mine(D):
                    if i not in d.hd:
                        self.give(d, i, D)
            self.sign(Y, 'deviceRemove', device=D.id, lost=True)
            D.bad = True                                   # it never takes the removal
            for _ in range(2):
                self.rogue(D, P)
            its = self.items[P]                            # a thief's entry that names ids nobody signed
            if its:
                self.rogue(D, P, item=r.choice(its), replaces=[W.newid() for _ in range(3)])
            for d in ys:
                for i in mine(D):
                    if i not in d.hd:
                        self.cnt['move own_removed: offered by the removed device: %s' % self.give(d, i, D)] += 1
        if self.mv('own_other_writer', .6):
            qs = [d for d in self.good() if d.person != P and d.id is not None and d.view().devs.get(d.id, (0, False))[1]]
            if qs:
                Z = self.new_device(r.choice(qs))
                Z.bad = True
                its = self.items[P]
                f = self.rogue(Z, P, key=M.okey(P), item=r.choice(its) if its else None, fields=['a'])
                if f is not None:
                    for d in ys:
                        self.step(d, 's', Z.id)
                        self.cnt['move own_other_writer: offered by the writer: %s' % self.give(d, f.id, Z)] += 1
                    if D is not None:              # D keeps it as it is, and offers it on
                        D.hd.add(f.id)
                        D.pl.add(f.id)
                        for d in ys:
                            self.cnt['move own_other_writer: offered by D: %s' % self.give(d, f.id, D)] += 1
        if self.mv('own_target', .6):        # a host device running a modified app signs a purge naming the
            Hm = self.new_device(self.hs[0])  # private part's person, a collectionDelete naming the host's genesis, and a
            Hm.bad = True                     # rekey declaring a key of the part; each does nothing
            its = self.items[P]
            if its:
                self.sign(Hm, 'purge', col=P, items=frozenset(its[:2]))
            self.sign(Hm, 'collectionDelete', col=W.host)
            k = W.newid()
            self.sign(Hm, 'rekey', kn=((P, k, frozenset()),), kb=((W.host, frozenset({k})), (P, frozenset({k}))))
        if self.mv('own_foreign', .6):
            G = D if D is not None else next((d for d in self.of(P) if d.bad), None)
            if G is None or not mine(G):
                return
            hs = mine(G)[:3]
            for d in [d for d in self.good() if d.person != P and d.id is not None][:3]:
                for i in hs:
                    self.cnt['move own_foreign: offered to another person: %s' % self.give(d, i, G)] += 1
            Hm = self.new_device(self.hs[0])
            Hm.bad = True
            Hm.hd |= set(hs)
            Hm.pl |= {i for i in hs if i in G.pl}
            for d in self.hs:
                self.step(d, 's', Hm.id)
                for i in hs:
                    self.cnt['move own_foreign: relayed by a host device: %s' % self.give(d, i, Hm)] += 1

    def a_keys(self):
        """The host enters the app password on a host device, which repairs and makes keys."""
        self.keycare(self.rng.choice(self.hs))

    def a_device_cut(self):
        r, W = self.rng, self.W
        Hd, Ho = r.sample(self.hs, 2)
        X = r.choice([d for d in self.devs if d.person != W.host])
        if self.mv('race_add', .5):           # a device paired just now, that the host's device has not heard of
            Y = r.choice([d for d in self.good() if d.person != W.host and d.view().devs.get(d.id, (0, 0))[1]] or [X])
            if not Y.bad:
                X = self.new_device(Y)
                for _ in range(2):
                    self.edit(X)
        self.cnt['deviceCut signed by a host device that lacks the deviceAdd'] += X.id not in Hd.st
        m = self.mode()
        self.sign(Hd, 'deviceCut', device=X.id, cuts=self.cuts(Hd, lambda e: e.dev == X.id, m), dflt=m == 'default')
        if self.mv('multi_remove', .5):
            m = self.mode()
            self.sign(Ho, 'deviceCut', device=X.id, cuts=self.cuts(Ho, lambda e: e.dev == X.id, m), dflt=m == 'default')
        if self.mv('after_cut'):
            self.after(X)

    def a_person_remove(self):
        r, W = self.rng, self.W
        Hd, Ho = r.sample(self.hs, 2)
        P = r.choice(self.guests)
        z = None
        if self.mv('race_add', .5):           # the person pairs a device while the host removes them
            Y = [d for d in self.of(P) if not d.bad]
            if Y:
                Z = self.new_device(Y[0])
                z = self.edit(Z)
        self.cnt['personRemove racing a deviceAdd of that person (not in last)'] += any(
            W.S[i].kind == 'deviceAdd' and W.S[i].by == P and i not in Hd.st for k, i in self.pool if k == 's')
        rm = self.person_remove(Hd, P, self.mode(), defer=r.random() < .15)   # as in a_revoke
        if z is not None and z.dev not in Hd.st and self.mv('void_add'):
            # Ho takes the new device's entry and writes over one of its fields, then takes the
            # removal, which leaves that deviceAdd out of last. Readers later get the entry by id with Ho's change.
            c = col_of(W, z)
            if self.give(Ho, z.id, Z) == 'take' and c in self.auths(Ho):
                self.edit(Ho, auth=c, item=z.item, fields=sorted(z.set | z.dele)[:1])
                self.step(Ho, 's', rm.id)
        if self.mv('multi_remove', .5):
            self.person_remove(Ho, P, self.mode())
        if self.mv('removed_signs'):
            X = self.of(P)[0]
            d = self.device(P)
            d.st, d.bad = set(X.st), True
            self.enrol(d, via=X)                                         # a device added after the removal
            self.raw(X, 'deviceRemove', P, device=self.of(P)[-1].id)
            self.raw(X, 'grant', P, col=self.cs[0], person=P, level='edit')        # not theirs to sign
            self.raw(X, 'personRemove', W.host, person=r.choice(self.guests), last=frozenset())   # forged `by`
            for c in self.cs:
                if W.S[self.gr[(P, c)]].level == 'edit':
                    self.rogue(d, self.gr[(P, c)])
            self.after(X)

    def a_device_remove(self):
        X = self.rng.choice([d for d in self.good() if d.person != self.W.host] or self.hs)
        Y = self.rng.choice(self.of(X.person))
        self.sign(X, 'deviceRemove', device=Y.id, lost=Y is not X)   # lost unless signed on the device itself
        if self.mv('remove_other'):           # a modified app: a guest's key removes someone else's device
            Y = self.rng.choice([d for d in self.devs if d.person != X.person])
            self.raw(X, 'deviceRemove', X.person, device=Y.id)

    def a_purge(self):
        c = self.rng.choice(self.cs)
        if self.items[c]:
            self.sign(self.rng.choice(self.hs), 'purge', col=c, items=frozenset({self.rng.choice(self.items[c])}))

    def a_delete(self):
        if self.rng.random() < 0.25:
            self.sign(self.rng.choice(self.hs), 'collectionDelete', col=self.cs[1])

    def a_viewer(self):
        if self.mv('viewer_writes'):
            P = self.viewer.person
            self.rogue(self.viewer, self.gr[(P, self.cs[1])])
            self.raw(self.viewer, 'grant', P, col=self.cs[1], person=P, level='edit')     # a guest's key signs a grant
            its = self.items[self.cs[1]] or [self.W.newid()]
            self.raw(self.viewer, 'purge', P, col=self.cs[1], items=frozenset({self.rng.choice(its)}))   # and a purge

    def a_replaces(self):
        W, r = self.W, self.rng
        X = r.choice([d for d in self.good() if d.person != W.host] or self.hs[1:])
        au = self.auths(X)
        if au and self.mv('forge_sig'):        # G4: an entry signed with another device's key
            t, Y = X.tip.get(au[0]), r.choice([d for d in self.devs if d is not X])
            e = self.rogue(X, au[0])
            if e is not None:
                e.sig = ('D', Y.id)
                X.tip[au[0]] = t
            if 'id_without_sig' in M.BREAK:     # break: an id leaves the signature out, so X re-signs an honest header
                c = au[0] if W.S[au[0]].kind == 'create' else W.S[au[0]].col      # under the same id and hands it to
                hs = sorted(i for i in X.hd if col_of(W, W.E[i]) == c and W.E[i].dev != X.id)   # a reader that lacks it
                vs = [d for d in self.good() if d.view().access.get((d.person, c), 0) >= 1]
                for h in hs[-1:]:
                    for d in [d for d in vs if h not in d.hd][:1]:
                        d.var[h] = ('D', X.id)
                        if self.step(d, 'e', h, byid=True, giver=X) != 'take':
                            del d.var[h]
        if au and self.mv('foreign_prev'):     # A: an entry whose prev is the end of another device's chain
            c = au[0] if W.S[au[0]].kind == 'create' else W.S[au[0]].col
            ends = sorted(i for i in X.hd if col_of(W, W.E[i]) == c and W.E[i].dev != X.id
                          and not any(W.E[k].prev == i for k in X.hd))
            if ends:
                t, n = X.tip.get(au[0]), r.choice(ends)
                f = self.rogue(X, au[0], prev=n)
                X.tip[au[0]] = t                                         # its own chain goes on as before
                Hd, Y = self.hs[0], next((d for d in self.devs if d.id == W.E[n].dev), None)
                if f is not None and Y is not None and Y.person != W.host and not Y.bad:   # the host later cuts the
                    self.give(Hd, n)                                     # honest writer whose end f names
                    self.give(Hd, f.id, X)
                    self.sign(Hd, 'deviceCut', device=Y.id, cuts=self.cuts(Hd, lambda e: e.dev == Y.id),
                              dflt=True)
        sib = [d for d in self.of(X.person) if d is not X]
        if au and sib and self.mv('forged_prev'):    # A: a header P that claims X's chain, signed by X's sibling Y;
            Y, a, t = sib[0], au[0], X.tip.get(au[0])  # Y's entry T names P in replaces, so P comes by id; X writes E on P
            p = self.rogue(X, a, prev=None)
            p.sig = ('D', Y.id)
            p.knew = frozenset(j for j in Y.st if W.S[j].kind in M.SHUTS and W.S[j].by in (W.host, Y.person))   # Y signed it
            X.tip[a] = t
            Y.hd.add(p.id)
            tt = self.rogue(Y, a, replaces=[p.id], item=p.item, fields=sorted(p.set | p.dele))
            e = self.rogue(X, a, prev=p.id)
            X.tip[a] = t
            Hd, Ho = self.hs
            if tt is not None and e is not None:
                self.give(Hd, tt.id, Y)                  # Hd takes T, and P with it
                self.give(Hd, e.id, X)
                self.sign(Ho, 'deviceCut', device=Y.id, cuts={})     # Ho, which never had T, cuts Y with nothing inside
                self.sign(Hd, 'deviceCut', device=X.id, cuts=self.cuts(Hd, lambda f: f.dev == X.id), dflt=True)
        if au and self.mv('foreign_gen'):       # an entry that names another collection's key, and one that
            v = X.view()                        # names a key nobody declared
            c = au[0] if W.S[au[0]].kind == 'create' else W.S[au[0]].col
            other = sorted(k for c2, k in v.held if c2 != c)
            if other:
                self.rogue(X, au[0], key=other[0])
            self.rogue(X, au[0], key=W.newid())
        if au and self.mv('bad_replaces'):
            v = self.hs[0].view()
            pick = [i for i, x in v.est.items() if x == VOID][:2] + r.sample(sorted(W.E), min(2, len(W.E)))
            self.rogue(X, au[0], replaces=pick)
            self.rogue(X, au[0], replaces=[W.newid()])                  # names an id that nobody signed
            a, b = W.newid(), W.newid()
            e = self.rogue(X, au[0], eid=a, replaces=[b])
            self.rogue(X, au[0], eid=b, replaces=[a], item=e.item)       # a cycle: no real hash allows it
            self.rogue(X, au[0], prev=W.newid())                        # a prev nobody signed: never whole

    def a_regrant(self):
        """The host grants a guest edit again and revokes it, three times, the guest writing each time; then
        removes the guest. The removal lists the chains under the revoked grants again, with their ends."""
        W, Hd = self.W, self.hs[0]
        P, c = self.guests[1], self.cs[0]
        ds = [d for d in self.of(P) if not d.bad]
        if not ds or not self.mv('regrant') or not Hd.view().people.get(P) or c not in Hd.view().colls:
            return
        for _ in range(3):
            g = self.sign(Hd, 'grant', col=c, person=P, level='edit').id
            for d in ds:
                for j in sorted(Hd.st - d.st, key=W.order.get):
                    self.step(d, 's', j)
                for _ in range(2):
                    e = self.edit(d, auth=g) if g in self.auths(d) else None
                    if e is not None:
                        self.give(Hd, e.id, d)
            self.sign(Hd, 'revoke', grant=g, cuts=self.cuts(Hd, lambda e: e.auth == g), dflt=True)
        self.mix(1)
        self.person_remove(Hd, P)

    def a_lost(self):
        """A host device signs a statement, then a removal built on it, and is destroyed having handed over only
        the removal. Nobody can ever hand over the first one."""
        if not self.mv('lost_stmt', .3):
            return
        L = self.new_device(self.hs[0])
        a = self.sign(L, 'create')
        self.pool.remove(('s', a.id))
        self.sign(L, 'collectionDelete', col=a.id)
        self.devs.remove(L)
        self.lost.add(a.id)

    def a_branch(self):
        X = self.rng.choice(self.good())
        if X.tip and self.mv('branch'):
            a = self.rng.choice(sorted(X.tip))
            p = self.W.E[X.tip[a]].prev                                   # restored from a backup onto itself
            if p:
                X.tip[a] = p
            else:
                del X.tip[a]
            self.edit(X, auth=a if a in self.auths(X) else None)

    def a_plant_cover(self):
        """Plant under a clock set ahead, cover it from a second device, the host writes over the cover, and the
        host cuts the second device just before the cover."""
        W = self.W
        P = self.guests[0]
        ds = [d for d in self.of(P) if not d.bad]
        if len(ds) < 2 or not self.mv('plant_cover'):
            return
        D1, D2 = ds[:2]
        au = [a for a in self.auths(D1) if a in self.auths(D2)]
        Hd = self.hs[1]
        if not au:
            return
        a = au[0]
        c = W.S[a].col
        item = W.newid()
        self.items[c].append(item)
        p = self.edit(D1, auth=a, item=item, fields=['a'], time=MAXT - 1)
        if p is None or self.give(D2, p.id, D1) != 'take':       # the change can wait for a key
            return
        cov = self.edit(D2, auth=a, item=item, fields=['a'])
        if cov is None:
            return
        for i, D in ((p.id, D1), (cov.id, D2)):
            self.give(Hd, i, D)
        if c not in self.auths(Hd):
            return
        self.edit(Hd, auth=c, item=item, fields=['a'])
        cuts = self.cuts(Hd, lambda e: e.dev == D2.id)
        cuts[(D2.id, a)] = frozenset({cov.prev} if cov.prev else ())
        self.sign(self.hs[0], 'deviceCut', device=D2.id, cuts=cuts)

    def play(self):
        r, W = self.rng, self.W
        H1 = self.devs[0]
        self.hs = [H1, self.new_device(H1)]
        gs = [self.new_person(r.choice(self.hs)) for _ in range(3)]
        self.guests, self.viewer = [g.person for g in gs], gs[2]
        self.mix(1)
        for g in gs[:2]:
            self.new_device(g)
        self.cs = [self.sign(r.choice(self.hs), 'create').id for _ in range(2)]
        self.gr = {(g.person, c): self.sign(r.choice(self.hs), 'grant', col=c, person=g.person,
                                            level='view' if g is gs[2] and c == self.cs[1] else 'edit').id
                   for g in gs for c in self.cs}
        self.mine = self.sign(r.choice(self.hs), 'create').id      # the host's own collection, never shared
        self.mix(5)
        self.a_foreign_header()
        acts = [self.a_keys, self.a_keys, self.a_keys, self.a_revoke, self.a_revoke, self.a_device_cut, self.a_device_cut, self.a_person_remove, self.a_device_remove,
                self.a_purge, self.a_delete, self.a_viewer, self.a_replaces, self.a_branch, self.a_branch,
                self.a_plant_cover, self.a_regrant, self.a_lost, self.a_own]
        r.shuffle(acts)
        for a in acts:
            a()
            self.mix(2)
        self.routed = True                   # from here on statements travel only along who gets what
        self.settle()
        self.kyend()
        self.converge()
        c, v, E = self.cnt, H1.view(), W.E
        for X in self.good():                # entries a reader lacks at the end that no holder may give it
            if v.devs.get(X.id, (0, False))[1]:
                for i in W.E:
                    if i not in X.hd and v.access.get((X.person, col_of(W, W.E[i])), 0) >= 1:
                        hs = [G for G in self.devs if G is not X and i in G.hd]
                        if hs and not any(self.may_give(G, X, i) for G in hs):
                            c['last delivery: an entry a reader lacks at the end, no holder may give it'] += 1
        for X in self.good():                # what the routed last delivery leaves out, per active device
            if v.devs.get(X.id, (0, False))[1]:
                for k, j in self.pool:
                    if k == 's' and self.fits(W.S[j]) and not self.has(X, j):
                        hs = [G for G in self.devs if G is not X and (j in G.st or j in G.kept)]
                        c['last delivery: a statement an active device lacks at the end, '
                          + ('held by no device' if not hs else 'no holder may hand it' if not any(
                              self.may_hand(G, X, j) for G in hs) else 'another reason')] += 1
        c['histories with an entry that counted, then could not be told, then counted again'] += self.flipped
        c['fields with a value "also there" (tie) at the end'] += sum(1 for w in v.win.values() if w[1])
        c['void entries on a host device'] += sum(x == VOID for x in v.est.values())
        c['entries a host device cannot tell at the end'] += sum(x == NOTYET for x in v.est.values())
        c['void statements (refused or dropped), one host device'] += len(H1.voided)
        sib = Counter((e.dev, e.auth, e.prev) for e in E.values())
        c['chain branches'] += sum(n > 1 for n in sib.values())
        cov = {(e.dev, e.auth) for i, e in ((i, E[i]) for i in H1.hd) if v.covers(e)}
        c['branched chains under a cut-off (host device, end)'] += sum(
            n > 1 for (d, a, p), n in Counter((E[i].dev, E[i].auth, E[i].prev) for i in H1.hd).items() if (d, a) in cov)
        thru = sum(1 for i, x in v.est.items() if x == COUNT and any(j in H1.hd and v.est[j] == VOID and E[j].replaces
                                                                     for j in v.seen(i)))
        c['counting entries whose "has seen" passes through a void entry (host device, end)'] += thru
        c['histories with such a path'] += thru > 0
        c['entries counting under a second grant that raced a revoke (host device, end)'] += sum(
            1 for i, x in v.est.items() if x == COUNT and E[i].auth in self.race)


def run(n, moves=MOVES, stop=(), cls=None):
    """cls: another history generator (mail.MailRun, copies.CopyRun), which makes its own moves."""
    steps, fails, cnt = Counter(), defaultdict(list), Counter()
    for s in range(n):
        R = Run(s, moves) if cls is None else cls(s)
        R.play()
        steps.update(R.steps)
        cnt.update(R.cnt)
        cnt['histories'] += 1
        cnt['steps'] += R.nstep
        for k, v in R.fail.items():
            fails[k] += v
            cnt['histories failing ' + k] += 1
        if any(k in stop for k in R.fail):
            break
    return steps, fails, cnt


def suite(name, n, cls, breaks, other, t0, keep=None):
    steps, fails, cnt = run(n, cls=cls)
    print('== %s: %d histories, %d delivery steps, %.0fs' % (name, n, cnt['steps'], time.time() - t0))
    for k in sorted(steps):
        print('  %-4s checked %7d  failed %5d  %s' % (k, steps[k], len(fails[k]), fails[k][:2] if fails[k] else ''))
    print('== counts')
    for k in sorted(cnt):
        if keep is None or any(w in k for w in keep):
            print('  %6d  %s' % (cnt[k], k))
    green = [k for k in steps if not fails[k]]
    print('== deliberate breaks and other readings (laws that hold in the baseline: %s)' % ' '.join(sorted(green)))
    for b in breaks:
        M.BREAK.clear()
        M.BREAK.add(b)
        s, f, c = run(max(8, n // 4), stop=green, cls=cls)
        print('  %-20s -> %s' % (b, ' '.join(sorted(k for k in f if k in green)) or 'NO LAW NOTICES (%d histories)' % c['histories']))
    print('== other readings, all laws (fails / histories)')
    for b in other:
        M.BREAK.clear()
        M.BREAK.add(b)
        s, f, c = run(max(8, n // 2), cls=cls)
        print('  %-20s -> %s' % (b, ' '.join('%s:%d' % (k, c['histories failing ' + k]) for k in sorted(steps) if f[k]) or 'all hold',
                                 ) + ' (%d histories)' % c['histories'])
    M.BREAK.clear()


def table(name, n, cls, t0, modes=((), ('keys_off',), ('taking_off',), ('taking_off', 'keys_off'))):
    """The same random histories with the taking rule on or off and keys on or off. Someone removed reads a change
    whose writer held their removal: A, an honest device that held it could hand it to them by its own state; B,
    every byte of every entry reaches them. Pairs (entry, person or device), and histories."""
    print('== the table of four, %s: %d histories each' % (name, n))
    print('  %-26s %-24s %-24s %-24s %-24s' % ('', 'A removed people', 'A cut-off devices', 'B removed people',
                                                'B cut-off devices'))
    for mode in modes:
        M.BREAK.clear()
        M.MODE.clear()
        M.MODE.update(mode)
        _, _, c = run(n, cls=cls)
        lab = 'taking rule %s, keys %s' % ('off' if 'taking_off' in mode else 'on', 'off' if 'keys_off' in mode else 'on')
        print('  %-26s' % lab + ''.join('%-24s' % ('%d (%d histories)' % (c['table %s: %s, pairs' % (a, k)],
                                                                      c['table %s: %s, histories' % (a, k)]))
                                        for a in 'AB' for k in ('removed people', 'cut-off devices')))
    M.MODE.clear()
    print('  %.0fs' % (time.time() - t0))


if __name__ == '__main__':
    import mail
    import copies
    import private
    n, t0 = int(sys.argv[1]) if len(sys.argv) > 1 else 60, time.time()
    suite('baseline', n, None, BREAKS, OTHER, t0)
    suite('mailbox (mail.py)', n, mail.MailRun, mail.BREAKS, (), time.time(),
          ('mail', 'M3', 'session', 'flood', 'histories', 'restored', 'cloned', 'KY', 'key', 'table', 'C3', 'honest device'))
    suite('kept copies (copies.py)', n, copies.CopyRun, copies.BREAKS, (), time.time(), ('K:', 'kept', 'histories', 'key', 'KY4'))
    suite('private account (private.py)', n, private.PrivRun, private.BREAKS, (), time.time(),
          ('private', 'histories', 'sign deviceCut', 'sign deviceRemove', 'keys made', 'keyboxes', 'table', 'C3', 'KY4'))
    table('baseline', n, None, time.time())
    table('mailbox', n, mail.MailRun, time.time())
    table('private account', n, private.PrivRun, time.time(), ((), ('taking_off',)))
    print('total %.0fs' % (time.time() - t0))
