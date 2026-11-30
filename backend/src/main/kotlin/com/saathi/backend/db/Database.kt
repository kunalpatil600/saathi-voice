package com.saathi.backend.db

import com.saathi.backend.DatabaseConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import javax.sql.DataSource

object Database {

    /** Opens a connection pool and applies pending migrations from `db/migration`. */
    fun connect(config: DatabaseConfig): HikariDataSource {
        val dataSource = HikariDataSource(
            HikariConfig().apply {
                jdbcUrl = config.url
                username = config.user
                password = config.password
                maximumPoolSize = 10
                poolName = "saathi-db"
            },
        )
        migrate(dataSource)
        return dataSource
    }

    fun migrate(dataSource: DataSource) {
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate()
    }
}
