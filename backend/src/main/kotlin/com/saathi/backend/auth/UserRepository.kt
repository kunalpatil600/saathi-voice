package com.saathi.backend.auth

import java.util.UUID
import javax.sql.DataSource

data class UserRecord(
    val id: UUID,
    val email: String,
    val passwordHash: String,
    val displayName: String?,
)

interface UserRepository {
    /** Case-insensitive lookup. [email] must already be normalised with [normalizeEmail]. */
    fun findByEmail(email: String): UserRecord?

    fun findById(id: UUID): UserRecord?

    /** Inserts a user and returns its id. Fails if the email already exists. */
    fun create(email: String, passwordHash: String, displayName: String?): UUID
}

/** Trim and lowercase, so `" Kamla@Example.com "` and `"kamla@example.com"` are the same account. */
fun normalizeEmail(email: String): String = email.trim().lowercase()

class JdbcUserRepository(private val dataSource: DataSource) : UserRepository {

    override fun findByEmail(email: String): UserRecord? =
        findOne("SELECT id, email, password_hash, display_name FROM users WHERE lower(email) = ?") {
            setString(1, email)
        }

    override fun findById(id: UUID): UserRecord? =
        findOne("SELECT id, email, password_hash, display_name FROM users WHERE id = ?") {
            setObject(1, id)
        }

    private fun findOne(sql: String, bind: java.sql.PreparedStatement.() -> Unit): UserRecord? =
        dataSource.connection.use { connection ->
            connection.prepareStatement(sql).use { statement ->
                statement.bind()
                statement.executeQuery().use { rows ->
                    if (!rows.next()) return null
                    UserRecord(
                        id = rows.getObject("id", UUID::class.java),
                        email = rows.getString("email"),
                        passwordHash = rows.getString("password_hash"),
                        displayName = rows.getString("display_name"),
                    )
                }
            }
        }

    override fun create(email: String, passwordHash: String, displayName: String?): UUID =
        dataSource.connection.use { connection ->
            connection.prepareStatement(
                "INSERT INTO users (email, password_hash, display_name) VALUES (?, ?, ?) RETURNING id",
            ).use { statement ->
                statement.setString(1, email)
                statement.setString(2, passwordHash)
                statement.setString(3, displayName)
                statement.executeQuery().use { rows ->
                    rows.next()
                    rows.getObject("id", UUID::class.java)
                }
            }
        }
}
