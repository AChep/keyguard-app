"""Scripted account histories, expected outcomes and protocol counterexamples.
Each history runs the same checks as the randomized model through check.Run.step.
Run python3 -I -B cex.py to compare the results with the expectations below."""
import os
import re
import sys
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import model as M
from model import COUNT, NOTYET, VOID
from check import Run
from gen import MAXT
import mail
import copies
import private

N = {COUNT: 'counts', NOTYET: 'cannot tell', VOID: 'void', None: 'not held'}


def base(cls=Run):
    R = cls(1, moves=())
    R.names = {}
    H = R.devs[0]
    G = R.new_person(H)
    c = R.sign(H, 'create').id
    g = R.sign(H, 'grant', col=c, person=G.person, level='edit').id
    X = R.new_device(H)                      # a second host device
    for s in (c, g, G.id):
        take(R, (G, X, H), s)
    return R, H, G, X, c, g


def fresh(R, X):
    """A new device of X's person that holds X's statements and no entries."""
    Y = R.new_device(X)
    Y.hd, Y.pl, Y.erased, Y.early, Y.er_at, Y.tip, Y.kept, Y._v = set(), set(), set(), set(), {}, {}, set(), None
    Y.hd0 = frozenset()
    return Y


def take(R, devs, *ids):
    """A statement as it is; an entry from the holder that d lacks fewest statements of, those statements first."""
    out = []
    for d in devs:
        for i in ids:
            out.append(R.step(d, 's', i) if i in R.W.S else R.give(d, i))
    return out


def st(d, *es):
    return ' '.join('%s:%s' % (n, N[d.view().est.get(e.id)]) for n, e in es)


def field(R, d, e, f='a'):
    k = (M.col_of(R.W, e), e.item, f)
    s = M.shown(R.W, d.view(), d.pl, k)
    return s[0] + (' ' + R.names.get(s[1], '?') if len(s) > 1 else '')


def laws(R):
    print('  laws that failed: %s' % (' '.join(sorted(R.fail)) or 'none'))


def l6_byid():
    """Law 6 requires both the named entries and their supporting statements. The giver sends the statements first."""
    R, H, G, X, c, g = base()
    e1 = R.edit(G, auth=g, item=7, fields=['a'])
    G2 = R.new_device(G)
    f1 = R.edit(G2, auth=g, item=7, fields=['a'])                  # replaces E1
    take(R, [H], G2.id, e1.id, f1.id)
    h1 = R.edit(H, auth=c, item=7, fields=['a'])                    # replaces F1
    cut = R.sign(H, 'deviceCut', device=G2.id, cuts=R.cuts(H, lambda e: e.dev == G2.id))
    print('  1. G writes E1; G\'s new device G2 writes F1 over it; host H writes H1 over F1, cuts G2 naming F1')
    take(R, [X], e1.id, cut.id, h1.id)
    print('  2. X takes E1, the cut-off, H1, and F1 with it (H1 names it): F1 %s; X %s G2\'s deviceAdd, which the giver'
          ' sent first' % (N[X.view().est[f1.id]], 'holds' if G2.id in X.st else 'lacks'))
    laws(R)


def stuck():
    """A void header that a counting "also there" entry names, held only by devices nobody keeps a room with. Fixed
    by the hand-over: V comes with A."""
    R, H, G, X, c, g = base()
    K1 = R.new_person(H)
    gk = R.sign(H, 'grant', col=c, person=K1.person, level='edit').id
    take(R, [K1, X, G, H], K1.person, gk, K1.id)
    take(R, [K1], c, g, G.id)
    K2 = R.new_device(K1)
    take(R, [H, X, G], K2.id)
    e0 = R.edit(H, auth=c, item=7, fields=['a'], time=1)
    take(R, [X, G, K1, K2], e0.id)
    v = R.edit(G, auth=g, item=7, fields=['a'], time=2)
    take(R, [K1], v.id)
    a = R.edit(K1, auth=gk, item=7, fields=['a'], time=3)           # replaces V
    w = R.edit(H, auth=c, item=7, fields=['a'], time=9)             # replaces E0
    cut = R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda e: e.dev == G.id))
    take(R, [K2], a.id)
    rm = R.sign(K2, 'deviceRemove', device=K1.id, lost=True)
    R.names = {w.id: 'W', a.id: 'A'}
    print('  1. G writes V over E0; K1 takes V, writes A over it; H writes W over E0 (time 9), cuts G (H never had V)')
    print('  2. K2 gets A from K1, then reports K1 lost')
    take(R, [H, X, K2], cut.id, rm.id, w.id, a.id, v.id)
    for d, n in ((H, 'H'), (X, 'X'), (K2, 'K2')):
        print('  3. %-2s: V %s, A %s; field a shows %s' % (n, N[d.view().est.get(v.id)], N[d.view().est[a.id]], field(R, d, w)))
    laws(R)


def other_collection():
    """A modified app names, in replaces, an entry of a collection some readers cannot read."""
    R, H, G, X, c, g = base()
    K = R.new_person(H)
    gk = R.sign(H, 'grant', col=c, person=K.person, level='edit').id
    d = R.sign(H, 'create').id
    gd = R.sign(H, 'grant', col=d, person=G.person, level='edit').id
    take(R, [G, K, X, H], K.person, gk, K.id, d, gd)
    take(R, [K], c, g, G.id)
    p = R.edit(G, auth=gd, item=9, fields=['a'])
    w = R.edit(H, auth=c, item=7, fields=['a'], time=5)
    t = R.rogue(G, g, item=7, fields=['a'], time=1, replaces=[p.id])
    R.names = {w.id: 'W'}
    print('  1. G reads collections c and d, K only c. G writes P in d; H writes W in c; G\'s modified app writes T in c')
    print('     (older clock) naming P in replaces')
    take(R, [H, K], w.id, t.id, p.id)
    print('  2. with T comes what it names: H shows %s, K shows %s; K cannot get P' % (field(R, H, w), field(R, K, w)))
    laws(R)


def header():
    """The header of a void entry comes with the counting entry that names it."""
    R, H, G, X, c, g = base()
    e1 = R.edit(H, auth=c, item=7, time=50, fields=['a'])
    take(R, [G, X], e1.id)
    e2 = R.edit(G, auth=g, item=7, time=10, fields=['a'])          # replaces E1; will be void
    H2 = R.new_device(H)
    take(R, [H2], e2.id)
    e3 = R.edit(H2, auth=c, item=7, time=20, fields=['a'])          # the host's other device saw E2 and wrote over it
    rv = R.sign(H, 'revoke', grant=g, cuts={})                      # H had not received E2: the chain is not listed
    R.names = {e1.id: 'E1', e3.id: 'E3'}
    take(R, [H, H2, X], rv.id, H2.id, e1.id, e3.id)
    print('  H2 (holds void E2): %s, field a %s' % (st(H2, ('E1', e1), ('E3', e3)), field(R, H2, e1)))
    print('  X (took E3, and E2 with it):  %s, E2 %s, field a %s' % (st(X, ('E1', e1), ('E3', e3)), N[X.view().est.get(e2.id)],
                                                                 field(R, X, e1)))
    M.BREAK.add('no_bring')
    Y = fresh(R, H)
    take(R, [Y], rv.id, H2.id, e1.id, e3.id)
    print('  break no_bring: Y takes E3 without E2: field a %s' % field(R, Y, e1))
    M.BREAK.clear()
    laws(R)


def flip():
    """A second cut-off on a chain that names an entry the first left out: counting entries stop until it is fetched."""
    R, H, G, X, c, g = base()
    es = [R.edit(G, auth=g, item=7).id for _ in range(4)]
    take(R, [H, X], *es[:2])
    H2 = R.new_device(H)
    take(R, [H2], *es)
    r1 = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    r2 = R.sign(H2, 'deviceCut', device=G.id, cuts={(G.id, g): frozenset({es[3]})})
    take(R, [X], r1.id)
    print('  X holds revoke(E2):', [N[X.view().est[i]] for i in es[:2]])
    take(R, [X], r2.id)
    print('  X also holds deviceCut(E4):', [N[X.view().est[i]] for i in es[:2]], '<- E1, E2 stopped counting')
    print('  X offered E4, E3:', take(R, [X], es[3], es[2]), [N[X.view().est[i]] for i in es])
    M.BREAK.add('take_all')
    Y = R.new_device(H)
    take(R, [Y], r2.id)
    print('  break take_all: Y offered E4:', Y.take_entry(es[3]), '-> E1, E2 stay', [N[Y.view().est[i]] for i in es[:2]])
    M.BREAK.clear()


def f6():
    """Collection counterpart to `own_lost_link`: P (clock far ahead) <- U <- V <- C, on four devices. Y takes P, V
    and C, not U (no header comes with them). By what Y holds, C has seen V and U, not P, and P's later clock
    wins: Y shows P, a value that U replaced. Asking for U, which V names, ends it: Y takes U and shows C. Where
    every device that held U is lost first, Y shows P for good, as would every reader that lacks U; Y writing
    the field again (naming P and C, which it holds) ends it."""
    R, H, G, X, c, g = base()
    G2, H2 = R.new_device(G), R.new_device(H)
    take(R, [H, X, G2, H2], G2.id, H2.id)
    p = R.edit(G, auth=g, item=7, fields=['a'], time=MAXT)
    take(R, [G2], p.id)
    u = R.edit(G2, auth=g, item=7, fields=['a'], time=1)            # replaces P
    take(R, [H2], u.id)
    v = R.edit(H2, auth=c, item=7, fields=['a'], time=2)            # replaces U
    take(R, [X], v.id)
    cc = R.edit(X, auth=c, item=7, fields=['a'], time=3)            # replaces V
    R.names = {p.id: 'P', cc.id: 'C'}
    print('  1. G writes P (clock far ahead); G2 writes U over P; H2 writes V over U; X writes C over V')
    out = []
    for lost in (False, True):
        M.BREAK.add('no_bring')
        Y = fresh(R, H)
        take(R, [Y], G.id, G2.id, p.id, v.id, cc.id)
        take(R, [G2, H2, X], Y.id)                  # they know Y
        M.BREAK.discard('no_bring')
        s0 = field(R, Y, p)
        keep = list(R.devs)
        if lost:
            for d in (G2, H2, X):
                R.devs.remove(d)
        R.retry(Y)
        s1 = field(R, Y, p)
        w = R.edit(Y, auth=c, item=7, fields=['a']) if lost else None
        if w is not None:
            R.names[w.id] = 'W'
        out.append('%s: Y shows %s; after asking for U: %s%s' % (
            'U\'s holders lost' if lost else 'as written', s0, s1,
            '; Y writes it: %s' % field(R, Y, p) if w is not None else ''))
        R.devs = keep
    print('  2. %s; laws that failed: %s' % ('; '.join(out), failed(R)))

