package com.dpallesen.circle.text

import android.app.assist.AssistStructure
import android.text.InputType
import android.view.View

/** Collects visible text and its screen position from the assist structure apps provide. */
object AssistReader {

    fun collect(structure: AssistStructure?): List<TextNode> {
        if (structure == null) return emptyList()
        val out = mutableListOf<TextNode>()
        for (i in 0 until structure.windowNodeCount) {
            val w = structure.getWindowNodeAt(i)
            w.rootViewNode?.let { walk(it, w.left, w.top, out) }
        }
        return out
    }

    private fun walk(node: AssistStructure.ViewNode, ox: Int, oy: Int, out: MutableList<TextNode>) {
        if (node.visibility != View.VISIBLE) return
        val x = ox + node.left
        val y = oy + node.top
        val text = node.text?.toString()
        if (!text.isNullOrBlank() && !isPassword(node.inputType) && node.width > 0 && node.height > 0) {
            out.add(TextNode(text, Box(x, y, x + node.width, y + node.height)))
        }
        for (c in 0 until node.childCount) {
            walk(node.getChildAt(c), x - node.scrollX, y - node.scrollY, out)
        }
    }

    private fun isPassword(type: Int): Boolean {
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        return when (cls) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }
}
