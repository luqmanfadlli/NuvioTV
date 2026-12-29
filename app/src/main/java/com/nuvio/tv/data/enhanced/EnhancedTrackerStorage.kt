package com.nuvio.tv.data.enhanced

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProtectedProfilePreferences
import com.nuvio.tv.data.anilist.AniListAuthPersistence
import com.nuvio.tv.data.anilist.AniListSyncStorage
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.publicmetadb.PublicMetaDbAuthPersistence
import com.nuvio.tv.data.publicmetadb.PublicMetaDbSyncStorage
import com.nuvio.tv.data.wetrakr.WeTrakrAuthPersistence
import com.nuvio.tv.data.wetrakr.WeTrakrSyncStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/** Keeps the sign-in of one tracker, encrypted, for each profile. */
class EnhancedAuthPersistence(
    context: Context,
    tracker: String
) : AniListAuthPersistence, WeTrakrAuthPersistence, PublicMetaDbAuthPersistence {
    private val preferences =
        ProtectedProfilePreferences(context, "${tracker}_auth", "com.nuvio.tv.$tracker.credentials.v1")

    override fun read(profileId: Int): String? = preferences.read(profileId)
    override fun write(profileId: Int, value: String?) = preferences.write(profileId, value)
    override fun clear() = preferences.clear()
}

/** Keeps the last synced account data of one tracker for each profile. */
class EnhancedSyncStorage(
    private val factory: ProfileDataStoreFactory,
    tracker: String
) : AniListSyncStorage, WeTrakrSyncStorage, PublicMetaDbSyncStorage {
    private val feature = "${tracker}_sync"

    override suspend fun load(profileId: Int): String? = factory.get(profileId, feature).data.first()[SNAPSHOT]

    override suspend fun save(profileId: Int, payload: String, checkScope: () -> Unit) {
        factory.get(profileId, feature).edit { preferences ->
            checkScope()
            if (factory.isProfileDeleted(profileId)) throw CancellationException("Profile removed")
            preferences[SNAPSHOT] = payload
        }
    }

    override suspend fun remove(profileId: Int, checkScope: () -> Unit) {
        factory.get(profileId, feature).edit { preferences ->
            checkScope()
            preferences.remove(SNAPSHOT)
        }
    }

    private companion object {
        val SNAPSHOT = stringPreferencesKey("snapshot")
    }
}
