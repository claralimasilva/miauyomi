package mihon.core.migration.migrations

import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.domain.extension.model.REPO_SIGNATURE
import tachiyomi.data.DatabaseHandler

/** Seeds only the official store metadata; does not fetch or install any extensions. */
class SeedMiauyomiExtensionStoreMigration : Migration {
    override val version: Float = Migration.ALWAYS
    override val isInitialOnly: Boolean = true

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val handler = migrationContext.get<DatabaseHandler>() ?: return false
        return handler.await(inTransaction = true) {
            if (extension_storeQueries.getCount().executeAsOne() != 0L) return@await false

            // Published at https://keiyoushi.github.io/docs/guides/getting-started
            extension_storeQueries.upsert(
                indexUrl = "https://github.com/keiyoushi/extensions/raw/repo/index.pb",
                name = "Keiyoushi",
                badgeLabel = "KEI",
                signingKey = REPO_SIGNATURE,
                contactWebsite = "https://keiyoushi.github.io",
                contactDiscord = null,
                isLegacy = false,
                extensionListUrl = null,
            )
            true
        }
    }
}
