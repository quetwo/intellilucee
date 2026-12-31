package com.quetwo.intellilucee.editor

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.quetwo.intellilucee.debugger.CFMLProfileLineSpan
import com.quetwo.intellilucee.debugger.CFMLProfileResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class CFMLProfileInlayHintsProviderTest : BasePlatformTestCase() {

    @Test
    fun testHintsUseSourceSpanStartLineAndSkipInvalidLocations() {
        val file = myFixture.configureByText("index.cfm", "first\r\nsecond\r\nthird")
        val path = file.virtualFile.path
        val modificationStamp = myFixture.editor.document.modificationStamp
        val result = CFMLProfileResult(
            targetPath = path,
            documentModificationStamp = modificationStamp,
            lines = listOf(
                CFMLProfileLineSpan(path, 2, 3, 4, 1_500_000),
                CFMLProfileLineSpan(path, 0, 1, 1, 10_000),
                CFMLProfileLineSpan(path, 1, 4, 1, 10_000),
                CFMLProfileLineSpan("/elsewhere.cfm", 1, 1, 1, 10_000)
            ),
            evictedRequests = 0,
            linesTruncated = false
        )

        val hints = CFMLProfileInlayHintsProvider.buildHints(file.text, path, modificationStamp, result)
        assertEquals(1, hints.size)
        assertEquals(myFixture.editor.document.getLineEndOffset(1), hints.single().offset)
        assertEquals("1.50 ms inclusive / 4x (lines 2-3)", hints.single().text)
        assertTrue(hints.single().tooltip.contains("not an individual-statement timing"))
    }

    @Test
    fun testDocumentEditsInvalidateCapturedHints() {
        val file = myFixture.configureByText("index.cfm", "<cfset value = 1>")
        val path = file.virtualFile.path
        val capturedStamp = myFixture.editor.document.modificationStamp
        val result = CFMLProfileResult(
            targetPath = path,
            documentModificationStamp = capturedStamp,
            lines = listOf(CFMLProfileLineSpan(path, 1, 1, 1, 250_000)),
            evictedRequests = 0,
            linesTruncated = false
        )

        assertEquals(1, CFMLProfileInlayHintsProvider.buildHints(file.text, path, capturedStamp, result).size)
        assertTrue(CFMLProfileInlayHintsProvider.buildHints(file.text, path, capturedStamp + 1, result).isEmpty())
    }
}