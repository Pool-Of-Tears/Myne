/**
 * Copyright (c) [2022 - Present] Stɑrry Shivɑm
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package com.starry.myne.epub

import android.graphics.BitmapFactory
import android.util.Log
import com.starry.myne.epub.models.HtmlSpan
import com.starry.myne.epub.models.ReaderItem
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.parser.Tag
import org.jsoup.parser.TagSet
import java.io.File
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Parses an XML file from an EPUB archive and extracts the title and body content.
 *
 * @property fileAbsolutePath The absolute path of the XML file.
 * @property data The raw data of the XML file.
 * @property zipFile The map of file paths to their respective [EpubParser.EpubFile] instances.
 * @property fragmentId The ID of the element where the chapter starts, null for the start of the file.
 * @property endFragmentIds The IDs of the elements where other chapters start.
 * @property isContinuation Whether the file continues a chapter that starts in a previous file.
 */
class EpubXMLFileParser(
    val fileAbsolutePath: String,
    val data: ByteArray,
    private val zipFile: Map<String, EpubParser.EpubFile>,
    private val fragmentId: String? = null,
    private val endFragmentIds: Set<String> = emptySet(),
    private val isContinuation: Boolean = false
) {

    /**
     * Represents the output of the XML document parsing.
     *
     * @property title The title of the XML document.
     * @property body The body content of the XML document as a list of [ReaderItem].
     * @property reachedEndFragment Whether another chapter starts later in this XML document.
     */
    data class Output(
        val title: String?,
        val body: List<ReaderItem>,
        val reachedEndFragment: Boolean
    )

    // The parent folder of the XML file.
    private val fileParentFolder: File = File(fileAbsolutePath).parentFile ?: File("")

    companion object {
        const val TAG = "EpubXMLFileParser"

        private const val HEADER_SELECTORS =
            "h1, h2, h3, h4, h5, h6, .title, .chapter-title, .header"

        /**
         * List of tags that should be treated as inline elements.
         * These tags will not trigger a line break (new ReaderItem.Text).
         */
        private val INLINE_TAGS = setOf(
            "a", "abbr", "b", "bdi", "bdo", "big", "br", "cite", "code", "del", "dfn",
            "em", "font", "i", "ins", "kbd", "mark", "q", "rp", "rt", "ruby", "s",
            "samp", "small", "span", "strike", "strong", "sub", "sup", "time", "u",
            "var", "wbr"
        )
    }


    /**
     * Parses the input data as an XML document and returns the title and body content.
     *
     * @return [Output] The title and body content of the XML document.
     */
    fun parseAsDocument(): Output {
        // XHTML files can contain empty tags like <a id="..."/>. By default they are read as
        // opening tags, which then wrap the rest of the document.
        val parser = Parser.htmlParser()
            .tagSet(TagSet.Html().onNewTag { it.set(Tag.SelfClose) })
        val document = Jsoup.parse(data.inputStream(), "UTF-8", "", parser)
        val bodyElement = document.body()

        // A chapter whose fragment is missing starts at the beginning of its file,
        // so there is nothing left for the previous chapter.
        if (isContinuation && endFragmentIds.any { document.getElementById(it) == null }) {
            return Output(title = "", body = emptyList(), reachedEndFragment = true)
        }

        val fragmentElement = fragmentId?.let { document.getElementById(it) }
        if (fragmentId != null && fragmentElement == null) {
            Log.w(TAG, "Fragment $fragmentId not found. Using the start of the file.")
        }
        val endElement = findEndElement(bodyElement, fragmentElement)
        endElement?.removeEverythingFrom()

        val header = when {
            // The title belongs to the file where the chapter starts.
            isContinuation -> null
            fragmentId == null -> document.selectFirst(HEADER_SELECTORS)
            else -> fragmentElement?.selectFirst(HEADER_SELECTORS)
        }
        val title = header?.text() ?: ""

        // The fragment itself is never removed, its position in the document is still needed.
        if (header !== fragmentElement) header?.remove()

        val bodyContent = if (fragmentElement == null || fragmentElement === bodyElement) {
            processNodes(bodyElement.childNodes())
        } else {
            // A <div> can hold more than its title, so it is kept even if it is the header.
            val isTitleOnly = header === fragmentElement && fragmentElement.tagName() != "div"
            val fragmentNodes = if (isTitleOnly) emptyList() else listOf(fragmentElement)
            // The chapter goes on after the fragment and then after each of its parents.
            processNodes(fragmentNodes + fragmentElement.nextSiblingNodes()) +
                    fragmentElement.parents().takeWhile { it !== bodyElement }
                        .flatMap { processNodes(it.nextSiblingNodes()) }
        }

        return Output(
            title = title.smartTrim(),
            body = bodyContent,
            reachedEndFragment = endElement != null
        )
    }

    // Finds the first element after the start of this chapter where another chapter starts.
    private fun findEndElement(body: Element, startElement: Element?): Element? {
        if (endFragmentIds.isEmpty()) return null
        val elements = body.allElements
        // If the start is not found (-1), the chapter starts at the beginning of the file.
        val startIndex = elements.indexOfFirst { it === startElement }
        return elements.withIndex()
            .filter { it.value.id() in endFragmentIds }
            // Unclosed tags are repeated by the HTML parser, only the first one is a start.
            .distinctBy { it.value.id() }
            .firstOrNull { it.index > startIndex }?.value
    }

    // Removes this element and everything that comes after it in the document.
    private fun Element.removeEverythingFrom() {
        for (node in listOf(this) + parents()) {
            val parent = node.parent() ?: break
            val nodesToKeep = parent.childNodes().take(node.siblingIndex() + 1)
            parent.empty().appendChildren(nodesToKeep)
        }
        // The end can be the <body> itself, so its content has to go too.
        empty()
        remove()
    }

    /**
     * Parses the input data as an image and returns the [ReaderItem.Image].
     *
     * @param absolutePathImage The absolute path of the image file.
     * @return [ReaderItem.Image] The image path and aspect ratio.
     */
    private fun parseAsImage(absolutePathImage: String): ReaderItem.Image {
        // Use run catching so it can be run locally without crash
        val bitmap = zipFile[absolutePathImage]?.data?.runCatching {
            BitmapFactory.decodeByteArray(this, 0, this.size)
        }?.getOrNull()

        return ReaderItem.Image(
            path = absolutePathImage,
            yrel = bitmap?.let { it.height.toFloat() / it.width.toFloat() } ?: 1.45f
        )
    }

    // Rewrites the image node to XML for the next stage.
    private fun declareImgEntry(node: Node): ReaderItem.Image {
        val attrs = node.attributes().associate { it.key to it.value }
        val relPathEncoded = attrs["src"] ?: attrs["xlink:href"] ?: ""

        val absolutePathImage = File(fileParentFolder, relPathEncoded.decodedURL)
            .canonicalFile
            .toPath()
            .invariantSeparatorsPathString
            .removePrefix("/")

        return parseAsImage(absolutePathImage)
    }

    private fun processNodes(nodes: List<Node>): List<ReaderItem> {
        val items = mutableListOf<ReaderItem>()
        val inlineBuffer = mutableListOf<Node>()

        fun addParagraph(paragraphNodes: List<Node>) {
            val spans = paragraphNodes.map { it.toHtmlSpan() }
            if (spans.any { it.isNotBlank() }) {
                items.add(ReaderItem.Text(spans))
            } else {
                // A paragraph without text can still hold images.
                paragraphNodes.filterIsInstance<Element>()
                    .flatMap { it.select("img, image") }
                    .mapTo(items) { declareImgEntry(it) }
            }
        }

        fun flushInlineBuffer() {
            addParagraph(inlineBuffer)
            inlineBuffer.clear()
        }

        for (node in nodes) {
            when (node) {
                is TextNode -> {
                    inlineBuffer.add(node)
                }

                is Element -> {
                    val tagName = node.tagName()
                    when (tagName) {
                        in INLINE_TAGS -> {
                            // Paragraphs that are wrapped in an inline tag stay separate items.
                            if (node.allElements.any { it.isBlock }) {
                                flushInlineBuffer()
                                items.addAll(processNodes(node.childNodes()))
                            } else {
                                inlineBuffer.add(node)
                            }
                        }

                        "p" -> {
                            flushInlineBuffer()
                            addParagraph(node.childNodes())
                        }

                        in listOf("img", "image") -> {
                            flushInlineBuffer()
                            items.add(declareImgEntry(node))
                        }

                        "pre" -> {
                            flushInlineBuffer()
                            // For code blocks, we want to preserve all whitespace.
                            items.add(ReaderItem.CodeBlock(node.wholeText()))
                        }

                        "blockquote" -> {
                            flushInlineBuffer()
                            val spans = node.childNodes().map { it.toHtmlSpan() }
                            if (spans.any { it.isNotBlank() }) {
                                items.add(ReaderItem.Blockquote(spans))
                            }
                        }

                        else -> {
                            // Recursively process children of unknown blocks, but keep them as blocks
                            flushInlineBuffer()
                            items.addAll(processNodes(node.childNodes()))
                        }
                    }
                }
            }
        }
        flushInlineBuffer()

        // Filter out leading and trailing empty items to avoid extra spacing
        // at the start or bottom of chapters.
        val finalItems = items.toMutableList()
        while (finalItems.isNotEmpty() && finalItems.first().isTrulyEmpty()) {
            finalItems.removeAt(0)
        }
        while (finalItems.isNotEmpty() && finalItems.last().isTrulyEmpty()) {
            finalItems.removeAt(finalItems.size - 1)
        }

        return finalItems
    }

    private fun ReaderItem.isTrulyEmpty(): Boolean {
        return when (this) {
            is ReaderItem.Text -> spans.all { !it.isNotBlank() }
            is ReaderItem.Blockquote -> spans.all { !it.isNotBlank() }
            is ReaderItem.CodeBlock -> code.isEmpty()
            is ReaderItem.Image -> false
        }
    }

    private fun HtmlSpan.isNotBlank(): Boolean {
        return when (this) {
            is HtmlSpan.Text -> text.any { !it.isWhitespace() && it != '\u00A0' && it != '\u200B' }
            is HtmlSpan.Tag -> name == "br" || children.any { it.isNotBlank() }
        }
    }

    private fun Node.toHtmlSpan(): HtmlSpan {
        return when (this) {
            is TextNode -> HtmlSpan.Text(this.wholeText)
            is Element -> HtmlSpan.Tag(
                name = this.tagName(),
                attributes = this.attributes().associate { it.key to it.value },
                children = this.childNodes().map { it.toHtmlSpan() }
            )

            else -> HtmlSpan.Text("")
        }
    }
}
