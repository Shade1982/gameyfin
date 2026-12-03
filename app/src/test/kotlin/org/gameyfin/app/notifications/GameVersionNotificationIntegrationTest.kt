package org.gameyfin.app.notifications

import org.gameyfin.app.core.notifications.*
import org.gameyfin.app.db.ApplicationJpaTestConfig
import org.gameyfin.app.games.repositories.GameRepository
import org.gameyfin.app.games.versions.*
import org.gameyfin.app.users.persistence.UserRepository
import org.gameyfin.pluginapi.gamestore.GameStoreVersion
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Import
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@SpringJUnitConfig(GameVersionNotificationIntegrationTest.Config::class)
class GameVersionNotificationIntegrationTest {
    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = [
        GameRepository::class, GameStoreLinkRepository::class, NotificationRepository::class, UserRepository::class
    ])
    @Import(ApplicationJpaTestConfig::class, NotificationStore::class, GameVersionStatusService::class, StoreVersionCacheService::class)
    class Config {
        @Bean fun events() = NotificationEvents()
        @Bean fun mapper(): ObjectMapper = JsonMapper.builder().findAndAddModules().build()
        @Bean fun stores() = registryOf(activeStore(STEAM_INFO), activeStore(GOG_INFO))
    }

    @Autowired private lateinit var cache: StoreVersionCacheService
    @Autowired private lateinit var status: GameVersionStatusService
    @Autowired private lateinit var links: GameStoreLinkRepository
    @Autowired private lateinit var versions: StoreVersionRepository
    @Autowired private lateinit var store: NotificationStore
    @Autowired private lateinit var notifications: NotificationRepository
    @Autowired private lateinit var dataSource: DataSource
    @Autowired private lateinit var transactionManager: JpaTransactionManager

    private val admin = NotificationActor(1, true)
    private val user = NotificationActor(1, false)
    private lateinit var link: GameStoreLink

    private fun version(id: String, branch: String = "") =
        GameStoreVersion(id, branch = branch, label = "Version $id", releasedAt = Instant.parse("2024-01-0${id}T00:00:00Z"))

    @BeforeEach
    fun reset() {
        val jdbc = JdbcTemplate(dataSource)
        TransactionTemplate(transactionManager).executeWithoutResult {
            notifications.deleteAllInBatch()
            jdbc.update("DELETE FROM GAME")
            jdbc.update("DELETE FROM LIBRARY")
            jdbc.update("INSERT INTO LIBRARY (ID, NAME, CREATED_AT, UPDATED_AT, DISPLAY_ON_HOMEPAGE, DISPLAY_ORDER) VALUES (1, 'Games', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, TRUE, 0)")
            jdbc.update("INSERT INTO GAME (ID, TITLE, PATH, CREATED_AT, UPDATED_AT, DOWNLOAD_COUNT, MATCH_CONFIRMED, LIBRARY_ID) VALUES (101, 'Test Game', '/game', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, FALSE, 1)")
            link = links.saveAndFlush(GameStoreLink(gameId = 101, store = "steam", storeAppId = "123", tracked = false))
        }
    }

    @Test
    fun `notifies admins for a new update and each later release without repeating unchanged versions`() {
        cache.update(link.id!!, listOf(version("1")))
        assertEquals(0, store.count(admin, false))
        status.setInstalledVersion(link.id!!, versions.findAllByLinkId(link.id!!).single().id, LinkSource.MANUAL)
        cache.update(link.id!!, listOf(version("1"), version("2"), version("3", "beta")))

        val first = store.page(admin, false, 0, 10).single()
        assertTrue(first.title.contains("Test Game") && first.title.contains("Steam") && first.title.contains("Version 2"))
        assertEquals("/game/101", first.actions.single().url)
        assertEquals(0, store.count(user, false))
        store.mutate(admin, setOf(first.id), false)
        cache.update(link.id!!, listOf(version("1"), version("2"), version("3", "beta")))
        assertEquals(0, store.count(admin, false))
        assertEquals(1, store.count(admin, true))

        cache.update(link.id!!, listOf(version("1"), version("2"), version("3")))
        assertEquals(1, store.count(admin, false))
        assertTrue(store.page(admin, false, 0, 10).single().title.contains("Version 3"))
    }

    @Test
    fun `unknown installed versions do not notify until an older version is selected`() {
        cache.update(link.id!!, listOf(version("1"), version("2")))
        assertEquals(0, store.count(admin, false))
        val installed = versions.findAllByLinkId(link.id!!).first { it.buildId == "1" }
        status.setInstalledVersion(link.id!!, installed.id, LinkSource.MANUAL)
        assertEquals(1, store.count(admin, false))
        status.setInstalledVersion(link.id!!, installed.id, LinkSource.MANUAL)
        assertEquals(1, store.count(admin, false))
    }

    @Test
    fun `existing outdated games are notified once on refresh even after notification deletion`() {
        val jdbc = JdbcTemplate(dataSource)
        jdbc.update("INSERT INTO STORE_VERSION (ID, LINK_ID, BUILD_ID, BRANCH, LABEL, RELEASED_AT) VALUES (901, ?, '1', '', 'Version 1', ?)",
            link.id, java.sql.Timestamp.from(Instant.parse("2024-01-01T00:00:00Z")))
        jdbc.update("INSERT INTO STORE_VERSION (ID, LINK_ID, BUILD_ID, BRANCH, LABEL, RELEASED_AT) VALUES (902, ?, '2', '', 'Version 2', ?)",
            link.id, java.sql.Timestamp.from(Instant.parse("2024-01-02T00:00:00Z")))
        jdbc.update("INSERT INTO GAME_VERSION_STATE (LINK_ID, INSTALLED_VERSION_ID, SOURCE) VALUES (?, 901, 'MANUAL')", link.id)

        assertTrue(status.getStatus(101).single().updateAvailable == true)
        cache.update(link.id!!, listOf(version("1"), version("2")))
        val notice = store.page(admin, false, 0, 10).single()
        assertTrue(notice.title.contains("Version 2"))
        store.mutate(admin, setOf(notice.id), false)
        store.mutate(admin, setOf(notice.id), true)
        cache.update(link.id!!, listOf(version("1"), version("2")))
        assertEquals(0, store.count(admin, false))
        cache.update(link.id!!, listOf(version("1"), version("2"), version("3")))
        assertEquals(1, store.count(admin, false))
    }

    @Test
    fun `each linked store is checked independently`() {
        val gog = links.saveAndFlush(GameStoreLink(gameId = 101, store = "gog", storeAppId = "456", tracked = true))
        for (storeLink in listOf(link, gog)) {
            cache.update(storeLink.id!!, listOf(version("1")))
            status.setInstalledVersion(
                storeLink.id!!, versions.findAllByLinkId(storeLink.id!!).single().id, LinkSource.MANUAL
            )
            cache.update(storeLink.id!!, listOf(version("1"), version("2")))
        }

        assertEquals(2, store.count(admin, false))
        val titles = store.page(admin, false, 0, 10).map { it.title }
        assertTrue(titles.any { it.contains("Steam") })
        assertTrue(titles.any { it.contains("GOG") })
    }

    @Test
    fun `library outdated filter matches game statuses across stores and excludes unknown versions and other libraries`() {
        val jdbc = JdbcTemplate(dataSource)
        jdbc.update("INSERT INTO LIBRARY (ID, NAME, CREATED_AT, UPDATED_AT, DISPLAY_ON_HOMEPAGE, DISPLAY_ORDER) VALUES (2, 'Other', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, TRUE, 0)")
        jdbc.update("INSERT INTO GAME (ID, TITLE, PATH, CREATED_AT, UPDATED_AT, DOWNLOAD_COUNT, MATCH_CONFIRMED, LIBRARY_ID) VALUES (102, 'Unknown', '/unknown', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, FALSE, 1)")
        jdbc.update("INSERT INTO GAME (ID, TITLE, PATH, CREATED_AT, UPDATED_AT, DOWNLOAD_COUNT, MATCH_CONFIRMED, LIBRARY_ID) VALUES (103, 'Other library', '/other', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0, FALSE, 2)")
        val unknown = links.saveAndFlush(GameStoreLink(gameId = 102, store = "steam", storeAppId = "456"))
        val other = links.saveAndFlush(GameStoreLink(gameId = 103, store = "steam", storeAppId = "789"))
        val secondStore = links.saveAndFlush(GameStoreLink(gameId = 101, store = "gog", storeAppId = "99"))

        for (storeLink in listOf(link, unknown, other, secondStore)) {
            cache.update(storeLink.id!!, listOf(version("1"), version("2"), version("3", "beta")))
        }
        status.setInstalledVersion(link.id!!, versions.findAllByLinkId(link.id!!).first { it.buildId == "2" }.id)
        status.setInstalledVersion(secondStore.id!!, versions.findAllByLinkId(secondStore.id!!).first { it.buildId == "1" }.id)
        status.setInstalledVersion(other.id!!, versions.findAllByLinkId(other.id!!).first { it.buildId == "1" }.id)

        assertEquals(setOf(101L), status.getOutdatedGameIds(1))
        assertEquals(setOf(103L), status.getOutdatedGameIds(2))
        assertEquals(emptySet(), status.getOutdatedGameIds(3))
        assertTrue(status.getStatus(101).any { it.updateAvailable == true })
        assertEquals(null, status.getStatus(102).single().updateAvailable)

        status.setInstalledVersion(secondStore.id!!, versions.findAllByLinkId(secondStore.id!!).first { it.buildId == "2" }.id)
        assertEquals(emptySet(), status.getOutdatedGameIds(1))
    }

    @Test
    fun `changing release metadata for the same latest version does not notify again`() {
        cache.update(link.id!!, listOf(version("1")))
        status.setInstalledVersion(link.id!!, versions.findAllByLinkId(link.id!!).single().id, LinkSource.MANUAL)
        cache.update(link.id!!, listOf(version("1"), version("2")))
        cache.update(
            link.id!!,
            listOf(version("1"), GameStoreVersion("2", label = "Updated label", releasedAt = Instant.parse("2024-01-03T00:00:00Z")))
        )
        assertEquals(1, store.count(admin, false))
    }

    @Test
    fun `a game becoming up to date allows a later outdated transition to notify again`() {
        cache.update(link.id!!, listOf(version("1"), version("2")))
        val builds = versions.findAllByLinkId(link.id!!).associateBy { it.buildId }
        status.setInstalledVersion(link.id!!, builds.getValue("1").id)
        status.setInstalledVersion(link.id!!, builds.getValue("2").id)
        status.setInstalledVersion(link.id!!, builds.getValue("1").id)
        assertEquals(2, store.count(admin, false))
    }

    @Test
    fun `detecting an older installed build produces an update notification`(@TempDir tempDir: Path) {
        val gamePath = Files.createDirectories(tempDir.resolve("steamapps/common/Test"))
        Files.writeString(tempDir.resolve("steamapps/appmanifest_123.acf"), "\"appid\" \"123\"\n\"buildid\" \"1\"")
        JdbcTemplate(dataSource).update("UPDATE GAME SET PATH = ? WHERE ID = 101", gamePath.toString())
        cache.update(link.id!!, listOf(version("1"), version("2")))

        assertTrue(status.detectInstalledVersion(link.id!!).detected)
        assertEquals(1, store.count(admin, false))
    }

    @Test
    fun `concurrent refreshes do not produce duplicate notifications`() {
        cache.update(link.id!!, listOf(version("1")))
        status.setInstalledVersion(link.id!!, versions.findAllByLinkId(link.id!!).single().id, LinkSource.MANUAL)
        Executors.newFixedThreadPool(2).use { executor ->
            val jobs = (1..2).map {
                executor.submit { cache.update(link.id!!, listOf(version("1"), version("2"))) }
            }
            jobs.forEach { it.get(30, TimeUnit.SECONDS) }
        }
        assertEquals(1, store.count(admin, false))
    }

    @Test
    fun `rolling back version changes also rolls back the notification`() {
        cache.update(link.id!!, listOf(version("1")))
        status.setInstalledVersion(link.id!!, versions.findAllByLinkId(link.id!!).single().id, LinkSource.MANUAL)
        assertFailsWith<IllegalStateException> {
            TransactionTemplate(transactionManager).executeWithoutResult {
                cache.update(link.id!!, listOf(version("1"), version("2")))
                error("Rollback")
            }
        }
        assertEquals(0, store.count(admin, false))
        assertEquals(listOf("1"), versions.findAllByLinkId(link.id!!).map { it.buildId })
        cache.update(link.id!!, listOf(version("1"), version("2")))
        assertEquals(1, store.count(admin, false))
    }
}
