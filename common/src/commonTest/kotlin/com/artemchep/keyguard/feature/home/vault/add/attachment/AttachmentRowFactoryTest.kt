package com.artemchep.keyguard.feature.home.vault.add.attachment

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AttachmentRowFactoryTest {
    @Test
    fun `remote skeleton attachment preserves remote identity`() {
        val output = SkeletonAttachment.Remote(
            size = "2 KB",
            identity = SkeletonAttachment.Remote.Identity(
                id = "remote-1",
            ),
            name = "invoice.pdf",
        )

        val attachment = assertIs<CreateRequest.Attachment.Remote>(
            output.toRequest(),
        )
        assertEquals("remote-1", attachment.id)
        assertEquals("invoice.pdf", attachment.name)
    }

    @Test
    fun `local skeleton attachment preserves local metadata`() {
        val output = SkeletonAttachment.Local(
            size = "2 KB",
            identity = SkeletonAttachment.Local.Identity(
                id = "local-1",
                uri = leParseUri("content://attachment/file"),
                size = 2048L,
                keyBase64 = "attachment-key",
            ),
            name = "invoice.pdf",
        )

        val attachment = assertIs<CreateRequest.Attachment.Local>(
            output.toRequest(),
        )
        assertEquals("local-1", attachment.id)
        assertEquals("content://attachment/file", attachment.uri.toString())
        assertEquals(2048L, attachment.size)
        assertEquals("attachment-key", attachment.keyBase64)
        assertEquals("invoice.pdf", attachment.name)
    }

    @Test
    fun renameBeforeRenderRetainsTheOriginalIdentity() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val original = SkeletonAttachment.Remote(SkeletonAttachment.Remote.Identity("remote"), "old", "2 KB")
        val row = with(AttachmentRowFactory()) { scope.bind("file", original) }
        requireNotNull(row.item.state.value.name.onChange)("new")
        assertEquals(CreateRequest.Attachment.Remote("remote", "new"), row.read()?.toRequest())
    }
}
