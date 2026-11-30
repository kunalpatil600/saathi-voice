package com.saathi.backend.cli

import com.saathi.backend.DatabaseConfig
import com.saathi.backend.auth.Argon2idPasswordHasher
import com.saathi.backend.auth.JdbcUserRepository
import com.saathi.backend.auth.normalizeEmail
import com.saathi.backend.db.Database
import com.saathi.protocol.AuthLimits
import java.sql.SQLException

/**
 * `create-user --email E [--name N]`: creates a login. There is no registration page; this is how
 * accounts are made. The password is read from the console (hidden) or, when piped, from the first
 * line of stdin. It is never accepted as a command-line argument (that would leak it into shell history).
 *
 * Usually run through `backend/scripts/create-user.sh`.
 */
object CreateUserCommand {

    private const val MIN_PASSWORD_LENGTH = 8

    fun run(args: List<String>): Int {
        val options = parse(args) ?: return usage()
        val email = normalizeEmail(options["--email"] ?: return usage())
        if (!looksLikeEmail(email)) {
            System.err.println("Not a valid email: $email")
            return 2
        }
        val password = readPassword() ?: run {
            System.err.println("No password given on stdin.")
            return 2
        }
        if (password.size !in MIN_PASSWORD_LENGTH..AuthLimits.MAX_PASSWORD_LENGTH) {
            System.err.println("Password must be $MIN_PASSWORD_LENGTH to ${AuthLimits.MAX_PASSWORD_LENGTH} characters.")
            return 2
        }

        val hash = Argon2idPasswordHasher().hash(password)
        Database.connect(DatabaseConfig.fromEnv()).use { dataSource ->
            return try {
                val id = JdbcUserRepository(dataSource).create(email, hash, options["--name"]?.trim()?.ifEmpty { null })
                println("Created user $email ($id)")
                0
            } catch (e: SQLException) {
                if (e.sqlState == UNIQUE_VIOLATION) {
                    System.err.println("A user with email $email already exists.")
                    1
                } else {
                    throw e
                }
            }
        }
    }

    private fun parse(args: List<String>): Map<String, String>? {
        if (args.size % 2 != 0) return null
        val options = args.chunked(2).associate { (key, value) -> key to value }
        return options.takeIf { it.keys.all { key -> key in setOf("--email", "--name") } }
    }

    private fun readPassword(): CharArray? {
        System.console()?.let { console ->
            val first = console.readPassword("Password: ") ?: return null
            val second = console.readPassword("Repeat password: ") ?: return null
            if (!first.contentEquals(second)) {
                System.err.println("Passwords do not match.")
                return null
            }
            return first
        }
        return readlnOrNull()?.trimEnd('\r', '\n')?.takeIf { it.isNotEmpty() }?.toCharArray()
    }

    private fun looksLikeEmail(email: String): Boolean =
        email.length <= AuthLimits.MAX_EMAIL_LENGTH && Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(email)

    private fun usage(): Int {
        System.err.println("Usage: create-user --email <email> [--name <display name>]   (password from stdin)")
        return 2
    }

    private const val UNIQUE_VIOLATION = "23505"
}
