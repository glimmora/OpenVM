package com.openvm

import android.text.Spanned
import android.text.style.StyleSpan
import com.openvm.ui.legal.legalDocumentSpanned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * LegalDocumentScreen rendering: the spanned body must lead with the
 * "Last updated" line and carry every section heading (bolded) so the
 * Terms / Privacy pages are never blank or truncated.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LegalDocumentSpannedTest {

    @Test
    fun termsBodyLeadsWithLastUpdatedAndContainsAllHeadings() {
        val spanned = legalDocumentSpanned(LegalDocuments.Kind.TERMS)
        val text = spanned.toString()

        assertTrue(
            "body must start with the Last updated line",
            text.startsWith("Last updated: ${LegalDocuments.LAST_UPDATED}")
        )
        LegalDocuments.termsSections.forEach { section ->
            assertTrue("missing heading: ${section.heading}", text.contains(section.heading))
            assertTrue(
                "missing body of ${section.heading}",
                text.contains(section.body.take(40))
            )
        }
    }

    @Test
    fun privacyBodyContainsAllHeadings() {
        val text = legalDocumentSpanned(LegalDocuments.Kind.PRIVACY).toString()
        LegalDocuments.privacySections.forEach { section ->
            assertTrue("missing heading: ${section.heading}", text.contains(section.heading))
        }
    }

    @Test
    fun headingsAreBoldedRelativeSizeBodyIsPlain() {
        val spanned = legalDocumentSpanned(LegalDocuments.Kind.TERMS)
        val boldSpans = spanned.getSpans(0, spanned.length, StyleSpan::class.java)
        assertEquals(
            "every section heading should be bolded",
            LegalDocuments.termsSections.size,
            boldSpans.size
        )
        boldSpans.forEach { span ->
            val spanText = spanned.subSequence(
                spanned.getSpanStart(span),
                spanned.getSpanEnd(span)
            ).toString()
            assertTrue("bold span should cover a heading, was: $spanText",
                LegalDocuments.termsSections.any { it.heading == spanText })
        }
        // Headings are exclusively bold-marked (body text carries no StyleSpans).
        boldSpans.forEach { span ->
            assertEquals(Spanned.SPAN_EXCLUSIVE_EXCLUSIVE, spanned.getSpanFlags(span))
        }
    }

    @Test
    fun bothKindsProduceNonEmptyMarkdown() {
        LegalDocuments.Kind.values().forEach { kind ->
            val md = LegalDocuments.markdown(kind)
            assertTrue("$kind markdown should not be blank", md.isNotBlank())
            assertTrue("$kind markdown needs a title", md.startsWith("# ${kind.title}"))
            assertTrue("$kind markdown needs a heading", md.contains("## "))
        }
    }
}
