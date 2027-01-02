package com.arcana.brain.core

import java.nio.file.Files

/** One thing the setup can create in a vault, and whether it is there already. */
data class SetupItem(val id: String, val title: String, val detail: String, val done: Boolean)

/**
 * Sets a vault up for Arcana: the memory file (with its rules for using tools) and the skills folder (a guide to writing skills and the
 * starter skills), both in the user's settings folder unless an older vault or a setting keeps them in the vault (proposal 0022). It only ever creates what is missing; an existing file is never touched. The first-run wizard, the palette command
 * and `arcana --init` all use it.
 */
object Bootstrap {
    const val MEMORY = "memory"
    const val SKILLS_FOLDER = "skills-folder"
    const val SKILLS_GUIDE = "skills-guide"
    const val STARTER_SKILLS = "starter-skills"
    const val OUTPUT = "output-folder"

    /** What can be created in [vault] with these [config] settings, and what already exists. */
    fun items(vault: Vault, config: AppConfig): List<SetupItem> {
        val skillsDir = Layout.skillsDir(vault.root, config.skillsFolder)
        val skills = if (skillsDir.startsWith(vault.root)) vault.root.relativize(skillsDir).toString() else Layout.tilde(skillsDir)
        return listOf(
            SetupItem(MEMORY, "Memory file", "${Layout.tilde(vault.memoryFile())}: who you are and the rules that make a model use its tools; read in every chat", Files.exists(vault.memoryFile())),
            SetupItem(SKILLS_FOLDER, "Skills folder", "$skills/: where skills (runbooks the model follows step by step) live", Files.isDirectory(skillsDir)),
            SetupItem(SKILLS_GUIDE, "Skills guide", "$skills/Skills Guide.md: how to write a skill", Files.exists(skillsDir.resolve("Skills Guide.md"))),
            SetupItem(STARTER_SKILLS, "Starter skills", "${StarterSkills.all.size} skills (${StarterSkills.all.take(4).joinToString { it.name }}, reports on software, language models and DeFi…) and the script they share: ready to use, and examples to copy", StarterSkills.all.all { s -> (s.files.keys + "${s.name}.skill.md").all { Files.exists(skillsDir.resolve("${s.name}/$it")) } } && ReportKit.files.keys.all { Files.exists(ReportKit.folder(vault, skillsDir).resolve(it)) }),
            SetupItem(OUTPUT, "Output folder", "${config.outputFolder.ifEmpty { "(vault root)" }}/: where notes Arcana writes go", config.outputFolder.isEmpty() || Files.isDirectory(vault.root.resolve(config.outputFolder))),
        )
    }

    /** Creates the [ids] that are missing and returns one line for each thing it made (empty when everything was there). */
    fun create(vault: Vault, config: AppConfig, ids: Set<String>): List<String> {
        val skillsDir = Layout.skillsDir(vault.root, config.skillsFolder)
        val skills = if (skillsDir.startsWith(vault.root)) vault.root.relativize(skillsDir).toString() else Layout.tilde(skillsDir)
        val made = ArrayList<String>()
        fun write(path: java.nio.file.Path, text: String, shown: String, note: Boolean = true) {
            if (Files.exists(path)) return
            path.parent?.let { Files.createDirectories(it) }
            Files.writeString(path, if (note) Vault.stamped(text, "", "setup") else text)
            made += shown
        }
        if (MEMORY in ids && !Files.exists(vault.memoryFile())) {
            vault.ensureMemory()
            made += if (vault.memoryFile().startsWith(vault.root)) Vault.MEMORY_FILE else Layout.tilde(vault.memoryFile())
        }
        if (SKILLS_FOLDER in ids && !Files.isDirectory(skillsDir)) {
            Files.createDirectories(skillsDir)
            made += "$skills/"
        }
        if (SKILLS_GUIDE in ids) write(skillsDir.resolve("Skills Guide.md"), StarterSkills.GUIDE, "$skills/Skills Guide.md")
        val kit = ReportKit.folder(vault, skillsDir)
        if (STARTER_SKILLS in ids) StarterSkills.all.forEach { skill ->
            val folder = skillsDir.resolve(skill.name)
            write(folder.resolve("${skill.name}.skill.md"), skill.entry(folder, kit), "$skills/${skill.name}/${skill.name}.skill.md")
            skill.files.forEach { (path, text) -> write(folder.resolve(path), text, "$skills/${skill.name}/$path", note = false) }
        }
        if (STARTER_SKILLS in ids) ReportKit.files.forEach { (name, text) ->
            write(kit.resolve(name), text, if (kit.startsWith(vault.root)) vault.root.relativize(kit.resolve(name)).toString() else Layout.tilde(kit.resolve(name)), note = false)
        }
        if (OUTPUT in ids && config.outputFolder.isNotEmpty() && !Files.isDirectory(vault.root.resolve(config.outputFolder))) {
            Files.createDirectories(vault.root.resolve(config.outputFolder))
            made += "${config.outputFolder}/"
        }
        return made
    }
}
