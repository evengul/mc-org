package app.mcorg.test.postgres

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import java.sql.DriverManager

/**
 * V2_88_0 turns PENDING/ACTIVE into OPEN with a plain UPDATE, which fires V2_78_0's trigger that clears
 * a gather-instead decision whenever the new state is not an unfinished one. The migration has to
 * replace the trigger function first; this seeds a database at V2_87_0 and migrates it forward (MCO-579).
 */
@Tag("database")
@ExtendWith(DatabaseTestExtension::class)
class GatherInsteadMigrationTest {

    private val dbName = "gather_instead_migration"

    private fun url(db: String) = DatabaseTestExtension.getJdbcUrl().replaceAfterLast('/', db)

    private fun flyway(target: String) = Flyway.configure()
        .dataSource(url(dbName), DatabaseTestExtension.getUsername(), DatabaseTestExtension.getPassword())
        .locations("classpath:db/migration")
        .target(target)
        .load()

    @Test
    fun `gather-instead decisions on PENDING and ACTIVE projects survive the move to OPEN`() {
        DatabaseTestExtension.executeSQL("DROP DATABASE IF EXISTS $dbName")
        DatabaseTestExtension.executeSQL("CREATE DATABASE $dbName")
        try {
            flyway("2.87.0").migrate()

            DriverManager.getConnection(url(dbName), DatabaseTestExtension.getUsername(), DatabaseTestExtension.getPassword()).use { c ->
                c.createStatement().use { st ->
                    st.execute("INSERT INTO world (name, version) VALUES ('W', '1.20.4')")
                    for ((name, state) in listOf("p" to "PENDING", "a" to "ACTIVE", "c" to "CANCELLED")) {
                        st.execute(
                            "INSERT INTO projects (name, world_id, description, stage, state, location_x, location_y, location_z, location_dimension) " +
                                "VALUES ('$name', (SELECT max(id) FROM world), '', 'PLANNING', '$state', 0, 0, 0, 'OVERWORLD')"
                        )
                    }
                    st.execute("INSERT INTO project_gather_instead (project_id) SELECT id FROM projects WHERE name IN ('p', 'a')")
                }

                flyway("latest").migrate()

                c.createStatement().use { st ->
                    st.executeQuery(
                        "SELECT p.name, p.state, (g.project_id IS NOT NULL) AS gathered FROM projects p " +
                            "LEFT JOIN project_gather_instead g ON g.project_id = p.id ORDER BY p.name"
                    ).use { rs ->
                        val rows = buildList { while (rs.next()) add(Triple(rs.getString(1), rs.getString(2), rs.getBoolean(3))) }
                        assertEquals(
                            listOf(Triple("a", "OPEN", true), Triple("c", "SHELVED", false), Triple("p", "OPEN", true)),
                            rows
                        )
                    }
                }
            }
        } finally {
            DatabaseTestExtension.executeSQL("DROP DATABASE IF EXISTS $dbName WITH (FORCE)")
        }
    }
}
