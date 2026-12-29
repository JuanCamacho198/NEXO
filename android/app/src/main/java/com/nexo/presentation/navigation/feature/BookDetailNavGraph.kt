package com.nexo.presentation.navigation.feature

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.PaddingValues
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import com.nexo.data.storage.CoverStorage
import com.nexo.domain.cover.BookCoverEnricher
import com.nexo.domain.model.BookFormat
import com.nexo.domain.repository.CollectionRepository
import com.nexo.domain.repository.LibraryRepository
import com.nexo.domain.session.ActiveUserProvider
import com.nexo.presentation.feature.bookdetail.BookDetailScreen
import com.nexo.presentation.feature.editmetadata.EditBookMetadataScreen
import com.nexo.presentation.navigation.NexoDestination
import com.nexo.presentation.navigation.ReaderRoute
import com.nexo.presentation.navigation.audiobookPlayerRoute
import com.nexo.presentation.navigation.rememberBookDetailViewModel
import com.nexo.presentation.navigation.rememberEditBookMetadataViewModel
import com.nexo.presentation.viewmodel.ReaderViewModel

/**
 * Feature NavGraph for book detail + edit.
 *
 * Holds navArgument bookId and delegates selection writes via [onSelectBook] lambda
 * (host-owned rememberSaveable state). Resolves its route-scoped ViewModels
 * through the designated provider (ViewModelProviders.kt) and passes them in —
 * no viewModel() inside composable.
 * Preserves slide transitions verbatim.
 */
fun NavGraphBuilder.bookDetailGraph(
    navController: NavController,
    libraryRepository: LibraryRepository,
    collectionRepository: CollectionRepository,
    activeUserProvider: ActiveUserProvider,
    coverStorage: CoverStorage,
    bookCoverEnricher: BookCoverEnricher? = null,
    readerViewModel: ReaderViewModel,
    contentPadding: PaddingValues,
    onSelectBook: (String, String?, String) -> Unit,
) {
    composable(
        route = NexoDestination.BookDetail.route,
        arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
        enterTransition = { slideInHorizontally { it } + fadeIn() },
        exitTransition = { slideOutHorizontally { it } + fadeOut() },
        popEnterTransition = { slideInHorizontally { -it } + fadeIn() },
        popExitTransition = { slideOutHorizontally { -it } + fadeOut() },
    ) { backStackEntry ->
        val bookId = backStackEntry.arguments?.getString("bookId") ?: return@composable
        val bookDetailViewModel =
            rememberBookDetailViewModel(
                bookId = bookId,
                libraryRepository = libraryRepository,
                collectionRepository = collectionRepository,
                activeUser = activeUserProvider,
                bookCoverEnricher = bookCoverEnricher,
            )
        BookDetailScreen(
            contentPadding = contentPadding,
            viewModel = bookDetailViewModel,
            onNavigateBack = { navController.popBackStack() },
            onEditBook = { navController.navigate("book_edit/$bookId") },
            onContinueReading = { id, filePath, format ->
                onSelectBook(id, filePath, format)
                if (format == BookFormat.AUDIOBOOK.id) {
                    navController.navigate(audiobookPlayerRoute(id)) { launchSingleTop = true }
                } else {
                    navController.navigate(ReaderRoute(id, filePath, format)) {
                        popUpTo<ReaderRoute> { inclusive = true }
                    }
                }
            },
        )
    }

    composable(
        route = NexoDestination.BookEdit.route,
        arguments = listOf(navArgument("bookId") { type = NavType.StringType }),
        enterTransition = { slideInHorizontally { it } + fadeIn() },
        exitTransition = { slideOutHorizontally { it } + fadeOut() },
        popEnterTransition = { slideInHorizontally { -it } + fadeIn() },
        popExitTransition = { slideOutHorizontally { -it } + fadeOut() },
    ) { backStackEntry ->
        val bookId = backStackEntry.arguments?.getString("bookId") ?: return@composable
        val editBookMetadataViewModel =
            rememberEditBookMetadataViewModel(
                bookId = bookId,
                libraryRepository = libraryRepository,
                activeUser = activeUserProvider,
                coverStorage = coverStorage,
                bookCoverEnricher = bookCoverEnricher,
                onSaved = { navController.popBackStack() },
            )
        EditBookMetadataScreen(
            contentPadding = contentPadding,
            viewModel = editBookMetadataViewModel,
            onNavigateBack = { navController.popBackStack() },
        )
    }
}
