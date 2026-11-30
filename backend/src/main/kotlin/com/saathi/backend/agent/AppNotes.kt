package com.saathi.backend.agent

import org.slf4j.LoggerFactory
import java.io.File

/**
 * Short facts about common apps (the Markdown files in `content/apps`), given to the agent the
 * first time a task enters that app, so it knows where things are without exploring.
 */
class AppNotes(private val byPackage: Map<String, Note>) {

    data class Note(val name: String, val text: String)

    fun forPackage(packageName: String?): Note? = packageName?.let(byPackage::get)

    companion object {
        private val log = LoggerFactory.getLogger(AppNotes::class.java)

        /** Reads every app note in [dir]; an empty set when the folder is missing. */
        fun load(dir: File): AppNotes {
            val files = dir.listFiles { f -> f.extension == "md" && f.name != "README.md" }.orEmpty()
            val notes = mutableMapOf<String, Note>()
            for (file in files) {
                val parsed = parse(file.readText()) ?: continue
                parsed.first.forEach { notes[it] = parsed.second }
            }
            log.info("app notes: {} apps from {}", files.size, dir.path)
            return AppNotes(notes)
        }

        /** Frontmatter `packages: [...]` and `display:`, then the body. */
        internal fun parse(markdown: String): Pair<List<String>, Note>? {
            val parts = markdown.split(Regex("^---\\s*$", RegexOption.MULTILINE))
            if (parts.size < 3) return null
            val front = parts[1]
            val packages = Regex("""^packages:\s*\[(.*)]""", RegexOption.MULTILINE).find(front)?.groupValues?.get(1)
                ?.split(',')?.map { it.trim().trim('"') }?.filter { it.isNotEmpty() } ?: return null
            val name = Regex("""^display:\s*(.+)$""", RegexOption.MULTILINE).find(front)?.groupValues?.get(1)?.trim() ?: packages.first()
            val body = parts.drop(2).joinToString("---").trim()
            return packages to Note(name, body)
        }

        /** `content/apps` from the working directory or its parent (`./gradlew :backend:run` runs in backend/). */
        fun defaultDir(): File =
            listOf(File("content/apps"), File("../content/apps")).firstOrNull { it.isDirectory } ?: File("content/apps")
    }
}
