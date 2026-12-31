package com.resonance.core.data.util

import java.io.File

object FilenameSanitizer {
    private const val MAX_SEGMENT_LENGTH = 120
    private val INVALID_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_SPACE = Regex("""\s+""")

    /**
     * Cleans an untrusted peer-provided filename or folder segment so it cannot perform path
     * traversal, inject control characters, or violate Android/FAT32 filename constraints.
     */
    fun sanitizeSegment(raw: String, fallback: String = "untitled"): String {
        val baseName = raw
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace("\u0000", "")
            .replace(INVALID_CHARS, "_")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trimStart('.')
            .trimEnd('.', ' ')

        if (baseName.isBlank() || baseName == "." || baseName == "..") {
            return fallback
        }
        return if (baseName.length > MAX_SEGMENT_LENGTH) {
            val dotIdx = baseName.lastIndexOf('.')
            if (dotIdx in 1 until baseName.length - 1 && baseName.length - dotIdx <= 8) {
                val ext = baseName.substring(dotIdx)
                val stem = baseName.substring(0, (MAX_SEGMENT_LENGTH - ext.length).coerceAtLeast(1))
                "$stem$ext"
            } else {
                baseName.take(MAX_SEGMENT_LENGTH)
            }
        } else {
            baseName
        }
    }

    /**
     * Resolves a safe child [File] strictly inside [rootDir], throwing if canonical path escapes.
     */
    fun resolveSafeChild(rootDir: File, vararg untrustedSegments: String): File {
        val rootCanonical = rootDir.canonicalFile
        var current = rootCanonical
        for (segment in untrustedSegments) {
            current = File(current, sanitizeSegment(segment))
        }
        val targetCanonical = current.canonicalFile
        val rootPath = rootCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
        require(targetCanonical.path.startsWith(rootPath) || targetCanonical == rootCanonical) {
            "Unsafe path outside target directory"
        }
        return targetCanonical
    }

    fun isSafeAudioExtension(fileNameOrPath: String): Boolean {
        val ext = fileNameOrPath.substringAfterLast('.', "").lowercase()
        return ext in SAFE_AUDIO_EXTENSIONS
    }

    private val SAFE_AUDIO_EXTENSIONS = setOf("mp3", "flac", "m4a", "mp4", "aac", "opus", "ogg", "oga", "wav")
}