def g1():
    """A header delivered without its predecessor cannot count or become a default cut-off. The byid_held break
    lets a modified removal force such a header to count, violating law 4."""
    for b in ((), ('byid_held',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        K = R.new_person(H)
        gk = R.sign(H, 'grant', col=c, person=K.person, level='edit').id
        take(R, [K, X, G, H], K.person, gk, K.id)
        take(R, [K], c, g, G.id)
        e0 = R.edit(G, auth=g, item=7, fields=['b'], time=1)
        x = R.edit(G, auth=g, item=7, fields=['a'], time=MAXT)
        take(R, [K], e0.id, x.id)
        y = R.edit(K, auth=gk, item=7, fields=['a'], time=2)           # replaces X
        take(R, [H], y.id)
        R.names = {x.id: 'X', y.id: 'Y'}
        print('  %s: 1. G writes E0 (field b), then X (field a, clock far ahead); K writes Y over X; H takes Y, and X with it, not E0: X %s'
              % ('as written' if not b else 'reading ' + b[0], N[H.view().est[x.id]]))
        dflt = R.cuts(H, lambda e: e.auth == g)
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g, 'tip'))
        print('     2. the default cut-off names %s; H revokes G naming X, the end it holds: X %s; laws that failed: %s'
              % (sorted(R.names.get(i, '?') for c in dflt.values() for i in c) or 'nothing',
                 N[H.view().est[x.id]], ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r4a():
    """Another chain's entry names an honest end as prev. K's modified app writes Z on its own chain with prev =
    G's P. The default cut-off of G's device is built from G's chain only and names P. With foreign_prev_end any
    held entry that names P as prev makes it no end: P is void, and law 20 notices."""
    for b in ((), ('foreign_prev_end',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        K = R.new_person(H)
        kg = R.sign(H, 'grant', col=c, person=K.person, level='edit').id
        take(R, [K, X, G, H], K.person, kg, K.id)
        p = R.edit(G, auth=g, item=7, fields=['a'])
        take(R, [H, K], p.id)
        z = R.rogue(K, kg, item=8, fields=['a'], prev=p.id)
        take(R, [H], z.id)
        R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda e: e.dev == G.id), dflt=True)
        print('  %s: H holds P (G) and Z (K, prev P), cuts G\'s device: P %s, Z %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], N[H.view().est[p.id]], N[H.view().est[z.id]],
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r4b():
    """A host device L signs A, then a purge built on A, hands over only the purge, and is lost. G writes E. As
    written X takes E from G, which holds everything X needs. With stmt_walk X needs A too, which nobody can
    hand over."""
    for b in ((), ('stmt_walk',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        L = R.new_device(H)
        take(R, [X, G], L.id)
        a = R.sign(L, 'create')
        p = R.sign(L, 'purge', col=c, items=frozenset({99}))
        R.devs.remove(L)
        take(R, [X, G], p.id)
        e = R.edit(G, auth=g, item=7, fields=['a'])
        print('  %s: A held by %s; X offered E by G: %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], 'nobody else' if a.id not in X.st | G.st else '?',
                 R.give(X, e.id, G), ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r4id():
    """Ids include the signature. G's modified app re-signs H's entry E with G's key. If an id left the signature
    out (break id_without_sig), that forged copy has E's id: Y takes it by id first, keeps it, and the honest E,
    offered later, is "have": E never counts on Y. With the signature in the id, the copy is another entry, and
    E counts."""
    for b in ((), ('id_without_sig',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        e = R.edit(H, auth=c, item=7, fields=['a'])
        take(R, [G], e.id)
        Y = fresh(R, H)
        if b:
            Y.var[e.id] = ('D', G.id)
            R.step(Y, 'e', e.id, byid=True, giver=G)
        else:
            f = R.rogue(G, g, item=7, fields=['a'])            # the copy is an entry of G's own
        take(R, [Y], e.id)
        print('  %s: Y holds E as %s; laws that failed: %s' % ('as written' if not b else 'reading ' + b[0],
                                                               N[Y.view().est[e.id]], ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r5a():
    """A header P that claims G's chain but carries G2's signature. G2's entry T names P in replaces, so P comes to
    H by id. G writes E with prev P. X never gets P. As written P makes nothing whole: E is never whole, the
    default cut-off does not name it: H holds it void, and X refuses it as outside the cut-off. With invalid_prev_whole, E counts on H, H's cut-off names it, and X can never tell it: law 21
    notices."""
    for b in ((), ('invalid_prev_whole',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        G2 = R.new_device(G)
        take(R, [H, X], G2.id)
        p = R.rogue(G, g, item=7, fields=['a'], prev=None)
        p.sig, p.knew = ('D', G2.id), frozenset()
        G.tip.pop(g, None)
        G2.hd.add(p.id)
        t = R.rogue(G2, g, item=7, fields=['a'], replaces=[p.id])
        e = R.rogue(G, g, item=8, fields=['a'], prev=p.id)
        R.give(H, t.id, G2)
        R.give(H, e.id, G)
        c2 = R.sign(X, 'deviceCut', device=G2.id, cuts={})               # X never had T: nothing inside
        take(R, [H], c2.id)
        c1 = R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda f: f.dev == G.id), dflt=True)
        take(R, [X], c1.id)
        R.give(X, e.id, H)
        print('  %s: H holds P %s; H\'s cut-off names E: %s; E on H %s, on X %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], N[H.view().est[p.id]],
                 e.id in c1.cuts.get((G.id, g), ()), N[H.view().est[e.id]], N[X.view().est.get(e.id)],
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r5p():
    """G holds the header of H's entry E without its payload; H revokes G's last grant. As written G takes no
    payload once it holds the revoke (S7). With stopped_payload it takes the payload."""
    for b in ((), ('stopped_payload',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        e = R.edit(H, auth=c, item=7, fields=['a'])
        G.take_entry(e.id, payload=False)
        rv = R.sign(H, 'revoke', grant=g, cuts={})
        take(R, [G], *sorted(H.st - G.st, key=R.W.order.get))
        print('  %s: G offered E\'s payload after the revoke: %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], R.step(G, 'e', e.id, full=True, giver=H),
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r5n():
    """Law 22, the converse of law 21. A model that counts nothing (break count_nothing) passed laws 1 to 21; law
    22 notices."""
    for b in ((), ('count_nothing',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        e = R.edit(H, auth=c, item=7, fields=['a'])
        f = R.edit(G, auth=g, item=8, fields=['a'])
        take(R, [X], e.id, f.id)
        print('  %s: X holds E (host) %s, F (guest) %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], N[X.view().est[e.id]], N[X.view().est[f.id]],
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r5f():
    """A modified host app's cut-off for G's chain names K's entry Z, whose prev V lacks. A held named entry of
    another chain is ignored for completeness, so the cut-off names nothing of G's chain on V, and E, which V
    took before it, is void. With foreign_named_whole: Z had to be held whole; V lacks Z0, so it could not tell
    E. No law notices here: law 22's check follows the break itself (`foreign_named_cut` shows it, by law 3)."""
    for b in ((), ('foreign_named_whole',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        K = R.new_person(H)
        kg = R.sign(H, 'grant', col=c, person=K.person, level='edit').id
        take(R, [K, X, G, H], K.person, kg, K.id)
        z0 = R.edit(K, auth=kg, item=8, fields=['a'])
        z = R.edit(K, auth=kg, item=8, fields=['a'])
        e = R.edit(G, auth=g, item=7, fields=['a'])
        V = fresh(R, H)
        cut = R.sign(H, 'deviceCut', device=G.id, cuts={(G.id, g): frozenset({z.id})})
        take(R, [V], e.id, cut.id)
        R.step(V, 'e', z.id, byid=True, giver=K)                   # as a header that some entry names
        print('  %s: V holds Z without Z0: E %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], N[V.view().est.get(e.id)], ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r6f():
    """G pairs U; only H2 hears. U writes E (fields a, b); H2 takes it and writes Q over E's b. H1 removes G,
    leaving U's deviceAdd out of last; H2 takes that, and keeps the deviceAdd, now void, beside E. H3 takes the
    removal, then Q, and E with it by id, and the void deviceAdd beside E: E is void, field a shows O. All of it
    is honest. With unheld_dev_waits (a void deviceAdd is neither kept nor handed over) E cannot be told for
    good (C2), and field a shows O there too."""
    for b in ((), ('unheld_dev_waits',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H1, G, H2, c, g = base()
        H3 = R.new_device(H1)
        take(R, [H2, G], H3.id)
        o = R.edit(H1, auth=c, item=7, fields=['a', 'b'])
        take(R, [H2, H3, G], o.id)
        U = R.new_device(G)
        take(R, [H2], U.id)
        e = R.edit(U, auth=g, item=7, fields=['a', 'b'])
        take(R, [H2], e.id)
        q = R.edit(H2, auth=c, item=7, fields=['b'])
        rm = R.person_remove(H1, G.person)
        take(R, [H2, H3], rm.id)
        take(R, [H3], q.id)
        R.names = {o.id: 'O'}
        R.hs = [H1, H2, H3]
        R.flood()                                    # then everything every device can take, and the end checks
        R.converge()
        print('  %s: H3 holds E %s, U\'s deviceAdd %s: E %s, field a shows %s; laws and checks that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], e.id in H3.hd,
                 'kept beside it' if U.id in H3.kept else 'held' if U.id in H3.st else 'not held', N[H3.view().est.get(e.id)],
                 field(R, H3, o), ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r6c():
    """G writes E; H takes it; H removes G, leaving G's deviceAdd out of last, so E is void on H. H then revokes
    G's grant with the default cut-offs. As written the cut-off names nothing of G's (rules 1 and 2 by what H
    holds). With cut_global it names E: S5 notices."""
    for b in ((), ('cut_global',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        e = R.edit(G, auth=g, item=7, fields=['a'])
        take(R, [H], e.id)
        R.sign(H, 'personRemove', person=G.person, last=frozenset(), cuts={})
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda f: f.auth == g), dflt=True)
        print('  %s: E on H %s; the revoke names E: %s; laws and checks that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], N[H.view().est[e.id]],
                 e.id in rv.cuts.get((G.id, g), ()), ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r6s():
    """Account state and the taking of statements. G pairs a second device G2 and later removes it. Breaks
    refuse_guest, ignore_remove and deny_access passed every law before; laws 23 and 24 notice them."""
    for b in ((), ('refuse_guest',), ('ignore_remove',), ('deny_access',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        G2 = R.new_device(G)
        rm = R.sign(G, 'deviceRemove', device=G2.id)
        take(R, [X], G2.id, rm.id)
        v = X.view()
        print('  %s: on X, G2 %s, G\'s access %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], 'unknown' if G2.id not in v.devs else
                 'active' if v.devs[G2.id][1] else 'removed', v.access.get((G.person, c), 0),
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r6a():
    """G writes T referencing P, a header whose auth names no statement. X has T's key and accepts T independently.
    X cannot identify the collection or key of P, so it discards that header."""
    R, H, G, X, c, g = base()
    p = R.W.add(R.W.E, dev=G.id, auth=R.W.newid(), prev=None, sig=('D', G.id), item=7, time=1, set=frozenset({'a'}),
                dele=frozenset(), replaces=frozenset(), gen=R.W.ckey.get(c))      # under the collection's key
    G.hd.add(p.id)
    t = R.rogue(G, g, item=7, fields=['a'], replaces=[p.id])
    R.give(X, t.id, G)
    R.names = {t.id: 'T'}
    print('  X holds P: %s, P %s; T %s; field a shows %s; laws that failed: %s'
          % (p.id in X.hd, N[X.view().est.get(p.id)], N[X.view().est.get(t.id)], field(R, X, t),
             ' '.join(sorted(R.fail)) or 'none'))


def withheld(R, G, item=7, time=1, f='a'):
    """G's modified app holds P, the entry of G's device U, without U's deviceAdd (signed on G's other device G2)."""
    U = R.new_device(R.new_device(G))
    p = R.rogue(U, R_g(R, G), item=item, fields=[f], time=time, replaces=[])
    G.hd.add(p.id)
    G._v = None
    return U, p


def R_g(R, G):
    return next(a for a in R.auths(G))


def r7m():
    """G's device U writes P (field a, clock far ahead); G's modified app holds P without U's deviceAdd and writes
    T (field b) naming P. H takes T, and P with it, writes B over field a, then gets U's deviceAdd. As written H
    cannot tell P until then, so B names P, and P never wins. With unheld_dev_void P was void on H, B did not
    name it, and P counted and won once the deviceAdd came: L3 and S4 notice."""
    for b in ((), ('unheld_dev_void',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        U, p = withheld(R, G, time=MAXT)
        t = R.rogue(G, g, item=7, fields=['b'], replaces=[p.id])
        R.give(H, t.id, G)
        x0 = N[H.view().est.get(p.id)]
        bb = R.edit(H, auth=c, item=7, fields=['a'], time=1)
        R.step(H, 's', U.id)
        R.names = {p.id: 'P', bb.id: 'B'}
        print('  %s: P on H %s; B names P: %s; after U\'s deviceAdd P %s, field a shows %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], x0, p.id in bb.replaces, N[H.view().est.get(p.id)],
                 field(R, H, p), ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r7c():
    """As in r7m, nobody writes field a. X receives T and P before U's deviceAdd. P waits and then counts. The
    unheld_dev_void break classifies P as void before it counts, violating L3 and S4."""
    for b in ((), ('unheld_dev_void',)):
        M.BREAK.clear()
        M.BREAK.update(b)
        R, H, G, X, c, g = base()
        U, p = withheld(R, G)
        t = R.rogue(G, g, item=7, fields=['b'], replaces=[p.id])
        R.give(X, t.id, G)
        R.names = {p.id: 'P'}
        x0, f0 = N[X.view().est.get(p.id)], field(R, X, p)
        R.step(X, 's', U.id)
        print('  %s: P on X %s, field a %s; after U\'s deviceAdd P %s, field a %s; laws that failed: %s'
              % ('as written' if not b else 'reading ' + b[0], x0, f0, N[X.view().est.get(p.id)], field(R, X, p),
                 ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def r7d(b=()):
    """G's modified app writes P with a `dev` nobody signed, and T naming P. X takes T, and P with it: nothing
    raises, X keeps P and cannot tell it, field a is absent (P is no candidate), and X's write gives it a value."""
    under(b)
    R, H, G, X, c, g = base()
    p = R.W.add(R.W.E, dev=R.W.newid(), auth=g, prev=None, sig=('D', 0), item=7, time=MAXT, set=frozenset({'a'}),
                dele=frozenset(), replaces=frozenset(), gen=R.W.ckey.get(c))     # under the collection's key
    G.hd.add(p.id)
    t = R.rogue(G, g, item=7, fields=['b'], replaces=[p.id])
    R.give(X, t.id, G)
    R.names = {p.id: 'P'}
    f0 = field(R, X, t)
    w = R.edit(X, auth=c, item=7, fields=['a'])
    R.names[w.id] = 'W'
    print('  X holds P: %s, P %s, field a %s; X writes W over it: field a %s; laws that failed: %s'
          % (p.id in X.hd, N[X.view().est.get(p.id)], f0, field(R, X, t), ' '.join(sorted(R.fail)) or 'none'))


def r7l():
    """Refuse unknown host statement kinds. Law 15 applies only to statements that meet rules 1 to 3."""
    R, H, G, X, c, g = base()
    s = R.sign(H, 'futureKind')
    print('  X offered it: %s; laws that failed: %s' % (R.step(X, 's', s.id), ' '.join(sorted(R.fail)) or 'none'))


def r8c():
    """G writes A; H writes W, a later clock, neither has seen the other. G2 takes A and writes B over it. Reader
    Rd takes A, B and W, and erases A's payload (B replaced it). H, which never got G2's entries, cuts G2 with
    nothing inside: B is void, W wins and A is also there. G offers A's payload again: Rd takes it. The variant
    (break refetch_winner_only: only if the entry wins): refused, S8."""
    for b in ((), ('refetch_winner_only',)):
        lab = under(b)
        R, H, G, X, c, g = base()
        G2 = R.new_device(G)
        Rd = R.new_person(H)
        gr = R.sign(H, 'grant', col=c, person=Rd.person, level='view').id
        take(R, [X, Rd], gr, Rd.id)
        take(R, [H, X, Rd], G2.id)
        a = R.edit(G, auth=g, item=7, fields=['a'], time=1)
        w = R.edit(H, auth=c, item=7, fields=['a'], time=5)
        take(R, [G2], a.id)
        e = R.edit(G2, auth=g, item=7, fields=['a'], time=2)
        for i in (a.id, w.id, e.id):
            R.step(Rd, 'e', i, full=True)
        Rd.erase()
        gone = a.id in Rd.erased
        take(R, [Rd], R.sign(H, 'deviceCut', device=G2.id, cuts=R.cuts(H, lambda x: x.dev == G2.id)).id)
        r = R.step(Rd, 'e', a.id, full=True, giver=G)
        k = (c, 7, 'a')
        print('  %s: A erased: %s; W wins: %s, A also there: %s; A offered again: %s; laws that failed: %s' % (
            lab, gone, Rd.view().win[k][0] == w.id, a.id in Rd.view().win[k][1], r, ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


# ---- the mailbox (mail.py): H is the host, B a guest that reads c, G a guest with edit
def mbase():
    R, H, G, X, c, g = base(mail.MailRun)
    B = R.new_person(H)
    take(R, [H], R.sign(H, 'grant', col=c, person=B.person, level='edit').id, B.id)
    R.session(H, B)
    return R, H, G, B, c, g


def under(b):
    """b: breaks, and 'keys_off' (MODE: one key per collection, never renewed)."""
    M.BREAK.clear()
    M.MODE.clear()
    M.BREAK.update(x for x in b if x != 'keys_off')
    M.MODE.update(x for x in b if x == 'keys_off')
    return ('reading ' + b[0] if b else 'as written') + (', keys off' if 'keys_off' in b else '')


def held(R, d, e):
    return '%s, laws that failed: %s' % ('taken' if e.id in d.hd else 'not taken', ' '.join(sorted(R.fail)) or 'none')


def but(R, *ids):
    """Deliver every item in the relay except the statements ids (withheld), and empty it."""
    xs, R.relay = R.relay, []
    for it in xs:
        if it.s not in ids:
            R.arrive(it)


def mb_r7():
    """H revokes G, writes E, leaves both for B, then signs S and leaves it. The relay withholds the revocation.
    E's item names it, so E waits; S changes nothing. If an item named nothing (break names_nothing): M1, L10."""
    for b in ((), ('names_nothing',), ('names_nothing', 'keys_off')):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
        e = R.edit(H, auth=c, item=7, fields=['a'])
        R.leave(H, B)
        R.sign(H, 'create')
        R.leave(H, B)
        but(R, rv.id)
        print('  %s: B offered S and E, not the revocation: E %s' % (lab, held(R, B, e)))
    M.BREAK.clear()


def mb_own():
    """Guest G removes its device G0 and writes E. H leaves both for B; the relay withholds the deviceRemove. E's
    item names it, so E waits. If an item named only the host's removals (break names_host_only): M1, L10."""
    for b in ((), ('names_host_only',)):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        G0 = R.new_device(G)
        take(R, [H, B], G0.id)
        dr = R.sign(G, 'deviceRemove', device=G0.id)
        e = R.edit(G, auth=g, item=7, fields=['a'])
        take(R, [H], dr.id, e.id)
        R.leave(H, B)
        but(R, dr.id)
        print('  %s: E %s' % (lab, held(R, B, e)))
    M.BREAK.clear()


def mb_restore():
    """Host device H writes E0, is backed up, signs S1 and writes E1, and leaves both for B, who takes them. H is
    restored from the backup onto itself: the same identity, its store (S1, E1, what it remembers of B) rolled
    back. It revokes G and writes E2 on E0, a second branch. The relay withholds the revocation: E2's item names
    it, and E2 waits; once it arrives, E2 is taken, and E1 and E2 both count. If an item named nothing
    (names_nothing): M1, L10."""
    for b in ((), ('names_nothing',), ('names_nothing', 'keys_off')):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        e0 = R.edit(H, auth=c, item=7, fields=['a'])
        R.leave(H, B)
        but(R)
        bk = R.snap(H)
        R.sign(H, 'create')
        e1 = R.edit(H, auth=c, item=8, fields=['a'])
        R.leave(H, B)
        but(R)
        H = R.revive(H, bk)
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
        e2 = R.edit(H, auth=c, item=9, fields=['a'])
        R.leave(H, B)
        but(R, rv.id)
        a = held(R, B, e2)
        R.leave_stmt(H, B, rv.id)
        but(R)
        print('  %s: E2 names E0 as prev, as E1 does: %s; without the revocation E2 %s; with it: E2 %s, E1 %s' % (
            lab, e2.prev == e1.prev == e0.id, a, N[B.view().est.get(e2.id)], N[B.view().est.get(e1.id)]))
    M.BREAK.clear()


def mb_recv_restore():
    """Reader B is backed up; H revokes G, and a session hands B the revocation. B is restored from the backup onto
    itself, without it. H writes E and leaves it: H remembers that B holds the revocation and does not leave it,
    but E's item names it, so E waits. B's next item shows what it holds, H leaves the revocation again, and E
    is taken. If the giver named only removals it does not remember giving (memory_gate): E is taken without it,
    M1, L10."""
    for b in ((), ('memory_gate',), ('memory_gate', 'keys_off')):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        bk = R.snap(B)
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
        R.session(H, B)
        a = rv.id in B.st
        B = R.revive(B, bk)
        e = R.edit(H, auth=c, item=7, fields=['a'])
        R.leave(H, B)
        but(R)
        x, y = held(R, B, e), rv.id in B.st
        R.finish()
        print('  %s: B took the revocation in the session: %s; restored, B holds it: %s; E %s; after B shows what it '
              'holds: E %s' % (lab, a, y, x, held(R, B, e)))
    M.BREAK.clear()


def mb_clone():
    """A device copied to a second machine. B is cloned to B2 before H revokes G; a session hands B the revocation;
    E's item, left for B, reaches B2: it names the revocation, so E waits there (memory_gate: taken, M1, L10).
    And H is cloned to H2: H revokes G and writes E; H2, without the revocation, writes F on the same prev, a
    branch. The relay withholds the revocation: B takes F, whose writer did not hold it, and E waits."""
    for b in ((), ('memory_gate',), ('memory_gate', 'keys_off')):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        B2 = R.revive(B, R.snap(B), clone=True)
        rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
        R.session(H, B)
        e = R.edit(H, auth=c, item=7, fields=['a'])
        R.leave(H, B)
        xs, R.relay = R.relay, []
        for it in xs:
            R.arrive(it, B2)
        print('  %s: receiver cloned: B2 holds the revocation: %s; E on B2 %s' % (lab, rv.id in B2.st, held(R, B2, e)))
    M.BREAK.clear()
    M.MODE.clear()
    R, H, G, B, c, g = mbase()
    e0 = R.edit(H, auth=c, item=7, fields=['a'])
    R.leave(H, B)
    but(R)
    H2 = R.revive(H, R.snap(H), clone=True)
    rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    e = R.edit(H, auth=c, item=7, fields=['a'])
    f = R.edit(H2, auth=c, item=8, fields=['a'])
    R.leave(H, B)
    R.leave(H2, B)
    but(R, rv.id)
    print('  as written: giver cloned: E and F name E0 as prev: %s; F %s; E %s' % (
        e.prev == f.prev == e0.id, 'taken' if f.id in B.hd else 'not taken', held(R, B, e)))


def mb_auth1():
    """Guest G's device removes G0 and writes E; H leaves both for B, and the relay drops the deviceRemove. H
    removes G (last keeps G's deviceAdds, the cut-off names E) and drops the now void deviceRemove. E is offered
    to B with no statement first: the taking rule asks for H's personRemove, so it waits. Once B holds it, the
    named deviceRemove is void there, and E is taken from the item: G0 is not active on B by then."""
    R, H, G, B, c, g = mbase()
    G0 = R.new_device(G)
    take(R, [H, B], G0.id)
    dr = R.sign(G, 'deviceRemove', device=G0.id)
    e = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H], dr.id, e.id)
    R.leave(H, B)
    but(R, dr.id)
    w = held(R, B, e)
    pr = R.person_remove(H, G.person)
    a = R.step(B, 'e', e.id, giver=H)
    R.leave(H, B)
    but(R)
    print('  as written: from the item, before the personRemove: E %s; offered in a session without it: %s; H holds the '
          'deviceRemove: %s; with the personRemove: E %s, G0 active on B: %s' % (
              w, a, dr.id in H.st, held(R, B, e), B.view().devs.get(G0.id, (0, False))[1]))


def mb_priv1():
    """Guest G removes its device G2 and writes E; H leaves both for B, and the relay drops both items. H removes
    G, which makes the deviceRemove void, and no device keeps it. H writes F over E and leaves it, with E's
    header: F's item names the personRemove. Once that arrives, F is taken and wins."""
    R, H, G, B, c, g = mbase()
    G2 = R.new_device(G)
    take(R, [H, B], G2.id)
    s = R.sign(G, 'deviceRemove', device=G2.id)
    e = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H], s.id, e.id)
    R.leave(H, B)
    R.relay = []
    R.person_remove(H, G.person)
    f = R.edit(H, auth=c, item=7, fields=['a'])
    R.leave(H, B)
    but(R)
    R.names = {e.id: 'E', f.id: 'F'}
    print('  as written: H holds the deviceRemove: %s; F %s; the field shows %s' % (
        s.id in H.st, held(R, B, f), field(R, B, f)))


def mb_modded2():
    """G plants P; H and B take it. G removes its device G2; H leaves that for B, and the relay drops it. H removes
    G, cutting at P, and the deviceRemove is void and dropped. H puts the old value back with E, which names P.
    E's item names the personRemove; once that arrives, E is taken and wins."""
    R, H, G, B, c, g = mbase()
    o = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, B], o.id)
    p = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H, B], p.id)
    G2 = R.new_device(G)
    take(R, [H], G2.id)
    s = R.sign(G, 'deviceRemove', device=G2.id)
    take(R, [H], s.id)
    R.leave(H, B)
    R.relay = [it for it in R.relay if it.s != s.id]
    but(R)
    R.person_remove(H, G.person)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    R.leave(H, B)
    but(R)
    R.names = {o.id: 'O', p.id: 'P', e.id: 'E'}
    print('  as written: E %s; the field shows %s' % (held(R, B, e), field(R, B, e)))


def mb_wait():
    """Guest K removes its device K2 and writes E. H leaves K's statements and E for X, its other device, which
    lacks K's personAdd. The deviceRemove arrives first and waits for it. E's item names it, and a statement
    that waits is not held, so E waits too until the personAdd comes."""
    R, H, G, X, c, g = base(mail.MailRun)
    K = R.new_person(H)
    K2 = R.new_device(K)
    gk = R.sign(H, 'grant', col=c, person=K.person, level='edit').id
    dr = R.sign(K, 'deviceRemove', device=K2.id)
    take(R, [K], gk)
    e = R.edit(K, auth=gk, item=7, fields=['a'])
    take(R, [H], K.id, K2.id, dr.id, e.id)
    R.leave(H, X)
    xs, R.relay = R.relay, []
    for it in sorted(xs, key=lambda it: (it.s != dr.id, it.s == K.person)):
        a = held(R, X, e) if it.s == K.person else None
        R.arrive(it)
        if a:
            break
    print('  as written: before the personAdd: E %s; after it: X holds the deviceRemove: %s; E %s' % (
        a, dr.id in X.st, held(R, X, e)))


# ---- kept copies (copies.py)
def takep(R, d, *ids):
    """Take entries and fetch any missing payload from a device that holds it."""
    for i in ids:
        take(R, [d], i)
        if i in d.hd and i not in d.pl:
            h = next((x for x in R.devs if i in x.pl), None)
            if h is not None:
                R.step(d, 'e', i, full=True, giver=h)


def kc_local():
    """A and B belong to one guest. Each loses access with a different item. Neither receives the other's copy."""
    R, H, A, X, c, g = base(copies.CopyRun)
    B = R.new_device(A)
    for device, item in ((A, 7), (B, 8)):
        R.edit(device, auth=g, item=item, fields=['a'])
    take(R, [A, B], R.sign(H, 'revoke', grant=g, cuts={}).id)
    R.klaws()
    groups = [sorted(i for _, i in copies.merged(R.W, R.copies[d, c])[0]) for d in (A, B)]
    print('  items per device: %s; laws that failed: %s' % (groups, failed(R)))


def kc_losses():
    """On regrant A sees X1 over X0 and item 8. A purge names 7 and 8 before the second loss.
    Only the first copy has 7. Neither has 8. X1 hides X0 only while its payload is available."""
    for case in ('held', 'missing', 'merge_purge_union', 'merge_purge_common', 'show_seen', 'also_seen',
                 'rejoin_replaces', 'copy_live'):
        lab = under(()) if case in ('held', 'missing') else under((case,))
        R, H, A, X, c, g = base(copies.CopyRun)
        x0 = R.edit(H, auth=c, item=9, fields=['a'])
        takep(R, A, x0.id, R.edit(H, auth=c, item=7, fields=['a']).id)
        take(R, [A], R.sign(H, 'revoke', grant=g, cuts={}).id)
        g2 = R.sign(H, 'grant', col=c, person=A.person, level='edit').id
        take(R, [A], g2)
        x1 = R.edit(H, auth=c, item=9, fields=['a'])
        # The second copy erases 7's new payload in the app. The trace also tests that distinction.
        takep(R, A, x1.id, R.edit(H, auth=c, item=7, fields=['a']).id, R.edit(H, auth=c, item=8, fields=['a']).id)
        if case == 'missing':
            A.pl.remove(x1.id)
            lab = 'missing payload'
        take(R, [A], R.sign(H, 'purge', col=c, items=frozenset({7, 8})).id,
             R.sign(H, 'revoke', grant=g2, cuts={}).id)
        R.klaws()
        group = R.copies[A, c]
        items, show, _, _ = copies.merged(R.W, group)
        now, also, beside, what, _ = show[c, 9, 'a']
        print('  %s: copies %d, items %s, X1 wins %s, shows %s, X0 visible %s; laws that failed: %s' % (
            lab, len(group), sorted(i for _, i in items), now == x1.id, what, x0.id in also | beside, failed(R)))
    M.BREAK.clear()


def kc_cut():
    """A loses access with W's entry current. On regrant it learns a cut that excludes that entry.
    The first copy stays fixed. After the second loss the entry can only show beside the item."""
    for b in ((), ('merge_skip_cut',), ('merge_drop_shadowed',)):
        lab = under(b)
        R, H, A, X, c, g = base(copies.CopyRun)
        W, gw = guest(R, H, c, to=[A])
        e = R.edit(W, auth=gw, item=7, fields=['a'])
        takep(R, A, e.id)
        take(R, [A], R.sign(H, 'revoke', grant=g, cuts={}).id)
        g2 = R.sign(H, 'grant', col=c, person=A.person, level='edit').id
        take(R, [A], g2, R.sign(H, 'deviceCut', device=W.id, cuts={}).id,
             R.sign(H, 'revoke', grant=g2, cuts={}).id)
        R.klaws()
        group = R.copies[A, c]
        now, _, beside, _, _ = copies.merged(R.W, group)[1][c, 7, 'a']
        print('  %s: %d copies, E current %s, E beside %s; laws that failed: %s' % (
            lab, len(group), now == e.id, e.id in beside, failed(R)))
    M.BREAK.clear()


def kc_unlisted():
    """A's first copy has U's entry and deviceAdd. After regrant a removal omits U.
    The second copy keeps the void add beside the header instead of in its statements."""
    R, H, A, X, c, g = base(copies.CopyRun)
    W, gw = guest(R, H, c, to=[A])
    U = R.new_device(W)
    e = R.edit(U, auth=gw, item=7, fields=['a'])
    takep(R, A, U.id, e.id)
    take(R, [A], R.sign(H, 'revoke', grant=g, cuts={}).id)
    g2 = R.sign(H, 'grant', col=c, person=A.person, level='edit').id
    take(R, [A], g2, R.person_remove(H, W.person).id, R.sign(H, 'revoke', grant=g2, cuts={}).id)
    R.klaws()
    first, second = R.copies[A, c]
    _, show, _, kept = copies.merged(R.W, [first, second])
    print('  U counted then kept %s, E beside %s; laws that failed: %s' % (
        U.id in first.st - second.st and U.id in second.kept & kept, e.id in show[c, 7, 'a'][2], failed(R)))


def host_laws():
    """Host statements count even before their targets arrive (L2 via L23). A valid purge is taken (L15 via L24)."""
    for b in ((), ('host_dep',), ('refuse_purge',)):
        lab = under(b)
        R, H, A, X, c, g = base()
        other = R.sign(H, 'grant', col=c, person=A.person, level='view')
        revoke = R.sign(H, 'revoke', grant=other.id, cuts={})
        purge = R.sign(H, 'purge', col=c, items=frozenset({7}))
        take(R, [A], revoke.id, purge.id)
        print('  %s: revoke counts %s, purge held %s; laws that failed: %s' % (
            lab, revoke.id in A.view().cnt, purge.id in A.st, failed(R)))
    M.BREAK.clear()


def r9p():
    """G's new device G2 removes G's first device and writes E. Host device X takes E's header by id from H without
    G2's deviceAdd, so X cannot tell its writer, and hands it to reader B the same way (law 10 leaves such a
    header out). B then takes G2's deviceAdd. A payload for E, from H, waits until B holds G's deviceRemove. The
    payload_ungated break takes it immediately and violates L10."""
    for b in ((), ('payload_ungated',)):
        lab = under(b)
        R, H, G, X, c, g = base()
        B = R.new_person(H)
        take(R, [H, X, B], R.sign(H, 'grant', col=c, person=B.person, level='edit').id, B.id)
        G2 = R.new_device(G)
        dr = R.sign(G2, 'deviceRemove', device=G.id)
        e = R.edit(G2, auth=g, item=7, fields=['a'])
        take(R, [H], G2.id, dr.id)
        R.step(H, 'e', e.id, giver=G2, full=True)
        R.step(X, 'e', e.id, byid=True, giver=H)
        R.step(B, 'e', e.id, byid=True, giver=X)
        R.step(B, 's', G2.id)
        a = R.step(B, 'e', e.id, giver=H, full=True)
        R.step(B, 's', dr.id)
        z = R.step(B, 'e', e.id, giver=H, full=True) if a == 'wait' else a
        print('  %s: the payload from H before B holds the deviceRemove: %s; after: %s; laws that failed: %s' % (
            lab, a, z, ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def mb_r9d():
    """Guest G's new device G2 removes G's first device and writes E; H writes Y over E and leaves it for B, and
    the relay withholds the item with G2's deviceAdd alone. B writes Z over Y and leaves it for F, and the relay
    withholds the deviceRemove from F for a while; F leaves what it holds for G's first device. As written the
    header comes with its deviceAdd: B can tell E's writer and names the deviceRemove, so F waits, and takes E
    once it holds it. With add_apart, B names nobody for E, and F hands E to G's first device: L10."""
    for b in ((), ('add_apart',)):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        F = R.new_person(H)
        gf = R.sign(H, 'grant', col=c, person=F.person, level='edit').id
        take(R, [H, F], gf, F.id)
        take(R, [B], F.person, F.id, gf)        # B must know that F reads c, or it may hand F no header
        R.session(H, F)
        G2 = R.new_device(G)
        dr = R.sign(G2, 'deviceRemove', device=G.id)
        e = R.edit(G2, auth=g, item=7, fields=['a'])
        take(R, [H], G2.id, dr.id)
        R.step(H, 'e', e.id, giver=G2, full=True)
        y = R.edit(H, auth=c, item=7, fields=['a'])
        R.leave_entries(H, B, [y.id])
        but(R, G2.id)
        z = R.edit(B, item=7, fields=['a'])
        R.leave_entries(B, F, [z.id])
        a = dr.id in B.st and G2.id in B.st
        but(R, dr.id)
        R.leave_stmt(H, F, G2.id)
        but(R)
        f0 = e.id in F.hd
        R.leave(F, G)
        but(R)
        R.leave_stmt(H, F, dr.id)
        but(R)
        print('  %s: B holds G2\'s deviceAdd and the deviceRemove: %s; F holds E before the deviceRemove: %s, after: %s; '
              'G\'s first device holds E: %s; laws that failed: %s' % (lab, a, f0, e.id in F.hd, e.id in G.hd,
                                                                      ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def mb_r9m():
    """H leaves E for B, who takes it; B is restored from a backup made before, and the relay hands the same item
    over again. What B took of an item is B's and rolls back with it, so E is taken again."""
    R, H, G, B, c, g = mbase()
    bk = R.snap(B)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    it = R.leave_entries(H, B, [e.id])
    R.arrive(it)
    B = R.revive(B, bk)
    a = e.id in B.hd
    R.arrive(it)
    R.finish()
    print('  as written: after the restore B holds E: %s; after the item again: E %s' % (a, held(R, B, e)))


def mb_r9e():
    """H and B are backed up; H revokes G and a session hands B the revocation; H writes E and leaves it, naming
    the revocation. Both are restored onto themselves: no device holds the revocation any more, and E waits for
    good. M3 leaves that item out, and counts it."""
    R, H, G, B, c, g = mbase()
    bh, bb = R.snap(H), R.snap(B)
    rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    R.session(H, B)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    R.leave(H, B)
    H, B = R.revive(H, bh), R.revive(B, bb)
    R.finish()
    print('  as written: some device holds the revocation: %s; E %s; items left out of M3: %d' % (
        any(rv.id in d.st for d in R.devs), held(R, B, e),
        R.cnt['M3: an item waits for a removal that no device holds any more (law 27 leaves it out)']))


def mb_r10a():
    """G's device U removes G's first device and writes E; host H gets E's header by id, without U's deviceAdd, and
    leaves it for B: it cannot tell the writer, so the item names nobody for it and holds no payload. H then
    takes U's deviceAdd, the deviceRemove and E's payload. Delivered, the item gives B E's header and nothing
    more. The item_live break takes the payload from H's store as it is now: MI."""
    for b in ((), ('item_live',)):
        lab = under(b)
        R, H, G, B, c, g = mbase()
        U = R.new_device(R.new_device(G))
        d = R.sign(U, 'deviceRemove', device=G.id)
        e = R.edit(U, auth=g, item=7, fields=['a'])
        G.hd.add(e.id)
        t = R.rogue(G, g, item=7, fields=['b'], replaces=[e.id])
        R.give(H, t.id, G)
        it = R.leave_entries(H, B, [e.id])
        take(R, [B, H], U.id)
        take(R, [H], d.id)
        R.step(H, 'e', e.id, giver=U, full=True)
        R.arrive(it)
        print('  %s: B holds the payload: %s, the deviceRemove: %s; laws that failed: %s' % (
            lab, e.id in B.pl, d.id in B.st, ' '.join(sorted(R.fail)) or 'none'))
    M.BREAK.clear()


def mb_r10b():
    """G writes A and then B. X receives a cut-off naming A, so B falls outside it. After J supplies a cut-off
    naming B, redelivery must let X take B. Refusing an entry cannot mark it delivered."""
    R, H, G, X, c, g = base(mail.MailRun)
    take(R, [G], X.id)
    a = R.edit(G, auth=g, item=7, fields=['a'])
    b = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H, X], a.id)
    J = fresh(R, H)
    take(R, [J], a.id, b.id)
    p = R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda e: e.dev == G.id))
    q = R.sign(J, 'deviceCut', device=G.id, cuts=R.cuts(J, lambda e: e.dev == G.id))
    take(R, [X], p.id)
    it = R.leave_entries(G, X, [b.id])
    R.arrive(it)
    x = b.id in X.hd
    take(R, [X], q.id)
    R.arrive(it)
    R.finish()
    print('  as written: B taken after the first cut-off: %s; after the second: B %s' % (x, held(R, X, b)))


# ---- keys. H and X are host devices, G a guest with edit (grant g) on c
def guest(R, H, c, level='edit', to=()):
    """A new guest with a grant on c; its statements reach H's other devices and the devices `to`."""
    K = R.new_person(H)
    gk = R.sign(H, 'grant', col=c, person=K.person, level=level).id
    take(R, [d for d in R.devs if d is not K and not d.bad and (d.person == H.person or d in to)], K.person, K.id, gk)
    take(R, [K], gk)
    return K, gk


def keyname(R, k):
    return R.knames.setdefault(k, 'k%d' % len(R.knames)) if k is not None else '-'


def opens(R, P, e):
    return 'can open' if R.opens(P, e.gen) else 'cannot open'


def cells(R):
    """The table of four for one history: A (honest hand-over) and B (every byte), removed people and cut-off devices."""
    b = [set(), set()]
    for i, e in R.W.E.items():
        rem, cut = R.victims(i)
        b[0] |= {(i, P) for P, _ in rem if R.opens(P, e.gen)}
        b[1] |= {(i, d) for d, Q, _ in cut if R.opens(Q, e.gen)}
    return len(R.tabA['removed']), len(R.tabA['cut']), len(b[0]), len(b[1])


def ybase(cls=Run):
    R, H, G, X, c, g = base(cls)
    R.knames = {}
    keyname(R, R.W.ckey.get(c))
    return R, H, G, X, c, g


def kn(R, s):
    """The new keys of statement s, named."""
    return [keyname(R, k) for _, k, _ in s.kn]


KY4_OFF = ('KY4: not checked, no active device of the host holds every statement of the host that any device holds or a '
           'key names')


def failed(R):
    return ' '.join(sorted(R.fail)) or 'none'


def ky_1():
    """H revokes guest G; the revoke carries a new key k1. H, which holds it, writes E1 under k1: G cannot open it,
    whatever bytes reach G. X, which has not heard of the revoke, writes E2 under k0: G can open it (stated, no
    law)."""
    R, H, G, X, c, g = ybase()
    rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    e1 = R.edit(H, auth=c, item=7, fields=['a'])
    e2 = R.edit(X, auth=c, item=8, fields=['a'])
    print('  the revoke carries %s; E1 under %s: G %s; E2 under %s: G %s; laws that failed: %s' % (
        kn(R, rv), keyname(R, e1.gen), opens(R, G.person, e1), keyname(R, e2.gen), opens(R, G.person, e2), failed(R)))
    return R


def ky_2():
    """H revokes G (k1) while X revokes K (k2). X then takes H's revoke: k1 does not name X's revoke, and k2 does
    not name H's, so neither is open there: X writes nothing, the collection is read-only on X. The host enters
    the password on X, which makes k3 after both; X writes under k3; neither guest can open it."""
    R, H, G, X, c, g = ybase()
    K, gk = guest(R, H, c, to=[G])
    r1 = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    r2 = R.sign(X, 'revoke', grant=gk, cuts=R.cuts(X, lambda e: e.auth == gk))
    kn(R, r1), kn(R, r2)
    take(R, [X], r1.id)
    v = X.view()
    e = R.edit(X, auth=c, item=7, fields=['a'])
    rk = R.keycare(X)
    t = R.edit(X, auth=c, item=7, fields=['a'])
    print('  on X: k1 closed %s, k2 closed %s; X writes: %s; the host signs a rekey with %s after %d removals; X writes '
          'under %s: G %s, K %s; laws that failed: %s' % (
              r1.kn[0][:2] in v.kclosed, r2.kn[0][:2] in v.kclosed, 'nothing (read-only)' if e is None else 'something',
              kn(R, rk), len(rk.kn[0][2]), keyname(R, t.gen), opens(R, G.person, t), opens(R, K.person, t), failed(R)))
    return R


def ky_3():
    """H grants Q, a new reader, while X revokes G without having heard of Q. X writes E under the revoke's key k1,
    not sealed to Q. Q is offered E: it waits. The host enters the password on H, which holds both and every
    removal k1 names: a rekey seals k1 to Q. Q takes E, and every entry of the collection."""
    R, H, G, X, c, g = ybase()
    o = R.edit(H, auth=c, item=6, fields=['a'])
    take(R, [X, G], o.id)
    Q = R.new_person(H)
    gq = R.sign(H, 'grant', col=c, person=Q.person, level='view')
    take(R, [Q], gq.id, o.id)
    rv = R.sign(X, 'revoke', grant=g, cuts=R.cuts(X, lambda e: e.auth == g))
    kn(R, rv)
    e = R.edit(X, auth=c, item=7, fields=['a'])
    take(R, [Q], rv.id)
    a = R.step(Q, 'e', e.id, giver=X)
    take(R, [H], rv.id)
    rk = R.keycare(H)
    take(R, [Q], rk.id)
    b = R.step(Q, 'e', e.id, giver=X)
    allc = [i for i, x in R.W.E.items() if M.col_of(R.W, x) == c and x.honest]
    print('  offered E (under %s): %s; the repair seals %s to Q; then E: %s; Q holds %d of the %d honest entries; laws '
          'that failed: %s' % (keyname(R, e.gen), a, [keyname(R, k) for p, ks in rk.kb if p == Q.person for k in sorted(ks)],
                              b, sum(i in Q.hd for i in allc), len(allc), failed(R)))
    return R


def ky_4():
    """H revokes G, writes E under the new key, and grants G again: the grant seals to G every key H holds and may
    seal that is not yet sealed to G, and G opens what was written meanwhile."""
    R, H, G, X, c, g = ybase()
    kn(R, R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g)))
    e = R.edit(H, auth=c, item=7, fields=['a'])
    a = opens(R, G.person, e)
    g2 = R.sign(H, 'grant', col=c, person=G.person, level='edit')
    take(R, [G], *sorted(H.st - G.st, key=R.W.order.get))
    print('  E under %s: G %s; the new grant seals %s to G: G %s, and takes E: %s; laws that failed: %s' % (
        keyname(R, e.gen), a, sorted(keyname(R, k) for _, ks in g2.kb for k in ks), opens(R, G.person, e),
        R.give(G, e.id, H), failed(R)))
    return R


def ky_5():
    """H removes G, who reads c and d; B reads c; collection f nobody else reads. One personRemove: a new key for
    every collection that exists (three), and one keybox per remaining person (the host's with three keys, B's
    with one)."""
    R, H, G, X, c, g = ybase()
    d, f = R.sign(H, 'create').id, R.sign(H, 'create').id
    take(R, [G, X], d, f, R.sign(H, 'grant', col=d, person=G.person, level='view').id)
    B, gb = guest(R, H, c, to=[G])
    pr = R.person_remove(H, G.person)
    print('  the personRemove carries %d new keys and keyboxes for %s; laws that failed: %s' % (
        len(pr.kn), ', '.join('%s (%d keys)' % ('the host' if p == H.person else 'B' if p == B.person else '?', len(ks))
                              for p, ks in pr.kb), failed(R)))
    return R


def ky_6():
    """Edit taken away and view given. The app signs the new grant first, then the revoke. Every revoke makes a
    key: G keeps view, so it is sealed to G too."""
    R, H, G, X, c, g = ybase()
    gv = R.sign(H, 'grant', col=c, person=G.person, level='view')
    rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    e = R.edit(H, auth=c, item=7, fields=['a'])
    print('  the revoke carries %s, sealed to G: %s; E under %s: G %s; laws that failed: %s' % (
        kn(R, rv), any(p == G.person for p, _ in rv.kb), keyname(R, e.gen), opens(R, G.person, e), failed(R)))
    return R


def ky_7(mode=()):
    """H grants guest K the collection (the grant seals k0 to K) while X, which has not heard of it, removes K.
    Every personRemove makes a key for every collection: X writes E under it, and K cannot open E, whatever the
    taking rule: H, which lacks the removal, does not hold E's key either, so it cannot take E or hand it on.
    Once H holds the removal, k0 is closed there, and H writes under the removal's key."""
    M.MODE.clear()
    M.MODE.update(mode)
    R, H, G, X, c, g = ybase()
    K = R.new_person(H)
    take(R, [X, G], K.person, K.id)
    gk = R.sign(H, 'grant', col=c, person=K.person, level='view')
    take(R, [K], gk.id)
    pr = R.person_remove(X, K.person)
    kn(R, pr)
    e = R.edit(X, auth=c, item=7, fields=['a'])
    a = R.step(H, 'e', e.id, giver=X)
    b = R.step(K, 'e', e.id, giver=H) if e.id in H.hd else 'not offered'
    take(R, [H], pr.id)
    f = R.edit(H, auth=c, item=8, fields=['a'])
    lab = 'taking rule %s' % ('off' if 'taking_off' in mode else 'on')
    print('  %s: E under %s: K %s; H offered E: %s; K offered E by H: %s; then H writes under %s; laws that failed: %s' % (
        lab, keyname(R, e.gen), opens(R, K.person, e), a, b, keyname(R, f.gen) if f else '-', failed(R)))
    M.MODE.clear()
    return R


def ky_8(mode=()):
    """The host cuts G2, a lost device of guest G, who stays. No key is made: a secret is sealed per person. H
    writes E. Taking rule on: G, offered E by H, first takes the cut-off, and hands E to nobody it shows
    removed; G2 gets nothing. Off: G takes E without the cut-off and hands it to G2, which takes it and opens
    it."""
    M.MODE.clear()
    M.MODE.update(mode)
    R, H, G, X, c, g = ybase()
    G2 = R.new_device(G)
    take(R, [H, X], G2.id)
    cut = R.sign(H, 'deviceCut', device=G2.id, cuts=R.cuts(H, lambda e: e.dev == G2.id))
    e = R.edit(H, auth=c, item=7, fields=['a'])
    a = R.step(G, 'e', e.id, giver=H)
    if a != 'take':
        take(R, [G], cut.id)
        a = R.step(G, 'e', e.id, giver=H)
    gives = G.view().devs.get(G2.id, (0, False))[1]
    b = R.step(G2, 'e', e.id, giver=G) if gives else 'not given (G holds the cut-off)'
    lab = 'taking rule %s' % ('off' if 'taking_off' in mode else 'on')
    print('  %s: the cut-off carries %d keys; G takes E: %s; G2 offered E by G: %s, %s; laws that failed: %s' % (
        lab, len(cut.kn), a, b, opens(R, G.person, e), failed(R)))
    M.MODE.clear()
    return R


def ky_9():
    """Mailbox delivery as in ky_2 (H revokes G, X revokes B), and the host enters the password on X, which makes
    k3; the relay keeps X's rekey back from writer K. K holds both revokes and no open key: it writes nothing.
    X's change under k3, left for K, waits for the key. Nothing reaches G or B. Once the rekey arrives, K takes
    X's change and can write."""
    R, H, G, B, c, g = mbase()
    R.knames = {}
    keyname(R, R.W.ckey.get(c))
    X = next(d for d in R.devs if d.person == H.person and d is not H)
    R.hs = [H, X]
    K, gk = guest(R, H, c, to=[G, B])
    R.session(H, K)
    gb = next(j for j in H.st if R.W.S[j].kind == 'grant' and R.W.S[j].person == B.person)
    r1 = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    r2 = R.sign(X, 'revoke', grant=gb, cuts=R.cuts(X, lambda e: e.auth == gb))
    take(R, [X], r1.id)
    rk = R.keycare(X)
    for q in (r1, r2, rk):
        kn(R, q)
    e = R.edit(X, auth=c, item=7, fields=['a'])
    R.leave(X, K)
    R.leave_stmt(H, K, r1.id)
    but(R, rk.id)
    f = R.edit(K, auth=gk, item=8, fields=['a'])
    a = e.id in K.hd
    R.leave_stmt(X, K, rk.id)
    but(R)
    t = R.edit(K, auth=gk, item=8, fields=['a'])
    print('  X\'s change under %s; K without the rekey: holds it: %s, writes: %s; with the rekey: holds it: %s, writes '
          'under %s; G %s, B %s; laws that failed: %s' % (
              keyname(R, e.gen), a, 'nothing (read-only)' if f is None else 'something', e.id in K.hd,
              keyname(R, t.gen) if t else '-', opens(R, G.person, e), opens(R, B.person, e), failed(R)))
    return R


def ky_10():
    """X is backed up; X revokes K (k1); X is restored from the backup, without that revoke, and revokes G: its key
    k2 names no removal, and is sealed to K, who still has access by its state. H holds both: k1 does not name
    the second revoke, k2 not the first, so neither is open there; H writes nothing until the host enters the
    password and H makes k3 after both. A writer that holds only the second revoke writes under k2, which K can
    open: it had not heard of K's revoke."""
    R, H, G, X, c, g = ybase(mail.MailRun)
    K, gk = guest(R, H, c, to=[G])
    bk = R.snap(X)
    r1 = R.sign(X, 'revoke', grant=gk, cuts=R.cuts(X, lambda e: e.auth == gk))
    X = R.revive(X, bk)
    r2 = R.sign(X, 'revoke', grant=g, cuts=R.cuts(X, lambda e: e.auth == g))
    kn(R, r1), kn(R, r2)
    take(R, [H], r1.id, r2.id)
    v = H.view()
    e = R.edit(H, auth=c, item=7, fields=['a'])
    R.hs = [H, X]
    rk = R.keycare(H)
    t = R.edit(H, auth=c, item=7, fields=['a'])
    print('  the second revoke\'s key names %d removals and is sealed to K: %s; on H k1 closed %s, k2 closed %s; H writes: '
          '%s; then %s, and H writes under %s: G %s, K %s; laws that failed: %s' % (
              len(r2.kn[0][2]), any(p == K.person for p, _ in r2.kb), r1.kn[0][:2] in v.kclosed, r2.kn[0][:2] in v.kclosed,
              'nothing (read-only)' if e is None else 'something', kn(R, rk), keyname(R, t.gen), opens(R, G.person, t),
              opens(R, K.person, t), failed(R)))
    return R


def ky_11(b=()):
    """G's modified app writes F1 naming the key of collection d, which G also reads, and F2 naming a key nobody
    declared, then F3 after F2 in its chain. H is offered each: none is taken; X's chain goes on."""
    under(b)
    R, H, G, X, c, g = ybase()
    d = R.sign(H, 'create').id
    take(R, [G, X], d, R.sign(H, 'grant', col=d, person=G.person, level='edit').id)
    kd = R.W.ckey[d]
    f1 = R.rogue(G, g, item=7, fields=['a'], key=kd, prev=None)
    f2 = R.rogue(G, g, item=8, fields=['a'], key=R.W.newid(), prev=None)
    f3 = R.rogue(G, g, item=9, fields=['a'], key=R.W.ckey[c], prev=f2.id)
    x = R.edit(X, auth=c, item=6, fields=['a'])
    print('  H offered F1 (the key of d): %s; F2 (a key nobody declared): %s; F3 (its key, after F2): %s; X\'s entry: %s; '
          'laws that failed: %s' % (R.step(H, 'e', f1.id, giver=G), R.step(H, 'e', f2.id, giver=G),
                                    R.step(H, 'e', f3.id, giver=G), R.give(H, x.id, X), failed(R)))
    return R


def ky_12():
    """G holds two grants on c, edit and view. H revokes the edit grant while X revokes the view grant, each seeing
    the other grant live, so each key is sealed to G. A writer that holds both revokes has neither key open
    (each names no removal), writes nothing until the host enters the password, and then writes under a key that
    names both and is not sealed to G. A writer that holds one revoke writes under its key, which G opens: by
    what it holds, G still reads."""
    R, H, G, X, c, g = ybase()
    gv = R.sign(H, 'grant', col=c, person=G.person, level='view')
    take(R, [X, G], gv.id)
    r1 = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    r2 = R.sign(X, 'revoke', grant=gv.id, cuts=R.cuts(X, lambda e: e.auth == gv.id))
    kn(R, r1), kn(R, r2)
    e1 = R.edit(X, auth=c, item=6, fields=['a'])
    take(R, [H], r2.id)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    rk = R.keycare(H)
    t = R.edit(H, auth=c, item=7, fields=['a'])
    print('  both keys sealed to G: %s; X (one revoke) writes under %s: G %s; H (both) writes: %s; then under %s: G %s; '
          'laws that failed: %s' % (
              all(any(p == G.person for p, _ in q.kb) for q in (r1, r2)), keyname(R, e1.gen), opens(R, G.person, e1),
              'nothing (read-only)' if e is None else 'something', kn(R, rk), opens(R, G.person, t), failed(R)))
    return R


# Key repair with withheld grants, membership and removals.
def rounds(R, devs, n=10):
    """The host enters the password on each host device, n times over, while the relay keeps the withheld statement
    back: how many keys and keyboxes that makes."""
    made = boxes = 0
    for _ in range(n):
        for d in devs:
            rk = R.keycare(d)
            if rk is not None:
                made += len(rk.kn)
                boxes += len(rk.kb)
                for o in devs:
                    if o is not d:
                        take(R, [o], rk.id)
    return made, boxes


def loop_grant():
    """H grants Q c; the relay keeps the grant from X. H revokes B: its key names nothing, is sealed to Q, and X
    takes it. X lacks Q's grant. Before, X closed the key (sealed to someone without access), made a new one, H
    repaired it to Q, without end. Now no rule reads who has access: the key is open on X."""
    R, H, G, X, c, g = ybase()
    B, gb = guest(R, H, c, to=[G])
    Q = R.new_person(H)
    take(R, [X], Q.person, Q.id)
    gq = R.sign(H, 'grant', col=c, person=Q.person, level='view')
    rv = R.sign(H, 'revoke', grant=gb, cuts={})
    take(R, [X], rv.id)
    made, boxes = rounds(R, [H, X])
    print('  ten rounds of the password on both host devices: %d keys made, %d keyboxes; laws that failed: %s' % (
        made, boxes, failed(R)))
    return R


def loop_add():
    """H adds Q and grants c; X gets the grant, the relay keeps Q's personAdd back."""
    R, H, G, X, c, g = ybase()
    Q = R.new_person(H)
    gq = R.sign(H, 'grant', col=c, person=Q.person, level='view')
    take(R, [X], gq.id)
    made, boxes = rounds(R, [H, X])
    print('  X holds the grant, not the personAdd; ten rounds: %d keys made, %d keyboxes; laws that failed: %s' % (
        made, boxes, failed(R)))
    return R


def loop_cross():
    """H grants A, X grants B, each kept from the other; H revokes Y."""
    R, H, G, X, c, g = ybase()
    A, B = R.new_person(H), R.new_person(X)
    take(R, [X], A.person, A.id)
    take(R, [H], B.person, B.id)
    ga = R.sign(H, 'grant', col=c, person=A.person, level='view')
    gb = R.sign(X, 'grant', col=c, person=B.person, level='view')
    rv = R.sign(H, 'revoke', grant=g, cuts={})
    take(R, [X], rv.id)
    made, boxes = rounds(R, [H, X])
    print('  the grants crosswise withheld; ten rounds: %d keys made, %d keyboxes; KY5 bound: %d; laws that failed: %s' % (
        made, boxes, len(R.rems(set(R.W.S), c)) * 2, failed(R)))
    return R


def loop_removal(b=()):
    """X revokes P (k1), then Q (k2, after P's revoke). The relay keeps P's revoke from H, which takes Q's: H holds
    k2, and by its state P still reads. Repair would seal k2 to P; the sealing rule forbids it, since H does not
    hold the removal k2 names. Break seal_unheld: H seals it, and P opens what X writes under k2 (KY2)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    R.knames = {}
    P, gp = guest(R, H, c, to=[G])
    rp = R.sign(X, 'revoke', grant=gp, cuts={})
    rq = R.sign(X, 'revoke', grant=g, cuts={})
    take(R, [H], rq.id)
    made, boxes = rounds(R, [H])
    e = R.edit(X, auth=c, item=7, fields=['a'])
    R.ky2end()
    print('  %s: H holds k2: %s; ten rounds on H: %d keys, %d keyboxes; k2 sealed to P: %s; X writes under it: P %s; '
          'laws that failed: %s' % (lab, rq.kn[0][:2] in H.view().held, made, boxes,
                                    R.opens(P.person, rq.kn[0][1]), opens(R, P.person, e), failed(R)))
    M.BREAK.clear()
    return R


# Headers whose key the receiver lacks.
def lacking(cls=Run):
    """H grants Q view while X, which has not heard of it, revokes B: X's key k1 is not sealed to Q. Writer W takes the
    revoke. Returns the run and its parts; the repair that would seal k1 to Q is the host's to sign later."""
    R, H, W, X, c, g = ybase(cls)
    B, gb = guest(R, H, c, to=[W])
    Q = R.new_person(H)
    gq = R.sign(H, 'grant', col=c, person=Q.person, level='view')
    take(R, [Q], gq.id)
    take(R, [W, X], Q.person, Q.id)                  # so that givers may give to Q
    r1 = R.sign(X, 'revoke', grant=gb, cuts={})
    take(R, [W, Q], r1.id)
    kn(R, r1)
    return R, H, W, X, Q, c, g, r1


def opaque_data():
    """H writes A under k0. W replaces A with B under k1 and then B with C under k2. Q has k2 but lacks k1 and
    cannot take B, the predecessor of C. Q shows A until the host supplies k1 and Q can take B and C. C waits
    for its predecessor, independently of the key used to encrypt it."""
    R, H, W, X, Q, c, g, r1 = lacking()
    a = R.edit(H, auth=c, item=7, fields=['a'], time=100)
    take(R, [W, Q], a.id)
    b = R.edit(W, auth=g, item=7, fields=['a'], time=2)
    take(R, [H], r1.id)
    K, gk = guest(R, H, c, to=[W, Q])
    r2 = R.sign(H, 'revoke', grant=gk, cuts={})
    take(R, [W, Q], r2.id)
    cc = R.edit(W, auth=g, item=7, fields=['a'], time=3)
    R.names = {a.id: 'A', b.id: 'B', cc.id: 'C'}
    x = R.step(Q, 'e', cc.id, giver=W)
    f0 = field(R, Q, a)
    rk = R.keycare(H)
    take(R, [Q], rk.id)
    y = [R.step(Q, 'e', i, giver=W) for i in (b.id, cc.id)]
    print('  Q offered C: %s, shows %s; after the repair: B, then C: %s, shows %s; laws that failed: %s' % (
        x, f0, y, field(R, Q, a), failed(R)))
    return R


def opaque_two():
    """In the setting of `lacking`, W's device writes P (fields a and b) under k1. H takes the revoke and revokes
    another reader: k2 names it and is sealed to Q and W. W's second device, on its own chain, writes E (field
    b) under k2 over P. Q is offered E. E is taken with its own key, and the next entry of its chain; P is not
    kept, and is an entry Q lacks. H's chain goes on."""
    R, H, W, X, Q, c, g, r1 = lacking()
    W2 = R.new_device(W)
    take(R, [H, X, Q], W2.id)
    p = R.edit(W, auth=g, item=7, fields=['a', 'b'])
    take(R, [W2, H], p.id)
    K, gk = guest(R, H, c, to=[W, W2, Q])
    r2 = R.sign(H, 'revoke', grant=gk, cuts={})
    take(R, [W2, Q], r2.id)
    kn(R, r2)
    e = R.edit(W2, auth=g, item=7, fields=['b'])
    e2 = R.edit(W2, auth=g, item=8, fields=['a'])
    x = R.edit(H, auth=c, item=9, fields=['a'])
    print('  P under %s, E under %s; Q offered E: %s, the next of its chain: %s; H\'s entry: %s; laws that failed: %s' % (
        keyname(R, p.gen), keyname(R, e.gen), R.step(Q, 'e', e.id, giver=W2), R.step(Q, 'e', e2.id, giver=W2),
        R.step(Q, 'e', x.id, giver=H), failed(R)))
    return R


def opaque_keys():
    """G's modified app writes P under k1, which Q lacks, with a clock far ahead, and T under k0 over P. Q is
    offered T. T is taken, P is not kept."""
    R, H, W, X, Q, c, g, r1 = lacking()
    p = R.rogue(W, g, item=7, fields=['a'], key=r1.kn[0][1], time=MAXT)
    t = R.rogue(W, g, item=7, fields=['b'], key=R.W.ckey[c], replaces=[p.id], prev=None)
    print('  Q offered T: %s; laws that failed: %s' % (R.step(Q, 'e', t.id, giver=W), failed(R)))
    return R


def opaque_other():
    """A reads c and d, B only c. A's modified app writes P in c (clock far ahead), Q under d's key naming P, and E
    in c with prev P naming Q. B takes P, is offered E. E is taken; Q, of a collection B cannot read, does not
    travel to B, which lacks it."""
    R, H, A, X, c, g = ybase()
    d = R.sign(H, 'create').id
    take(R, [A, X], d, R.sign(H, 'grant', col=d, person=A.person, level='edit').id)
    B, gb = guest(R, H, c, to=[A])
    p = R.rogue(A, g, item=7, fields=['a'], time=MAXT)
    q = R.rogue(A, g, item=7, fields=['a'], key=R.W.ckey[d], replaces=[p.id], prev=None)
    e = R.rogue(A, g, item=7, fields=['a'], time=1, prev=p.id, replaces=[q.id])
    take(R, [B], p.id)
    print('  B offered E: %s; laws that failed: %s' % (R.step(B, 'e', e.id, giver=A), failed(R)))
    return R


def opaque_model():
    """H writes O. G's modified app writes P under an undeclared key, naming O, then T under the collection key,
    naming P. X takes T but lacks P and cannot establish that T replaces O. O's later clock wins."""
    R, H, G, X, c, g = ybase()
    o = R.edit(H, auth=c, item=7, fields=['a'], time=100)
    take(R, [G, X], o.id)
    p = R.rogue(G, g, item=7, fields=['a'], key=R.W.newid(), replaces=[o.id])
    t = R.rogue(G, g, item=7, fields=['a'], time=2, replaces=[p.id], prev=None)
    R.names = {o.id: 'O', t.id: 'T'}
    print('  X offered T: %s; the field shows %s; laws that failed: %s' % (R.step(X, 'e', t.id, giver=G), field(R, X, o),
                                                                       failed(R)))
    return R


# Cross-collection references and revocation.
def foreign_block(b=()):
    """G edits c and d; K reads only c. G writes P in d, and its modified app writes T in c naming P in replaces. H
    takes T and P, writes the correction F over T, then U on another item. K takes F and U with their own keys;
    P is of a collection K cannot read, so it does not travel to K, and K lacks it. F wins on K. After
    everything is delivered, the readers of c agree. With wait_header_key: F waits for P's key for good, U
    behind it, and the readers end apart (C1, C3). The item's other fields b and c, set by H's O before, show O
    on K (P, which K lacks, has no effect there). H writes b: it names only what it holds for b, O, not P; K
    shows it. Naming nothing in d changes nothing there: P keeps its answer, its winner and its payload."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    K, q = guest(R, H, c, to=[G])
    d = R.sign(H, 'create').id
    gd = R.sign(H, 'grant', col=d, person=G.person, level='edit').id
    take(R, [G, X], d, gd)
    o = R.edit(H, auth=c, item=7, fields=['a', 'b', 'c'], time=1)
    take(R, [G, K], o.id)
    p = R.edit(G, auth=gd, item=9, fields=['a'])
    t = R.rogue(G, g, item=7, fields=['a'], replaces=[p.id], time=MAXT)
    R.give(H, t.id, G)
    f = R.edit(H, auth=c, item=7, fields=['a'])
    u = R.edit(H, auth=c, item=8, fields=['a'])
    R.names = {t.id: 'T', f.id: 'F'}
    a = [R.give(K, i, H) for i in (f.id, u.id)]
    shows = field(R, K, f)
    R.hs = [H, X]
    R.settle()
    R.converge()
    fb = field(R, K, f, 'b')
    vh = H.view()
    d0 = (vh.est.get(p.id), vh.win.get((d, 9, 'a')), p.id in H.pl)
    wb = R.edit(H, auth=c, item=7, fields=['b'])
    R.names[wb.id], R.names[o.id] = 'B', 'O'
    R.give(K, wb.id, H)
    H.erase()
    vh = H.view()
    d1 = (vh.est.get(p.id), vh.win.get((d, 9, 'a')), p.id in H.pl)
    print('  %s: K offered F and U: %s; K holds P: %s; field a shows %s, field b %s; H writes b, naming P: %s; on K b '
          '%s, c %s; in d nothing changed: %s; laws and checks that failed: %s' % (
              lab, a, p.id in K.hd, shows, fb.split()[0], p.id in wb.replaces, field(R, K, f, 'b'),
              field(R, K, f, 'c').split()[0], d0 == d1, failed(R)))
    M.BREAK.clear()
    return R


def foreign_data():
    """G's modified app plants P (a URL) in c; H, X and B take it. G writes Q in d and T in c naming P and Q; only
    H gets T and Q. H corrects with F over T. X removes G, cutting G's chain at P. B, which reads only c, takes
    F and lacks Q: F wins on B, and P does not stay current."""
    R, H, G, X, c, g = ybase()
    B, q = guest(R, H, c, to=[G])
    d = R.sign(H, 'create').id
    gd = R.sign(H, 'grant', col=d, person=G.person, level='edit').id
    take(R, [G, X], d, gd)
    p = R.rogue(G, g, item=7, fields=['a'], time=MAXT)
    take(R, [H, X, B], p.id)
    qq = R.rogue(G, gd, item=9, fields=['a'])
    t = R.rogue(G, g, item=7, fields=['b'], replaces=[p.id, qq.id])
    R.give(H, t.id, G)
    f = R.edit(H, auth=c, item=7, fields=['a'])
    pr = R.person_remove(X, G.person)
    take(R, [H, B], pr.id)
    R.names = {p.id: 'P', f.id: 'F'}
    print('  B offered F: %s; B holds Q: %s; field a on B shows %s, on H %s; laws that failed: %s' % (
        R.give(B, f.id, H), qq.id in B.hd, field(R, B, f), field(R, H, f), failed(R)))
    return R


def revoke_exact():
    """H revokes G's grant g; writer X takes it. H grants G again (g2), then revokes g2; X takes that revoke, not
    g2. X writes E under the open key. G is shut out by what X held (a grant whose revoke the writer held
    exempts nobody), and G cannot open E (law 38). With a hidden grant, X grants G g3, kept from H; H revokes g (as
    before) and writes E2: G has a grant of which H held neither the grant nor a revoke, so G is no victim, and
    X, which holds g3 and the revoke, may seal the key to G."""
    R, H, G, X, c, g = ybase()
    r1 = R.sign(H, 'revoke', grant=g, cuts={})
    take(R, [X], r1.id)
    g2 = R.sign(H, 'grant', col=c, person=G.person, level='edit')
    r2 = R.sign(H, 'revoke', grant=g2.id, cuts={})
    take(R, [X], r2.id)
    e = R.edit(X, auth=c, item=7, fields=['a'])
    v = R.victims(e.id)
    a = (G.person in [P for P, _ in v[0]], opens(R, G.person, e))
    R2, H2, G2, X2, c2, g0 = ybase()
    g3 = R2.sign(X2, 'grant', col=c2, person=G2.person, level='view')
    r3 = R2.sign(H2, 'revoke', grant=g0, cuts={})
    e2 = R2.edit(H2, auth=c2, item=7, fields=['a'])
    take(R2, [X2], r3.id)
    rk = R2.keycare(X2)
    b = (G2.person in [P for P, _ in R2.victims(e2.id)[0]], opens(R2, G2.person, e2))
    print('  revoked grant: G a victim: %s, G %s; hidden grant: G a victim: %s, G %s; laws that failed: %s, %s' % (
        a[0], a[1], b[0], b[1], failed(R), failed(R2)))
    return R


def restore_rekeys():
    """H revokes G, X revokes K; H takes both and holds no open key. H is backed up, the host enters the password,
    H makes a key; H is restored from the backup and makes another, five times. Each time H held no open key
    (law 41, KY5, holds); the keys exceed the product of removals and devices."""
    R, H, G, X, c, g = ybase(mail.MailRun)
    R.hs = [H, X]
    K, q = guest(R, H, c, to=[G])
    R.sign(H, 'revoke', grant=g, cuts={})
    b = R.sign(X, 'revoke', grant=q, cuts={})
    take(R, [H], b.id)
    snap = R.snap(H)
    for _ in range(5):
        R.keycare(H)
        H = R.revive(H, snap)
    R.hs = [H, X]
    R.settle()
    n = sum(len(s.kn) for s in R.W.S.values() if s.kind == 'rekey')
    print('  keys made by rekey: %d (removals times devices: %d); laws that failed: %s' % (
        n, len(R.rems(set(R.W.S), c)) * 2, failed(R)))
    return R


# ---- asking again, a personRemove that does not fit
def retry_keyed():
    """H writes A (clock 100). In the setting of `lacking`, W writes B under k1 over A (clock 2); W's second device
    writes E under k2 over B (clock 3). A host device that never had B cuts W's first device with nothing
    inside: B is void. Q takes E without B; S, which reads c and holds every key, takes E from Q, which cannot
    give B. E names B, which they lack, so by what they hold E has not seen A, and A's later clock wins: both
    show A, a value that E replaced (both devices can determine a value). The host repairs Q; both ask again for
    B, and both show E."""
    R, H, W, X, Q, c, g, r1 = lacking()
    S, gs = guest(R, H, c, to=[W, Q, X])
    take(R, [S], r1.id)
    W2 = R.new_device(W)
    take(R, [H, X, Q, S], W2.id)
    a = R.edit(H, auth=c, item=7, fields=['a'], time=100)
    take(R, [W, W2, Q, S], a.id)
    bb = R.edit(W, auth=g, item=7, fields=['a'], time=2)
    take(R, [W2, H], bb.id)
    K, gk = guest(R, H, c, to=[W, W2, Q, S])
    r2 = R.sign(H, 'revoke', grant=gk, cuts={})
    take(R, [W2, Q, S], r2.id)
    e = R.edit(W2, auth=g, item=7, fields=['a'], time=3)
    cut = R.sign(X, 'deviceCut', device=W.id, cuts={})
    take(R, [H, Q, S, W2], cut.id)
    R.names = {a.id: 'A', bb.id: 'B', e.id: 'E'}
    R.step(Q, 'e', e.id, giver=W2)
    R.step(S, 'e', e.id, giver=Q)
    s0 = (field(R, Q, a), field(R, S, a))
    take(R, [Q], R.keycare(H).id)
    n = R.retry(Q) + R.retry(S)
    print('  Q and S lack B: %s, %s; after the repair and asking again (%d taken): %s, %s; laws that failed: %s' % (
        s0[0], s0[1], n, field(R, Q, a), field(R, S, a), failed(R)))
    return R


def remove_overflow():
    """H removes G; the personRemove does not fit and leaves the declarations for d and f to a rekey. Every
    personRemove closes the old keys of every collection: d and f are read-only on X until the rekey. G can open
    none of the new keys, nor what is written under them."""
    R, H, G, X, c, g = ybase()
    d, f = R.sign(H, 'create').id, R.sign(H, 'create').id
    take(R, [G, X], d, f, R.sign(H, 'grant', col=d, person=G.person, level='edit').id)
    pr = R.person_remove(H, G.person, overflow={d, f})
    take(R, [X], pr.id)
    ro = [R.edit(X, auth=k, item=7, fields=['a']) is None for k in (c, d, f)]
    rk = R.keycare(H)
    take(R, [X], rk.id)
    es = [R.edit(X, auth=k, item=7, fields=['a']) for k in (c, d, f)]
    print('  the personRemove declares %d keys, the rekey %d; X read-only in c, d, f before the rekey: %s; after, G opens: '
          '%s; laws that failed: %s' % (len(pr.kn), len(rk.kn), ro, [opens(R, G.person, e) for e in es], failed(R)))
    return R


def whole_local(b=()):
    """X holds G's entry E. G's other device U writes P, then Z. The host cuts G's first device naming Z, of U's
    chain; a modified giver hands X P and Z by id and keeps U's deviceAdd back. As written, X cannot judge P, so
    Z is not whole; Z, of another chain, is left out of the test, the cut-off names nothing of G's chain, and E
    is void. Break global_whole (judging P by every statement ever signed): Z whole."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    e = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [X], e.id)
    U = R.new_device(G)
    p = R.edit(U, auth=g, item=8, fields=['a'])
    z = R.edit(U, auth=g, item=8, fields=['a'])
    r = R.sign(H, 'deviceCut', device=G.id, cuts={(G.id, g): frozenset({z.id})})
    take(R, [X], r.id)
    for q in (p, z):
        R.step(X, 'e', q.id, byid=True, giver=U)
    print('  %s: X holds U\'s deviceAdd: %s; Z whole: %s; E %s; laws that failed: %s' % (
        lab, U.id in X.st, z.id in X.view().wh, N[X.view().est[e.id]], failed(R)))
    M.BREAK.clear()
    return R


# ---- a field with no entry, stuffed names, a cut-off naming another chain, an auth the device lacks
def purge_asks(b=()):
    """G's modified app names 90 ids nobody signed in three entries of item 7; X holds them and asks for 90
    headers. H deletes item 7 for good: X asks for none. G writes 30 more at item 7, and H removes G: still
    none. Break ask_purged: 120 for good."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    ts = [R.rogue(G, g, item=7, fields=['b'], replaces=[R.W.newid() for _ in range(30)]) for _ in range(3)]
    for t in ts:
        R.give(X, t.id, G)
    n0 = len(R.asked(X))
    take(R, [X, G], R.sign(H, 'purge', col=c, items=frozenset({7})).id)
    n1 = len(R.asked(X))
    t = R.rogue(G, g, item=7, fields=['b'], replaces=[R.W.newid() for _ in range(30)])
    R.give(X, t.id, G)
    n2 = len(R.asked(X))
    take(R, [X], R.person_remove(H, G.person).id)
    print('  %s: X asks for %d headers; after the purge %d; after 30 more %d; after G\'s removal %d; laws that failed: '
          '%s' % (lab, n0, n1, n2, len(R.asked(X)), failed(R)))
    M.BREAK.clear()
    return R


def foreign_named_cut(b=(), late=True):
    """As `whole_local`, then the host removes G, keeping G's first deviceAdd and naming E for G's chain; U's
    deviceAdd arrives after the removal (late) or before. A held named entry of another chain is ignored for
    completeness, so in both orders E's answer does not change with U's deviceAdd (laws 3 and 8 hold). Break
    foreign_named_whole: law 3 notices, in both orders."""
    lab = under(b) + (", U's deviceAdd late" if late else ", U's deviceAdd early")
    R = quiet(whole_local, ())
    M.BREAK.update(x for x in b)
    H, G, X, U = R.devs[:4]
    e = next(iter(R.W.E.values()))
    if not late:
        R.step(X, 's', U.id)
    a0 = N[X.view().est[e.id]]
    r = R.sign(H, 'personRemove', person=G.person, last=frozenset({G.id}), cuts={(G.id, e.auth): frozenset({e.id})})
    take(R, [X], r.id)
    a1 = N[X.view().est[e.id]]
    if late:
        R.step(X, 's', U.id)
    print('  %s: E %s, after the removal %s, at the end %s; laws that failed: %s' % (
        lab, a0, a1, N[X.view().est[e.id]], failed(R)))
    M.BREAK.clear()
    return R


def auth_unheld(b=()):
    """H grants G a second edit grant q, which X does not hold. G writes P under q; T, under g, names P. G's
    modified app hands X T, then P by id, and keeps q back. P's collection, read off q, cannot be told on X, so
    P is not kept (break auth_global: the model read q from the whole history and kept P)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    q = R.sign(H, 'grant', col=c, person=G.person, level='edit')
    take(R, [G], q.id)
    p = R.edit(G, auth=q.id, item=7, fields=['a'])
    t = R.rogue(G, g, item=7, fields=['b'], replaces=[p.id])
    M.BREAK.add('no_bring')                      # a modified giver: T, then P by id, and q kept back
    R.step(X, 'e', t.id, giver=G)
    M.BREAK.discard('no_bring')
    R.step(X, 'e', p.id, byid=True, giver=G)
    print('  %s: X holds q: %s; P kept: %s; laws that failed: %s' % (lab, q.id in X.st, p.id in X.hd, failed(R)))
    M.BREAK.clear()
    return R


# ---- whom a device asks, the host's keybox, a repeated declaration
def ask_former(b=()):
    """In the setting of `lacking`, W's device writes B under k1 (URL a, password b, the trash t). Q takes a later
    entry that names B, and lacks B. The only devices left that hold B are W's, and W is removed or revoked by the time Q asks. Q holds every key after the host's repair. As written
    Q asks W's devices, which a grant of c names: W hands B over. B is void by then (W's removal or revoke
    leaves it outside), so t, which only B sets, stays absent; "has seen" now holds B. Break ask_readers_only: Q
    asks only people who read c by its state, none of whom holds B. Break ask_any_giver: Q also asks Z, who never read c (law 40)."""
    lab = under(b)
    out = []
    for case in ('cutoffs', 'data', 'privacy', 'model'):
        R, H, W, X, Q, c, g, r1 = lacking()
        W2 = R.new_device(W)
        take(R, [H, X, Q], W2.id)
        Z = R.new_person(H)                        # someone who never read c, whom Q knows
        take(R, [Q], Z.person, Z.id)
        gq = next(j for j in Q.st if R.W.S[j].kind == 'grant' and R.W.S[j].person == Q.person)
        take(R, [W, W2], gq)                       # W's devices know Q reads c
        bb = R.edit(W, auth=g, item=7, fields=['a', 'b', 't'], time=2)
        if case != 'data':
            R.give(W2, bb.id, W)
        take(R, [H], r1.id)
        if case in ('data', 'model'):
            R.give(H, bb.id, W)                    # only W's devices and H hold B
        K, gk = guest(R, H, c, to=[W, W2, Q])
        r2 = R.sign(H, 'revoke', grant=gk, cuts={})
        take(R, [W, W2, Q], r2.id)
        take(R, [X], *sorted(H.st - X.st, key=R.W.order.get))     # X now holds Q's grant
        if case == 'data':                         # H writes C over B; X, which never had B, revokes W from nothing
            e = R.edit(H, auth=c, item=7, fields=['a', 'b'], time=3)
            R.step(Q, 'e', e.id, giver=H)
            R.devs.remove(H)                       # H is lost
            R.step(X, 'e', e.id, giver=Q)
            rm = R.sign(X, 'revoke', grant=g, cuts={})
        else:                                      # W's second device writes E, its first entry, over B
            e = R.edit(W2, auth=g, item=7, fields=['a', 'b'], time=3)
            R.step(Q, 'e', e.id, giver=W2)
            if case == 'cutoffs':                  # Q relays E to H; H removes W, naming E, leaving W's first chain out
                R.step(H, 'e', e.id, giver=Q)
                rm = R.person_remove(H, W.person)
            elif case == 'privacy':                # H revokes W's grant, holding neither B nor E
                rm = R.sign(H, 'revoke', grant=g, cuts={})
            else:                                  # X removes W; then H, which holds B, is lost
                rm = R.person_remove(X, W.person)
        take(R, [d for d in R.devs if d is not Q and d.person != H.person] + [Q] +
             [d for d in R.devs if d.person == H.person], rm.id)
        hd = X if case in ('data', 'model') else H
        take(R, [Q], R.keycare(hd).id)
        if case == 'model':
            R.devs.remove(H)
        b0 = field(R, Q, e, 't').split()[0]
        holders = sorted('W' if d is W else 'W2' if d is W2 else 'H' if d is H else '?' for d in R.devs if bb.id in d.hd)
        n = R.retry(Q)
        out.append('%s: B held by %s; t %s, asked again %d, then B held: %s, t %s' % (
            case, '+'.join(holders), b0, n, bb.id in Q.hd, field(R, Q, e, 't').split()[0]))
    print('  %s: %s; laws that failed: %s' % (lab, '; '.join(out), failed(R)))
    M.BREAK.clear()
    return R


def host_box(b=()):
    """H revokes G with a cut-off so large that the revoke leaves the keyboxes of other readers to a rekey
    (`defer`). As written it carries its key K and the host's keybox. X takes it; H is lost before its rekey.
    The host enters the password on X, which holds K and repairs B's box: every reader holds every key (law 40).
    Break defer_host_box: the revoke carries K and no keybox; nobody can ever hold K, X makes another key, and K
    stays declared for good (laws 40 and 42)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    B, gb = guest(R, H, c, level='view', to=[G])
    rv = R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g), defer=True)
    k = rv.kn[0][:2]
    take(R, [X, B, G], rv.id)
    R.devs.remove(H)
    R.hs = [X, X]
    a = k in X.view().held
    rk = R.keycare(X)
    R.settle()
    R.kyend()
    print('  %s: X holds K: %s; the password on X: %s; B holds K: %s; laws that failed: %s' % (
        lab, a, ('a rekey with %d new keys, %d keyboxes' % (len(rk.kn), len(rk.kb))) if rk else 'nothing to sign',
        k in B.view().held, failed(R)))
    M.BREAK.clear()
    return R


def repeat_decl(b=()):
    """H revokes G: the revoke R declares K. A modified app on a host device signs a rekey S that repeats K's
    declaration. A device that reads R, then S, and one that reads S, then R, hold the same statements: K is
    open on both (law 1). Break decl_last (the declaring statement is the last one read): K is closed in one
    order."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    rv = R.sign(H, 'revoke', grant=g, cuts={})
    k = rv.kn[0]
    Hm = R.new_device(H)
    Hm.bad = True
    sv = R.sign(Hm, 'rekey', kn=(k,), kb=())
    take(R, [X], rv.id, sv.id)
    rest = sorted(j for j in X.st if j not in (rv.id, sv.id))

    def opn(order):
        return k[:2] not in M.keys(R.W, M.state(R.W, X.st), rest + order, X.person).kclosed
    print('  %s: K open, R read last: %s, S read last: %s; laws that failed: %s' % (
        lab, opn([sv.id, rv.id]), opn([rv.id, sv.id]), failed(R)))
    M.BREAK.clear()
    return R


def grant_old_key(b=()):
    """H writes E under k0; H revokes G (k1; k0 closed). H grants Q, a new reader: the grant seals k0 and k1 to Q,
    and Q takes E. Break grant_newest_only: the grant seals k1 only; Q cannot take E until a rekey (law 42)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    e = R.edit(H, auth=c, item=7, fields=['a'])
    R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
    Q, gq = guest(R, H, c, level='view')
    a = R.step(Q, 'e', e.id, giver=H)
    rk = R.keycare(H)
    if rk is not None:
        take(R, [Q], rk.id)
    print('  %s: the grant seals %d keys; Q offered E: %s; after the password: %s; laws that failed: %s' % (
        lab, sum(len(ks) for _, ks in R.W.S[gq].kb), a, R.step(Q, 'e', e.id, giver=H) if a != 'take' else 'held',
        failed(R)))
    M.BREAK.clear()
    return R


# ---- a holder the removal did not list, a deleted collection, erasure after deletion, a lost removal, two
# `create` statements with one first key
def ask_unlisted(b=()):
    """W writes B (the trash among its fields) under k1, which Q lacks; W's new device D copies B, and Q holds D's
    deviceAdd. H writes E over B's other fields; Q takes E and lacks B. X, which never had D's deviceAdd,
    removes W: `last` leaves D out, and Q drops D's deviceAdd, now void. H and W are lost. Q holds every key but
    cannot ask D, the only holder of B (B is void there, so t stays absent either way). A direct hand-over from
    D brings it. Reading keep_contacts: Q keeps D's void deviceAdd as a contact,
    asks D, and gets B."""
    lab = under(b)
    R, H, W, X, Q, c, g, _ = lacking()
    gq = next(j for j in Q.st if R.W.S[j].kind == 'grant' and R.W.S[j].person == Q.person)
    take(R, [W], gq)
    bb = R.edit(W, auth=g, item=7, fields=['a', 'b', 't'])
    D = R.new_device(W)
    take(R, [Q], D.id)
    R.give(H, bb.id, W)
    K, gk = guest(R, H, c, to=[W, Q])
    r = R.sign(H, 'revoke', grant=gk, cuts={})
    take(R, [Q], r.id)
    e = R.edit(H, auth=c, item=7, fields=['a', 'b'])
    R.step(Q, 'e', e.id, giver=H)
    take(R, [X], *sorted(H.st - X.st - {D.id}, key=R.W.order.get))
    r = R.person_remove(X, W.person)
    take(R, [Q, H, W, D], r.id)
    take(R, [Q], R.keycare(H).id)
    R.devs.remove(H)
    R.devs.remove(W)
    n = R.retry(Q)
    R.hs = [X, X]
    R.settle()
    R.kyend()
    R.converge()
    b0 = field(R, Q, e, 't').split()[0]
    d = R.step(Q, 'e', bb.id, byid=True, giver=D) if bb.id not in Q.hd else 'held'
    print('  %s: asked again, taken %d; t on Q %s; a direct hand-over from D: %s, B held by Q %s; laws and checks that '
          'failed: %s' % (lab, n, b0, d, bb.id in Q.hd, failed(R)))
    M.BREAK.clear()
    return R


def deleted_asks(b=()):
    """G's modified app writes three entries of the name item of c, each naming 30 ids nobody signed; X holds them
    and asks for 90 headers. H removes G: still 90. H creates d and deletes c: X asks for none. Break
    ask_deleted: 90 for good (law 40's check of each request)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    ts = [R.rogue(G, g, item=0, fields=['name'], replaces=[R.W.newid() for _ in range(30)]) for _ in range(3)]
    for t in ts:
        R.give(X, t.id, G)
    n0 = len(R.asked(X))
    take(R, [X], R.person_remove(H, G.person).id)
    n1 = len(R.asked(X))
    take(R, [X], R.sign(H, 'create').id, R.sign(H, 'collectionDelete', col=c).id)
    n2 = len(R.asked(X))
    R.retry(X)
    print('  %s: X asks for %d headers; after G\'s removal %d; after a new collection and the old one deleted %d; laws '
          'that failed: %s' % (lab, n0, n1, n2, failed(R)))
    M.BREAK.clear()
    return R


def erase_deleted(b=()):
    """H writes E in c; Y, a host device the host cut, holds E too. H deletes c. Under the deletion rule, E's
    payload goes on H, an active device of the host; its header stays and E still wins (law 9 is about
    collections that exist). On Y, which has stopped, nothing is erased: its kept copy. Break erase_kept: Y
    erases too (violating law 9)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    Y = R.new_device(H)
    take(R, [X], Y.id)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [X, Y], e.id)
    take(R, [H, X, Y], R.sign(X, 'deviceCut', device=Y.id, cuts={}).id)
    dl = R.sign(H, 'collectionDelete', col=c)
    take(R, [X, Y], dl.id)
    print('  %s: on H, E\'s payload erased %s, its header held %s, E wins %s; on Y (cut) erased %s; laws that failed: %s'
          % (lab, e.id in H.erased, e.id in H.hd, H.view().win.get((c, 7, 'a'), (None,))[0] == e.id, e.id in Y.erased,
             failed(R)))
    M.BREAK.clear()
    return R


def erase_lost_seen(b=()):
    """As erase_lost, then X writes C over B. C has seen A, but A is what a device reported lost replaced and no
    cut-off covers G: A's payload stays on X, so the host can still put it back. Once a cut-off covers G, A
    goes. Break erase_lost_seen: A is erased while G is only reported lost (law 9)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    G2 = R.new_device(G)
    take(R, [X], G2.id)
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X], a.id)
    bb = R.edit(G, auth=g, item=7, fields=['a'])
    r = R.sign(G2, 'deviceRemove', device=G.id, lost=True)
    take(R, [X], r.id)
    R.step(X, 'e', bb.id, giver=G, full=True)
    cc = R.edit(X, auth=c, item=7, fields=['a'])
    take(R, [X], R.sign(H, 'create').id)
    a0 = a.id in X.erased
    take(R, [X], R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda e: e.dev == G.id)).id)
    take(R, [X], R.sign(H, 'create').id)
    print('  %s: X\'s C over B wins %s; A erased while G is only reported lost: %s; once a cut-off covers G: %s; '
          'laws that failed: %s' % (lab, X.view().win.get((c, 7, 'a'), (None,))[0] == cc.id, a0, a.id in X.erased,
                                    failed(R)))
    M.BREAK.clear()
    return R


def erase_lost(b=()):
    """H writes A; G writes B over it; G's other device reports G lost. X takes the report, then B. No cut-off
    covers G: A's payload stays on X. Break erase_lost: A is erased (violating law 9)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    G2 = R.new_device(G)
    take(R, [X], G2.id)
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X], a.id)
    bb = R.edit(G, auth=g, item=7, fields=['a'])
    r = R.sign(G2, 'deviceRemove', device=G.id, lost=True)
    take(R, [X], r.id)
    R.step(X, 'e', bb.id, giver=G, full=True)
    a0 = a.id in X.erased
    take(R, [X], R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda e: e.dev == G.id)).id)
    R.step(X, 'e', bb.id, giver=G, full=True)
    print('  %s: reported lost %s; A erased while no cut-off covers G: %s; once one does: %s; laws that failed: %s' % (
        lab, r.id in X.st, a0, a.id in X.erased, failed(R)))
    M.BREAK.clear()
    return R


def lost_removal(two=True):
    """H signs R1, a personRemove of G, then R2, a revoke of B's grant: R2's key K2 names R1 in `after`. Only R2
    survives (with two host devices it reaches X; with one, it reaches B and comes back), and H is restored from
    a backup made before R1: no device holds R1 any more. A new reader Q is granted c: no host device may seal
    K2 to Q, and none makes another key, since K2 is open. What is written under K2 never reaches Q. Law 40's
    premise (an active device of the host holds every removal the keys name) fails, so it is not checked. G
    stays active on every device: R1 exists nowhere."""
    R, H, G, X, c, g = ybase(mail.MailRun)
    B, gb = guest(R, H, c, to=[G])
    R.hs = [H, X] if two else [H, H]
    if not two:
        R.devs.remove(X)
    snap = R.snap(H)
    r1 = R.person_remove(H, G.person)
    r2 = R.sign(H, 'revoke', grant=gb, cuts={})
    R.pool.remove(('s', r1.id))
    take(R, [X if two else B], r2.id)
    H = R.revive(H, snap)
    R.hs = [H, X] if two else [H, H]
    take(R, [H], r2.id)
    Hs = X if two else H
    Q = R.new_person(Hs)
    gq = R.sign(Hs, 'grant', col=c, person=Q.person, level='view')
    take(R, [d for d in R.devs if d.person == H.person and d is not Hs] + [Q], gq.id)
    e = R.edit(Hs, auth=c, item=7, fields=['a'])
    a = R.step(Q, 'e', e.id, giver=Hs)
    rk = [R.keycare(d) for d in dict.fromkeys(R.hs)]
    R.settle()
    R.cnt.clear()
    R.kyend()
    s0 = ('two host devices' if two else 'one host device', 'X' if two else 'H', r2.kn[0][:2] not in Hs.view().kclosed,
          a, 'nothing signed' if not any(rk) else 'a rekey', R.step(Q, 'e', e.id, giver=Hs),
          bool(R.cnt[KY4_OFF]),
          H.view().people.get(G.person), X.view().people.get(G.person), failed(R))
    pr = R.person_remove(Hs, G.person)          # the host removes G again: a new key, which reaches Q
    take(R, [d for d in R.devs if d is not Hs], pr.id)
    f = R.edit(Hs, auth=c, item=8, fields=['a'])
    W2 = R.new_device(Hs)                       # a host device with a chain of its own
    take(R, [Q], W2.id)
    f2 = R.edit(W2, auth=c, item=9, fields=['a'])
    print('  %s: E under K2 (open on %s: %s); Q offered E: %s; the password: %s; then E: %s; law 40\'s premise fails: '
          '%s; G active on H %s, on X %s; laws that failed: %s' % s0)
    print('  ... the host removes G again: Q offered %s\'s next change, under the new key: %s; E: %s; a change from '
          'another host device: %s; laws that failed: %s' % ('X' if two else 'H', R.step(Q, 'e', f.id, giver=Hs),
                                                              R.step(Q, 'e', e.id, giver=Hs),
                                                              R.step(Q, 'e', f2.id, giver=W2), failed(R)))
    return R


def two_creates():
    """A modified app on a host device signs two `create` statements, A and Z, with the same first key record. H
    grants K access to A and revokes it: a key of A is closed. Two keys, (A, k) and (Z, k): read in either
    order, (A, k) is closed and (Z, k) open (law 1's order check)."""
    R, H, G, X, c, g = ybase()
    Hm = R.new_device(H)
    Hm.bad = True
    a = R.sign(Hm, 'create')
    k, af = a.kn[0][1], a.kn[0][2]
    M.MODE.add('keys_off')
    z = R.sign(Hm, 'create', kn=(), kb=a.kb)
    M.MODE.clear()
    z.kn, Hm._v = ((z.id, k, af),), None
    take(R, [H, X], a.id, z.id)
    K, gk = guest(R, H, a.id)
    take(R, [X], R.sign(H, 'revoke', grant=gk, cuts={}).id)
    rest = sorted(j for j in X.st if j not in (a.id, z.id))
    out = []
    for order in ([a.id, z.id], [z.id, a.id]):
        v = M.keys(R.W, M.state(R.W, X.st), rest + order, X.person)
        out.append(((a.id, k) in v.kclosed, (z.id, k) in v.kclosed))
    print('  closed (A, k), (Z, k), A read last: %s; Z read last: %s; laws that failed: %s' % (out[0], out[1], failed(R)))
    return R


def won(R, d, e, f='a'):
    """The entry that wins field f of e's item on d, by name, whether or not its value is held."""
    w = d.view().win.get((M.col_of(R.W, e), e.item, f))
    return 'none' if w is None or w[0] is None else R.names.get(w[0], '?')


# Accepted risks and the conditions that bound them.
def risk_person_key():
    """The kit, the app password and the hardware key are not in the model. A
    guest's person key adds that guest's devices and removes them, and X takes both. It stops: the same key's grant,
    purge or removal of another person's device changes nothing, and after the host removes the guest, a device their
    key adds is void."""
    R, H, G, X, c, g = base()
    G2 = R.new_device(G)
    a = (take(R, [X], G2.id)[0], X.view().devs.get(G2.id, (0, False))[1])
    rm = R.sign(G, 'deviceRemove', device=G2.id)
    b = (take(R, [X], rm.id)[0], X.view().devs.get(G2.id, (0, False))[1])
    gr = R.raw(G, 'grant', G.person, col=c, person=G.person, level='edit')
    pg = R.raw(G, 'purge', G.person, col=c, items=frozenset({7}))
    dx = R.raw(G, 'deviceRemove', G.person, device=X.id)
    other = take(R, [X], gr.id, pg.id, dx.id)
    acc = X.view().access.get((G.person, c), 0)
    pr = R.person_remove(H, G.person)
    take(R, [X], pr.id)
    G3 = R.new_device(G)
    late = take(R, [X], G3.id)[0]
    print('  G adds G2: %s, active on X %s; G removes G2: %s, active %s; G\'s grant, purge and removal of X: %s, X active '
          '%s, G\'s access %d; after the host removes G, a device G adds: %s, active %s; laws that failed: %s' % (
              a[0], a[1], b[0], b[1], other, X.view().devs.get(X.id, (0, False))[1],
              acc, late, X.view().devs.get(G3.id, (0, False))[1],
              failed(R)))
    return R


def risk_cutoff_received():
    """A change of the removed device that the host's device had not received
    is void for the account, on a reader that holds it too, and the value before it is back. It stops: what the host's
    device had received counts, and the writer's own device keeps the void change, payload included."""
    R, H, G, X, c, g = base()
    K, gk = guest(R, H, c, level='view', to=[G])
    a = R.edit(H, auth=c, item=7, fields=['a', 'b'], time=1)
    take(R, [G, K], a.id)
    e0 = R.edit(G, auth=g, item=7, fields=['b'], time=2)
    take(R, [H, K], e0.id)
    e = R.edit(G, auth=g, item=7, fields=['a'], time=3)
    take(R, [K], e.id)
    cut = R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda x: x.dev == G.id))
    take(R, [K], cut.id)
    R.names = {a.id: 'A', e0.id: 'E0', e.id: 'E'}
    print('  on K: E %s, field a\'s winner %s; E0 %s, field b\'s winner %s; G holds E with its payload: %s; laws that '
          'failed: %s' % (N[K.view().est.get(e.id)], won(R, K, a), N[K.view().est.get(e0.id)], won(R, K, a, 'b'),
             e.id in G.hd and e.id in G.pl, failed(R)))
    return R


def risk_read_only():
    """Host device A (H) creates d, which host device B (X) has not heard of; B
    removes G, who never read d; on a device that holds both, d has no open key, and neither H nor K, d's reader, writes
    to it. It stops: G can open nothing in d, before or after, and a rekey with the password on H, which holds both,
    opens d again."""
    R, H, G, X, c, g = ybase()
    d = R.sign(H, 'create').id
    K = R.new_person(H)
    gk = R.sign(H, 'grant', col=d, person=K.person, level='edit').id
    take(R, [K], gk)
    e1 = R.edit(H, auth=d, item=7, fields=['a'])
    pr = R.person_remove(X, G.person)
    take(R, [H, K], pr.id)
    vh = H.view()
    opn = len([q for q in vh.keyc if q[0] == d and q not in vh.kclosed])
    w = (R.edit(H, auth=d, item=8, fields=['a']), R.edit(K, auth=gk, item=9, fields=['a']))
    rk = R.keycare(H)
    take(R, [K], rk.id)
    e2 = R.edit(H, auth=d, item=8, fields=['a'])
    e3 = R.edit(K, auth=gk, item=9, fields=['a'])
    print('  X held d: %s; before the removal H writes to d: %s, G %s; on H after both, open keys of d: %d, H writes: %s, '
          'K writes: %s; the password on H: a rekey with %d new keys; then H writes: %s, K writes: %s, G %s, %s; laws that '
          'failed: %s' % (d in X.st, e1 is not None, opens(R, G.person, e1), opn, 'nothing' if w[0] is None else 'something',
                          'nothing' if w[1] is None else 'something', len(rk.kn) if rk else 0, e2 is not None,
                          e3 is not None, opens(R, G.person, e2), opens(R, G.person, e3), failed(R)))
    return R


def risk_cut_unfair():
    """The list kept for 30 days is not in the model. A modified app on a host
    device revokes G with a cut-off that names nothing, and everything G wrote is void on every reader that holds it.
    It stops: the host's own change counts, and G's device keeps what G wrote, payloads included."""
    R, H, G, X, c, g = base()
    a = R.edit(H, auth=c, item=7, fields=['a'], time=1)
    take(R, [G, X], a.id)
    e1 = R.edit(G, auth=g, item=8, fields=['a'])
    e2 = R.edit(G, auth=g, item=7, fields=['b'])
    take(R, [H, X], e1.id, e2.id)
    rv = R.sign(H, 'revoke', grant=g, cuts={(G.id, g): frozenset()})
    take(R, [X], rv.id)
    v = X.view()
    print('  on X: G\'s two entries %s, %s; the host\'s %s; G holds both with payloads: %s; laws that failed: %s' % (
        N[v.est.get(e1.id)], N[v.est.get(e2.id)], N[v.est.get(a.id)],
        all(i in G.hd and i in G.pl for i in (e1.id, e2.id)), failed(R)))
    return R


def risk_names_less():
    """Sizes are not in the model; the removal is written to name less. A
    removal that leaves out G2's chain makes G2's change void, and the value it had replaced is back. It stops: the
    chain it names counts, G's entry inside it among them."""
    R, H, G, X, c, g = base()
    G2 = R.new_device(G)
    take(R, [H, X], G2.id)
    a = R.edit(H, auth=c, item=7, fields=['a'], time=1)
    take(R, [G, G2, X], a.id)
    e1 = R.edit(G, auth=g, item=8, fields=['a'])
    b = R.edit(G2, auth=g, item=7, fields=['a'], time=2)
    take(R, [H, X], e1.id, b.id)
    pr = R.sign(H, 'personRemove', person=G.person, last=frozenset({G.id, G2.id}),
                cuts={(G.id, g): frozenset({e1.id})})
    take(R, [X], pr.id)
    R.names = {a.id: 'A', b.id: 'B'}
    v = X.view()
    print('  on X: G2\'s B %s, field a\'s winner %s; G\'s entry %s; laws that failed: %s' % (
        N[v.est.get(b.id)], won(R, X, a), N[v.est.get(e1.id)], failed(R)))
    return R


def risk_undeliverable():
    """The honest case, a holder nobody can ask, is `ask_unlisted`. A modified host
    app's cut-off names G's E and an id nobody signed. E is inside and counts on X; X never has all of G's
    chain, so what lies behind the ghost could never count (the field shows E). Readers agree. Writing the field
    replaces E as any change does."""
    R, H, G, X, c, g = base()
    e = R.edit(G, auth=g, item=7, fields=['a'])
    R.names = {e.id: 'E'}
    take(R, [H, X], e.id)
    rv = R.sign(H, 'revoke', grant=g, cuts={(G.id, g): frozenset({e.id, R.W.newid()})})
    take(R, [X], rv.id)
    s0 = field(R, X, e)
    R.hs = [H, X]
    R.settle()
    s1 = field(R, X, e)
    f = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [X], f.id)
    R.names = {f.id: 'F', e.id: 'E'}
    print('  field a on X: %s; after everything is delivered: %s; the host writes it: %s; laws that failed: %s' % (
        s0.split()[0] + ' ' + s0.split()[1], s1.split()[0] + ' ' + s1.split()[1], field(R, X, f), failed(R)))
    return R


def risk_lost_device():
    """G2 reports G lost, G goes
    on writing, and X, which holds the report, takes the change and counts it. It stops: the host's deviceCut makes it
    void on X."""
    R, H, G, X, c, g = base()
    G2 = R.new_device(G)
    take(R, [H, X], G2.id)
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X], a.id)
    rm = R.sign(G2, 'deviceRemove', device=G.id, lost=True)
    take(R, [X], rm.id)
    e = R.edit(G, auth=g, item=7, fields=['a'])
    t = R.step(X, 'e', e.id, giver=G)
    R.names = {a.id: 'A', e.id: 'E'}
    s0 = (N[X.view().est.get(e.id)], field(R, X, a))
    cut = R.sign(H, 'deviceCut', device=G.id, cuts=R.cuts(H, lambda x: x.dev == G.id))
    take(R, [X], cut.id)
    print('  X holds the report: %s; offered E: %s, E %s, field a shows %s; after the host\'s cut: E %s, field a shows '
          '%s; laws that failed: %s' % (rm.id in X.st, t, s0[0], s0[1], N[X.view().est.get(e.id)], field(R, X, a),
                                        failed(R)))
    return R


def risk_unheard():
    """X, which has not heard of G's removal, takes G's later change and shows
    it. It stops: K, which holds the removal, does not take it, and once X holds the removal the change is void there
    and the value before it is back."""
    R, H, G, X, c, g = base()
    K, gk = guest(R, H, c, level='view', to=[G, X])
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X, K], a.id)
    pr = R.person_remove(H, G.person)
    take(R, [K], pr.id)
    e = R.edit(G, auth=g, item=7, fields=['a'])
    R.names = {a.id: 'A', e.id: 'E'}
    tx = R.step(X, 'e', e.id, giver=G)
    s0 = field(R, X, a)
    tk = R.step(K, 'e', e.id, giver=G)
    take(R, [X], pr.id)
    print('  X offered E: %s, shows %s; K, holding the removal, offered E: %s; X after the removal: E %s, field a\'s '
          'winner %s; laws that failed: %s' % (tx, s0, tk, N[X.view().est.get(e.id)], won(R, X, a), failed(R)))
    return R


def risk_other_grant():
    """X grants G g3, kept from H; H revokes g and writes E2, and G can open
    E2 once X repairs the keyboxes. It stops: after the host removes G, what H writes is under a key G cannot open."""
    R, H, G, X, c, g = ybase()
    g3 = R.sign(X, 'grant', col=c, person=G.person, level='view')
    r3 = R.sign(H, 'revoke', grant=g, cuts={})
    e2 = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [X], r3.id)
    R.keycare(X)
    a = opens(R, G.person, e2)
    take(R, [H], g3.id)
    pr = R.person_remove(H, G.person)
    take(R, [X], pr.id)
    e3 = R.edit(H, auth=c, item=8, fields=['a'])
    R.keycare(X)
    R.keycare(H)
    print('  E2, H unaware of g3: G %s; after the host removes G, E3: G %s; laws that failed: %s' % (
        a, opens(R, G.person, e3), failed(R)))
    return R


def risk_tie():
    """H and G change field a without knowing of each other, the later clock
    wins on X, and the other shows with the item. It stops: X picks, its change names both, and nothing else shows."""
    R, H, G, X, c, g = base()
    h = R.edit(H, auth=c, item=7, fields=['a'], time=5)
    e = R.edit(G, auth=g, item=7, fields=['a'], time=9)
    take(R, [X], h.id, e.id)
    R.names = {h.id: 'H', e.id: 'G'}
    w = X.view().win[(c, 7, 'a')]
    s0 = (field(R, X, h), sorted(R.names.get(i, '?') for i in w[1]))
    p = R.edit(X, auth=c, item=7, fields=['a'])
    R.names[p.id] = 'X'
    w = X.view().win[(c, 7, 'a')]
    print('  field a on X: %s, also there %s; X picks: %s, also there %s; laws that failed: %s' % (
        s0[0], s0[1], field(R, X, h), sorted(R.names.get(i, '?') for i in w[1]), failed(R)))
    return R


def risk_move():
    """The model has no move; the app's showing of the late change is not in it. H writes item 8 with the value of item 7 and puts 7 in the trash while G changes item 7; X shows the old
    value on item 8. It stops: once someone picks the late change, writing item 8, item 8 shows it."""
    R, H, G, X, c, g = base()
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X], a.id)
    n = R.edit(H, auth=c, item=8, fields=['a'])
    t = R.edit(H, auth=c, item=7, fields=['t'])
    e = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [X], n.id, t.id, e.id)
    R.names = {n.id: 'the move', e.id: 'G\'s late change'}
    s0 = field(R, X, n)
    p = R.edit(H, auth=c, item=8, fields=['a'])
    R.names[p.id] = 'the late change, picked'
    take(R, [X], p.id)
    print('  item 8 on X: %s; item 7: %s; after the pick: %s; laws that failed: %s' % (
        s0, field(R, X, e), field(R, X, n), failed(R)))
    return R


def risk_late_cutoff():
    """The model omits the 30-day retention period. X erases A as soon as B replaces it.
    When a cut-off voids B, A wins again but X lacks its payload. X takes A from a device
    that kept it and displays it again."""
    R, H, G, X, c, g = base()
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [G, X], a.id)
    b = R.edit(G, auth=g, item=7, fields=['a'])
    R.step(X, 'e', b.id, giver=G, full=True)
    er = a.id in X.erased
    cut = R.sign(H, 'deviceCut', device=G.id, cuts={})
    take(R, [X], cut.id)
    R.names = {a.id: 'A', b.id: 'B'}
    s0 = field(R, X, a)
    r = R.step(X, 'e', a.id, giver=H, full=True)
    print('  A erased on X: %s; after the cut-off: %s; offered A by H: %s, shows %s; laws that failed: %s' % (
        er, s0, r, field(R, X, a), failed(R)))
    return R


# Private accounts.
def pbase():
    """A private account: the host's devices H, X and Y, and one collection c."""
    R = private.PrivRun(1)
    H = R.devs[0]
    X, Y = R.new_device(H), R.new_device(H)
    c = R.sign(H, 'create').id
    take(R, [X, Y], c)
    R.hs, R.names = [H, X, Y], {}
    return R, H, X, Y, c


def private_refuses():
    """Two account types: a modified app with the app password signs a personAdd, a grant and a rekey with the
    host's key in a private account. Every device refuses all three, and nothing changes on any device: one
    person, no grant, the one key of c open."""
    R, H, X, Y, c = pbase()
    Hm = R.new_device(H)
    Hm.bad = True
    take(R, [X, Y], Hm.id)
    d0 = [M.digest(d.view()) for d in (H, X, Y)]
    p = R.sign(Hm, 'personAdd')
    gq = R.sign(Hm, 'grant', col=c, person=p.id, level='edit')
    k = R.W.newid()
    rk = R.sign(Hm, 'rekey', kn=((c, k, frozenset()),), kb=((R.W.host, frozenset({k})),))
    res = take(R, [H, X, Y], p.id, gq.id, rk.id)
    v = X.view()
    print('  offered to H, X and Y: %s; state unchanged on each: %s; people on X: %d, grants: %d, open keys of c: %d; laws '
          'that failed: %s' % (sorted(set(res)), [M.digest(d.view()) for d in (H, X, Y)] == d0, len(v.people),
                               len([j for j in X.st if R.W.S[j].kind == 'grant']),
                               len([q for q in v.keyc if q[0] == c and q not in v.kclosed]), failed(R)))
    return R


def private_lost_device():
    """Two account types: in a private account the person reports device L lost (X signs its deviceRemove) and cuts
    it (H's deviceCut). What L writes afterwards is not taken by a device that holds the cut (X), and on one
    that took it before (Y) it is void once the cut arrives, and the value before it is back; under honest
    hand-over the person's later changes do not reach L. No key protects L: a change's bytes would open there
    (only the taking rule protects a cut-off device)."""
    R, H, X, Y, c = pbase()
    L = R.new_device(H)
    take(R, [X, Y], L.id)
    a = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [X, Y, L], a.id)
    rm = R.sign(X, 'deviceRemove', device=L.id, lost=True)
    cut = R.sign(H, 'deviceCut', device=L.id, cuts=R.cuts(H, lambda e: e.dev == L.id))
    take(R, [X], rm.id, cut.id)
    take(R, [Y], rm.id)
    L.bad = True
    e = R.rogue(L, c, item=7, fields=['a'])
    R.names = {a.id: 'A', e.id: 'E'}
    t = (R.step(X, 'e', e.id, giver=L), R.step(Y, 'e', e.id, giver=L), field(R, Y, a))
    take(R, [Y], cut.id)
    f = R.edit(H, auth=c, item=8, fields=['a'])
    take(R, [X], f.id)
    print('  X (holds the cut) offered E: %s; Y (not yet) offered E: %s, shows %s; Y after the cut: E %s, shows %s; the '
          'person\'s later change F: X may give it to L %s, H %s; F\'s key opens on L: %s; laws that failed: %s' % (
              t[0], t[1], t[2], N[Y.view().est.get(e.id)], field(R, Y, a), R.may_give(X, L, f.id), R.may_give(H, L, f.id),
              (c, f.gen) in L.view().held, failed(R)))
    return R


def private_never_read_only():
    """Two account types: in a private account H and X, out of touch, each cut another device and create a
    collection. Nothing closes a key (no removal of a collection exists there): Y, which holds everything, has an open
    key of every collection, and so do H and X (law 44); no rekey is signed."""
    R, H, X, Y, c = pbase()
    A, B = R.new_device(H), R.new_device(X)
    take(R, [H, X, Y], A.id, B.id)
    ca = R.sign(H, 'deviceCut', device=A.id, cuts={})
    cb = R.sign(X, 'deviceCut', device=B.id, cuts={})
    d1, d2 = R.sign(H, 'create').id, R.sign(X, 'create').id
    take(R, [H, X, Y], ca.id, cb.id, d1, d2)
    cols = (c, d1, d2)
    v = Y.view()
    rk = [R.keycare(d) for d in (H, X)]
    print('  on Y, collections with an open key: %d of %d; closed keys: %d; writes in each, on H: %s, on X: %s; rekeys '
          'signed: %d; laws that failed: %s' % (
              sum(any(q[0] == k and q not in v.kclosed for q in v.held) for k in cols), len(cols), len(v.kclosed),
              [R.edit(H, auth=k, item=7, fields=['a']) is not None for k in cols],
              [R.edit(X, auth=k, item=7, fields=['a']) is not None for k in cols], sum(r is not None for r in rk), failed(R)))
    return R


# ---- a removal stranded on a stopped device, a keys part where none is read
def stranded_removal():
    """H removes P (R), then creates C, whose key K names R; H signs its own deviceRemove. X takes C and that
    removal, not R, enrols Y, and is lost. Y grants Q c. R survives only on H, which has stopped and knows
    neither Y nor Q: every hand-over that "Who gets what" allows is done, and none can carry R. Y holds K open,
    may not seal it to Q, and makes no other key. Law 40's premise: an active device of the host holds every
    removal the keys name. None does, so law 40 is not checked, and that is counted."""
    R = mail.MailRun(1)
    h = R.devs[0]
    x = R.new_device(h)
    p = R.sign(h, 'personAdd')
    take(R, [x], p.id)
    a = R.person_remove(h, p.id)
    c = R.sign(h, 'create').id
    s = R.sign(h, 'deviceRemove', device=h.id)
    take(R, [x], c, s.id)
    y = R.new_device(x)
    R.devs.remove(x)
    R.hs = [y, h]
    q = R.new_person(y)
    take(R, [y], q.id)
    R.sign(y, 'grant', col=c, person=q.person, level='view')
    for _ in range(4):
        for giver in R.devs:
            for receiver in R.devs:
                if giver is not receiver:
                    take(R, [receiver], *[j for j in sorted(giver.st, key=R.W.order.get) if R.may_stmt(giver, receiver, j)])
        for d in R.hs:
            R.keycare(d)
    R.cnt.clear()
    R.kyend()
    print('  R survives on H: %s; H may hand it to Y, Q: %s; the password on Y: %s; law 40\'s premise fails: %s; laws that '
          'failed: %s' % (a.id in h.st, [R.may_stmt(h, d, a.id) for d in (y, q)],
                          'nothing to sign' if R.keycare(y) is None else 'a rekey',
                          bool(R.cnt[KY4_OFF]), failed(R)))
    return R


def settings_key(b=()):
    """In a private account the host's device signs a settings statement that carries a key declaration for c and a
    keybox. As written only create, grant, revoke, personRemove and rekey carry keys, and a create only its own
    collection's first: the keys part is not read, c keeps exactly the key its create made (law 44), and law 42
    notices the statement. Break keys_anywhere: c has two keys on X; law 23 notices (the key rows of the state,
    worked out again in check.py by the protocol; law 44's check reads keys the same way, so it cannot)."""
    lab = under(b)
    R, H, X, Y, c = pbase()
    k0 = {q for q in X.view().keyc if q[0] == c}
    st0 = frozenset(H.st)
    k = R.W.newid()
    sv = R.sign(H, 'settings', kn=((c, k, frozenset()),), kb=((R.W.host, frozenset({k})),))
    take(R, [X, Y], sv.id)
    print('  %s: keys of c on X: %d; held: %d; law 42 on the statement: %s; laws that failed: %s' % (
        lab, len([q for q in X.view().keyc if q[0] == c]), len([q for q in X.view().held if q[0] == c]),
        R.ky6(st0, sv), failed(R)))
    M.BREAK.clear()
    return R


def hosts_stop():
    """Host devices H and X, out of touch, each revoke a viewer (P and Q), then each removes itself. G, an editor,
    takes both revokes. No device of the host is active, so law 40's premise (an active device of the host that
    holds every removal the keys name) fails and law 40 is not checked: G holds no open key, and nobody can make
    one until the host pairs a device again ("While the host is away")."""
    R, H, G, X, c, g = ybase()
    P, gp = guest(R, H, c, level='view', to=[G])
    Q, gq = guest(R, H, c, level='view', to=[G])
    rp = R.sign(H, 'revoke', grant=gp, cuts={})
    rq = R.sign(X, 'revoke', grant=gq, cuts={})
    dh = R.sign(H, 'deviceRemove', device=H.id)
    dx = R.sign(X, 'deviceRemove', device=X.id)
    take(R, [H, X, G, P, Q], dh.id, dx.id)
    take(R, [G], rp.id, rq.id)
    R.hs = [H, X]
    R.settle()
    R.cnt.clear()
    R.kyend()
    v = G.view()
    print('  host devices active: %d; G\'s open keys of c: %d; law 40\'s premise fails: %s; laws that failed: %s' % (
        sum(d.view().devs.get(d.id, (0, False))[1] for d in (H, X)),
        len([q for q in v.held if q[0] == c and q not in v.kclosed]),
        bool(R.cnt[KY4_OFF]), failed(R)))
    return R


def ky4_declaration(b=()):
    """Host devices H and X revoke two grants at once; G, a guest's device, takes both. H signs a rekey declaring
    K; only G takes it, then G removes itself (stopped). X grants a new reader Q; H seals K to Q in a repair
    keybox and writes E under K; Q takes the box and E, but the relay loses the rekey. H is lost. K's declaring
    statement survives only on stopped G, which may hand it to nobody. X is active and holds every removal K
    names, so the removals alone cannot ensure Q obtains K. Law 40 requires that an active device of the host
    hold every statement of the host that any device holds: it fails, and the history's end is counted, not
    checked. Break ky4_removals_only: KY4 is checked and fails (Q lacks a key some device declared)."""
    lab = under(b)
    R, H, G, X, c, g = ybase(mail.MailRun)
    R.hs = [X]
    p = R.sign(H, 'personAdd').id
    a, b2 = [R.sign(H, 'grant', col=c, person=p, level='view').id for _ in range(2)]
    take(R, [X, G], p, a, b2)
    s = R.sign(H, 'revoke', grant=a, cuts={})
    t = R.sign(X, 'revoke', grant=b2, cuts={})
    take(R, [H, X, G], s.id, t.id)
    r = R.keycare(H)
    take(R, [G], r.id)
    z = R.sign(G, 'deviceRemove', device=G.id)
    take(R, [H, X], z.id)
    Q, gq = guest(R, X, c, level='view', to=[H])
    box = R.keycare(H)
    take(R, [Q], box.id)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    R.arrive(R.leave_entries(H, Q, [e.id]))
    R.relay.clear()
    R.forever.clear()
    R.devs.remove(H)
    R.routed = True
    R.settle()
    R.cnt.clear()
    R.kyend()
    need = set().union(*(d.view().kafter[q] for d in R.devs for q in d.view().keyc))
    print('  %s: X active and holds every removal the keys name: %s; the rekey may reach X, Q: %s; Q holds K: %s; '
          'law 40\'s premise fails: %s; laws that failed: %s' % (
              lab, not X.stopped() and need <= X.st, [R.may_stmt(G, d, r.id) for d in (X, Q)],
              (c, e.gen) in Q.view().held, bool(R.cnt[KY4_OFF]), failed(R)))
    M.BREAK.clear()
    return R


def create_two(b=()):
    """In a private account a modified app on a host device signs a create D with two key records for D and a host
    keybox holding both. As written a create carries one key record, the first of its own collection, and the
    host's box for it: X holds one key of D, open (law 44). Break keys_anywhere: two keys of D (law 23 notices;
    law 44's check reads by the protocol too)."""
    lab = under(b)
    R, H, X, Y, c = pbase()
    Hm = R.new_device(H)
    Hm.bad = True
    take(R, [X], Hm.id)
    d = R.sign(Hm, 'create')
    k = R.W.newid()
    d.kn += ((d.id, k, frozenset()),)
    d.kb = ((R.W.host, frozenset(q[1] for q in d.kn)),)
    take(R, [X], d.id)
    v = X.view()
    print('  %s: keys of D on X: %d, held %d, open %d; laws that failed: %s' % (
        lab, len([q for q in v.keyc if q[0] == d.id]), len([q for q in v.held if q[0] == d.id]),
        len([q for q in v.keyc if q[0] == d.id and q not in v.kclosed]), failed(R)))
    M.BREAK.clear()
    return R


def create_box(b=()):
    """A modified app on a host device signs a create D with D's first key and, beside the host's box, a box
    sealing c's key to K, a guest with no grant on c. As written a create's keys part is its own first key and
    the host's box for it: K holds no key of c, nor of D. Break keys_anywhere: K holds c's key (law 23)."""
    lab = under(b)
    R, H, G, X, c, g = ybase()
    K = R.new_person(H)
    take(R, [X], K.person, K.id)
    Hm = R.new_device(H)
    Hm.bad = True
    take(R, [X, K], Hm.id)
    k0 = next(q[1] for q in X.view().keyc if q[0] == c)
    d = R.sign(Hm, 'create')
    d.kb = d.kb + ((K.person, frozenset({k0})),)
    take(R, [K, X], d.id)
    v = K.view()
    print('  %s: K holds a key of c: %s, of D: %s; laws that failed: %s' % (
        lab, any(q[0] == c for q in v.held), any(q[0] == d.id for q in v.held), failed(R)))
    M.BREAK.clear()
    return R


def ky_table():
    """History 1 (a revoke; with the taking rule off a reader B takes E1 before the revoke and could hand it to G),
    history 7 and history 8 (a cut-off device). Columns: A removed people, A cut-off devices, B removed people,
    B cut-off devices (pairs)."""
    def h1(mode):
        M.MODE.clear()
        M.MODE.update(mode)
        R, H, G, X, c, g = ybase()
        B, gb = guest(R, H, c, to=[G])
        R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g))
        e1 = R.edit(H, auth=c, item=7, fields=['a'])
        R.step(B, 'e', e1.id, giver=H)
        M.MODE.clear()
        return R
    for mode in ((), ('keys_off',), ('taking_off',), ('taking_off', 'keys_off')):
        lab = 'taking rule %s, keys %s' % ('off' if 'taking_off' in mode else 'on', 'off' if 'keys_off' in mode else 'on')
        rows = []
        for f in (h1, lambda m: quiet(ky_7, m), lambda m: quiet(ky_8, m)):
            R = f(mode)
            M.MODE.update(mode)
            rows.append(cells(R))
            M.MODE.clear()
        print('  %-26s history 1: %s  history 7: %s  history 8: %s' % (lab, *rows))


def cells(R):
    """The table of four for one history (as check.Run.kyend counts it)."""
    R.hs = [d for d in R.devs if d.person == R.W.host][:2]
    R.cnt.clear()
    R.kyend()
    c = R.cnt
    return tuple(c['table %s: %s, pairs' % (a, k)] for a in 'AB' for k in ('removed people', 'cut-off devices'))


def quiet(f, mode):
    import io
    import contextlib
    with contextlib.redirect_stdout(io.StringIO()):
        return f(mode)


# Each person's private part.
def own_names(R, d):
    """The private headers device d holds, named, sorted."""
    return sorted(R.names.get(i, '?') for i in d.hd if R.part(i) is not None)


def own_cut(b=()):
    """Guest G's device D writes a mark M in G's private part, and E under its grant; G's other device K takes M,
    and the host takes E. Host device H cuts D with a deviceCut that lists D's chains (the one under g: the host
    holds nothing of G's private part). On K, M still counts and G's private field shows M (law 46). Break
    own_cut (cut-offs cover private chains like any chain): D's private chain is covered and not listed, so
    nothing is inside it: M is void on K (L46)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    D, K = G, fresh(R, G)
    m = R.edit(D, auth=G.person, item=70, fields=['a'])
    e = R.edit(D, auth=g, item=7, fields=['a'])
    R.names = {m.id: 'M', e.id: 'E'}
    take(R, [H], e.id)
    take(R, [K], m.id)
    cut = R.sign(H, 'deviceCut', device=D.id, cuts=R.cuts(H, lambda x: x.dev == D.id))
    take(R, [K], cut.id)
    print('  %s: the cut lists %d chain(s) of D, its private chain among them: %s; on K: M %s, G\'s private field a '
          'shows %s; laws that failed: %s' % (lab, len(cut.cuts), (D.id, G.person) in cut.cuts, N[K.view().est.get(m.id)],
                                             field(R, K, m), failed(R)))
    M.BREAK.clear()
    return R


def own_foreign(b=()):
    """A modified app on guest G's device offers P, a header of G's private part, with its payload, to host device
    H and to a device B of another guest: neither takes it (neither holds the key, and the giver is no device of
    their own person). A host device Hm running a modified app keeps P's bytes and offers them to H: H does not
    take it, lacking the key. Break own_key_all (every device holds every private part's key): the direct offers
    are still refused, since the giver is no device of the taker's own person (as written); Hm's offer is taken,
    and H holds P (L45)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    B, gk = guest(R, H, c, to=[G])
    p = R.edit(G, auth=G.person, item=70, fields=['a'])
    G.bad = True
    R.names = {p.id: 'P'}
    r1, r2 = R.give(H, p.id, G), R.give(B, p.id, G)
    Hm = R.new_device(H)
    Hm.bad = True
    Hm.hd.add(p.id)
    Hm.pl.add(p.id)
    r3 = R.give(H, p.id, Hm)
    print('  %s: offered P by G: H %s, B %s; offered P by Hm: H %s; P held by H %s, by B %s; laws that failed: %s' % (
        lab, r1, r2, r3, p.id in H.hd, p.id in B.hd, failed(R)))
    M.BREAK.clear()
    return R


def own_removed_giver(b=()):
    """Guest G has devices Y, X and D. Y removes D (reported lost). D has not heard and writes a mark M in G's
    private part. Offered by D to Y, which holds the removal: not taken. Offered by D to X, which has not heard:
    taken. X then hands M to Y: taken, and both show M. Break own_from_removed (taken from any giver): Y takes M
    from D (L47)."""
    lab = under(b)
    R, H, G, X0, c, g = base()
    Y, X = G, fresh(R, G)
    D = fresh(R, G)
    take(R, [X], D.id)
    rm = R.sign(Y, 'deviceRemove', device=D.id, lost=True)
    m = R.edit(D, auth=G.person, item=70, fields=['a'])
    R.names = {m.id: 'M'}
    r1 = R.step(Y, 'e', m.id, giver=D, full=True)
    r2 = R.give(X, m.id, D)
    r3 = R.give(Y, m.id, X)
    print('  %s: Y (holds the removal) offered M by D: %s; X (has not heard) offered M by D: %s; Y offered M by X: %s; '
          'Y shows %s, X shows %s; laws that failed: %s' % (lab, r1, r2, r3, field(R, Y, m), field(R, X, m), failed(R)))
    M.BREAK.clear()
    return R


def own_other_writer(b=()):
    """Rule 2: a modified app on a device Z of guest B signs F, an entry whose auth is guest G's personAdd, under
    G's key. Offered by Z to G's device: not taken (Z is no device of G's, and F fails rule 2). A device Mo of G
    running a modified app keeps F as it is and offers it to G's device: still not taken, since F fails rule 2
    there. No device counts it. Break own_any_writer (any person's device may write there): G's device takes F
    from Mo and counts it (L11, L21). Without such a relay the break shows nowhere: only G's devices take a
    header of G's part, and only from one another."""
    lab = under(b)
    R, H, G, X, c, g = base()
    B, gk = guest(R, H, c, to=[G])
    Mo = R.new_device(G)
    Mo.bad = True
    f = R.rogue(B, G.person, key=M.okey(G.person), item=70, fields=['a'])
    R.names = {f.id: 'F'}
    r1 = R.give(G, f.id, B)
    Mo.hd.add(f.id)
    Mo.pl.add(f.id)
    r2 = R.give(G, f.id, Mo)
    cnt = [d for d in R.devs if d.view().est.get(f.id) == COUNT]
    print('  %s: G offered F by its writer: %s; by Mo: %s; devices that count F: %d, G among them: %s; laws that failed: '
          '%s' % (lab, r1, r2, len(cnt), G in cnt, failed(R)))
    M.BREAK.clear()
    return R


def own_grant(b=()):
    """The host's key signs a grant of edit to guest B that
    names, as its collection, guest G's personAdd. A modified app on B's device signs F under that grant, naming
    G's key. Only a `create` makes a collection, so the grant names none: F is of nothing, B has no access
    anywhere through it, and nobody takes F, also when a device Mo of G running a modified app keeps F as it is
    and offers it to G's device. Break own_grant_col (such a grant names the private part): G's device takes F
    from its writer, a device of another person, and counts it in G's private part (L11; also KY3 and S7)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    B, gk = guest(R, H, c, to=[G])
    Mo = R.new_device(G)
    Mo.bad = True
    gx = R.sign(H, 'grant', col=G.person, person=B.person, level='edit')
    take(R, [d for d in R.devs if d is not H], gx.id)
    f = R.rogue(B, gx.id, key=M.okey(G.person), item=70, fields=['a'])
    R.names = {f.id: 'F'}
    r1 = R.give(G, f.id, B)
    Mo.hd.add(f.id)
    Mo.pl.add(f.id)
    r2 = R.give(G, f.id, Mo)
    cnt = [d for d in R.devs if d.view().est.get(f.id) == COUNT]
    acc = sorted(k[1] == G.person for k, x in G.view().access.items() if k[0] == B.person and x >= 1)
    print('  %s: F is of a private part: %s; B has access to it by G\'s state: %s; G offered F by its writer: %s; by Mo: %s; '
          'devices that count F: %d, G among them: %s; laws that failed: %s' % (
              lab, M.own_part(R.W, M.col_of(R.W, f)) is not None, any(acc), r1, r2, len(cnt), G in cnt, failed(R)))
    M.BREAK.clear()
    return R


def own_person_removed():
    """Guest G's devices G and K each write a mark in G's private part (M1, M2) and hand it to the other; G writes
    M3 that K lacks. The host removes G: both devices stop. What each holds of the private part stays as it was,
    like a kept copy: the same headers, the same fields shown, M1 and M2 counting (their deviceAdds are in
    `last`); G does not hand K M3 (K is not active by G's state), and K would not take it; K, honest, writes
    nothing more there; no host device holds anything of it."""
    R, H, G, X, c, g = base()
    K = fresh(R, G)
    take(R, [H, X], K.id)
    m1 = R.edit(G, auth=G.person, item=70, fields=['a'])
    m2 = R.edit(K, auth=G.person, item=71, fields=['a'])
    take(R, [K], m1.id)
    take(R, [G], m2.id)
    m3 = R.edit(G, auth=G.person, item=72, fields=['a'])
    R.names = {m1.id: 'M1', m2.id: 'M2', m3.id: 'M3'}
    show = lambda d: (own_names(R, d), [field(R, d, e) for e in (m1, m2, m3)])
    s0 = [show(d) for d in (G, K)]
    rm = R.person_remove(H, G.person)
    take(R, [G, K, X], rm.id)
    r = (R.may_give(G, K, m3.id), R.step(K, 'e', m3.id, giver=G, full=True), K.take_entry(m3.id))
    w = R.own_write(K)
    print('  stopped: G %s, K %s; G may hand K M3: %s, offered: %s, K would take it: %s; K writes there: %s; unchanged on '
          'G: %s, on K: %s; K holds %s, shows %s; M1 on K %s; private headers held by H, X: %d, %d; laws that failed: %s' % (
              G.stopped(), K.stopped(), *r, w is not None, show(G) == s0[0], show(K) == s0[1], ' '.join(own_names(R, K)),
              ', '.join(show(K)[1]), N[K.view().est.get(m1.id)], len(own_names(R, H)), len(own_names(R, X)), failed(R)))
    return R


def own_named():
    """G writes P in its private part, and G's
    other device K takes it. A modified app on G then writes E under its grant, naming P in replaces. Host
    device H takes E; P does not come with it. H lacks P and, each time it syncs, asks the devices of the host
    and of G for it, as for a header named by an entry of c: it cannot tell that P is of a
    private part. K refuses (who gets what). Field a on H settles on E, which has seen P."""
    R, H, G, X, c, g = base()
    K = fresh(R, G)
    take(R, [H, X], K.id)
    p = R.edit(G, auth=G.person, item=70, fields=['a'])
    take(R, [K], p.id)
    e = R.rogue(G, g, item=7, fields=['a'], replaces=[p.id])
    R.names = {p.id: 'P', e.id: 'E'}
    r = R.give(H, e.id, G)
    asked = p.id in R.asked(H)
    whom = sorted('G' if d.person == G.person else 'host' for d in R.ask(H, {c}, count=False))
    got = [R.retry(H) for _ in range(3)]
    print('  H offered E: %s; H asks for P: %s, of %s; taken in three syncs: %s; P held by H: %s; field a on H shows %s; '
          'laws that failed: %s' % (r, asked, ' '.join(sorted(set(whom))), sum(got), p.id in H.hd, field(R, H, e),
                                    failed(R)))
    return R


def own_mail_left():
    """Guest G's device D, active, writes a mark M in G's private part and
    leaves it in a mailbox item for G's device Y. Before the item arrives, Y reports D lost (its deviceRemove).
    On arrival, Y refuses the private entry because D is no longer active. Y loses M unless another active device took it before removal."""
    R, H, G, B, c, g = mbase()
    D = R.new_device(G)
    R.session(G, D)
    m = R.edit(D, auth=G.person, item=70, fields=['a'])
    R.names = {m.id: 'M'}
    R.leave(D, G)
    rm = R.sign(G, 'deviceRemove', device=D.id, lost=True)
    xs, R.relay = R.relay, []
    for it in xs:
        R.arrive(it)
    left = any(m.id in it.es for it in xs)
    print('  M left for Y in an item: %s; Y holds the removal: %s; M taken from the item: %s; why not: %s; laws that '
          'failed: %s' % (left, rm.id in G.st, m.id in G.hd, R.takeable(G, next(it for it in xs if m.id in it.es), m.id),
                          failed(R)))
    return R


# Private entry visibility and delivery.
def own_last(b=()):
    """Guest G has device A, known to the host, and B, which the host has not heard of. B writes M in G's private
    part; A takes it. The host removes G: its `last` lists A only, so B's deviceAdd is void, kept beside M on A.
    M still counts on A and shows (law 46). A second personRemove that lists nothing changes nothing either (law
    48). Break own_last_voids (the deviceAdd must count): M is void (L46, L48)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    B = R.new_device(G)
    m = R.edit(B, auth=G.person, item=70, fields=['a'])
    R.names = {m.id: 'M'}
    R.give(G, m.id, B)
    rm = R.person_remove(H, G.person)
    take(R, [G], rm.id)
    s1 = '%s, %s, B listed %s' % (N[G.view().est.get(m.id)], field(R, G, m), B.id in rm.last)
    rm2 = R.sign(H, 'personRemove', person=G.person, last=frozenset(), cuts={})
    take(R, [G], rm2.id)
    print('  %s: on A after the removal: M %s; after a second that lists nothing: M %s, %s; laws that failed: %s' % (
        lab, s1, N[G.view().est.get(m.id)], field(R, G, m), failed(R)))
    M.BREAK.clear()
    return R


def own_stuffed(b=()):
    """A thief holds D, an active device of guest G. D writes three entries for one view of G's private part: E1
    and E2 name ids nobody signed, E3 has a clock set ahead. G's device A takes them; G removes D. A writes C:
    it names only what A holds (E1, E2, E3), wins and shows; A asks nobody for the stray ids. Break
    own_names_lacking (a device asks for what an entry of a private part names): A asks for the stray ids (KY4)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    D = R.new_device(G)
    D.bad = True
    e1 = R.rogue(D, G.person, item=70, fields=['a'], replaces=[R.W.newid(), R.W.newid()])
    e2 = R.rogue(D, G.person, item=70, fields=['a'], replaces=[R.W.newid()])
    e3 = R.rogue(D, G.person, item=70, fields=['a'], replaces=[], time=MAXT)
    R.names = {e1.id: 'E1', e2.id: 'E2', e3.id: 'E3'}
    for e in (e1, e2, e3):
        R.give(G, e.id, D)
    s0 = field(R, G, e3)
    take(R, [G], R.sign(G, 'deviceRemove', device=D.id, lost=True).id)
    cc = R.edit(G, auth=G.person, item=70, fields=['a'])
    R.names[cc.id] = 'C'
    held = sorted(R.names.get(j, 'unsigned') for j in cc.replaces)
    asked = len(R.asked(G))
    R.retry(G)
    print('  %s: before, A shows %s; C names %s; A shows %s; ids A asks for: %d; laws that failed: %s' % (
        lab, s0, ' '.join(held), field(R, G, cc), asked, failed(R)))
    M.BREAK.clear()
    return R


def own_purge(b=()):
    """Only a `create` makes a collection. The host signs a purge whose collection is guest G's personAdd, naming
    the item of G's mark M. On G it does nothing: M counts and shows. Break own_target (a purge or a
    collectionDelete names whatever statement it names): the item is absent on G (L48, L23)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    m = R.edit(G, auth=G.person, item=70, fields=['a'])
    R.names = {m.id: 'M'}
    take(R, [G], R.sign(H, 'purge', col=G.person, items=frozenset({70})).id)
    print('  %s: on G, M %s, shows %s; laws that failed: %s' % (lab, N[G.view().est.get(m.id)], field(R, G, m),
                                                              failed(R)))
    M.BREAK.clear()
    return R


def own_delete(b=()):
    """Host device H writes M in the host's private part and signs a collectionDelete whose collection is the
    host's genesis. It does nothing: M's payload stays on H. Break own_target: it deletes the private part, and
    the collection deletion rule erases M's payload on H (L9, L23)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    m = R.edit(H, auth=H.person, item=70, fields=['a'])
    R.names = {m.id: 'M'}
    R.sign(H, 'collectionDelete', col=H.person)
    take(R, [H], R.sign(H, 'create').id)
    print('  %s: M\'s payload on H: %s, shows %s; laws that failed: %s' % (lab, m.id in H.pl, field(R, H, m), failed(R)))
    M.BREAK.clear()
    return R


def own_keydecl():
    """A host device Hm running a modified app signs a rekey that declares a key K for guest G's personAdd, with
    keyboxes for G and the host. Nobody holds K as a key of anything: G's private part keeps its one key, G
    writes there under it, and K is no key of the part on G or H."""
    R, H, G, X, c, g = base()
    Hm = R.new_device(H)
    Hm.bad = True
    k = R.W.newid()
    rk = R.sign(Hm, 'rekey', kn=((G.person, k, frozenset()),), kb=((H.person, frozenset({k})), (G.person, frozenset({k}))))
    take(R, [G, X], rk.id)
    m = R.edit(G, auth=G.person, item=70, fields=['a'])
    print('  K a key of G\'s part on G: %s, on X: %s; G writes under its part\'s key: %s; laws that failed: %s' % (
        any(q[1] == k for q in G.view().keyc), any(q[1] == k for q in X.view().keyc), m.gen == M.okey(G.person),
        failed(R)))
    return R


def last_kinds(b=()):
    """`last` lists the removed person's deviceAdd statements and nothing
    else. Guest G removes its device D; a host device running a modified app removes G with a `last` that lists
    G's deviceAdd and that deviceRemove. On G the deviceRemove is void. Break last_any_kind (any listed
    statement keeps counting): it counts (L23)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    D = R.new_device(G)
    q = R.sign(G, 'deviceRemove', device=D.id, lost=True)
    Hm = R.new_device(H)
    Hm.bad = True
    p = R.sign(Hm, 'personRemove', person=G.person, last=frozenset({G.id, q.id}), cuts={})
    take(R, [G], p.id)
    print('  %s: on G the deviceRemove counts: %s, G\'s deviceAdd counts: %s; laws that failed: %s' % (
        lab, q.id in G.view().cnt, G.id in G.view().cnt, failed(R)))
    M.BREAK.clear()
    return R


def ky2_modded(b=()):
    """Law 38: host device H removes G and writes E under the renewed key.
    Host device X, running a modified app, signs a rekey that seals E's key to G. G can open E: the host can
    always disclose. Law 38 speaks of keyboxes that a host device signed according to the key distribution
    rules, so KY2 holds. Break ky2_any_signer (any statement ever signed): KY2 fails."""
    lab = under(b)
    R, H, G, X, c, g = base()
    p = R.person_remove(H, G.person)
    e = R.edit(H, auth=c, item=7, fields=['a'])
    X.bad = True
    take(R, [X], p.id)
    R.sign(X, 'rekey', kb=((G.person, frozenset({e.gen})),))
    R.ky2end()
    print('  %s: G can open E: %s; laws that failed: %s' % (lab, R.opens(G.person, e.gen), failed(R)))
    M.BREAK.clear()
    return R


def own_stop_keeps(b=()):
    """Guest G writes A, then B over it, in collection c; the host takes both and revokes G's grant: c is a kept
    copy on G, and A of c keeps its payload. G writes A, then B over it, in its private part, and removes itself
    (its own deviceRemove) at once: it has stopped, and A of its private part keeps its payload. Break
    erase_stopped: both are erased (KP)."""
    lab = under(b)
    R, H, G, X, c, g = base()
    ac = R.edit(G, auth=g, item=7, fields=['a'])
    bc = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H], ac.id, bc.id)
    take(R, [G], R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g)).id)
    kc = ac.id in G.pl
    a = R.edit(G, auth=G.person, item=70, fields=['a'])
    R.edit(G, auth=G.person, item=70, fields=['a'])
    take(R, [G], R.sign(G, 'deviceRemove', device=G.id).id)
    print('  %s: after the revoke, A of c held: %s; stopped: %s, A of the private part held: %s; laws that failed: %s' % (
        lab, kc, G.stopped(), a.id in G.pl, failed(R)))
    M.BREAK.clear()
    return R


def cut_unsigned(b=()):
    """A cut-off must follow only signed, authorized headers. Both readers hold G's entry V. Only H receives the
    invalid tip T through a signed sibling M that replaces it. A modified host signs a deviceCut naming T. Both
    readers lack evidence that V is inside. With cut_unsigned_tip, H follows T to V while X cannot, violating C1
    and C3."""
    lab = under(b)
    R, H, G, X, c, g = base()
    Z = R.new_device(H)
    Z.bad = True
    v = R.edit(G, auth=g, item=7, fields=['a'])
    take(R, [H, X], v.id)
    t = R.rogue(G, g, item=8, prev=v.id)
    t.sig = None
    m = R.rogue(G, g, item=8, prev=v.id, replaces=[t.id])
    R.names = {v.id: 'V', t.id: 'T', m.id: 'M'}
    R.give(H, m.id, G)
    R.sign(Z, 'deviceCut', device=G.id, cuts={(G.id, g): frozenset([t.id])})
    R.hs = [H, X]
    R.routed = True
    R.settle()
    R.kyend()
    R.converge()
    print('  %s: same statements: %s; T held by H: %s, by X: %s; V on H: %s, on X: %s; field a on H: %s, on X: %s; laws that '
          'failed: %s' % (lab, H.st == X.st, t.id in H.hd, t.id in X.hd, N[H.view().est.get(v.id)],
                          N[X.view().est.get(v.id)], field(R, H, v), field(R, X, v), failed(R)))
    M.BREAK.clear()
    return R


def names_shown(b=()):
    """H writes O. G writes U over O. H receives U by id without its predecessor and still sees O. H's correction
    must name both O and U. With names_frontier the correction names only U, allowing O's later clock to win on
    a reader missing U."""
    lab = under(b)
    R, H, G, X, c, g = base()
    o = R.edit(H, auth=c, item=7, fields=['a'], time=90)
    take(R, [G], o.id)
    R.edit(G, auth=g, item=8, fields=['z'])
    u = R.edit(G, auth=g, item=7, fields=['a', 'b'])
    Y = R.new_device(G)
    R.give(H, R.edit(Y, auth=g, item=7, fields=['b']).id, Y)
    R.names = {o.id: 'O', u.id: 'U'}
    shows = field(R, H, o)
    w = R.edit(H, auth=c, item=7, fields=['a'], time=3)
    print('  %s: H shows %s and cannot tell U: %s; its correction names O: %s, U: %s; laws that failed: %s' % (
        lab, shows, H.view().est.get(u.id) == NOTYET, o.id in w.replaces, u.id in w.replaces, failed(R)))
    M.BREAK.clear()
    return R


def own_cross_prev(b=()):
    """A private entry must belong to a whole chain. Guest devices A and B hold W. Only A holds P in a collection
    the host has revoked. A stolen device writes N over W with P as its predecessor, then J on another chain
    over N. Both devices reject N and show W. With own_take_unwhole only A accepts N, follows J to W through N,
    and shows J, violating L46."""
    lab = under(b)
    R, H, G, X0, c, g = base()
    A, B = G, fresh(R, G)
    T = fresh(R, G)
    take(R, [B], T.id)
    p = R.edit(H, auth=c, item=7, fields=['a'])
    take(R, [A, T], p.id)
    w = R.edit(A, auth=G.person, item=70, fields=['a'], time=MAXT)
    take(R, [B, T], w.id)
    take(R, [A, B, T], R.sign(H, 'revoke', grant=g, cuts=R.cuts(H, lambda e: e.auth == g)).id)
    n = R.rogue(T, G.person, prev=p.id, replaces=[w.id], item=70, fields=['a'])
    j = R.rogue(T, G.person, prev=None, replaces=[n.id], item=70, fields=['a'])
    R.names = {p.id: 'P', w.id: 'W', n.id: 'N', j.id: 'J'}
    r1, r2 = R.give(A, n.id, T), R.give(B, n.id, T)
    r3, r4 = R.give(A, j.id, T), R.give(B, j.id, T)
    take(R, [B], R.sign(A, 'deviceRemove', device=T.id, lost=True).id)
    r5 = R.give(B, n.id, A) if n.id in A.hd else 'none'
    print('  %s: offered N by T: A %s, B %s; offered J: A %s, B %s; B offered N by A: %s; N held by A: %s, by B: %s; A shows '
          '%s, B shows %s; laws that failed: %s' % (lab, r1, r2, r3, r4, r5, n.id in A.hd, n.id in B.hd, field(R, A, w),
                                                    field(R, B, w), failed(R)))
    M.BREAK.clear()
    return R


def own_stopped_write(b=()):
    """A device that removes itself cannot write to its person's private part, even with explicit authorization.
    The own_stopped_writes break admits the write and violates L48."""
    lab = under(b)
    R, H, G, X, c, g = base()
    take(R, [G], R.sign(G, 'deviceRemove', device=G.id).id)
    e = R.edit(G, auth=G.person, item=70, fields=['a'])
    print('  %s: stopped: %s; wrote to its private part: %s; laws that failed: %s' % (
        lab, G.stopped(), e is not None, failed(R)))
    M.BREAK.clear()
    return R


def own_lost_link():
    """A missing link can make a replaced private value reappear. Y writes W with its clock ahead, D replaces W
    with N and Z replaces N with J. X and Y have W and J but never obtain N before D and Z are removed. Neither
    can establish that J supersedes W and both show W."""
    R, H, G, X0, c, g = base()
    Y = G
    D, Z, X = fresh(R, G), fresh(R, G), fresh(R, G)
    for d in (Y, D, Z, X):
        take(R, [d], D.id, Z.id, X.id)
    w = R.edit(Y, auth=G.person, item=70, fields=['a'], time=MAXT - 1)
    R.give(D, w.id, Y)
    n = R.edit(D, auth=G.person, item=70, fields=['a'])
    R.give(Z, w.id, Y)
    R.give(Z, n.id, D)
    j = R.edit(Z, auth=G.person, item=70, fields=['a'])
    R.names = {w.id: 'W', n.id: 'N', j.id: 'J'}
    R.give(X, w.id, Y)
    R.give(X, j.id, Z)
    for r in (R.sign(Y, 'deviceRemove', device=D.id, lost=True), R.sign(Y, 'deviceRemove', device=Z.id, lost=True)):
        take(R, [X], r.id)
    offers = [R.give(d, n.id, Z) for d in (X, Y)]
    R.give(Y, j.id, X)
    print('  J names %s; N offered by Z to X, Y: %s; X shows %s, Y shows %s; J has seen W, by every entry signed: %s; '
          'laws that failed: %s' % (' '.join(sorted(R.names.get(i, '?') for i in j.replaces)), offers, field(R, X, w),
                                    field(R, Y, w), w.id in R.gseen(j.id), failed(R)))
    return R


def apart_key():
    """The one shape found in which two readers of a collection, active, holding the same statements and handed
    everything that can be handed, end with a field apart: one of them lacks a key (law 40's premise fails). As
    `lost_removal`: R1 is lost with H's backup, so K2, which names R1 in `after`, can never be sealed to Q. X
    writes E under K2: X shows E, Q shows nothing there (C3 counts it: "a header it would not take (nokey)").
    Writing the field again does not end it (the new change is under K2 too). The host's next personRemove makes
    a key that reaches Q, but X's chain in c stays cut short on Q for good: its next entry waits for a `prev` Q
    can never take. A change of the field from the host's other device, under the new key, reaches both, and
    both show it."""
    R, H, G, X, c, g = ybase(mail.MailRun)
    B, gb = guest(R, H, c, to=[G])
    R.hs = [H, X]
    snap = R.snap(H)
    r1 = R.person_remove(H, G.person)
    r2 = R.sign(H, 'revoke', grant=gb, cuts={})
    R.pool.remove(('s', r1.id))
    take(R, [X], r2.id)
    H = R.revive(H, snap)
    R.hs = [H, X]
    take(R, [H], r2.id)
    Q = R.new_person(X)
    gq = R.sign(X, 'grant', col=c, person=Q.person, level='view')
    take(R, [H, Q], gq.id)
    e = R.edit(X, auth=c, item=7, fields=['a'])
    R.names = {e.id: 'E'}
    R.settle()
    s0 = (field(R, X, e), field(R, Q, e))
    e2 = R.edit(X, auth=c, item=7, fields=['a'])
    R.names[e2.id] = 'E2'
    R.settle()
    s1 = (field(R, X, e), field(R, Q, e))
    why = R.why_apart(X, Q, (c, 7, 'a'))
    pr = R.person_remove(X, G.person)
    take(R, [d for d in R.devs if d is not X], pr.id)
    x4 = R.edit(X, auth=c, item=8, fields=['a'])
    e3 = R.edit(H, auth=c, item=7, fields=['a'])
    R.names[e3.id] = 'E3'
    R.settle()
    print('  X, Q show %s, %s; after X writes it again: %s, %s; C3 would say: %s; after the host\'s next removal, X\'s '
          'next change reaches Q: %s; H\'s change of the field: %s, %s; laws that failed: %s' % (
              s0 + s1 + (why, x4.id in Q.hd, field(R, X, e), field(R, Q, e), failed(R))))
    return R


# Expected outcomes for each scenario and its variants.
#   laws  the "failed:" groups the history prints, in order: 'none', or the laws that must be among those that failed
#   has   facts that must appear in what it prints (no raw ids, nothing that depends on set order)
#   base  for a variant: the history it varies; its output must differ from that one's (a break must show)
#   same  the variant is said NOT to change the outcome that matters (no difference asked for)
#   disputed  text and model, or the history's own claim and the model, differ: reported, not failed
def X(laws=(), has=(), base=None, same=False, disputed=None):
    return dict(laws=tuple(laws), has=tuple(has), base=base, same=same, disputed=disputed)


def _laws(out):
    got = []
    for m in re.finditer(r'failed: (none(?:, none)*|[A-Z][A-Z0-9+]*(?: [A-Z][A-Z0-9+]*)*)', out):
        got += m.group(1).split(', ')
    return got


def _norm(out):
    out = re.sub(r'(as written|reading [a-z_]+(?:, keys off)?)', '', out)
    return re.sub(r'\d{6,}', '#', out)


def judge(name, ex, out, outs):
    """What differs from the expectation: a list of lines, empty if none."""
    bad, got = [], _laws(out)
    if len(got) != len(ex['laws']):
        bad.append('laws: expected %s, got %s' % (list(ex['laws']), got))
    else:
        for want, g in zip(ex['laws'], got):
            if want == 'none' and g != 'none' or want != 'none' and (g == 'none' or not set(want.split()) <= set(g.split())):
                bad.append('laws: expected %s, got %s' % (want, g))
    bad += ['missing: %s' % h for h in ex['has'] if h not in out]
    if ex['base'] and not ex['same'] and _norm(out) == _norm(outs.get(ex['base'], '')):
        bad.append('the variant shows nothing its baseline %s does not' % ex['base'])
    return bad


ALIASES = {        # Risks covered by existing histories.
    'risk_removed_reads': 'ky_1', 'risk_lost_removal': 'lost_removal',
    'risk_relay': 'mb_r7'}


def entries():
    T = 'laws that failed'
    return [
        ('l6_byid', l6_byid, X(['none'], ['F1 counts', "X holds G2's deviceAdd"])),
        ('stuck', stuck, X(['none'], ['H : V void, A counts; field a shows value W', 'X : V void, A counts; field a shows value W',
                                      'K2: V void, A counts; field a shows value W'])),
        ('other_collection', other_collection, X(['none'], ['H shows value W, K shows not received W; K cannot get P'])),
        ('header', header, X(['none'], ['E2 void, field a not received E3', 'without E2: field a value E1'])),
        ('flip', flip, X([], ["deviceCut(E4): ['cannot tell', 'cannot tell']", "['counts', 'counts', 'void', 'void']",
                              "take_all: Y offered E4: outside"])),
        ('f6', f6, X(['none'], ['as written: Y shows value P; after asking for U: value C',
                                "U's holders lost: Y shows value P; after asking for U: value P; Y writes it: value W"])),
        ('g1', g1, X(['none', 'L4'], ['the end it holds: X cannot tell', 'the end it holds: X counts'])),
        ('r4a', r4a, X(['none', 'L20'], ["cuts G's device: P counts", "cuts G's device: P void"])),
        ('r4b', r4b, X(['none', 'none'], ['as written: A held by nobody else; X offered E by G: take',
                                          'reading stmt_walk: A held by nobody else; X offered E by G: wait'])),
        ('r4id', r4id, X(['none', 'L1'], ['as written: Y holds E as counts', 'reading id_without_sig: Y holds E as void'])),
        ('r5a', r5a, X(['none', 'L21'], ["H's cut-off names E: False; E on H void, on X not held",
                                         "H's cut-off names E: True; E on H counts, on X cannot tell"])),
        ('r5p', r5p, X(['none', 'S7'], ['after the revoke: stopped', 'after the revoke: payload'])),
        ('r5n', r5n, X(['none', 'L22'], ['E (host) counts, F (guest) counts', 'E (host) void, F (guest) void'])),
        ('r5f', r5f, X(['none', 'none'], ['as written: V holds Z without Z0: E void', 'foreign_named_whole: V holds Z without Z0: E cannot tell'])),
        ('r6f', r6f, X(['none', 'C2'], ['E void, field a shows value O', 'E cannot tell, field a shows value O'])),
        ('r6c', r6c, X(['none', 'S5'], ['as written: E on H void; the revoke names E: False', 'the revoke names E: True'])),
        ('r6s', r6s, X(['none', 'L24', 'L23', 'L23'], ['as written: on X, G2 removed, G\'s access 2',
                                                       'refuse_guest: on X, G2 unknown', 'ignore_remove: on X, G2 active',
                                                       "deny_access: on X, G2 removed, G's access 0"])),
        ('r6a', r6a, X(['none'], ['P not held; T counts; field a shows value T'])),
        ('r7m', r7m, X(['none', 'L3 S4'], ['as written: P on H cannot tell; B names P: True; after U\'s deviceAdd P counts, field a shows value B',
                                           'unheld_dev_void: P on H void; B names P: False'])),
        ('r7c', r7c, X(['none', 'L3 S4'], ['as written: P on X cannot tell, field a absent; after U\'s deviceAdd P counts',
                                           'unheld_dev_void: P on X void'])),
        ('r7d', r7d, X(['none'], ['X holds P: True, P cannot tell, field a absent; X writes W over it: field a value W'])),
        ('r7d byid_checked', lambda: r7d(('byid_checked',)),
         X(['none'], ['X holds P: False, P not held'], base='r7d')),
        ('r7d drop_header', lambda: r7d(('drop_header',)),
         X(['none'], ['X holds P: False, P not held'], base='r7d')),
        ('r7l', r7l, X(['none'], ['X offered it: refuse'])),
        ('r8c', r8c, X(['none', 'S8'], ['W wins: True, A also there: True; A offered again: refetch', 'A offered again: have'])),
        ('mb_r7', mb_r7, X(['none', 'none', 'L10 M1'], ['as written: B offered S and E, not the revocation: E not taken',
                                                         'names_nothing, keys off: B offered S and E, not the revocation: E taken'])),
        ('mb_own', mb_own, X(['none', 'L10 M1'], ['as written: E not taken', 'names_host_only: E taken'])),
        ('mb_restore', mb_restore, X(['none', 'none', 'L10 M1'], ['as written: E2 names E0 as prev, as E1 does: True; without the revocation E2 not taken',
                                                                   'with it: E2 counts, E1 counts',
                                                                   'keys off: E2 names E0 as prev, as E1 does: True; without the revocation E2 taken'])),
        ('mb_recv_restore', mb_recv_restore, X(['none', 'none', 'none', 'none', 'L10 M1', 'L10 M1'],
                                               ['as written: B took the revocation in the session: True; restored, B holds it: False; E not taken',
                                                'after B shows what it holds: E taken', 'memory_gate, keys off: B took the revocation in the session: True; restored, B holds it: False; E taken'])),
        ('mb_clone', mb_clone, X(['none', 'none', 'L10 M1', 'none'], ['as written: receiver cloned: B2 holds the revocation: False; E on B2 not taken',
                                                                     'keys off: receiver cloned: B2 holds the revocation: False; E on B2 taken',
                                                                     'F taken; E not taken'])),
        ('mb_auth1', mb_auth1, X(['none', 'none'], ['before the personRemove: E not taken', 'offered in a session without it: wait',
                                                    'with the personRemove: E taken', 'G0 active on B: False'])),
        ('mb_priv1', mb_priv1, X(['none'], ['H holds the deviceRemove: False; F taken', 'the field shows value F'])),
        ('mb_modded2', mb_modded2, X(['none'], ['E taken', 'the field shows value E'])),
        ('mb_wait', mb_wait, X(['none', 'none'], ['before the personAdd: E not taken', 'X holds the deviceRemove: True; E taken'])),
        ('kc_local', kc_local, X(['none'], ['items per device: [[7], [8]]'])),
        ('kc_losses', kc_losses, X(['none', 'none', 'K3', 'K6', 'K3', 'K3', 'K4', 'K5'], [
            'as written: copies 2, items [7, 9], X1 wins True, shows value, X0 visible False',
            'missing payload: copies 2, items [7, 9], X1 wins True, shows not received, X0 visible True',
            'merge_purge_union: copies 2, items [9]', 'merge_purge_common: copies 2, items [7, 8, 9]',
            'rejoin_replaces: copies 1, items [9]'])),
        ('kc_cut', kc_cut, X(['none', 'K2 KD', 'K3'], ['as written: 2 copies, E current False, E beside True',
                                                     'merge_skip_cut: 2 copies, E current True'])),
        ('kc_unlisted', kc_unlisted, X(['none'], ['U counted then kept True, E beside True'])),
        ('host_laws', host_laws, X(['none', 'L23', 'L24'], [
            'as written: revoke counts True, purge held True', 'host_dep: revoke counts False',
            'refuse_purge: revoke counts True, purge held False'])),
        ('r9p', r9p, X(['none', 'L10'], ['as written: the payload from H before B holds the deviceRemove: wait; after: payload',
                                         'payload_ungated: the payload from H before B holds the deviceRemove: payload'])),
        ('mb_r9d', mb_r9d, X(['none', 'L10'], ["as written: B holds G2's deviceAdd and the deviceRemove: True; F holds E before the deviceRemove: False, after: True; G's first device holds E: False",
                                              "add_apart: B holds G2's deviceAdd and the deviceRemove: False", "G's first device holds E: True"])),
        ('mb_r9m', mb_r9m, X(['none'], ['after the restore B holds E: False; after the item again: E taken'])),
        ('mb_r9e', mb_r9e, X(['none'], ['some device holds the revocation: False; E not taken', 'items left out of M3: 1'])),
        ('mb_r10a', mb_r10a, X(['none', 'MI'], ['as written: B holds the payload: False', 'item_live: B holds the payload: True'])),
        ('mb_r10b', mb_r10b, X(['none'], ['B taken after the first cut-off: False; after the second: B taken'])),
        ('ky_1', ky_1, X(['none'], ['E1 under k1: G cannot open', 'E2 under k0: G can open'])),
        ('ky_2', ky_2, X(['none'], ['k1 closed True, k2 closed True; X writes: nothing (read-only)', "a rekey with ['k3'] after 2 removals",
                                    'X writes under k3: G cannot open, K cannot open'])),
        ('ky_3', ky_3, X(['none'], ['offered E (under k1): nokey', "the repair seals ['k1'] to Q; then E: take", 'Q holds 2 of the 2 honest entries'])),
        ('ky_4', ky_4, X(['none'], ['E under k1: G cannot open', "the new grant seals ['k1'] to G: G can open, and takes E: take"])),
        ('ky_5', ky_5, X(['none'], ['3 new keys', 'the host (3 keys), B (1 keys)'])),
        ('ky_6', ky_6, X(['none'], ['sealed to G: True', 'G can open'])),
        ('ky_7', ky_7, X(['none'], ['taking rule on: E under k1: K cannot open', 'K offered E by H: not offered', 'then H writes under k1'])),
        ('ky_7 taking_off', lambda: ky_7(('taking_off',)), X(['none'], ['taking rule off: E under k1: K cannot open', 'K offered E by H: not offered'],
                                                             base='ky_7', same=True)),
        ('ky_8', ky_8, X(['none'], ['taking rule on: the cut-off carries 0 keys; G takes E: take; G2 offered E by G: not given'])),
        ('ky_8 taking_off', lambda: ky_8(('taking_off',)), X(['L10'], ['taking rule off', 'G2 offered E by G: take, can open'], base='ky_8')),
        ('ky_9', ky_9, X(['none'], ['K without the rekey: holds it: False, writes: nothing (read-only)', 'with the rekey: holds it: True, writes under k3',
                                    'G cannot open, B cannot open'])),
        ('ky_10', ky_10, X(['none'], ['names 0 removals and is sealed to K: True', 'k1 closed True, k2 closed True; H writes: nothing (read-only)',
                                      'G cannot open, K cannot open'])),
        ('ky_11', ky_11, X(['none'], ['F1 (the key of d): nokey; F2 (a key nobody declared): nokey; F3 (its key, after F2): wait', "X's entry: take"])),
        ('ky_11 no_prev_gate', lambda: ky_11(('no_prev_gate',)),
         X(['none'], ['F3 (its key, after F2): take'], base='ky_11')),
        ('ky_12', ky_12, X(['none'], ['both keys sealed to G: True', 'writes under k2: G can open', 'H (both) writes: nothing (read-only)', "G cannot open"])),
        ('loop_grant', loop_grant, X(['none'], ['0 keys made'])),
        ('loop_add', loop_add, X(['none'], ['0 keys made'])),
        ('loop_cross', loop_cross, X(['none'], ['0 keys made'])),
        ('loop_removal', loop_removal, X(['none'], ['k2 sealed to P: False; X writes under it: P cannot open'])),
        ('loop_removal seal_unheld', lambda: loop_removal(('seal_unheld',)), X(['KY2'], ['k2 sealed to P: True; X writes under it: P can open'],
                                                                              base='loop_removal')),
        ('opaque_data', opaque_data, X(['none'], ['Q offered C: wait, shows value A', "['take', 'take'], shows value C"])),
        ('opaque_two', opaque_two, X(['none'], ['Q offered E: take, the next of its chain: take', "H's entry: take"])),
        ('opaque_keys', opaque_keys, X(['none'], ['Q offered T: take'])),
        ('opaque_other', opaque_other, X(['none'], ['B offered E: take'])),
        ('opaque_model', opaque_model, X(['none'], ['X offered T: take; the field shows value O'])),
        ('foreign_block', foreign_block, X(['none'], ["K offered F and U: ['take', 'take']; K holds P: False; field a shows value F, field b value",
                                                      'H writes b, naming P: False', 'on K b value B, c value', 'in d nothing changed: True'])),
        ('foreign_block wait_header_key', lambda: foreign_block(('wait_header_key',)), X(['C1 C3'], ["K offered F and U: ['nokey'"], base='foreign_block')),
        ('foreign_data', foreign_data, X(['none'], ['B offered F: take; B holds Q: False; field a on B shows value F'])),
        ('revoke_exact', revoke_exact, X(['none', 'none'], ['revoked grant: G a victim: True, G cannot open', 'hidden grant: G a victim: False, G can open'])),
        ('restore_rekeys', restore_rekeys, X(['none'], ['keys made by rekey: 5 (removals times devices: 4)'])),
        ('retry_keyed', retry_keyed, X(['none'], ['Q and S lack B: value A, value A', 'value E, value E'])),
        ('remove_overflow', remove_overflow, X(['none'], ['declares 1 keys, the rekey 2', '[False, True, True]',
                                                          "['cannot open', 'cannot open', 'cannot open']"])),
        ('whole_local', whole_local, X(['none'], ["X holds U's deviceAdd: False; Z whole: False; E void"])),
        ('whole_local global_whole', lambda: whole_local(('global_whole',)), X(['none'], ['Z whole: True; E void'], base='whole_local')),
        ('foreign_named_cut', foreign_named_cut, X(['none'], ["U's deviceAdd late: E void, after the removal void, at the end void"])),
        ('foreign_named_cut early', lambda: foreign_named_cut(late=False),
         X(['none'], ["U's deviceAdd early: E void, after the removal void, at the end void"], base='foreign_named_cut', same=True)),
        ('foreign_named_cut foreign_named_whole', lambda: foreign_named_cut(('foreign_named_whole',)),
         X(['L3'], ['after the removal cannot tell'], base='foreign_named_cut')),
        ('foreign_named_cut foreign_named_whole early', lambda: foreign_named_cut(('foreign_named_whole',), False),
         X(['L3'], ['after the removal cannot tell'], base='foreign_named_cut early')),
        ('auth_unheld', auth_unheld, X(['none'], ['X holds q: False; P kept: False'])),
        ('auth_unheld auth_global', lambda: auth_unheld(('auth_global',)), X(['KY3'], ['P kept: True'], base='auth_unheld')),
        ('purge_asks', purge_asks,
         X(['none'], ["X asks for 90 headers; after the purge 0; after 30 more 0; after G's removal 0;"])),
        ('purge_asks ask_purged', lambda: purge_asks(('ask_purged',)),
         X(['none'], ["X asks for 90 headers; after the purge 90; after 30 more 120; after G's removal 120;"],
           base='purge_asks')),
        ('ask_former', ask_former, X(['none'], ['cutoffs: B held by W+W2; t absent, asked again 1, then B held: True',
                                                'data: B held by W; t absent, asked again 1, then B held: True',
                                                'privacy: B held by W+W2; t absent, asked again 1, then B held: True',
                                                'model: B held by W+W2; t absent, asked again 1, then B held: True'])),
        ('ask_former ask_readers_only', lambda: ask_former(('ask_readers_only',)),
         X(['none'], ['cutoffs: B held by W+W2; t absent, asked again 0, then B held: False', 'model: B held by W+W2; t absent, asked again 0, then B held: False'],
           base='ask_former')),
        ('ask_former ask_any_giver', lambda: ask_former(('ask_any_giver',)), X(['KY4'], ['asked again 1, then B held: True'], base='ask_former')),
        ('host_box', host_box, X(['none'], ['X holds K: True', 'B holds K: True'])),
        ('host_box defer_host_box', lambda: host_box(('defer_host_box',)), X(['KY4 KY6'], ['X holds K: False', 'B holds K: False'], base='host_box')),
        ('repeat_decl', repeat_decl, X(['none'], ['K open, R read last: True, S read last: True'])),
        ('repeat_decl decl_last', lambda: repeat_decl(('decl_last',)), X(['L1'], ['S read last: False'], base='repeat_decl')),
        ('grant_old_key', grant_old_key, X(['none'], ['the grant seals 2 keys; Q offered E: take'])),
        ('grant_old_key grant_newest_only', lambda: grant_old_key(('grant_newest_only',)),
         X(['KY6'], ['the grant seals 1 keys; Q offered E: nokey; after the password: take'], base='grant_old_key')),
        ('ask_unlisted', ask_unlisted, X(['none'], ['asked again, taken 0; t on Q absent',
                                                    'a direct hand-over from D: take, B held by Q True'])),
        ('ask_unlisted keep_contacts', lambda: ask_unlisted(('keep_contacts',)), X(['none'], ['asked again, taken 1'],
                                                                                    base='ask_unlisted')),
        ('deleted_asks', deleted_asks,
         X(['none'], ["X asks for 90 headers; after G's removal 90; after a new collection and the old one deleted 0;"])),
        ('deleted_asks ask_deleted', lambda: deleted_asks(('ask_deleted',)),
         X(['KY4'], ["X asks for 90 headers; after G's removal 90; after a new collection and the old one deleted 90;"],
           base='deleted_asks')),
        ('erase_deleted', erase_deleted, X(['none'], ["on H, E's payload erased True, its header held True, E wins True; on Y (cut) erased False"])),
        ('erase_deleted erase_kept', lambda: erase_deleted(('erase_kept',)), X(['L9'], ['on Y (cut) erased True'], base='erase_deleted')),
        ('erase_lost', erase_lost, X(['none'], ['A erased while no cut-off covers G: False'])),
        ('erase_lost erase_lost', lambda: erase_lost(('erase_lost',)), X(['L9'], ['A erased while no cut-off covers G: True'], base='erase_lost')),
        ('erase_lost_seen', erase_lost_seen, X(['none'], ["X's C over B wins True; A erased while G is only reported lost: False; once a cut-off covers G: True"])),
        ('erase_lost_seen erase_lost_seen', lambda: erase_lost_seen(('erase_lost_seen',)), X(['L9'], ['A erased while G is only reported lost: True'], base='erase_lost_seen')),
        ('lost_removal', lost_removal, X(['none', 'none'], ["two host devices: E under K2 (open on X: True); Q offered E: nokey; the password: nothing signed; then E: nokey; law 40's premise fails: True; G active on H True, on X True",
                                                            "under the new key: wait; E: nokey; a change from another host device: take"])),
        ('lost_removal one host device', lambda: lost_removal(False),
         X(['none', 'none'], ['one host device: E under K2 (open on H: True); Q offered E: nokey', "law 40's premise fails: True"], base='lost_removal', same=True)),
        ('two_creates', two_creates, X(['none'], ['A read last: (True, False); Z read last: (True, False)'])),
        ('risk_person_key', risk_person_key, X(['none'], ['G adds G2: take, active on X True; G removes G2: take, active False',
                                                          "G's grant, purge and removal of X: ['refuse', 'refuse', 'take'], X active True, G's access 2",
                                                          'a device G adds: void, active False'])),
        ('risk_cutoff_received', risk_cutoff_received, X(['none'], ["on K: E void, field a's winner A; E0 counts, field b's winner E0; G holds E with its payload: True"])),
        ('private_refuses', private_refuses, X(['none'], ["offered to H, X and Y: ['refuse']; state unchanged on each: True; people on X: 1, grants: 0, open keys of c: 1"])),
        ('private_lost_device', private_lost_device, X(['none'], ['X (holds the cut) offered E: outside; Y (not yet) offered E: take, shows value E',
                                                                  'Y after the cut: E void, shows value A',
                                                                  'X may give it to L False, H False', "key opens on L: True"])),
        ('private_never_read_only', private_never_read_only, X(['none'], ['on Y, collections with an open key: 3 of 3; closed keys: 0',
                                                                          'on H: [True, True, True], on X: [True, True, True]; rekeys signed: 0'])),
        ('create_two', create_two, X(['none'], ['as written: keys of D on X: 1, held 1, open 1'])),
        ('create_two keys_anywhere', lambda: create_two(('keys_anywhere',)), X(['L23'], ['keys of D on X: 2'], base='create_two')),
        ('create_box', create_box, X(['none'], ['as written: K holds a key of c: False, of D: False'])),
        ('create_box keys_anywhere', lambda: create_box(('keys_anywhere',)), X(['L23'], ['K holds a key of c: True'], base='create_box')),
        ('hosts_stop', hosts_stop, X(['none'], ["host devices active: 0; G's open keys of c: 0; law 40's premise fails: True"])),
        ('ky4_declaration', ky4_declaration, X(['none'], ["as written: X active and holds every removal the keys name: True; the rekey may reach X, Q: [False, False]; Q holds K: False; law 40's premise fails: True"])),
        ('ky4_declaration ky4_removals_only', lambda: ky4_declaration(('ky4_removals_only',)), X(['KY4'], ["law 40's premise fails: False"], base='ky4_declaration')),
        ('stranded_removal', stranded_removal, X(['none'], ["R survives on H: True; H may hand it to Y, Q: [False, False]; the password on Y: nothing to sign; law 40's premise fails: True"])),
        ('settings_key', settings_key, X(['KY6'], ['as written: keys of c on X: 1; held: 1; law 42 on the statement: False'])),
        ('settings_key keys_anywhere', lambda: settings_key(('keys_anywhere',)), X(['KY6 L23'], ['keys of c on X: 2'], base='settings_key')),
        ('risk_read_only', risk_read_only, X(['none'], ['X held d: False; before the removal H writes to d: True, G cannot open',
                                                        'on H after both, open keys of d: 0, H writes: nothing, K writes: nothing',
                                                        'a rekey with 1 new keys; then H writes: True, K writes: True, G cannot open, cannot open'])),
        ('risk_cut_unfair', risk_cut_unfair, X(['none'], ["G's two entries void, void; the host's counts; G holds both with payloads: True"])),
        ('risk_names_less', risk_names_less, X(['none'], ["G2's B void, field a's winner A; G's entry counts"])),
        ('risk_undeliverable', risk_undeliverable, X(['none'], ['field a on X: value E; after everything is delivered: value E; the host writes it: value F'])),
        ('risk_lost_device', risk_lost_device, X(['none'], ['X holds the report: True; offered E: take, E counts', "after the host's cut: E void"])),
        ('risk_unheard', risk_unheard, X(['none'], ['X offered E: take, shows value E', 'K, holding the removal, offered E: outside',
                                                    "X after the removal: E void, field a's winner A"])),
        ('risk_other_grant', risk_other_grant, X(['none'], ['E2, H unaware of g3: G can open; after the host removes G, E3: G cannot open'])),
        ('risk_tie', risk_tie, X(['none'], ["field a on X: value G, also there ['H']; X picks: value X, also there []"])),
        ('risk_move', risk_move, X(['none'], ['item 8 on X: value the move', "item 7: value G's late change", 'after the pick: value the late change, picked'])),
        ('risk_late_cutoff', risk_late_cutoff, X(['none'], ['A erased on X: True; after the cut-off: not received A; offered A by H: refetch, shows value A'])),
        ('own_cut', own_cut, X(['none'], ["as written: the cut lists 1 chain(s) of D, its private chain among them: False; on K: M counts, G's private field a shows value M"])),
        ('own_cut own_cut', lambda: own_cut(('own_cut',)), X(['L46'], ["on K: M void"], base='own_cut')),
        ('own_foreign', own_foreign, X(['none'], ['as written: offered P by G: H notown, B notown; offered P by Hm: H nokey; P held by H False, by B False'])),
        ('own_foreign own_key_all', lambda: own_foreign(('own_key_all',)), X(['L45'], ['offered P by G: H notown, B notown; offered P by Hm: H take; P held by H True'], base='own_foreign')),
        ('own_removed_giver', own_removed_giver, X(['none'], ['as written: Y (holds the removal) offered M by D: notown; X (has not heard) offered M by D: take; Y offered M by X: take; Y shows value M, X shows value M'])),
        ('own_removed_giver own_from_removed', lambda: own_removed_giver(('own_from_removed',)), X(['L47'], ['Y (holds the removal) offered M by D: take'], base='own_removed_giver')),
        ('own_other_writer', own_other_writer, X(['none'], ['as written: G offered F by its writer: notown; by Mo: refuse; devices that count F: 0'])),
        ('own_other_writer own_any_writer', lambda: own_other_writer(('own_any_writer',)), X(['L11 L21'], ['G offered F by its writer: notown; by Mo: take', 'G among them: True'], base='own_other_writer')),
        ('own_grant', own_grant, X(['none'], ["as written: F is of a private part: False; B has access to it by G's state: False; G offered F by its writer: wait; by Mo: wait; devices that count F: 0"])),
        ('own_grant own_grant_col', lambda: own_grant(('own_grant_col',)), X(['L11'], ['F is of a private part: True', 'G offered F by its writer: take', 'G among them: True'], base='own_grant')),
        ('cut_unsigned', cut_unsigned, X(['none'], ['as written: same statements: True; T held by H: True, by X: False; V on H: cannot tell, on X: cannot tell'])),
        ('cut_unsigned cut_unsigned_tip', lambda: cut_unsigned(('cut_unsigned_tip',)), X(['C3'], ['V on H: counts, on X: cannot tell'], base='cut_unsigned')),
        ('names_shown', names_shown, X(['none'], ['as written: H shows value O and cannot tell U: True; its correction names O: True, U: True'])),
        ('names_shown names_narrow', lambda: names_shown(('names_narrow',)),
         X(['none'], ['its correction names O: True, U: False'], base='names_shown')),
        ('names_shown names_frontier', lambda: names_shown(('names_frontier',)), X(['W'], ['its correction names O: False, U: True'], base='names_shown')),
        ('own_cross_prev', own_cross_prev, X(['none'], ['as written: offered N by T: A wait, B wait', 'N held by A: False, by B: False; A shows value W, B shows value W'])),
        ('own_cross_prev own_take_unwhole', lambda: own_cross_prev(('own_take_unwhole',)), X(['L46'], ['offered N by T: A take, B wait', 'B offered N by A: wait', 'A shows not received J, B shows value W'], base='own_cross_prev')),
        ('own_stopped_write', own_stopped_write, X(['none'], ['as written: stopped: True; wrote to its private part: False'])),
        ('own_stopped_write own_stopped_writes', lambda: own_stopped_write(('own_stopped_writes',)), X(['L48'], ['wrote to its private part: True'], base='own_stopped_write')),
        ('own_person_removed', own_person_removed, X(['none'], ['stopped: G True, K True; G may hand K M3: False, offered: none, K would take it: stopped; K writes there: False; unchanged on G: True, on K: True; K holds M1 M2, shows value M1, value M2, absent; M1 on K counts; private headers held by H, X: 0, 0'])),
        ('own_named', own_named, X(['none'], ['H offered E: take; H asks for P: True, of G host; taken in three syncs: 0; P held by H: False; field a on H shows value E'])),
        ('own_mail_left', own_mail_left, X(['none'], ['M left for Y in an item: True; Y holds the removal: True; M taken from the item: False; why not: notown'])),
        ('own_last', own_last, X(['none'], ['as written: on A after the removal: M counts, value M, B listed False; after a second that lists nothing: M counts, value M'])),
        ('own_last own_last_voids', lambda: own_last(('own_last_voids',)), X(['L46 L48'], ['on A after the removal: M void'], base='own_last')),
        ('own_stuffed', own_stuffed, X(['none'], ['as written: before, A shows value E3; C names E1 E2 E3; A shows value C; ids A asks for: 0'])),
        ('own_stuffed own_names_lacking', lambda: own_stuffed(('own_names_lacking',)), X(['KY4'], ['ids A asks for: 3'], base='own_stuffed')),
        ('own_purge', own_purge, X(['none'], ['as written: on G, M counts, shows value M'])),
        ('own_purge own_target', lambda: own_purge(('own_target',)), X(['L48'], ['shows absent'], base='own_purge')),
        ('own_delete', own_delete, X(['none'], ["as written: M's payload on H: True, shows value M"])),
        ('own_delete own_target', lambda: own_delete(('own_target',)), X(['L9'], ["M's payload on H: False"], base='own_delete')),
        ('own_keydecl', own_keydecl, X(['none'], ["K a key of G's part on G: False, on X: False; G writes under its part's key: True"])),
        ('last_kinds', last_kinds, X(['none'], ["as written: on G the deviceRemove counts: False, G's deviceAdd counts: True"])),
        ('last_kinds last_any_kind', lambda: last_kinds(('last_any_kind',)), X(['L23'], ['the deviceRemove counts: True'], base='last_kinds')),
        ('ky2_modded', ky2_modded, X(['none'], ['as written: G can open E: True'])),
        ('ky2_modded ky2_any_signer', lambda: ky2_modded(('ky2_any_signer',)), X(['KY2'], ['G can open E: True'], base='ky2_modded')),
        ('own_stop_keeps', own_stop_keeps, X(['none'], ['as written: after the revoke, A of c held: True; stopped: True, A of the private part held: True'])),
        ('own_stop_keeps erase_stopped', lambda: own_stop_keeps(('erase_stopped',)), X(['KP'], ['A of c held: False', 'A of the private part held: False'], base='own_stop_keeps')),
        ('own_lost_link', own_lost_link, X(['none'], ["J names N; N offered by Z to X, Y: ['notown', 'notown']; X shows value W, Y shows value W; J has seen W, by every entry signed: True"])),
        ('apart_key', apart_key, X(['none'], ['X, Q show value E, absent; after X writes it again: value E2, absent', 'C3 would say: a header it would not take (nokey)', "X's next change reaches Q: False; H's change of the field: value E3, value E3"])),
        ('ky_table', ky_table, X([], ['taking rule on, keys on    history 1: (0, 0, 0, 0)  history 7: (0, 0, 0, 0)  history 8: (0, 0, 0, 1)',
                                      'taking rule on, keys off   history 1: (0, 0, 1, 0)  history 7: (0, 0, 2, 0)  history 8: (0, 0, 0, 1)',
                                      'taking rule off, keys on   history 1: (0, 0, 0, 0)  history 7: (0, 0, 0, 0)  history 8: (0, 1, 0, 1)',
                                      'taking rule off, keys off  history 1: (1, 0, 1, 0)  history 7: (1, 0, 2, 0)  history 8: (0, 1, 0, 1)'])),
    ]


def main():
    import io
    import contextlib
    outs, bad, disputed, agreed = {}, [], [], 0
    for name, f, ex in entries():
        if ' ' in name:
            print('  ... and:')
        else:
            print(name + ': ' + f.__doc__)
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            f()
        out = buf.getvalue()
        M.BREAK.clear()
        M.MODE.clear()
        sys.stdout.write(out)
        outs[name] = out
        diff = judge(name, ex, out, outs)
        if ex['disputed']:
            disputed.append((name, ex['disputed'], diff))
        elif diff:
            bad.append((name, diff))
        else:
            agreed += 1
    n = len(outs)
    print('== expected outcomes: %d histories and variants (%d variants), %d as expected, %d DISPUTED, %d not as expected'
          % (n, sum(' ' in k for k in outs), agreed, len(disputed), len(bad)))
    print('   accepted risks with a history: %d (%d of them existing histories: %s)' % (
        sum(k.startswith('risk_') for k in outs) + len(ALIASES), len(ALIASES),
        ', '.join('%s = %s' % kv for kv in sorted(ALIASES.items()))))
    for name, why, diff in disputed:
        print('   DISPUTED %s: %s%s' % (name, why, ('; differs: ' + ' | '.join(diff)) if diff else '; agrees now'))
    for name, diff in bad:
        print('   NOT AS EXPECTED %s: %s' % (name, ' | '.join(diff)))
    sys.exit(1 if bad else 0)


if __name__ == '__main__':
    main()
