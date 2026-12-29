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

package com.starry.myne

import android.graphics.Bitmap
import com.google.common.truth.Truth.assertThat
import com.starry.myne.epub.EpubParser
import com.starry.myne.epub.models.HtmlSpan
import com.starry.myne.epub.models.ReaderItem
import com.starry.myne.epub.parseXMLFile
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34]) // Run on Android 14
class EpubParserTest {

    private lateinit var epubParser: EpubParser
    private lateinit var testEpubFile: ByteArray
    private lateinit var testEpubWithTocFile: ByteArray

    @Before
    fun setup() {
        epubParser = EpubParser()
        // Create a sample EPUB file for testing
        testEpubFile = createSampleEpubFile(hasToc = false)
        testEpubWithTocFile = createSampleEpubFile(hasToc = true)
    }

    @Test
    fun testCreateEpubBookFromInputStream() = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubFile)
        val epubBook = epubParser.createEpubBook(inputStream, true)

        assertThat(epubBook.title).isEqualTo("Test Book")
        assertThat(epubBook.author).isEqualTo("Test Author")
        assertThat(epubBook.language).isEqualTo("en")
        assertThat(epubBook.chapters.map { it.title }).containsExactly("Chapter 1", "Chapter 2")
        assertThat(epubBook.images).isNotEmpty()
        assertThat(epubBook.coverImage).isNotNull()

    }

    @Test
    fun testCreateEpubBookFromFilePath(): Unit = runBlocking {
        val tempFile = createTempEpubFile(testEpubFile)
        val epubBook = epubParser.createEpubBook(tempFile.absolutePath, true)

        assertThat(epubBook.title).isEqualTo("Test Book")
        assertThat(epubBook.author).isEqualTo("Test Author")
        assertThat(epubBook.language).isEqualTo("en")
        assertThat(epubBook.chapters.map { it.title }).containsExactly("Chapter 1", "Chapter 2")
        assertThat(epubBook.images).isNotEmpty()
        assertThat(epubBook.coverImage).isNotNull()

        tempFile.delete()
    }

    @Test
    fun testParseUsingTocFile(): Unit = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubWithTocFile)
        val epubBook = epubParser.createEpubBook(inputStream, shouldUseToc = true)

        assertThat(epubBook.chapters).isNotEmpty()
        assertThat(epubBook.chapters.map { it.title }).containsExactly("Chapter 1", "Chapter 2")
    }

    @Test
    fun testParseUsingSpine(): Unit = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubFile)
        // Should not use TOC since it's not present in the EPUB file
        val epubBook = epubParser.createEpubBook(inputStream, shouldUseToc = true)

        assertThat(epubBook.chapters).isNotEmpty()
        assertThat(epubBook.chapters.map { it.title }).containsExactly("Chapter 1", "Chapter 2")
    }

    @Test
    fun testParseUsingSpineWithToc(): Unit = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubWithTocFile)
        // Should not use TOC since it's disabled.
        val epubBook = epubParser.createEpubBook(inputStream, shouldUseToc = false)

        assertThat(epubBook.chapters).isNotEmpty()
        assertThat(epubBook.chapters.map { it.title }).containsExactly("Chapter 1", "Chapter 2")
    }

    @Test
    fun testParseXmlDoesNotResolveExternalResources() {
        val externalFile = File.createTempFile("epub-external", ".xml")
        try {
            externalFile.writeText("external content that is not a DTD")
            val externalUri = externalFile.toURI()
            val documentWithDtd = parseXMLFile(
                """<!DOCTYPE ncx SYSTEM "$externalUri"><ncx><navMap/></ncx>""".toByteArray()
            )
            val documentWithEntity = parseXMLFile(
                """<!DOCTYPE ncx [<!ENTITY external SYSTEM "$externalUri">]><ncx>&external;</ncx>""".toByteArray()
            )

            assertThat(documentWithDtd!!.getElementsByTagName("navMap").length).isEqualTo(1)
            assertThat(documentWithEntity!!.documentElement.textContent).isEmpty()
        } finally {
            externalFile.delete()
        }
    }

    @Test
    fun testParseImages() = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubFile)
        val epubBook = epubParser.createEpubBook(inputStream, true)

        assertThat(epubBook.images).isNotEmpty()
        assertThat(epubBook.images.map { it.absPath }).contains("image1.jpg")
        assertThat(epubBook.images.map { it.absPath }).contains("image2.png")
    }

    @Test
    fun testParseCoverImage() = runBlocking {
        val inputStream = ByteArrayInputStream(testEpubFile)
        val epubBook = epubParser.createEpubBook(inputStream, true)

        assertThat(epubBook.coverImage).isNotNull()
        assertThat(epubBook.coverImage).isInstanceOf(Bitmap::class.java)
        assertThat(epubBook.coverImage!!.byteCount).isGreaterThan(0)
    }

    @Test
    fun testTocChapterContinuesInFollowingFiles(): Unit = runBlocking {
        // The ToC only points to the titles, the text comes after them or in the next files.
        val chapters = readChapters(
            files = listOf(
                "title1.xhtml" to "<p>ONE</p>",
                "text1a.xhtml" to "<p>First text.</p>",
                "text1b.xhtml" to "<h2>Not in the ToC</h2><p>More text.</p>",
                "title2.xhtml" to "<p>TWO</p>",
                "text2.xhtml" to "<p>Second text.</p>",
                // The end of the second chapter is in the same file as the next ones.
                "rest.xhtml" to """<p>Second end.</p><h2 id="c3">Three</h2><p>Third text.</p>
                    <div id="c4"><p>FOUR</p></div><p>Fourth text.</p>"""
            ),
            toc = listOf("title1.xhtml", "title2.xhtml", "rest.xhtml#c3", "rest.xhtml#c4")
        )

        assertThat(chapters).containsExactly(
            listOf("ONE", "First text.", "Not in the ToC", "More text."),
            listOf("TWO", "Second text.", "Second end."),
            listOf("Third text."),
            listOf("FOUR", "Fourth text.")
        ).inOrder()
    }

    @Test
    fun testTocChaptersInOneFileAreNotRepeated(): Unit = runBlocking {
        val chapters = readChapters(
            files = listOf(
                "book.xhtml" to """
                    <h1 id="title">The Book</h1>
                    <div id="part"><h2>Part One</h2>
                        <div><h3 id="c1">One</h3><p>First text.</p></div>
                        <p>First end.</p>
                    </div>
                    <div><div><h3 id="c2">Two</h3><p>Second text.</p></div>
                    </div>
                    <p>Second end.</p><p><a><img src="image.png"/></a></p><pre/>
                    <h3 id="c3"><a id="link"/>Three</h3>
                    <p>Third text.</p>
                    <p>Third end.</p>
                """,
                "end.xhtml" to "<p>The end.</p>"
            ),
            toc = listOf(
                "book.xhtml#title", "book.xhtml#part", "book.xhtml#c1",
                "book.xhtml#c2", "book.xhtml#c3", "end.xhtml", "end.xhtml"
            )
        )

        assertThat(chapters).containsExactly(
            emptyList<String>(),
            emptyList<String>(),
            listOf("First text.", "First end."),
            listOf("Second text.", "Second end.", "image.png"),
            listOf("Third text.", "Third end."),
            emptyList<String>(),
            listOf("The end.")
        ).inOrder()
    }

    @Test
    fun testTocWithMissingFragment(): Unit = runBlocking {
        val chapters = readChapters(
            files = listOf(
                "one.xhtml" to "<h1>One</h1><p>First text.</p>",
                "two.xhtml" to "<h1>Two</h1><p>Second text.</p>",
                "three.xhtml" to "<h1>Three</h1><p>Third text.</p>",
                "four.xhtml" to "<h1>Four</h1><p>Fourth text.</p>"
            ),
            toc = listOf("one.xhtml", "two.xhtml#missing", "three.xhtml", "four.xhtml")
        )

        assertThat(chapters).containsExactly(
            listOf("First text."),
            listOf("Two", "Second text."),
            listOf("Third text."),
            listOf("Fourth text.")
        ).inOrder()
    }

    // Reads the text and image items of each chapter of a book with the given files and ToC entries.
    private suspend fun readChapters(
        files: List<Pair<String, String>>, toc: List<String>
    ): List<List<String>> {
        val manifest = files.joinToString("") { (name, _) ->
            """<item id="$name" href="$name" media-type="application/xhtml+xml"/>"""
        }
        val spine = files.joinToString("") { (name, _) -> """<itemref idref="$name"/>""" }
        val navPoints = toc.joinToString("") {
            """<navPoint><navLabel><text>Title</text></navLabel><content src="$it"/></navPoint>"""
        }
        val metadataFiles = listOf(
            "META-INF/container.xml" to
                    """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""",
            "content.opf" to """<package><metadata/><manifest>$manifest
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest>
                <spine toc="ncx">$spine</spine></package>""",
            "toc.ncx" to "<ncx><navMap>$navPoints</navMap></ncx>"
        )

        val content = ByteArrayOutputStream()
        ZipOutputStream(content).use { zip ->
            val pages = files.map { (name, body) -> name to "<html><body>$body</body></html>" }
            for ((name, text) in metadataFiles + pages) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }

        val epubFile = createTempEpubFile(content.toByteArray())
        try {
            val book = epubParser.createEpubBook(epubFile.absolutePath, shouldUseToc = true)
            return book.chapters.map { chapter ->
                epubParser.getChapterBody(book.filePath, chapter).body.map { item ->
                    if (item is ReaderItem.Image) item.path
                    else (item as ReaderItem.Text).spans.joinToString("") { it.plainText() }.trim()
                }
            }
        } finally {
            epubFile.delete()
        }
    }

    private fun HtmlSpan.plainText(): String = when (this) {
        is HtmlSpan.Text -> text
        is HtmlSpan.Tag -> children.joinToString("") { it.plainText() }
    }

    // Creates a sample EPUB file with two chapters and two images
    private fun createSampleEpubFile(hasToc: Boolean): ByteArray {
        val containerXml = """
           <?xml version="1.0" encoding="UTF-8"?>
           <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
               <rootfiles>
                   <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/>
               </rootfiles>
           </container>
       """.trimIndent()

        val contentOpf = """
           <?xml version="1.0" encoding="UTF-8"?>
           <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="BookId" version="2.0">
               <metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
                   <dc:title>Test Book</dc:title>
                   <dc:creator opf:role="aut">Test Author</dc:creator>
                   <dc:language>en</dc:language>
                   <meta name="cover" content="cover-image"/>
               </metadata>
               <manifest>
                   <item id="cover-image" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/>
                   <item id="chapter1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
                   <item id="chapter2" href="chapter2.xhtml" media-type="application/xhtml+xml"/>
                   <item id="image1" href="image1.jpg" media-type="image/jpeg"/>
                   <item id="image2" href="image2.png" media-type="image/png"/>
                   ${if (hasToc) "<item id=\"toc\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>" else ""}
               </manifest>
               <spine toc="${if (hasToc) "toc" else ""}">
                   <itemref idref="chapter1"/>
                   <itemref idref="chapter2"/>
               </spine>
           </package>
       """.trimIndent()

        val chapter1 = """
           <?xml version="1.0" encoding="UTF-8"?>
           <!DOCTYPE html>
           <html xmlns="http://www.w3.org/1999/xhtml">
               <head>
                   <title>Chapter 1</title>
               </head>
               <body>
                   <h1>Chapter 1</h1>
                   <p>This is the content of Chapter 1.</p>
                   <img src="image1.jpg" alt="Image 1"/>
               </body>
           </html>
       """.trimIndent()

        val chapter2 = """
           <?xml version="1.0" encoding="UTF-8"?>
           <!DOCTYPE html>
           <html xmlns="http://www.w3.org/1999/xhtml">
               <head>
                   <title>Chapter 2</title>
               </head>
               <body>
                   <h1>Chapter 2</h1>
                   <p>This is the content of Chapter 2.</p>
                   <img src="image2.png" alt="Image 2"/>
               </body>
           </html>
       """.trimIndent()

        val tocNcx = """
           <?xml version="1.0" encoding="UTF-8"?>
           <!DOCTYPE ncx PUBLIC "-//NISO//DTD ncx 2005-1//EN" "http://www.daisy.org/z3986/2005/ncx-2005-1.dtd">
           <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
               <head>
                   <meta name="dtb:uid" content="urn:uuid:1234567890"/>
                   <meta name="dtb:depth" content="2"/>
                   <meta name="dtb:totalPageCount" content="0"/>
                   <meta name="dtb:maxPageNumber" content="0"/>
                   <docTitle>
                       <text>Test Book</text>
                   </docTitle>
               </head>
               <navMap>
                   <navPoint id="navPoint-1" playOrder="1">
                       <navLabel>
                           <text>Chapter 1</text>
                       </navLabel>
                       <content src="chapter1.xhtml"/>
                   </navPoint>
                   <navPoint id="navPoint-2" playOrder="2">
                       <navLabel>
                           <text>Chapter 2</text>
                       </navLabel>
                       <content src="chapter2.xhtml"/>
                   </navPoint>
               </navMap>
           </ncx>
       """.trimIndent()

        val coverImage = Random.nextBytes(1024)

        val image1 = Random.nextBytes(2048)
        val image2 = Random.nextBytes(4096)

        return ByteArrayOutputStream().use { outputStream ->
            ZipOutputStream(outputStream).use { zipOutputStream ->
                zipOutputStream.putNextEntry(ZipEntry("META-INF/container.xml"))
                zipOutputStream.write(containerXml.toByteArray())
                zipOutputStream.closeEntry()

                zipOutputStream.putNextEntry(ZipEntry("content.opf"))
                zipOutputStream.write(contentOpf.toByteArray())
                zipOutputStream.closeEntry()

                zipOutputStream.putNextEntry(ZipEntry("chapter1.xhtml"))
                zipOutputStream.write(chapter1.toByteArray())
                zipOutputStream.closeEntry()

                zipOutputStream.putNextEntry(ZipEntry("chapter2.xhtml"))
                zipOutputStream.write(chapter2.toByteArray())
                zipOutputStream.closeEntry()

                if (hasToc) {
                    zipOutputStream.putNextEntry(ZipEntry("toc.ncx"))
                    zipOutputStream.write(tocNcx.toByteArray())
                    zipOutputStream.closeEntry()
                }

                zipOutputStream.putNextEntry(ZipEntry("cover.jpg"))
                zipOutputStream.write(coverImage)
                zipOutputStream.closeEntry()

                zipOutputStream.putNextEntry(ZipEntry("image1.jpg"))
                zipOutputStream.write(image1)
                zipOutputStream.closeEntry()

                zipOutputStream.putNextEntry(ZipEntry("image2.png"))
                zipOutputStream.write(image2)
                zipOutputStream.closeEntry()
            }
            outputStream.toByteArray()
        }
    }

    private fun createTempEpubFile(content: ByteArray): File {
        val tempFile = File.createTempFile("test.epub", null)
        tempFile.writeBytes(content)
        return tempFile
    }
}