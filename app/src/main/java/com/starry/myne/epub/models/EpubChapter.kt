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


package com.starry.myne.epub.models

/**
 * Represents a chapter in an epub book.
 *
 * @param chapterId The unique ID of the chapter.
 * @param absPath The absolute path of the chapter.
 * @param title The title of the chapter.
 * @param body The body of the chapter as a list of [ReaderItem].
 * @param sections The parts of the book's files that hold the text of the chapter, in reading order.
 */
data class EpubChapter(
    val chapterId: String,
    val absPath: String,
    val title: String,
    val body: List<ReaderItem> = emptyList(),
    val sections: List<EpubSection> = listOf(EpubSection(absPath))
)

/**
 * Represents a part of a file in an epub book.
 *
 * @param absPath The absolute path of the file.
 * @param fragmentId The ID of the element where the part starts, null for the start of the file.
 * @param endFragmentIds The IDs where other chapters start. The part ends at the first one of them.
 */
data class EpubSection(
    val absPath: String,
    val fragmentId: String? = null,
    val endFragmentIds: Set<String> = emptySet()
)
