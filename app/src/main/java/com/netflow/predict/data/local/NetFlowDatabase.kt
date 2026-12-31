package com.netflow.predict.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.netflow.predict.data.local.dao.*
import com.netflow.predict.data.local.entity.*
import com.netflow.predict.data.local.security.DatabasePassphraseStore
import com.netflow.predict.data.local.security.KeystoreSecretWrapper
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/**
 * Encrypted Room database (SQLCipher). Schema changes are destructive until a migration
 * strategy exists: the logs are re-creatable, and settings live in DataStore.
 */
@Database(
    entities = [
        AppEntity::class,
        DomainEntity::class,
        ConnectionEntity::class,
        DnsQueryEntity::class,
        HttpRequestEntity::class,
        AlertEntity::class,
        TrafficHourlyEntity::class,
        DomainDailyEntity::class,
        RiskSnapshotEntity::class,
    ],
    version = 2,
    exportSchema = false,
)
@TypeConverters(Converters::class)
abstract class NetFlowDatabase : RoomDatabase() {
    abstract fun appDao(): AppDao
    abstract fun domainDao(): DomainDao
    abstract fun connectionDao(): ConnectionDao
    abstract fun dnsQueryDao(): DnsQueryDao
    abstract fun httpRequestDao(): HttpRequestDao
    abstract fun alertDao(): AlertDao
    abstract fun trafficHourlyDao(): TrafficHourlyDao
    abstract fun domainDailyDao(): DomainDailyDao
    abstract fun riskSnapshotDao(): RiskSnapshotDao

    companion object {
        const val NAME = "netflow_v2.db"

        /** Unencrypted database of NetFlow 1.x; deleted on first open. */
        const val LEGACY_NAME = "netflow_database"

        private const val TAG = "NetFlowDatabase"
        private const val KEY_FILE = "netflow_db.key"

        /** Builds the database. Cheap: the key is obtained and the file opened on first use, off the main thread. */
        fun build(context: Context): NetFlowDatabase {
            val appContext = context.applicationContext
            val passphrases = DatabasePassphraseStore(
                keyFile = File(appContext.noBackupFilesDir, KEY_FILE),
                wrapper = KeystoreSecretWrapper(),
            )
            val factory = DeferredSqlCipherOpenHelperFactory {
                System.loadLibrary("sqlcipher")
                if (appContext.getDatabasePath(LEGACY_NAME).exists()) appContext.deleteDatabase(LEGACY_NAME)
                val key = passphrases.obtain()
                if (key.isNew && appContext.getDatabasePath(NAME).exists()) {
                    Log.w(TAG, "Database key was lost; starting with an empty database")
                    appContext.deleteDatabase(NAME)
                }
                key.sqlCipherKey
            }
            return Room.databaseBuilder(appContext, NetFlowDatabase::class.java, NAME)
                .openHelperFactory(factory)
                .fallbackToDestructiveMigration()
                .build()
        }
    }
}

/**
 * SQLCipher open-helper factory that defers loading the native library and unwrapping the
 * key until the database is first opened. Room opens it on its query executor, so Hilt can
 * build the database on the main thread without keystore or file I/O there.
 */
internal class DeferredSqlCipherOpenHelperFactory(
    private val keyProvider: () -> ByteArray,
) : SupportSQLiteOpenHelper.Factory {

    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
        DeferredHelper(configuration)

    private inner class DeferredHelper(
        private val configuration: SupportSQLiteOpenHelper.Configuration,
    ) : SupportSQLiteOpenHelper {
        private val lock = Any()

        @Volatile
        private var delegate: SupportSQLiteOpenHelper? = null
        private var writeAheadLogging = false

        private fun delegate(): SupportSQLiteOpenHelper = delegate ?: synchronized(lock) {
            delegate ?: SupportOpenHelperFactory(keyProvider()).create(configuration).also {
                it.setWriteAheadLoggingEnabled(writeAheadLogging)
                delegate = it
            }
        }

        override val databaseName: String? get() = configuration.name

        override fun setWriteAheadLoggingEnabled(enabled: Boolean) {
            synchronized(lock) {
                writeAheadLogging = enabled
                delegate?.setWriteAheadLoggingEnabled(enabled)
            }
        }

        override val writableDatabase: SupportSQLiteDatabase get() = delegate().writableDatabase

        override val readableDatabase: SupportSQLiteDatabase get() = delegate().readableDatabase

        override fun close() {
            synchronized(lock) { delegate?.close() }
        }
    }
}
