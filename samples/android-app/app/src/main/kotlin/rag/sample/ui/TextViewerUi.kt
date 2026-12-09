package rag.sample.ui

/**
 * The text viewer (Phase 15 step 1): a section's stored text with the hit's paragraph highlighted. An implementation
 * builds the screen when created (a title line above a scrollable, selectable body) and performs every change to it.
 */
interface TextViewerUi {

    /** Shows [message] as the body, plain (e.g. "This passage isn't in the index any more."). */
    fun showMessage(message: String)

    /**
     * Shows [text] as the body with the characters `highlightStart until highlightEnd` on a yellow background
     * (`Color.argb(90, 255, 213, 0)`), and once laid out scrolls so the highlight's first line sits 120 px below the top
     * (never above the start).
     */
    fun showText(text: String, highlightStart: Int, highlightEnd: Int)
}
