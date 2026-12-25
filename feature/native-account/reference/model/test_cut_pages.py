"""Compare every delivery order with a single unlimited removal. Run python3 -I -B test_cut_pages.py."""
from copy import deepcopy
from itertools import permutations
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import cex
import model as m


class CutPages(unittest.TestCase):
    def test_delivery(self):
        run, host, guest, _, collection, grant = cex.base()
        world = run.W
        old = run.edit(host, auth=collection, item=41, fields=['pwd'])
        cex.take(run, [guest], old.id)
        new = run.edit(guest, auth=grant, item=41, fields=['pwd'])
        first = run.edit(guest, auth=grant, item=42, fields=['name'])
        second = run.edit(guest, auth=grant, item=43, prev=new.id, fields=['name'])
        unseen = run.edit(guest, auth=grant, item=44, fields=['name'])
        cex.take(run, [host], new.id, first.id, second.id)
        host.pl.update([new.id, first.id, second.id])  # cex.take can deliver headers alone
        before = set(host.st)
        original = run.person_remove(host, guest.person)
        full = host.view()
        key = (collection, 41, 'pwd')
        self.assertEqual(('value', new.id), m.shown(world, full, host.pl, key))
        # Put the last list and the two ends into three pages. Drop every ancestor hint.
        chain = guest.id, grant
        records = [chain + (i,) for i in sorted([first.id, second.id])]
        links = []
        for index, ends in enumerate([[], records[:1], records[1:]]):
            page = m.Obj(id=world.newid(), kind='cutPage', by=world.host, sig=('P', world.host),
                         scope=original.kind, target=guest.person, index=index,
                         previous=links[-1] if links else None, devices=sorted(original.last) if not index else [],
                         records=ends)
            world.S[page.id] = page
            links.append(page.id)
        root = deepcopy(original)
        root.pages, root.last, root.cuts = (links[-1], len(links)), frozenset(), {}
        world.S[root.id] = root
        for order in permutations([root.id] + links):
            for erased in (False, True):
                device = m.Device(world, host.person)
                device.id, device.st, device.hd = host.id, set(before), set(host.hd)
                device.pl = host.pl - {old.id} if erased else host.pl | {old.id}
                for i in order:
                    self.assertEqual('take', device.take_stmt(i))
                    self.assertEqual('have', device.take_stmt(i))
                    view = device.view()
                    self.assertIn(guest.id, view.cnt)
                    if root.id not in device.st:
                        self.assertIn((guest.person, collection), view.access)
                        self.assertFalse(view.pending)
                    elif i != order[-1]:
                        self.assertNotIn((guest.person, collection), view.access)
                        self.assertFalse(view.devs[guest.id][1])
                        self.assertIn(key, view.pending)
                        self.assertNotIn(key, view.win)
                        self.assertNotIn(key, view.names)
                        self.assertFalse(device.erase())
                        self.assertIn(new.id, device.pl)
                self.assertFalse(view.pending)
                self.assertEqual(full.est, view.est)
                self.assertEqual(full.win, view.win)
                self.assertEqual(full.devs, view.devs)
                self.assertEqual(('value', new.id), m.shown(world, view, device.pl, key))
                late = m.compute(world, device.st, device.hd | {unseen.id}, person=host.person)
                self.assertEqual(m.VOID, late.est[unseen.id])
        # Contradictory page chain. Even holding all named objects never implies an empty cut.
        page.target = host.person
        self.assertIsNone(m.evidence(world, device.st, root))
        self.assertIn(key, m.compute(world, device.st, device.hd, person=host.person).pending)


if __name__ == '__main__':
    unittest.main()
