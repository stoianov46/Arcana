package com.arcana.brain.core

import java.nio.file.Path

/**
 * Files that hold secrets (proposal 0016, phase 5): environment files, private keys, certificates, key stores and credential files. The file tools do not read, write or search them, and a command
 * that prints them is refused ([ShellPolicy]): the model has no need of a password, and its text would travel in every later request and be saved in the chat. `.env.example`, `.env.sample` and
 * `.env.template` are fine (they hold names, not values). If a value is needed, the user names the variable or pastes what is needed.
 */
object SecretFiles {
    private val SAMPLE = Regex("""(?i)\.(example|sample|template|dist)$""")
    private val NAMES = Regex("""(?i)^(\.env(\.[\w.-]+)?|id_(rsa|dsa|ecdsa|ed25519)(\.pub)?|\.netrc|\.npmrc|\.pypirc|credentials(\.json)?|secrets?\.(json|ya?ml|toml|env)|service-account[\w.-]*\.json|.*\.(pem|key|p12|pfx|jks|keystore|kdbx|gpg|asc))$""")
    private val FOLDERS = setOf(".ssh", ".aws", ".gnupg", ".kube", ".docker")

    /** True when [path] is a secret file by its name or its folder. `id_rsa.pub` is public, but still left alone: it names a person's machine. */
    fun isSecret(path: Path): Boolean {
        val name = path.fileName?.toString() ?: return false
        if (SAMPLE.containsMatchIn(name)) return false
        if (name.endsWith(".pub")) return false
        return NAMES.matches(name) || path.any { it.toString() in FOLDERS }
    }

    /** The refusal the model reads. */
    fun refusal(shown: String) = "$shown is a secret file (environment values, keys, credentials): Arcana does not read or change it for the model. Ask the user for the value you need, or work with the variable's name."
}
