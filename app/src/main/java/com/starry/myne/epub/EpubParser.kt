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

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.starry.myne.epub.models.EpubBook
import com.starry.myne.epub.models.EpubChapter
import com.starry.myne.epub.models.EpubImage
import com.starry.myne.epub.models.EpubSection
import com.starry.myne.epub.models.ReaderItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.InputStream
import java.util.concurrent.ThreadLocalRandom
import java.util.zip.ZipFile


/**
 * Parses an EPUB file and creates an [EpubBook] object.
 */
class EpubParser {

    companion object {
        const val TAG = "EpubParser"

        private val CHAPTER_EXTENSIONS = listOf(".xhtml", ".xml", ".html", ".htm")
    }

    /**
     * Represents an EPUB document.
     *
     * @param metadata The metadata of the document.
     * @param manifest The manifest of the document.
     * @param spine The spine of the document.
     * @param opfFilePath The file path of the OPF file.
     */
    data class EpubDocument(
        val metadata: Node, val manifest: Node, val spine: Node, val opfFilePath: String
    )

    /**
     * Represents an item in the EPUB manifest.
     *
     * @param id The ID of the item.
     * @param absPath The absolute path of the item.
     * @param mediaType The media type of the item.
     * @param properties The properties of the item.
     */
    data class EpubManifestItem(
        val id: String, val absPath: String, val mediaType: String, val properties: String
    )

    /**
     * Represents a temporary EPUB chapter.
     *
     * @param url The URL of the chapter.
     * @param title The title of the chapter.
     * @param body The body content of the chapter.
     * @param chapterIndex The index of the chapter.
     */
    data class TempEpubChapter(
        val url: String, val title: String?, val body: List<ReaderItem>, val chapterIndex: Int
    )

    /**
     * Represents an EPUB file.
     *
     * @param absPath The absolute path of the file.
     * @param data The file data.
     */
    data class EpubFile(val absPath: String, val data: ByteArray) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as EpubFile

