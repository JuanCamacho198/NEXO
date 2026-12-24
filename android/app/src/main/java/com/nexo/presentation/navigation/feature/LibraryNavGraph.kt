package com.nexo.presentation.navigation.feature

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.domain.model.BookFormat
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.feature.library.LibraryScreen
import com.nexo.presentation.navigation.NexoDestination
import com.nexo.presentation.navigation.audiobookPlayerRoute
import com.nexo.presentation.navigation.importMimeTypes
import com.nexo.presentation.navigation.navigateToSettingsTab
import com.nexo.presentation.navigation.rememberImportLauncher
import com.nexo.presentation.navigation.rememberSyncChipViewModel
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.ui.components.molecules.TopBarIdentity

/**
 * Feature NavGraph for Library (bookshelf).
 *
 * Receives host [libraryViewModel] + [topBarIdentity] threading verbatim.
 * onSelectBook write lambda keeps selectedBook* in host rememberSaveable.
 * The shelf's import buttons use the same [rememberImportLauncher] as Home.
 */
fun NavGraphBuilder.libraryGraph(
    navController: NavController,
    libraryViewModel: LibraryViewModel,
    activeUser: ActiveUserProvider,
    driveAuthHelper: GoogleDriveAuthHelper,
    topBarIdentity: TopBarIdentity,
    contentPadding: PaddingValues,
    onSelectBook: (String, String?, String) -> Unit,
    onSettingsInitialRoute: (String) -> Unit,
) {
    composable(
        route = NexoDestination.Library.route,
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { fadeOut() },
    ) {
        val importLauncher = rememberImportLauncher(libraryViewModel, activeUser)
        val syncChip by rememberSyncChipViewModel().chip.collectAsStateWithLifecycle()
        LibraryScreen(
            contentPadding = contentPadding,
            viewModel = libraryViewModel,
            driveAuthHelper = driveAuthHelper,
            identity = topBarIdentity,
            onBookSelected = { bookId, filePath, format ->
                onSelectBook(bookId, filePath, format)
                if (format == BookFormat.AUDIOBOOK.id) {
                    navController.navigate(audiobookPlayerRoute(bookId)) { launchSingleTop = true }
                } else {
                    navController.navigate("book_detail/$bookId")
                }
            },
            onEditBook = { bookId ->
                navController.navigate("book_edit/$bookId")
            },
            onImportBook = { importLauncher.launch(importMimeTypes()) },
            syncChip = syncChip,
            onSyncChipClick = {
                onSettingsInitialRoute(NexoDestination.SettingsSync.route)
                navController.navigateToSettingsTab(homeRoute = NexoDestination.Home.route)
            },
        )
    }
}
