package com.artemchep.keyguard.feature.home.vault.folders

import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class FolderBrowseTreeTest {
    @Test
    fun `path folders with missing ancestors are exposed as real roots`() {
        val folders = listOf(
            folder(id = "1", name = "Work/Clients/Acme"),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1"),
            parent = null,
        )
        assertEquals(null, root.current)
        assertEquals(listOf("Work/Clients/Acme"), root.items.map { it.name })
        assertFalse(root.items.single().hasVisibleChildren)
        assertEquals(setOf("1"), root.items.single().directFolderIds)
        assertEquals(setOf("1"), root.items.single().descendantFolderIds)

        val staleParent = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1"),
            parent = FoldersRoute.Args.Parent(
                accountId = accountId,
                folderId = "missing",
            ),
        )
        assertEquals(null, staleParent.current)
        assertTrue(staleParent.missing)
        assertEquals(emptyList(), staleParent.items)
    }

    @Test
    fun `nested path routes expose their current node including filtered ancestors and leaves`() {
        val folders = listOf(
            folder(id = "1", name = "Work"),
            folder(id = "2", name = "Work/Clients"),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("2"),
            parent = null,
        )
        val work = root.items.single()
        assertTrue(work.hasVisibleChildren)
        val workScreen = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("2"),
            parent = work.anchor,
        )
        assertEquals("Work", workScreen.current?.name)
        assertEquals(setOf("1"), workScreen.current?.directFolderIds)
        assertEquals(setOf("1", "2"), workScreen.current?.descendantFolderIds)

        val clients = workScreen.items.single()
        val clientsScreen = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("2"),
            parent = clients.anchor,
        )
        assertEquals("Clients", clientsScreen.current?.name)
        assertEquals(setOf("2"), clientsScreen.current?.directFolderIds)
        assertEquals(emptyList(), clientsScreen.items)
    }

    @Test
    fun `path folders use nearest real ancestor when intermediate path is missing`() {
        val folders = listOf(
            folder(id = "1", name = "Work"),
            folder(id = "2", name = "Work/Clients/Acme"),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2"),
            parent = null,
        )
        val work = root.items.single()
        assertEquals("Work", work.name)
        assertEquals(setOf("1"), work.directFolderIds)
        assertEquals(setOf("1", "2"), work.descendantFolderIds)
        assertTrue(work.hasVisibleChildren)

        val children = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2"),
            parent = work.anchor,
        )
        val acme = children.items.single()
        assertEquals("Clients/Acme", acme.name)
        assertEquals(setOf("2"), acme.directFolderIds)
        assertFalse(acme.hasVisibleChildren)
    }

    @Test
    fun `parent id folders expose root child and grandchild levels`() {
        val folders = listOf(
            folder(
                id = "1",
                name = "Work",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
            folder(
                id = "2",
                name = "Clients",
                parentId = "1",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
            folder(
                id = "3",
                name = "Acme",
                parentId = "2",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2", "3"),
            parent = null,
        )
        assertEquals(listOf("Work"), root.items.map { it.name })
        assertEquals(setOf("1", "2", "3"), root.items.single().descendantFolderIds)

        val clients = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2", "3"),
            parent = root.items.single().anchor,
        )
        assertEquals("Work", clients.current?.name)
        assertEquals(setOf("1", "2", "3"), clients.current?.descendantFolderIds)
        assertEquals(listOf("Clients"), clients.items.map { it.name })

        val acme = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2", "3"),
            parent = clients.items.single().anchor,
        )
        assertEquals(listOf("Acme"), acme.items.map { it.name })
    }

    @Test
    fun `same name folders in one account remain separate browse nodes`() {
        FolderHierarchyMode.entries.forEach { mode ->
            val folders = listOf(
                folder(id = "1", name = "Work", hierarchyMode = mode),
                folder(id = "2", name = "Work", hierarchyMode = mode),
            )

            val root = buildFolderBrowseTree(
                folders = folders,
                visibleFolderIds = setOf("1", "2"),
                parent = null,
            )

            assertEquals(listOf("Work", "Work"), root.items.map { it.name }, mode.name)
            assertEquals(
                setOf(setOf("1"), setOf("2")),
                root.items.mapTo(mutableSetOf()) { it.directFolderIds },
            )
            assertEquals(2, root.items.map { it.key }.distinct().size)

            root.items.forEach { work ->
                val workScreen = buildFolderBrowseTree(
                    folders = folders,
                    visibleFolderIds = setOf("1", "2"),
                    parent = work.anchor,
                )
                assertEquals(work.directFolderIds, workScreen.current?.directFolderIds)
            }
        }
    }

    @Test
    fun `same path folders in different accounts stay separate`() {
        val folders = listOf(
            folder(id = "1", accountId = "account1", name = "Work"),
            folder(id = "2", accountId = "account1", name = "Work/Clients"),
            // The same id as in the first account.
            folder(id = "1", accountId = "account2", name = "Work"),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2"),
            parent = null,
        )

        assertEquals(2, root.items.size)
        assertEquals(setOf("account1", "account2"), root.items.mapTo(mutableSetOf()) { it.anchor.accountId })
        assertEquals(2, root.items.map { it.key }.distinct().size)

        val childrenByAccountId = root.items.associate { item ->
            val screen = buildFolderBrowseTree(
                folders = folders,
                visibleFolderIds = setOf("1", "2"),
                parent = item.anchor,
            )
            item.anchor.accountId to screen.items.map { it.name }
        }
        assertEquals(
            mapOf(
                "account1" to listOf("Clients"),
                "account2" to emptyList(),
            ),
            childrenByAccountId,
        )
    }

    @Test
    fun `stable folder route follows a path rename`() {
        val folder = folder(id = "1", name = "Work")
        val initialNode = buildFolderBrowseTree(
            folders = listOf(folder),
            visibleFolderIds = setOf(folder.id),
            parent = null,
        ).items.single()

        val renamed = folder.copy(name = "Business")
        val screen = buildFolderBrowseTree(
            folders = listOf(renamed),
            visibleFolderIds = setOf(renamed.id),
            parent = initialNode.anchor,
        )

        assertEquals("Business", screen.current?.name)
        assertEquals("1", screen.current?.anchor?.folderId)
        assertEquals(initialNode.key, screen.current?.key)
    }

    @Test
    fun `path prefix rename cascades through descendants`() {
        val folders = listOf(
            folder(id = "1", name = "Work"),
            folder(id = "2", name = "Work/Clients"),
            folder(id = "3", name = "Work/Clients/Acme"),
        )
        val node = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id },
            parent = null,
        ).items.single()

        val renameMap = createFolderRenameMap(
            nodes = listOf(node),
            namesByNodeKey = mapOf(node.key to "Business"),
        )

        assertEquals(
            mapOf(
                "1" to "Business",
                "2" to "Business/Clients",
                "3" to "Business/Clients/Acme",
            ),
            renameMap,
        )
    }

    @Test
    fun `renaming duplicate path node affects only its displayed subtree`() {
        val folders = listOf(
            folder(id = "2", name = "Work"),
            folder(id = "3", name = "Work/Clients"),
            folder(id = "1", name = "Work"),
        )
        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id },
            parent = null,
        )
        val owner = root.items.single { it.anchor.folderId == "1" }
        val other = root.items.single { it.anchor.folderId == "2" }

        assertEquals(
            mapOf(
                "1" to "Business",
                "3" to "Business/Clients",
            ),
            createFolderRenameMap(
                nodes = listOf(owner),
                namesByNodeKey = mapOf(owner.key to "Business"),
            ),
        )
        assertEquals(
            mapOf("2" to "Personal"),
            createFolderRenameMap(
                nodes = listOf(other),
                namesByNodeKey = mapOf(other.key to "Personal"),
            ),
        )
    }

    @Test
    fun `nested selected renames follow the actual parent folder identity`() {
        val folders = listOf(
            folder(id = "2", name = "Work"),
            folder(id = "3", name = "Work/Clients"),
            folder(id = "1", name = "Work"),
        )
        val visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id }
        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = null,
        )
        val owner = root.items.single { it.anchor.folderId == "1" }
        val other = root.items.single { it.anchor.folderId == "2" }
        val child = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = owner.anchor,
        ).items.single()

        assertEquals(
            mapOf(
                "1" to "Business",
                "2" to "Personal",
                "3" to "Business/Customers",
            ),
            createFolderRenameMap(
                nodes = listOf(other, child, owner),
                namesByNodeKey = mapOf(
                    owner.key to "Business",
                    other.key to "Personal",
                    child.key to "Customers",
                ),
            ),
        )
    }

    @Test
    fun `path rename uses resolved parent when intermediate ancestor is missing`() {
        val folders = listOf(
            folder(id = "1", name = "Work"),
            folder(id = "2", name = "Work/Clients/Acme"),
            folder(id = "3", name = "Work/Clients/Acme/Prod"),
        )
        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id },
            parent = null,
        )
        val node = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id },
            parent = root.items.single().anchor,
        ).items.single()

        val renameMap = createFolderRenameMap(
            nodes = listOf(node),
            namesByNodeKey = mapOf(node.key to "Partners/Acme"),
        )

        assertEquals(
            mapOf(
                "2" to "Work/Partners/Acme",
                "3" to "Work/Partners/Acme/Prod",
            ),
            renameMap,
        )
    }

    @Test
    fun `parent id folders in a cycle or without their parent are exposed as real roots`() {
        val folders = listOf(
            folder(
                id = "1",
                name = "Alpha",
                parentId = "2",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
            folder(
                id = "2",
                name = "Beta",
                parentId = "1",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
            folder(
                id = "3",
                name = "Orphan",
                parentId = "missing",
                hierarchyMode = FolderHierarchyMode.ParentId,
            ),
        )

        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2", "3"),
            parent = null,
        )

        assertEquals(listOf("Alpha", "Beta", "Orphan"), root.items.map { it.name })
        // Neither folder of the cycle is a descendant of the other.
        root.items.forEach { item ->
            assertEquals(item.directFolderIds, item.descendantFolderIds)
            assertFalse(item.hasVisibleChildren)
        }
    }

    @Test
    fun `real intermediate folders nest where a bare delimiter name would not`() {
        val folders = listOf(
            folder(id = "1", name = "A"),
            folder(id = "2", name = "A/B"),
            folder(id = "3", name = "A/B/C"),
        )

        // A bare `A/B/C` with no real ancestors collapses into a single root node
        // (see `path folders with missing ancestors are exposed as real roots`);
        // with real `A` and `A/B` folders the same leaf path must instead expose
        // three distinct nesting levels.
        val visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id }
        val root = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = null,
        )
        val a = root.items.single()
        assertEquals("A", a.name)
        assertTrue(a.hasVisibleChildren)
        assertEquals(setOf("1", "2", "3"), a.descendantFolderIds)

        val b = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = a.anchor,
        ).items.single()
        assertEquals("B", b.name)
        assertTrue(b.hasVisibleChildren)

        val c = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = b.anchor,
        ).items.single()
        assertEquals("C", c.name)
        assertFalse(c.hasVisibleChildren)
    }

    @Test
    fun `visible child folder count reflects visible direct children`() {
        val folders = listOf(
            folder(id = "1", name = "Work"),
            folder(id = "2", name = "Work/Clients"),
            folder(id = "3", name = "Work/Partners"),
        )
        val visibleFolderIds = folders.mapTo(mutableSetOf()) { it.id }

        val work = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = null,
        ).items.single()

        // The badge counts the visible direct child nodes (Clients, Partners).
        assertEquals(1, work.directFolderIds.size)
        assertEquals(2, work.visibleChildFolderCount)

        // A hidden child must not be counted.
        val workPartial = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = setOf("1", "2"),
            parent = null,
        ).items.single()
        assertEquals(1, workPartial.visibleChildFolderCount)

        // A leaf with no children has a zero count.
        val clients = buildFolderBrowseTree(
            folders = folders,
            visibleFolderIds = visibleFolderIds,
            parent = work.anchor,
        ).items.single { it.name == "Clients" }
        assertEquals(0, clients.visibleChildFolderCount)
    }

    private fun folder(
        id: String,
        accountId: String = Companion.accountId,
        name: String,
        parentId: String? = null,
        hierarchyMode: FolderHierarchyMode = FolderHierarchyMode.Path,
    ) = DFolder(
        id = id,
        accountId = accountId,
        revisionDate = Instant.fromEpochMilliseconds(0),
        service = BitwardenService(
            version = BitwardenService.VERSION,
        ),
        deleted = false,
        synced = true,
        name = name,
        parentId = parentId,
        hierarchyMode = hierarchyMode,
    )

    private companion object {
        const val accountId = "account"
    }
}
