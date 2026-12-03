package io.element.android.features.messages.impl.timeline.factories.event

import android.text.Spannable
import android.text.TextPaint
import android.text.style.URLSpan
import androidx.core.text.getSpans

/**
 * Haven: links found in a message's text are drawn like the links of its HTML (link colour, no underline). A plain
 * [URLSpan] is always underlined, and in the timeline's tight lines that underline runs into the next line and is cut
 * off below the last.
 */
internal fun CharSequence.havenWithoutLinkUnderlines(): CharSequence {
    val spannable = this as? Spannable ?: return this
    for (span in spannable.getSpans<URLSpan>(0, spannable.length)) {
        if (span is HavenLinkSpan || span.javaClass != URLSpan::class.java) continue
        val start = spannable.getSpanStart(span)
        val end = spannable.getSpanEnd(span)
        val flags = spannable.getSpanFlags(span)
        spannable.removeSpan(span)
        spannable.setSpan(HavenLinkSpan(span.url), start, end, flags)
    }
    return spannable
}

/** A [URLSpan] in the link colour without an underline, like the rich text library's own link span. */
private class HavenLinkSpan(url: String) : URLSpan(url) {
    override fun updateDrawState(ds: TextPaint) {
        val underline = ds.isUnderlineText
        super.updateDrawState(ds)
        ds.isUnderlineText = underline
    }
}
