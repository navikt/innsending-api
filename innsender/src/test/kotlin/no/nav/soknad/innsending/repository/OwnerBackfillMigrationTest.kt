package no.nav.soknad.innsending.repository

import com.opentable.db.postgres.embedded.EmbeddedPostgres
import no.nav.soknad.innsending.repository.domain.enums.SoknadsStatus
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.AbstractDataSource
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OwnerBackfillMigrationTest {

	private lateinit var postgres: EmbeddedPostgres
	private lateinit var schemaName: String
	private lateinit var dataSource: DataSource
	private lateinit var jdbc: JdbcTemplate

	@BeforeAll
	fun startDatabase() {
		postgres = EmbeddedPostgres.builder().setTag("18").start()
	}

	@AfterAll
	fun stopDatabase() {
		postgres.close()
	}

	@BeforeEach
	fun migrateIsolatedSchemaToAdditiveOwnerColumn() {
		schemaName = "owner_backfill_" + UUID.randomUUID().toString().replace("-", "")
		// The identifier is generated here, never supplied by a caller.
		JdbcTemplate(postgres.postgresDatabase).execute("CREATE SCHEMA $schemaName")
		dataSource = object : AbstractDataSource() {
			// The lock timeout makes an index build that waits on Flyway's lock fail instead of hanging the build.
			override fun getConnection(): Connection = postgres.postgresDatabase.connection.apply {
				schema = schemaName
				createStatement().use { it.execute("SET lock_timeout = '30s'") }
			}
			override fun getConnection(username: String, password: String): Connection = connection
		}
		jdbc = JdbcTemplate(dataSource)
		migrate("1.44")
	}

	@AfterEach
	fun removeIsolatedSchema() {
		JdbcTemplate(postgres.postgresDatabase).execute("DROP SCHEMA $schemaName CASCADE")
	}

	@Test
	fun `backfill fills missing digital owners, keeps existing owners and leaves nologin without owner`() {
		DIGITAL_DISPLAY_TYPES.forEach { displayType ->
			SoknadsStatus.entries.forEach { status -> insert("digital-$displayType-${status.name}", displayType, status = status.name) }
		}
		insert("legacy-brukertype", userType = "0")
		insert("distinct-owner", owner = OTHER_OWNER)
		insert("nologin", NOLOGIN)
		val otherColumns = snapshots(" - 'owner'")

		migrate("1.46")

		assertEquals(otherColumns, snapshots(" - 'owner'"))
		assertEquals(DIGITAL_DISPLAY_TYPES.size.toLong() * SoknadsStatus.entries.size + 1, count("owner = '$OWNER'::jsonb"))
		assertEquals(1L, count("innsendingsid = 'distinct-owner' AND owner = '$OTHER_OWNER'::jsonb"))
		assertEquals(1L, count("innsendingsid = 'nologin' AND owner IS NULL"))
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidRows")
	fun `invalid rows abort the backfill without changes`(
		description: String,
		displayType: String?,
		legacyId: String?,
		userType: String?,
		owner: String?,
	) {
		insert("valid-digital")
		insert("invalid", displayType, legacyId, userType, owner)
		val before = snapshots()

		val failure = assertFailsWith<FlywayException>(description) { migrate("1.46") }

		assertEquals(before, snapshots())
		val databaseError = generateSequence<Throwable>(failure) { it.cause }
			.filterIsInstance<SQLException>().last().message.orEmpty()
		assertTrue(databaseError.contains("Owner backfill rejected: invalid_rows=1"), description)
		assertFalse(databaseError.contains(LEGACY_ID), description)
		assertFalse(databaseError.contains(OTHER_ID), description)
	}

	@Test
	fun `owner index is valid and serves digital owner lookups`() {
		insert("digital")

		migrate("1.46")

		assertEquals(true, jdbc.queryForObject(
			"SELECT indisvalid FROM pg_index WHERE indexrelid = 'soknad_owner_status_idx'::regclass", Boolean::class.java,
		))
		assertTrue(plan(DIGITAL_OWNER_LOOKUP).contains("soknad_owner_status_idx"))
	}

	private fun migrate(target: String) {
		Flyway.configure()
			// Same lock mode as application.yml.
			.configuration(mapOf("flyway.postgresql.transactional.lock" to "false"))
			.dataSource(dataSource).defaultSchema(schemaName).schemas(schemaName)
			.locations("classpath:db/migration").target(target).load().migrate()
	}

	private fun insert(
		submissionId: String,
		displayType: String? = "0",
		legacyId: String? = LEGACY_ID,
		userType: String? = null,
		owner: String? = null,
		status: String = SoknadsStatus.Opprettet.name,
	) {
		jdbc.update(
			"INSERT INTO soknad (innsendingsid, visningstype, brukerid, brukertype, owner, status) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?)",
			submissionId, displayType, legacyId, userType, owner, status,
		)
	}

	// Sequential scans are disabled so the plan shows whether the index can serve the query on a small table.
	private fun plan(query: String): String = checkNotNull(jdbc.execute(ConnectionCallback { connection ->
		connection.createStatement().use { statement ->
			statement.execute("SET enable_seqscan = off")
			statement.executeQuery("EXPLAIN $query").use { rows ->
				generateSequence { if (rows.next()) rows.getString(1) else null }.joinToString("\n")
			}
		}
	}))

	private fun snapshots(excludedFields: String = ""): List<String> =
		// excludedFields is a test-local SQL constant, never external input.
		jdbc.queryForList("SELECT (to_jsonb(s)$excludedFields)::text FROM soknad s ORDER BY id", String::class.java).map { checkNotNull(it) }

	private fun count(predicate: String): Long? =
		// predicate is a test-local SQL constant, never external input.
		jdbc.queryForObject("SELECT count(*) FROM soknad WHERE $predicate", Long::class.java)

	companion object {
		private const val NOLOGIN = "4"
		private val DIGITAL_DISPLAY_TYPES = listOf("0", "1", "2", "3")
		private const val LEGACY_ID = "12345678901"
		private const val OTHER_ID = "10987654321"
		private const val OWNER = """{"id":"$LEGACY_ID","idType":"FNR"}"""
		private const val OTHER_OWNER = """{"id":"$OTHER_ID","idType":"FNR"}"""
		private const val DIGITAL_OWNER_LOOKUP =
			"SELECT id FROM soknad WHERE owner ->> 'idType' = 'FNR' AND owner ->> 'id' = '$LEGACY_ID' " +
				"AND status = 'Opprettet' AND visningstype IN ('0', '1', '2', '3')"

		@JvmStatic
		fun invalidRows(): List<Arguments> = listOf(
			Arguments.of("unknown display type", "5", LEGACY_ID, null, null),
			Arguments.of("digital row without brukerid", "0", null, null, null),
			Arguments.of("brukerid that is not eleven digits", "0", "1234567890", null, null),
			Arguments.of("brukertype that is not FNR", "0", LEGACY_ID, "1", null),
			Arguments.of("owner with an extra field", "0", LEGACY_ID, null, """{"id":"$OTHER_ID","idType":"FNR","extra":true}"""),
			Arguments.of("nologin with JSON null owner", NOLOGIN, LEGACY_ID, null, "null"),
		)
	}
}
