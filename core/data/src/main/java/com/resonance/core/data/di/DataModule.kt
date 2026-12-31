package com.resonance.core.data.di

import android.content.Context
import androidx.room.Room
import com.resonance.core.data.db.LocalLibraryDao
import com.resonance.core.data.db.ResonanceDatabase
import com.resonance.core.data.db.SeekDownloadDao
import com.resonance.core.data.db.WebMetadataDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    fun provideHttpClient(json: Json): HttpClient = HttpClient(OkHttp) {
        install(ContentNegotiation) {
            json(json)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 12_000
            socketTimeoutMillis = 20_000
        }
        followRedirects = true
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ResonanceDatabase =
        Room.databaseBuilder(
            context,
            ResonanceDatabase::class.java,
            "resonance.db",
        ).fallbackToDestructiveMigration().build()

    @Provides
    fun provideLocalLibraryDao(db: ResonanceDatabase): LocalLibraryDao = db.localLibraryDao()

    @Provides
    fun provideWebMetadataDao(db: ResonanceDatabase): WebMetadataDao = db.webMetadataDao()

    @Provides
    fun provideSeekDownloadDao(db: ResonanceDatabase): SeekDownloadDao = db.seekDownloadDao()
}
