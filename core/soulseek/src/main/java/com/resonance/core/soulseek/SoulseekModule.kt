package com.resonance.core.soulseek

import android.content.Context
import com.resonance.core.data.db.LocalLibraryDao
import com.resonance.core.data.prefs.UserPreferencesRepository
import com.resonance.core.data.seek.DownloadTransferCoordinator
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SoulseekModule {
    @Provides
    @Singleton
    fun provideNativeSoulseekInitializer(
        @ApplicationContext context: Context,
        preferencesRepository: UserPreferencesRepository,
        localLibraryDao: LocalLibraryDao,
        coordinator: DownloadTransferCoordinator,
    ): NativeSoulseekBackend = NativeSoulseekBackend(
        context = context,
        preferencesRepository = preferencesRepository,
        localLibraryDao = localLibraryDao,
        coordinator = coordinator,
    )
}
