package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.core.ui.theme.SmartPdfEditorTheme
import com.example.presentation.editor.EditorScreen
import com.example.presentation.editor.EditorViewModel
import com.example.presentation.export.ExportScreen
import com.example.presentation.home.HomeScreen
import com.example.presentation.home.HomeViewModel

private object Routes {
    const val HOME = "home"
    const val EDITOR = "editor"
    const val EXPORT = "export"
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val container = (application as SmartPdfApp).container
        val externalUri: Uri? = if (intent?.action == Intent.ACTION_VIEW) intent.data else null

        setContent {
            val homeViewModel: HomeViewModel = viewModel(
                factory = HomeViewModel.Factory(
                    appContext = applicationContext,
                    repository = container.repository,
                    ocrEngine = container.ocrEngine,
                    ocrModelManager = container.ocrModelManager,
                )
            )
            val editorViewModel: EditorViewModel = viewModel(
                factory = EditorViewModel.Factory(
                    appContext = applicationContext,
                    repository = container.repository,
                    pdfEngine = container.pdfEngine,
                    ocrEngine = container.ocrEngine,
                    ocrModelManager = container.ocrModelManager,
                    docxEngine = container.docxEngine,
                    imageToPdfEngine = container.imageToPdfEngine,
                )
            )

            val darkPref by homeViewModel.darkModePreference.collectAsStateWithLifecycle()
            val darkTheme = darkPref ?: isSystemInDarkTheme()

            SmartPdfEditorTheme(darkTheme = darkTheme) {
                val navController = rememberNavController()

                LaunchedEffect(externalUri) {
                    if (externalUri != null) {
                        editorViewModel.openFromUri(externalUri)
                        navController.navigate(Routes.EDITOR)
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = Routes.HOME,
                ) {
                    composable(Routes.HOME) {
                        HomeScreen(
                            viewModel = homeViewModel,
                            onOpenUri = { uri ->
                                editorViewModel.openFromUri(uri)
                                navController.navigate(Routes.EDITOR)
                            },
                            onOpenRecentDoc = { doc ->
                                editorViewModel.openRecentDocument(doc)
                                navController.navigate(Routes.EDITOR)
                            },
                            onCreateBlankPdf = {
                                editorViewModel.createBlankDocument()
                                navController.navigate(Routes.EDITOR)
                            },
                        )
                    }

                    composable(Routes.EDITOR) {
                        EditorScreen(
                            viewModel = editorViewModel,
                            darkModeOverride = darkPref,
                            onNavigateBack = {
                                navController.popBackStack(Routes.HOME, inclusive = false)
                            },
                            onNavigateExport = {
                                navController.navigate(Routes.EXPORT)
                            },
                        )
                    }

                    composable(Routes.EXPORT) {
                        ExportScreen(
                            viewModel = editorViewModel,
                            onNavigateBack = { navController.popBackStack() },
                            onDoneHome = {
                                navController.popBackStack(Routes.HOME, inclusive = false)
                            },
                        )
                    }
                }
            }
        }
    }
}
