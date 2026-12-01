package com.nexo.presentation.navigation.feature

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.PaddingValues
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.nexo.data.remote.drive.GoogleDriveAuthHelper
import com.nexo.presentation.feature.library.LibraryScreen
import com.nexo.presentation.navigation.NexoDestination
import com.nexo.presentation.viewmodel.LibraryViewModel
import com.nexo.ui.components.molecules.TopBarIdentity

/**
 * Feature NavGraph for Library (bookshelf).
 *
 * Receives host [libraryViewModel] + [topBarIdentity] threading verbatim.
 * onSelectBook write lambda keeps selectedBook* in host rememberSaveable.
 */
fun NavGraphBuilder.libraryGraph(
    navController: NavController,
    libraryViewModel: LibraryViewModel,
    driveAuthHelper: GoogleDriveAuthHelper,
    topBarIdentity: TopBarIdentity,
    contentPadding: PaddingValues,
    onSelectBook: (String, String?, String) -> Unit,
) {
    composable(
        route = NexoDestination.Library.route,
        enterTransition = { fadeIn() },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { fadeOut() },
    ) {
        LibraryScreen(
            contentPadding = contentPadding,
            viewModel = libraryViewModel,
            driveAuthHelper = driveAuthHelper,
            identity = topBarIdentity,
            onBookSelected = { bookId, filePath, format ->
                onSelectBook(bookId, filePath, format)
                navController.navigate("book_detail/$bookId")
            },
            onEditBook = { bookId ->
                navController.navigate("book_edit/$bookId")
            },
        )
    }
}
