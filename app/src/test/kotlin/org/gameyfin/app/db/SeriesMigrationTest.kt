package org.gameyfin.app.db

import liquibase.Contexts
import liquibase.LabelExpression
import liquibase.Liquibase
import liquibase.database.DatabaseFactory
import liquibase.database.jvm.JdbcConnection
import liquibase.resource.ClassLoaderResourceAccessor
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.util.UUID
import kotlin.test.*

class SeriesMigrationTest {
    @Test
    fun `game update notification upgrade and rollback preserve existing links and versions`() {
        val source = DriverManagerDataSource("jdbc:h2:mem:version-notice-${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "sa", "")
        val jdbc = JdbcTemplate(source)
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(source.connection))
        Liquibase("db/changelog/db.changelog-master.yaml", ClassLoaderResourceAccessor(), database).use { migration ->
            val contexts = Contexts()
            val labels = LabelExpression()
            val beforeNotice = migration.listUnrunChangeSets(contexts, labels)
                .indexOfFirst { it.id == "game-update-notification-state" }
            assertTrue(beforeNotice > 0)
            migration.update(beforeNotice, contexts, labels)
            jdbc.update("INSERT INTO GAME (ID, TITLE, CREATED_AT, UPDATED_AT) VALUES (1, 'Existing game', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")
            jdbc.update("INSERT INTO GAME_STORE_LINK (ID, GAME_ID, STORE, STORE_APP_ID, TRACKED) VALUES (2, 1, 'steam', '123', TRUE)")
            jdbc.update("INSERT INTO STORE_VERSION (ID, LINK_ID, BUILD_ID, BRANCH, LABEL) VALUES (3, 2, 'old', '', 'Old')")
            jdbc.update("INSERT INTO GAME_VERSION_STATE (LINK_ID, INSTALLED_VERSION_ID, SOURCE) VALUES (2, 3, 'MANUAL')")

            migration.update(contexts, labels)
            migration.update(contexts, labels)
            assertNull(jdbc.queryForObject("SELECT NOTIFIED_BUILD_ID FROM GAME_STORE_LINK WHERE ID = 2", String::class.java))
            assertEquals(3L, jdbc.queryForObject("SELECT INSTALLED_VERSION_ID FROM GAME_VERSION_STATE WHERE LINK_ID = 2", Long::class.java))
            jdbc.update("UPDATE GAME_STORE_LINK SET NOTIFIED_BUILD_ID = 'new', NOTIFIED_BRANCH = '' WHERE ID = 2")
            migration.rollback(1, contexts, labels)
            assertEquals("old", jdbc.queryForObject("SELECT BUILD_ID FROM STORE_VERSION WHERE ID = 3", String::class.java))
            migration.update(1, contexts, labels)
            assertNull(jdbc.queryForObject("SELECT NOTIFIED_BUILD_ID FROM GAME_STORE_LINK WHERE ID = 2", String::class.java))
        }
    }

    @Test
    fun `upgrade preserves existing metadata supplements and overrides`() {
        val source = DriverManagerDataSource("jdbc:h2:mem:metadata-${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "sa", "")
        val jdbc = JdbcTemplate(source)
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(source.connection))
        val resources = ClassLoaderResourceAccessor()
        val contexts = Contexts()
        val labels = LabelExpression()
        Liquibase("db/changelog/db.changelog-master.yaml", resources, database).use { migration ->
            val beforeRelease = migration.listUnrunChangeSets(contexts, labels).indexOfFirst { it.id == "game-social-features" }
            assertTrue(beforeRelease > 0)
            migration.update(beforeRelease, contexts, labels)
            Liquibase("db/changelog/db.changelog-metadata-management.yaml", resources, database).update(contexts, labels)
            jdbc.update("INSERT INTO GAME (ID, TITLE, CREATED_AT, UPDATED_AT) VALUES (1, 'Existing game', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")
            jdbc.update("INSERT INTO GAME_SUPPLEMENT (ID, GAME_ID, PLUGIN_ID, ORIGINAL_ID) VALUES (1, 1, 'source', 'base')")
            jdbc.update("INSERT INTO GAME_FIELD_OVERRIDE (ID, GAME_ID, FIELD, PLUGIN_ID, BASE_GAME) VALUES (1, 1, 'TITLE', 'source', TRUE)")

            migration.update(contexts, labels)
            migration.update(contexts, labels)

            assertEquals("base", jdbc.queryForObject("SELECT ORIGINAL_ID FROM GAME_SUPPLEMENT WHERE GAME_ID = 1", String::class.java))
            assertEquals("source", jdbc.queryForObject("SELECT PLUGIN_ID FROM GAME_FIELD_OVERRIDE WHERE GAME_ID = 1", String::class.java))
            assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM DATABASECHANGELOG WHERE ID IN ('2.6.0-game-supplement', '2.6.0-game-field-override') AND FILENAME = 'db/changelog/db.changelog-master.yaml'",
                Int::class.java
            ))
        }
    }

    @Test
    fun `series upgrade and rollback preserve existing games`() {
        val source = DriverManagerDataSource("jdbc:h2:mem:series-${UUID.randomUUID()};DB_CLOSE_DELAY=-1", "sa", "")
        val jdbc = JdbcTemplate(source)
        val database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(JdbcConnection(source.connection))
        Liquibase("db/changelog/db.changelog-master.yaml", ClassLoaderResourceAccessor(), database).use { liquibase ->
            val contexts = Contexts()
            val labels = LabelExpression()
            val beforeSeries = liquibase.listUnrunChangeSets(contexts, labels).indexOfFirst { it.id == "2.8.0-game-series" }
            assertTrue(beforeSeries > 0)
            liquibase.update(beforeSeries, contexts, labels)
            jdbc.update("INSERT INTO GAME (ID, TITLE, CREATED_AT, UPDATED_AT) VALUES (1, 'Existing game', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")
            liquibase.update(1, contexts, labels)
            assertEquals("Existing game", jdbc.queryForObject("SELECT TITLE FROM GAME WHERE ID = 1", String::class.java))
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM GAME_SERIES", Int::class.java))
            jdbc.update("INSERT INTO GAME_SERIES (GAME_ID, SERIES) VALUES (1, 'A series')")
            liquibase.rollback(1, contexts, labels)
            assertEquals("Existing game", jdbc.queryForObject("SELECT TITLE FROM GAME WHERE ID = 1", String::class.java))
            liquibase.update(1, contexts, labels)
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM GAME_SERIES", Int::class.java))
        }
    }
}