            if (absPath != other.absPath) return false
            return data.contentEquals(other.data)
        }

        override fun hashCode(): Int {
            var result = absPath.hashCode()
            result = 31 * result + data.contentHashCode()
            return result
        }
    }

    /**
     * Represents the content of a chapter.
     *
     * @param title The title found in the chapter document.
     * @param body The body content of the chapter.
     */
    data class ChapterContent(val title: String, val body: List<ReaderItem>)

    /**
     * Creates an [EpubBook] object from an EPUB file.
     *
     * @param filePath The file path of the EPUB file.
     * @param shouldUseToc Whether to use the table of contents (ToC) file for parsing.
     * @return The [EpubBook] object.
     */
    suspend fun createEpubBook(filePath: String, shouldUseToc: Boolean): EpubBook {
        return withContext(Dispatchers.IO) {
            Log.d(TAG, "Parsing EPUB file: $filePath")
            val files = getZipFilesFromFile(filePath)
            val document = createEpubDocument(files)
            return@withContext parseAndCreateEbook(files, document, shouldUseToc, filePath)
        }
    }

    /**
     * Creates an [EpubBook] object from an EPUB input stream.
     *
     * Note: Caller is responsible for closing the input stream.
     *
     * @param inputStream The input stream of the EPUB file.
     * @param shouldUseToc Whether to use the table of contents (ToC) file for parsing.
     * @return The [EpubBook] object.
     */
    suspend fun createEpubBook(inputStream: InputStream, shouldUseToc: Boolean): EpubBook {
        return withContext(Dispatchers.IO) {
            Log.d(TAG, "Parsing EPUB input stream")
            val tempFile = createTempEpubFile(inputStream)
            val files = getZipFilesFromFile(tempFile.absolutePath)
            val document = createEpubDocument(files)
            parseAndCreateEbook(files, document, shouldUseToc, tempFile.absolutePath)
        }
    }

    /**
     * Loads the content of a chapter.
     *
     * @param filePath The file path of the EPUB file.
     * @param chapter The chapter to load the content for.
     * @return The [ChapterContent] of the chapter.
     */
    suspend fun getChapterBody(filePath: String, chapter: EpubChapter): ChapterContent {
        return withContext(Dispatchers.IO) {
            ZipFile(filePath).use { zipFile ->
                val entries = zipFile.entries().asSequence()
                    .filterNot { it.isDirectory }
                    .associateBy { it.name }

                val epubFiles = entries.mapValues { (path, _) ->
                    EpubFile(absPath = path, data = byteArrayOf())
                }

                var title = ""
                val body = mutableListOf<ReaderItem>()

                for ((index, section) in chapter.sections.withIndex()) {
                    val entry = entries[section.absPath] ?: continue
                    val res = EpubXMLFileParser(
                        fileAbsolutePath = section.absPath,
                        data = zipFile.getInputStream(entry).readBytes(),
                        zipFile = epubFiles,
                        fragmentId = section.fragmentId,
                        endFragmentIds = section.endFragmentIds,
                        isContinuation = index > 0
                    ).parseAsDocument()

                    if (index == 0) title = res.title ?: ""
                    body.addAll(res.body)
                    // The next chapter starts in this file.
                    if (res.reachedEndFragment) break
                }

                ChapterContent(title, body)
            }
        }
    }

    /**
     * Loads the image data of an image.
     *
     * @param filePath The file path of the EPUB file.
     * @param imagePath The absolute path of the image in the EPUB.
     * @return The image data.
     */
    suspend fun getImageData(filePath: String, imagePath: String): ByteArray? {
        return withContext(Dispatchers.IO) {
            ZipFile(filePath).use { zipFile ->
                val entry = zipFile.getEntry(imagePath) ?: return@withContext null
                return@withContext zipFile.getInputStream(entry).readBytes()
            }
        }
    }

    /**
     * Peeks the language of an EPUB file without parsing the entire book.
     *
     * @param filePath The file path of the EPUB file.
     * @return The language of the EPUB file.
     */
    fun peekLanguage(filePath: String): String {
        val files = getZipFilesFromFile(filePath)
        val document = createEpubDocument(files)
        return document.metadata.selectFirstChildTag("dc:language")?.textContent ?: "en"
    }


    /**
     * Get all of the files located in the EPUB archive.
     * This method is called from [createEpubBook].
     *
     * @param filePath The file path of the EPUB file.
     * @return The EPUB files.
     */
    private fun getZipFilesFromFile(
        filePath: String
    ): Map<String, EpubFile> {
        return ZipFile(filePath).use { zipFile ->
            zipFile.entries().asSequence()
                .filterNot { it.isDirectory }
                .map { entry ->
                    val content = if (isMetadataFile(entry.name)) {
                        zipFile.getInputStream(entry).readBytes()
                    } else {
                        byteArrayOf()
                    }
                    EpubFile(absPath = entry.name, data = content)
                }
                .associateBy { it.absPath }
        }
    }

    /**
     * Creates a temporary EPUB file from an input stream.
     * This method is called from [createEpubBook].
     *
     * @param inputStream The input stream of the EPUB file.
     */
    private suspend fun createTempEpubFile(inputStream: InputStream): File =
        withContext(Dispatchers.IO) {
            val file = File.createTempFile("epub_${System.currentTimeMillis()}", ".epub")
            file.deleteOnExit()
            file.outputStream().use { output ->
                inputStream.copyTo(output)
            }
            file
        }

    /**
     * Parses and creates an [EpubBook] object from the EPUB files and document.
     * This function is called from [createEpubBook] and [createEpubBook].
     *
     * @param files The EPUB files.
     * @param document The EPUB document.
     * @param shouldUseToc Whether to use the table of contents (ToC) file for parsing.
     * @param filePath The file path of the EPUB file.
     * @return The [EpubBook] object.
     */
    private suspend fun parseAndCreateEbook(
        files: Map<String, EpubFile>,
        document: EpubDocument,
        shouldUseToc: Boolean,
        filePath: String
    ): EpubBook = withContext(Dispatchers.IO) {
        val metadataTitle =
            document.metadata.selectFirstChildTag("dc:title")?.textContent ?: "Unknown Title"
        val metadataAuthor =
            document.metadata.selectFirstChildTag("dc:creator")?.textContent ?: "Unknown Author"
        val metadataLanguage =
            document.metadata.selectFirstChildTag("dc:language")?.textContent ?: "en"

        val metadataCoverId = getMetadataCoverId(document.metadata)
        val hrefRootPath = File(document.opfFilePath).parentFile ?: File("")

        val manifestItems = getManifestItems(manifest = document.manifest, hrefRootPath)

        // Find the table of contents (toc.ncx) file.
        val tocFileItem = manifestItems.values.firstOrNull {
            it.absPath.endsWith(".ncx", ignoreCase = true)
        }

        // Find the nested navPoints in the table of contents (toc.ncx) file.
        val tocNavPoints = tocFileItem?.let { navItem ->
            val tocFile = files[navItem.absPath]
            val tocDocument = tocFile?.let { parseXMLFile(it.data) }
            findNestedNavPoints((tocDocument?.selectFirstTag("navMap") as Element?))
        }

        // Try to detect broken or incomplete TOC
        val isTocReliable = tocNavPoints != null &&
                tocNavPoints.size > 3 &&
                tocNavPoints.map { it.selectFirstChildTag("content")?.getAttributeValue("src") }
                    .distinct().size > 1

        val spineItemCount =
            document.spine.childElements.filter { it.tagName.contains("itemref") }.size
        val isTocIncomplete = tocNavPoints != null &&
                tocNavPoints.size < (spineItemCount / 2) &&
                spineItemCount > 10

        // Determine the method of parsing chapters based on the presence of ToC and
        // the shouldUseToc flag. We also check if the ToC file has more than two navPoint
        // to ensure that it is a valid ToC file.
        val chapters = if (shouldUseToc && isTocReliable && !isTocIncomplete) {
            Log.d(TAG, "Parsing based on ToC file")
            val spinePaths = document.spine.selectChildTag("itemref")
                .ifEmpty { document.spine.selectChildTag("opf:itemref") }
                .filter { it.getAttribute("linear") != "no" }
                .mapNotNull { manifestItems[it.getAttribute("idref")]?.absPath }
                .filter { path -> CHAPTER_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) } }
            parseUsingTocFile(tocNavPoints, hrefRootPath, spinePaths)
        } else {
            Log.d(
                TAG,
                "Parsing based on spine; shouldUseToc: $shouldUseToc, isTocReliable: $isTocReliable, isTocIncomplete: $isTocIncomplete"
            )
            parseUsingSpine(document.spine, manifestItems, files)
        }

        Log.d(TAG, "Parsing images")
        val images = parseImages(manifestItems, files)
        Log.d(TAG, "Parsing cover image")
        val coverImage = parseCoverImage(metadataCoverId, manifestItems, files, filePath)

        Log.d(TAG, "EpubBook created")
        return@withContext EpubBook(
            fileName = metadataTitle.asFileName(),
            title = metadataTitle,
            author = metadataAuthor,
            language = metadataLanguage,
            coverImage = coverImage,
            chapters = chapters,
            images = images,
            filePath = filePath
        )
    }

    /**
     * Check if the path is a metadata file.
     * @param path The path to check.
     * @return True if the path is a metadata file, false otherwise.
     */
    private fun isMetadataFile(path: String): Boolean {
        return path == "META-INF/container.xml" || path.endsWith(".opf") || path.endsWith(".ncx")
    }

    /**
     * Create an [EpubDocument] object from the EPUB files.
     *
     * @param files The EPUB files.
     * @return The [EpubDocument] object.
     */
    @Throws(EpubParserException::class)
    private fun createEpubDocument(files: Map<String, EpubFile>): EpubDocument {
        val container = files["META-INF/container.xml"]
            ?: throw EpubParserException("META-INF/container.xml file missing")

        val opfFilePathAttr = parseXMLFile(container.data)?.selectFirstTag("rootfile")
            ?.getAttributeValue("full-path")
            ?: throw EpubParserException("Invalid container.xml file")

        val opfFilePath = opfFilePathAttr.decodedURL
        val opfFile = files[opfFilePath] ?: throw EpubParserException(".opf file missing")

        val document = parseXMLFile(opfFile.data)
            ?: throw EpubParserException(".opf file failed to parse data")
        val metadata = document.selectFirstTag("metadata")
            ?: document.selectFirstTag("opf:metadata")
            ?: throw EpubParserException(".opf file metadata section missing")
        val manifest = document.selectFirstTag("manifest")
            ?: document.selectFirstTag("opf:manifest")
            ?: throw EpubParserException(".opf file manifest section missing")
        val spine = document.selectFirstTag("spine")
            ?: document.selectFirstTag("opf:spine")
            ?: throw EpubParserException(".opf file spine section missing")

        return EpubDocument(metadata, manifest, spine, opfFilePath)
    }

    /**
     * Get the cover ID from the EPUB metadata.
     * This method is called from [parseAndCreateEbook].
     *
     * @param metadata The metadata of the EPUB document.
     * @return The cover ID.
     */
    private fun getMetadataCoverId(metadata: Node): String? {
        return metadata.selectChildTag("meta")
            .ifEmpty { metadata.selectChildTag("opf:meta") }
            .find { it.getAttributeValue("name") == "cover" }?.getAttributeValue("content")
    }

    /**
     * Get the manifest items from the EPUB manifest.
     * This method is called from [parseAndCreateEbook].
     *
     * @param manifest The manifest of the EPUB document.
     * @param hrefRootPath The root path of the href attribute.
     * @return The manifest items.
     */
    private fun getManifestItems(
        manifest: Node,
        hrefRootPath: File
    ): Map<String, EpubManifestItem> {
        return manifest.selectChildTag("item")
            .ifEmpty { manifest.selectChildTag("opf:item") }
            .map {
                EpubManifestItem(
                    id = it.getAttribute("id"),
                    absPath = it.getAttribute("href").decodedURL.hrefAbsolutePath(hrefRootPath),
                    mediaType = it.getAttribute("media-type"),
                    properties = it.getAttribute("properties")
                )
            }.associateBy { it.id }
    }

    /**
     * Find all the nested navPoints in the table of contents (ToC) file.
     * This method is called from [parseAndCreateEbook].
     *
     * @param element The element to search for nested navPoints.
     * @return The list of nested navPoints.
     */
    private fun findNestedNavPoints(element: Element?): List<Element> {
        val navPoints = mutableListOf<Element>()
        if (element == null) {
            return navPoints
        }
        if (element.tagName == "navPoint") {
            navPoints.add(element)
        }
        // Recursively search for nested navPoints
        for (child in element.childElements) {
            navPoints.addAll(findNestedNavPoints(child))
        }
        return navPoints
    }

    /**
     * Generate a unique ID for a chapter.
     *
     * @return The generated ID.
     */
    private fun generateId(): String {
        val timestamp = System.currentTimeMillis()
        val randomSuffix = ThreadLocalRandom.current().nextInt(1000, 9999)
        return "$timestamp-$randomSuffix"
    }

    /**
     * Parse the EPUB file using the table of contents (ToC) file.
     * This method is called from [parseAndCreateEbook].
     *
     * @param tocNavPoints The list of navPoints in the ToC file.
     * @param hrefRootPath The root path of the href attribute.
     * @param spinePaths The absolute paths of the files in reading order.
     * @return The list of parsed chapters.
     */
    private fun parseUsingTocFile(
        tocNavPoints: List<Element>,
        hrefRootPath: File,
        spinePaths: List<String>,
    ): List<EpubChapter> {
        // Resolve the title and the file path (with fragment ID) of each chapter entry.
        val entries = tocNavPoints.mapNotNull { navPoint ->
            val title =
                navPoint.selectFirstChildTag("navLabel")?.selectFirstChildTag("text")?.textContent
            val chapterSrc = navPoint.selectFirstChildTag("content")?.getAttributeValue("src")
                ?.decodedURL?.hrefAbsolutePath(hrefRootPath)
            chapterSrc?.let { title to it }
        }

        // The places in each file where chapters start, null stands for the start of the file.
        val chapterStarts = entries.map { (_, src) -> src }
            .groupBy({ it.substringBefore('#') }, { it.fragmentIdOrNull() })

        return entries.mapIndexed { index, (title, chapterSrc) ->
            val filePath = chapterSrc.substringBefore('#')
            val fragmentId = chapterSrc.fragmentIdOrNull()

            val sections = if (chapterSrc == entries.getOrNull(index + 1)?.second) {
                // Both entries point to the same place (e.g. a part and its first chapter),
                // the text belongs to the last one.
                emptyList()
            } else {
                val ownSection = EpubSection(
                    absPath = filePath,
                    fragmentId = fragmentId,
                    endFragmentIds = chapterStarts.getValue(filePath)
                        .filterNotNull().filter { it != fragmentId }.toSet()
                )
                listOf(ownSection) + findFollowingSections(filePath, spinePaths, chapterStarts)
            }

            EpubChapter(
                chapterId = generateId(),
                absPath = chapterSrc,
                title = title?.takeIf { it.isNotEmpty() } ?: "Chapter ${index + 1}",
                body = emptyList(), // Lazy loaded later.
                sections = sections
            )
        }
    }

    /**
     * Find the files after the given one which continue its last chapter. A chapter can be split
     * into several files while the table of contents (ToC) only points to the first one.
     * This method is called from [parseUsingTocFile].
     *
     * @param filePath The absolute path of the file.
     * @param spinePaths The absolute paths of the files in reading order.
     * @param chapterStarts The fragment IDs where chapters start, by file path.
     * @return The sections up to the start of the next chapter.
     */
    private fun findFollowingSections(
        filePath: String,
        spinePaths: List<String>,
        chapterStarts: Map<String, List<String?>>
    ): List<EpubSection> {
        val sections = mutableListOf<EpubSection>()
        val position = spinePaths.indexOf(filePath)
        if (position == -1) return sections

        for (path in spinePaths.drop(position + 1)) {
            val starts = chapterStarts[path]
            if (starts == null) {
                sections.add(EpubSection(path))
                continue
            }
            // The text before the first chapter of this file still belongs to the previous one.
            if (null !in starts) {
                sections.add(EpubSection(path, endFragmentIds = starts.filterNotNull().toSet()))
            }
            break
        }
        return sections
    }

    private fun String.fragmentIdOrNull(): String? =
        substringAfter('#', "").takeIf { it.isNotEmpty() }

    /**
     * Parse the EPUB file using the spine.
     * This method is called from [parseAndCreateEbook].
     *
     * @param spine The spine of the EPUB document.
     * @param manifestItems The manifest items.
     * @param files The EPUB files.
     * @return The list of parsed chapters.
     */
    private fun parseUsingSpine(
        spine: Node,
        manifestItems: Map<String, EpubManifestItem>,
        files: Map<String, EpubFile>,
    ): List<EpubChapter> {
        var chapterIndex = 0

        return spine.selectChildTag("itemref")
            .ifEmpty { spine.selectChildTag("opf:itemref") }
            .asSequence() // as sequence to avoid creating a copy of the list
            .mapNotNull { manifestItems[it.getAttribute("idref")] }
            .filter { item ->
                CHAPTER_EXTENSIONS.any {
                    item.absPath.endsWith(it, ignoreCase = true)
                } || item.mediaType.startsWith("image/")
            }
            .mapNotNull { files[it.absPath]?.let { file -> it to file } }
            // A full chapter usually is split in multiple sequential entries,
            // try to merge them and extract the main title of each one.
            // It is not perfect but better than nothing.
            .map { (item, file) ->
                if (item.mediaType.startsWith("image/")) {
                    TempEpubChapter(
                        url = "image_${file.absPath}",
                        title = null,
                        body = emptyList(),
                        chapterIndex = chapterIndex,
                    )
                } else {
                    val currentIndex = chapterIndex
                    val chapterTitle = "Chapter ${currentIndex + 1}"
                    chapterIndex += 1

                    TempEpubChapter(
                        url = file.absPath,
                        title = chapterTitle,
                        body = emptyList(),
                        chapterIndex = currentIndex,
                    )
                }
            }
            .groupBy { it.chapterIndex }
            .map { (index, list) ->
                EpubChapter(
                    chapterId = generateId(),
                    absPath = list.first().url,
                    title = list.first().title?.takeIf { it.isNotBlank() } ?: "Chapter $index",
                    body = list.flatMap { it.body }
                )
            }
            .toList()
    }

    /**
     * Parse the EPUB images.
     * This method is called from [parseAndCreateEbook].
     *
     * @param manifestItems The manifest items.
     * @param files The EPUB files.
     * @return The list of parsed images.
     */
    private fun parseImages(
        manifestItems: Map<String, EpubManifestItem>, files: Map<String, EpubFile>
    ): List<EpubImage> {
        val imageExtensions =
            listOf("gif", "raw", "png", "jpg", "jpeg", "webp", "svg").map { ".$it" }
        val unlistedImages = files.asSequence().filter { (_, file) ->
            imageExtensions.any { file.absPath.endsWith(it, ignoreCase = true) }
        }.map { (_, file) ->
            EpubImage(absPath = file.absPath, image = null)
        }

        val listedImages =
            manifestItems.asSequence()
                .map { it.value }.filter { it.mediaType.startsWith("image") }
                .mapNotNull { files[it.absPath] }
                .map { EpubImage(absPath = it.absPath, image = null) }

        return (listedImages + unlistedImages).distinctBy { it.absPath }.toList()
    }

    /**
     * Parse the EPUB cover image.
     * This method is called from [parseAndCreateEbook].
     *
     * @param metadataCoverId The cover ID from the EPUB metadata.
     * @param manifestItems The manifest items.
     * @param files The EPUB files.
     * @param filePath The file path of the EPUB file.
     * @return The cover image.
     */
    private suspend fun parseCoverImage(
        metadataCoverId: String?,
        manifestItems: Map<String, EpubManifestItem>,
        files: Map<String, EpubFile>,
        filePath: String
    ): Bitmap? = withContext(Dispatchers.IO) {
        val coverImageItem = manifestItems[metadataCoverId]?.let { files[it.absPath] }
        val coverImageData = coverImageItem?.let {
            if (it.data.isNotEmpty()) {
                it.data
            } else {
                ZipFile(filePath).use { zipFile ->
                    val entry = zipFile.getEntry(it.absPath)
                    zipFile.getInputStream(entry).readBytes()
                }
            }
        }

        if (coverImageData != null) {
            BitmapFactory.decodeByteArray(coverImageData, 0, coverImageData.size)
        } else {
            Log.e(TAG, "Cover image not found")
            null
        }
    }
}
