package com.example

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.model.ExpenseEntity
import com.example.data.model.ExpenseSplit
import com.example.data.model.IncomeEntity
import com.example.data.model.CategoryCatalog
import com.example.data.model.ParticipantEntity
import com.example.data.model.TripEntity
import com.example.domain.DebtCalculator
import com.example.util.FormatUtils
import com.example.util.UiTexts
import com.example.ui.components.ActiveTripHeaderAndBudgetCard
import com.example.ui.components.EditableParticipantAvatar
import com.example.ui.components.EditableTripRouteIcon
import com.example.ui.components.TopFeedbackToast
import com.example.ui.components.TravelCashTopBar
import com.example.ui.components.TravelLocationPinIcon
import com.example.ui.modals.AddExpenseModal
import com.example.ui.modals.CreateTripModal
import com.example.ui.modals.CsvColumnMappingModal
import com.example.ui.modals.IncomeModal
import com.example.ui.modals.SuggestionsModal
import com.example.ui.screens.ExpensesTabScreen
import com.example.ui.screens.HelpFaqModal
import com.example.ui.screens.MapTabScreen
import com.example.ui.screens.SettingsTabScreen
import com.example.ui.screens.SplashScreen
import com.example.ui.screens.SplitsTabScreen
import com.example.ui.screens.StatsTabScreen
import com.example.ui.screens.TripsTabScreen
import com.example.ui.theme.AppLanguage
import com.example.ui.theme.isEnglish
import com.example.ui.theme.CoralRed
import com.example.ui.theme.TravelBlue
import com.example.ui.theme.TravelBlueLight
import com.example.ui.theme.TravelCashTheme
import com.example.ui.viewmodel.DuplicateResolutionAction
import com.example.ui.viewmodel.MainTab
import com.example.ui.viewmodel.TravelCashViewModel
import com.example.util.CloudBackupNotFoundException
import com.example.util.ExportImportManager
import com.example.util.GoogleDriveBackupManager
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class CloudBackupAction { SIGN_IN_ONLY, EXPORT, IMPORT }

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: TravelCashViewModel = viewModel()
            val themeMode by vm.themeMode.collectAsStateWithLifecycle()
            val language by vm.language.collectAsStateWithLifecycle()

            TravelCashTheme(
                themeMode = themeMode,
                language = language
            ) {
                var isSplashActive by rememberSaveable { mutableStateOf(!vm.hasSplashScreenBeenShown) }

                if (isSplashActive && !vm.hasSplashScreenBeenShown) {
                    SplashScreen(
                        onSplashFinished = {
                            vm.hasSplashScreenBeenShown = true
                            isSplashActive = false
                        }
                    )
                } else {
                    TravelCashApp(viewModel = vm)
                }
            }
        }
    }
}

@Composable
fun TravelCashApp(
    viewModel: TravelCashViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedDateFilter by viewModel.selectedDateFilter.collectAsStateWithLifecycle()
    val selectedCategoryFilter by viewModel.selectedCategoryFilter.collectAsStateWithLifecycle()
    val userLocation by viewModel.userLocation.collectAsStateWithLifecycle()
    val placeSuggestions by viewModel.placeSuggestions.collectAsStateWithLifecycle()
    val isSearchingPlaces by viewModel.isSearchingPlaces.collectAsStateWithLifecycle()
    val pendingCsvManualImport by viewModel.pendingCsvManualImport.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val language by viewModel.language.collectAsStateWithLifecycle()
    val reminderNotificationsEnabled by viewModel.reminderNotificationsEnabled.collectAsStateWithLifecycle()
    val reminderHour by viewModel.reminderHour.collectAsStateWithLifecycle()
    val reminderMinute by viewModel.reminderMinute.collectAsStateWithLifecycle()
    val showBackupOverdueReminder by viewModel.showBackupOverdueReminder.collectAsStateWithLifecycle()
    val daysSinceLastBackup by viewModel.daysSinceLastBackup.collectAsStateWithLifecycle()
    val driveAccountEmail by viewModel.driveAccountEmail.collectAsStateWithLifecycle()
    val texts = UiTexts.get(language)

    fun sanitizeTripFileName(title: String, extension: String): String {
        val clean = title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val finalName = if (clean.isEmpty()) "viaje" else clean
        return "$finalName.$extension"
    }

    // Estados de modales
    var showAddOrEditExpenseModal by remember { mutableStateOf(false) }
    var editingExpense by remember { mutableStateOf<ExpenseEntity?>(null) }

    var showIncomeModal by remember { mutableStateOf(false) }
    var editingIncome by remember { mutableStateOf<IncomeEntity?>(null) }

    var showCreateTripModal by remember { mutableStateOf(false) }
    var editingTrip by remember { mutableStateOf<TripEntity?>(null) }
    var showSuggestionsModal by remember { mutableStateOf(false) }
    var showHelpFaqModal by remember { mutableStateOf(false) }

    // Apertura automática del modal de primer viaje si la base de datos está limpia/vacía
    var hasAutoPromptedFirstTrip by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(uiState.isInitialized, uiState.trips.isEmpty()) {
        if (uiState.isInitialized && uiState.trips.isEmpty() && !hasAutoPromptedFirstTrip) {
            hasAutoPromptedFirstTrip = true
            editingTrip = null
            showCreateTripModal = true
        }
    }

    // 1. Estado para cambiar la foto del icono de una ruta/viaje (o dejar el de carretera por defecto)
    var tripForIconPhotoDialog by remember { mutableStateOf<TripEntity?>(null) }

    val tripPhotoGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val targetTrip = tripForIconPhotoDialog ?: uiState.activeTrip
        if (uri != null && targetTrip != null) {
            try {
                val destFile = File(context.filesDir, "trip_icon_${targetTrip.id}_${System.currentTimeMillis()}.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
                viewModel.updateTrip(targetTrip.copy(headerPhotoUri = Uri.fromFile(destFile).toString()))
                tripForIconPhotoDialog = null
            } catch (e: Exception) {
                val saveRoutePhotoError = when (language) {
                    AppLanguage.ES -> "Error al guardar la foto de la ruta"
                    AppLanguage.EN -> "Error saving route photo"
                    AppLanguage.FR -> "Erreur lors de l'enregistrement de la photo de l'itinéraire"
                    AppLanguage.IT -> "Errore durante il salvataggio della foto dell'itinerario"
                    AppLanguage.ZH -> "保存路线照片时出错"
                    AppLanguage.NL -> "Fout bij opslaan van routefoto"
                    AppLanguage.DE -> "Fehler beim Speichern des Routenfotos"
                    AppLanguage.PL -> "Błąd podczas zapisywania zdjęcia trasy"
                    AppLanguage.PT -> "Erro ao guardar a foto da rota"
                }
                viewModel.showToast(saveRoutePhotoError, isError = true)
            }
        }
    }

    val tripPhotoCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        val targetTrip = tripForIconPhotoDialog ?: uiState.activeTrip
        if (bitmap != null && targetTrip != null) {
            try {
                val destFile = File(context.filesDir, "trip_icon_${targetTrip.id}_${System.currentTimeMillis()}.jpg")
                FileOutputStream(destFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                viewModel.updateTrip(targetTrip.copy(headerPhotoUri = Uri.fromFile(destFile).toString()))
                tripForIconPhotoDialog = null
            } catch (e: Exception) {
                val saveCameraPhotoError = when (language) {
                    AppLanguage.ES -> "Error al guardar la foto de la cámara"
                    AppLanguage.EN -> "Error saving camera photo"
                    AppLanguage.FR -> "Erreur lors de l'enregistrement de la photo"
                    AppLanguage.IT -> "Errore durante il salvataggio della foto"
                    AppLanguage.ZH -> "保存相机照片时出错"
                    AppLanguage.NL -> "Fout bij opslaan van camerafoto"
                    AppLanguage.DE -> "Fehler beim Speichern des Kamerafotos"
                    AppLanguage.PL -> "Błąd podczas zapisywania zdjęcia z aparatu"
                    AppLanguage.PT -> "Erro ao guardar a foto da câmara"
                }
                viewModel.showToast(saveCameraPhotoError, isError = true)
            }
        }
    }

    // 2. Estado para añadir/cambiar la foto de un participante (o dejar inicial + color por defecto)
    var participantForPhotoDialog by remember { mutableStateOf<ParticipantEntity?>(null) }

    val participantPhotoGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        val targetParticipant = participantForPhotoDialog
        if (uri != null && targetParticipant != null) {
            try {
                val destFile = File(context.filesDir, "part_avatar_${targetParticipant.id}_${System.currentTimeMillis()}.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
                viewModel.updateParticipantPhoto(targetParticipant, Uri.fromFile(destFile).toString())
                participantForPhotoDialog = null
            } catch (e: Exception) {
                val savePartPhotoError = when (language) {
                    AppLanguage.ES -> "Error al guardar la foto del participante"
                    AppLanguage.EN -> "Error saving participant photo"
                    AppLanguage.FR -> "Erreur lors de l'enregistrement de la photo du participant"
                    AppLanguage.IT -> "Errore durante il salvataggio della foto del partecipante"
                    AppLanguage.ZH -> "保存参与者照片时出错"
                    AppLanguage.NL -> "Fout bij opslaan van foto van deelnemer"
                    AppLanguage.DE -> "Fehler beim Speichern des Teilnehmerfotos"
                    AppLanguage.PL -> "Błąd podczas zapisywania zdjęcia uczestnika"
                    AppLanguage.PT -> "Erro ao guardar a foto do participante"
                }
                viewModel.showToast(savePartPhotoError, isError = true)
            }
        }
    }

    val participantPhotoCameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap: Bitmap? ->
        val targetParticipant = participantForPhotoDialog
        if (bitmap != null && targetParticipant != null) {
            try {
                val destFile = File(context.filesDir, "part_avatar_${targetParticipant.id}_${System.currentTimeMillis()}.jpg")
                FileOutputStream(destFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                viewModel.updateParticipantPhoto(targetParticipant, Uri.fromFile(destFile).toString())
                participantForPhotoDialog = null
            } catch (e: Exception) {
                val saveCameraPhotoError = when (language) {
                    AppLanguage.ES -> "Error al guardar la foto de la cámara"
                    AppLanguage.EN -> "Error saving camera photo"
                    AppLanguage.FR -> "Erreur lors de l'enregistrement de la photo"
                    AppLanguage.IT -> "Errore durante il salvataggio della foto"
                    AppLanguage.ZH -> "保存相机照片时出错"
                    AppLanguage.NL -> "Fout bij opslaan van camerafoto"
                    AppLanguage.DE -> "Fehler beim Speichern des Kamerafotos"
                    AppLanguage.PL -> "Błąd podczas zapisywania zdjęcia z aparatu"
                    AppLanguage.PT -> "Erro ao guardar a foto da câmara"
                }
                viewModel.showToast(saveCameraPhotoError, isError = true)
            }
        }
    }

    // Estado auxiliar para importaciones
    var csvImportCreatesNewTrip by remember { mutableStateOf(false) }

    // Launcher para importar archivo CSV
    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                val content = context.contentResolver.openInputStream(uri)?.use { input ->
                    BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readText()
                } ?: ""
                val csvSuggestedName = when (language) {
                    AppLanguage.ES -> "Viaje Importado CSV"
                    AppLanguage.EN -> "Imported CSV Trip"
                    AppLanguage.FR -> "Voyage importé CSV"
                    AppLanguage.IT -> "Viaggio importato CSV"
                    AppLanguage.ZH -> "导入的 CSV 行程"
                    AppLanguage.NL -> "Geïmporteerde CSV-reis"
                    AppLanguage.DE -> "Importierte CSV-Reise"
                    AppLanguage.PL -> "Zaimportowana podróż CSV"
                    AppLanguage.PT -> "Viagem Importada CSV"
                }
                viewModel.processCsvImportContent(
                    csvContent = content,
                    createNewTrip = csvImportCreatesNewTrip,
                    suggestedFileName = csvSuggestedName
                )
            } catch (e: Exception) {
                val csvReadError = when (language) {
                    AppLanguage.ES -> "No se pudo leer el archivo CSV seleccionado"
                    AppLanguage.EN -> "Could not read selected CSV file"
                    AppLanguage.FR -> "Impossible de lire le fichier CSV sélectionné"
                    AppLanguage.IT -> "Impossibile leggere il file CSV selezionato"
                    AppLanguage.ZH -> "无法读取所选的 CSV 文件"
                    AppLanguage.NL -> "Kan het geselecteerde CSV-bestand niet lezen"
                    AppLanguage.DE -> "Ausgewählte CSV-Datei konnte nicht gelesen werden"
                    AppLanguage.PL -> "Nie można odczytać wybranego pliku CSV"
                    AppLanguage.PT -> "Não foi possível ler o ficheiro CSV selecionado"
                }
                viewModel.showToast(csvReadError, isError = true)
            }
        }
    }

    // Launcher para importar archivo ZIP o JSON de viaje
    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.importTripsFromUri(uri)
        }
    }

    // Estado y flujo de copia de seguridad en la nube (Google Drive - carpeta independiente TravelCash)
    val coroutineScope = rememberCoroutineScope()
    var isCloudSyncInProgress by remember { mutableStateOf(false) }
    var pendingCloudAction by remember { mutableStateOf<CloudBackupAction?>(null) }
    var pendingSignInPromptAction by remember { mutableStateOf<CloudBackupAction?>(null) }

    fun executeCloudActionWithToken(
        action: CloudBackupAction,
        accessToken: String,
        accountEmailHint: String? = null
    ) {
        coroutineScope.launch {
            isCloudSyncInProgress = true
            try {
                if (driveAccountEmail.isNullOrBlank()) {
                    val resolvedEmail = accountEmailHint?.takeIf { it.isNotBlank() }
                        ?: GoogleDriveBackupManager.fetchDriveUserEmail(accessToken)
                    if (!resolvedEmail.isNullOrBlank()) {
                        viewModel.setDriveAccountEmail(resolvedEmail)
                    }
                }
                when (action) {
                    CloudBackupAction.SIGN_IN_ONLY -> {
                        val linkedEmail = viewModel.driveAccountEmail.value
                        val okSignIn = when (language) {
                            AppLanguage.ES -> if (linkedEmail != null) "Cuenta de Google Drive vinculada: $linkedEmail" else "Sesión iniciada en Google Drive"
                            AppLanguage.EN -> if (linkedEmail != null) "Google Drive account linked: $linkedEmail" else "Signed in to Google Drive"
                            AppLanguage.FR -> if (linkedEmail != null) "Compte Google Drive lié : $linkedEmail" else "Connecté à Google Drive"
                            AppLanguage.IT -> if (linkedEmail != null) "Account Google Drive collegato: $linkedEmail" else "Accesso a Google Drive effettuato"
                            AppLanguage.ZH -> if (linkedEmail != null) "已关联 Google Drive 账号：$linkedEmail" else "已登录 Google Drive"
                            AppLanguage.NL -> if (linkedEmail != null) "Google Drive-account gekoppeld: $linkedEmail" else "Ingelogd bij Google Drive"
                            AppLanguage.DE -> if (linkedEmail != null) "Google Drive-Konto verknüpft: $linkedEmail" else "Bei Google Drive angemeldet"
                            AppLanguage.PL -> if (linkedEmail != null) "Połączono konto Dysku Google: $linkedEmail" else "Zalogowano na Dysku Google"
                            AppLanguage.PT -> if (linkedEmail != null) "Conta Google Drive associada: $linkedEmail" else "Sessão iniciada no Google Drive"
                        }
                        viewModel.showToast(okSignIn)
                    }

                    CloudBackupAction.EXPORT -> {
                        val zipBytes = withContext(Dispatchers.IO) {
                            ByteArrayOutputStream().use { baos ->
                                ExportImportManager.writeTripsToZip(
                                    outputStream = baos,
                                    tripsToExport = uiState.trips,
                                    allParticipants = uiState.allParticipants,
                                    allExpenses = uiState.allExpenses,
                                    allIncomes = uiState.allIncomes,
                                    context = context
                                )
                                baos.toByteArray()
                            }
                        }
                        val uploadResult = GoogleDriveBackupManager.uploadAllTripsBackupZip(accessToken, zipBytes)
                        uploadResult.fold(
                            onSuccess = {
                                val okMsg = when (language) {
                                    AppLanguage.ES -> "Copia de todos los viajes guardada en Google Drive (TravelCash)"
                                    AppLanguage.EN -> "All trips backup saved to Google Drive (TravelCash)"
                                    AppLanguage.FR -> "Sauvegarde de tous les voyages enregistrée sur Google Drive (TravelCash)"
                                    AppLanguage.IT -> "Backup di tutti i viaggi salvato su Google Drive (TravelCash)"
                                    AppLanguage.ZH -> "全部行程备份已保存至 Google Drive（TravelCash）"
                                    AppLanguage.NL -> "Back-up van alle reizen opgeslagen in Google Drive (TravelCash)"
                                    AppLanguage.DE -> "Sicherung aller Reisen in Google Drive (TravelCash) gespeichert"
                                    AppLanguage.PL -> "Kopia wszystkich podróży zapisana na Dysku Google (TravelCash)"
                                    AppLanguage.PT -> "Cópia de todas as viagens guardada no Google Drive (TravelCash)"
                                }
                                viewModel.markBackupCompleted()
                                viewModel.showToast(okMsg)
                            },
                            onFailure = { err ->
                                val errMsg = when (language) {
                                    AppLanguage.ES -> "Error al subir copia a Google Drive: ${err.localizedMessage ?: ""}"
                                    AppLanguage.EN -> "Error uploading backup to Google Drive: ${err.localizedMessage ?: ""}"
                                    AppLanguage.FR -> "Erreur lors de l'envoi vers Google Drive : ${err.localizedMessage ?: ""}"
                                    AppLanguage.IT -> "Errore durante il caricamento su Google Drive: ${err.localizedMessage ?: ""}"
                                    AppLanguage.ZH -> "上传备份至 Google Drive 失败：${err.localizedMessage ?: ""}"
                                    AppLanguage.NL -> "Fout bij uploaden naar Google Drive: ${err.localizedMessage ?: ""}"
                                    AppLanguage.DE -> "Fehler beim Hochladen zu Google Drive: ${err.localizedMessage ?: ""}"
                                    AppLanguage.PL -> "Błąd przesyłania na Dysk Google: ${err.localizedMessage ?: ""}"
                                    AppLanguage.PT -> "Erro ao enviar cópia para o Google Drive: ${err.localizedMessage ?: ""}"
                                }
                                viewModel.showToast(errMsg, isError = true)
                            }
                        )
                    }

                    CloudBackupAction.IMPORT -> {
                        val downloadResult = GoogleDriveBackupManager.downloadAllTripsBackupZip(accessToken)
                        downloadResult.fold(
                            onSuccess = { bytes ->
                                viewModel.importTripsFromBytes(bytes)
                            },
                            onFailure = { err ->
                                val errMsg = if (err is CloudBackupNotFoundException) {
                                    when (language) {
                                        AppLanguage.ES -> "No se encontró ninguna copia en la carpeta TravelCash de Google Drive"
                                        AppLanguage.EN -> "No backup found in the TravelCash folder on Google Drive"
                                        AppLanguage.FR -> "Aucune sauvegarde trouvée dans le dossier TravelCash sur Google Drive"
                                        AppLanguage.IT -> "Nessun backup trovato nella cartella TravelCash su Google Drive"
                                        AppLanguage.ZH -> "在 Google Drive 的 TravelCash 文件夹中未找到备份"
                                        AppLanguage.NL -> "Geen back-up gevonden in de map TravelCash op Google Drive"
                                        AppLanguage.DE -> "Keine Sicherung im Ordner TravelCash auf Google Drive gefunden"
                                        AppLanguage.PL -> "Nie znaleziono kopii zapasowej w folderze TravelCash na Dysku Google"
                                        AppLanguage.PT -> "Nenhuma cópia encontrada na pasta TravelCash do Google Drive"
                                    }
                                } else {
                                    when (language) {
                                        AppLanguage.ES -> "Error al descargar copia de Google Drive: ${err.localizedMessage ?: ""}"
                                        AppLanguage.EN -> "Error downloading backup from Google Drive: ${err.localizedMessage ?: ""}"
                                        AppLanguage.FR -> "Erreur lors du téléchargement depuis Google Drive : ${err.localizedMessage ?: ""}"
                                        AppLanguage.IT -> "Errore durante il download da Google Drive: ${err.localizedMessage ?: ""}"
                                        AppLanguage.ZH -> "从 Google Drive 下载备份失败：${err.localizedMessage ?: ""}"
                                        AppLanguage.NL -> "Fout bij downloaden van Google Drive: ${err.localizedMessage ?: ""}"
                                        AppLanguage.DE -> "Fehler beim Herunterladen von Google Drive: ${err.localizedMessage ?: ""}"
                                        AppLanguage.PL -> "Błąd pobierania z Dysku Google: ${err.localizedMessage ?: ""}"
                                        AppLanguage.PT -> "Erro ao transferir cópia do Google Drive: ${err.localizedMessage ?: ""}"
                                    }
                                }
                                viewModel.showToast(errMsg, isError = true)
                            }
                        )
                    }
                }
            } finally {
                isCloudSyncInProgress = false
            }
        }
    }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val action = pendingCloudAction
        pendingCloudAction = null
        val activity = context.findActivity()
        if (result.resultCode == Activity.RESULT_OK && activity != null && action != null) {
            try {
                val authResult = GoogleDriveBackupManager.extractAuthorizationResultFromIntent(activity, result.data)
                val token = authResult.accessToken
                val emailHint = authResult.toGoogleSignInAccount()?.email
                if (!token.isNullOrBlank()) {
                    executeCloudActionWithToken(action, token, emailHint)
                } else {
                    isCloudSyncInProgress = false
                    val noTokenMsg = when (language) {
                        AppLanguage.ES -> "No se obtuvo autorización para acceder a Google Drive"
                        AppLanguage.EN -> "Authorization to access Google Drive was not granted"
                        else -> "No Google Drive authorization token"
                    }
                    viewModel.showToast(noTokenMsg, isError = true)
                }
            } catch (e: Exception) {
                isCloudSyncInProgress = false
                viewModel.showToast(e.localizedMessage ?: "Error de autorización con Google Drive", isError = true)
            }
        } else {
            isCloudSyncInProgress = false
        }
    }

    fun startCloudBackupFlow(action: CloudBackupAction, bypassEmailCheck: Boolean = false) {
        if (action == CloudBackupAction.EXPORT && uiState.trips.isEmpty()) {
            viewModel.showToast(texts.toastNoTripsToExport, isError = true)
            return
        }
        if (!bypassEmailCheck && action != CloudBackupAction.SIGN_IN_ONLY && driveAccountEmail.isNullOrBlank()) {
            pendingSignInPromptAction = action
            return
        }
        val activity = context.findActivity() ?: return
        isCloudSyncInProgress = true
        coroutineScope.launch {
            try {
                val authResult = GoogleDriveBackupManager.authorizeDrive(activity)
                val pendingIntent = authResult.pendingIntent
                if (authResult.hasResolution() && pendingIntent != null) {
                    pendingCloudAction = action
                    driveAuthLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                } else {
                    val token = authResult.accessToken
                    val emailHint = authResult.toGoogleSignInAccount()?.email
                    if (!token.isNullOrBlank()) {
                        executeCloudActionWithToken(action, token, emailHint)
                    } else {
                        isCloudSyncInProgress = false
                        val authErr = when (language) {
                            AppLanguage.ES -> "No se pudo autorizar el acceso a Google Drive"
                            AppLanguage.EN -> "Could not authorize Google Drive access"
                            else -> "Google Drive authorization failed"
                        }
                        viewModel.showToast(authErr, isError = true)
                    }
                }
            } catch (e: Exception) {
                isCloudSyncInProgress = false
                val configErr = when (language) {
                    AppLanguage.ES -> "Error al conectar con Google Drive: ${e.localizedMessage ?: "verifica la configuración OAuth"}"
                    AppLanguage.EN -> "Error connecting to Google Drive: ${e.localizedMessage ?: "check OAuth configuration"}"
                    else -> "Google Drive error: ${e.localizedMessage ?: ""}"
                }
                viewModel.showToast(configErr, isError = true)
            }
        }
    }

    // Función para invocar el selector nativo de compartir de Android (Share Sheet / Intent Chooser)
    fun shareGeneratedFile(file: File, mimeType: String, dialogTitle: String) {
        try {
            val uri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, dialogTitle)
                putExtra(Intent.EXTRA_TEXT, dialogTitle)
                clipData = ClipData.newRawUri(dialogTitle, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooserIntent = Intent.createChooser(sendIntent, dialogTitle).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooserIntent)
        } catch (e: Exception) {
            val shareError = when (language) {
                AppLanguage.ES -> "Error al compartir archivo: ${e.message}"
                AppLanguage.EN -> "Error sharing file: ${e.message}"
                AppLanguage.FR -> "Erreur lors du partage du fichier : ${e.message}"
                AppLanguage.IT -> "Errore durante la condivisione del file: ${e.message}"
                AppLanguage.ZH -> "分享文件时出错: ${e.message}"
                AppLanguage.NL -> "Fout bij delen van bestand: ${e.message}"
                AppLanguage.DE -> "Fehler beim Teilen der Datei: ${e.message}"
                AppLanguage.PL -> "Błąd podczas udostępniania pliku: ${e.message}"
                AppLanguage.PT -> "Erro ao partilhar ficheiro: ${e.message}"
            }
            viewModel.showToast(shareError, isError = true)
        }
    }

    fun exportAndShareTripPdf(trip: TripEntity) {
        try {
            val cleanTitle = trip.title.ifBlank { "Viaje" }.trim()
            val fileName = sanitizeTripFileName("Gastos - $cleanTitle", "pdf")
            val targetFile = File(context.cacheDir, fileName)
            val parts = uiState.allParticipants.filter { it.tripId == trip.id }
            val exps = uiState.allExpenses.filter { it.tripId == trip.id }
            val incs = uiState.allIncomes.filter { it.tripId == trip.id }
            FileOutputStream(targetFile).use { out ->
                ExportImportManager.writeTripPdfReport(out, trip, parts, exps, incs, context, language)
            }
            val title = when (language) {
                AppLanguage.ES -> "Compartir Reporte PDF - ${trip.title}"
                AppLanguage.EN -> "Share PDF Report - ${trip.title}"
                AppLanguage.FR -> "Partager le rapport PDF - ${trip.title}"
                AppLanguage.IT -> "Condividi report PDF - ${trip.title}"
                AppLanguage.ZH -> "分享 PDF 报表 - ${trip.title}"
                AppLanguage.NL -> "PDF-rapport delen - ${trip.title}"
                AppLanguage.DE -> "PDF-Bericht teilen - ${trip.title}"
                AppLanguage.PL -> "Udostępnij raport PDF - ${trip.title}"
                AppLanguage.PT -> "Partilhar Relatório PDF - ${trip.title}"
            }
            shareGeneratedFile(
                file = targetFile,
                mimeType = "application/pdf",
                dialogTitle = title
            )
        } catch (e: Exception) {
            val errorMsg = when (language) {
                AppLanguage.ES -> "Error al generar el reporte PDF"
                AppLanguage.EN -> "Error generating PDF report"
                AppLanguage.FR -> "Erreur lors de la génération du rapport PDF"
                AppLanguage.IT -> "Errore durante la generazione del report PDF"
                AppLanguage.ZH -> "生成 PDF 报表时出错"
                AppLanguage.NL -> "Fout bij genereren van PDF-rapport"
                AppLanguage.DE -> "Fehler beim Erstellen des PDF-Berichts"
                AppLanguage.PL -> "Błąd podczas generowania raportu PDF"
                AppLanguage.PT -> "Erro ao gerar o relatório PDF"
            }
            viewModel.showToast(errorMsg, isError = true)
        }
    }

    fun exportAndShareTripCsv(trip: TripEntity) {
        try {
            val fileName = sanitizeTripFileName(trip.title, "csv")
            val targetFile = File(context.cacheDir, fileName)
            val parts = uiState.allParticipants.filter { it.tripId == trip.id }
            val exps = uiState.allExpenses.filter { it.tripId == trip.id }
            val csvStr = ExportImportManager.generateTripExpensesCsv(trip, parts, exps)
            targetFile.writeText(csvStr, Charsets.UTF_8)
            val title = when (language) {
                AppLanguage.ES -> "Compartir Gastos CSV - ${trip.title}"
                AppLanguage.EN -> "Share CSV Expenses - ${trip.title}"
                AppLanguage.FR -> "Partager les dépenses CSV - ${trip.title}"
                AppLanguage.IT -> "Condividi spese CSV - ${trip.title}"
                AppLanguage.ZH -> "分享 CSV 支出 - ${trip.title}"
                AppLanguage.NL -> "CSV-uitgaven delen - ${trip.title}"
                AppLanguage.DE -> "CSV-Ausgaben teilen - ${trip.title}"
                AppLanguage.PL -> "Udostępnij wydatki CSV - ${trip.title}"
                AppLanguage.PT -> "Partilhar Despesas CSV - ${trip.title}"
            }
            shareGeneratedFile(
                file = targetFile,
                mimeType = "text/csv",
                dialogTitle = title
            )
        } catch (e: Exception) {
            val errorMsg = when (language) {
                AppLanguage.ES -> "Error al exportar CSV"
                AppLanguage.EN -> "Error exporting CSV"
                AppLanguage.FR -> "Erreur lors de l'exportation CSV"
                AppLanguage.IT -> "Errore durante l'esportazione CSV"
                AppLanguage.ZH -> "导出 CSV 时出错"
                AppLanguage.NL -> "Fout bij exporteren van CSV"
                AppLanguage.DE -> "Fehler beim Exportieren von CSV"
                AppLanguage.PL -> "Błąd podczas eksportowania CSV"
                AppLanguage.PT -> "Erro ao exportar CSV"
            }
            viewModel.showToast(errorMsg, isError = true)
        }
    }

    fun exportAndShareDayPdf(trip: TripEntity, dateIso: String, dayExpenses: List<ExpenseEntity>) {
        try {
            val datePrefix = try {
                val cleanDate = if (dateIso.length >= 10) dateIso.take(10) else dateIso
                LocalDate.parse(cleanDate).format(DateTimeFormatter.ofPattern("ddMMyy"))
            } catch (_: Exception) {
                val digits = dateIso.filter { it.isDigit() }
                if (digits.length >= 8) {
                    "${digits.substring(6, 8)}${digits.substring(4, 6)}${digits.substring(2, 4)}"
                } else {
                    digits
                }
            }
            val cleanTitle = trip.title.ifBlank { "Viaje" }.trim()
            val fileName = sanitizeTripFileName("${datePrefix}${cleanTitle}", "pdf")
            val targetFile = File(context.cacheDir, fileName)
            val parts = uiState.allParticipants.filter { it.tripId == trip.id }
            val incs = uiState.allIncomes.filter { it.tripId == trip.id && it.date == dateIso }
            FileOutputStream(targetFile).use { out ->
                ExportImportManager.writeTripPdfReport(
                    outputStream = out,
                    trip = trip,
                    participants = parts,
                    expenses = dayExpenses,
                    incomes = incs,
                    context = context,
                    language = language,
                    dayFilterIso = dateIso
                )
            }
            val dateFormatted = FormatUtils.formatShortDate(dateIso, language.locale)
            val title = when (language) {
                AppLanguage.ES -> "Compartir Reporte Diario PDF ($dateFormatted) - ${trip.title}"
                AppLanguage.EN -> "Share Daily PDF Report ($dateFormatted) - ${trip.title}"
                AppLanguage.FR -> "Partager le rapport quotidien PDF ($dateFormatted) - ${trip.title}"
                AppLanguage.IT -> "Condividi report giornaliero PDF ($dateFormatted) - ${trip.title}"
                AppLanguage.ZH -> "分享每日 PDF 报表 ($dateFormatted) - ${trip.title}"
                AppLanguage.NL -> "Dagelijks PDF-rapport delen ($dateFormatted) - ${trip.title}"
                AppLanguage.DE -> "Tagesbericht PDF teilen ($dateFormatted) - ${trip.title}"
                AppLanguage.PL -> "Udostępnij raport dzienny PDF ($dateFormatted) - ${trip.title}"
                AppLanguage.PT -> "Partilhar Relatório Diário PDF ($dateFormatted) - ${trip.title}"
            }
            shareGeneratedFile(
                file = targetFile,
                mimeType = "application/pdf",
                dialogTitle = title
            )
        } catch (e: Exception) {
            val errorMsg = when (language) {
                AppLanguage.ES -> "Error al generar el reporte diario en PDF"
                AppLanguage.EN -> "Error generating daily PDF report"
                AppLanguage.FR -> "Erreur lors de la génération du rapport quotidien PDF"
                AppLanguage.IT -> "Errore durante la generación del report giornaliero PDF"
                AppLanguage.ZH -> "生成每日 PDF 报表时出错"
                AppLanguage.NL -> "Fout bij genereren van dagelijks PDF-rapport"
                AppLanguage.DE -> "Fehler beim Erstellen des täglichen PDF-Berichts"
                AppLanguage.PL -> "Błąd podczas generowania raportu dziennego PDF"
                AppLanguage.PT -> "Erro ao gerar o relatório diário em PDF"
            }
            viewModel.showToast(errorMsg, isError = true)
        }
    }

    fun exportAndShareTripJson(trip: TripEntity) {
        try {
            val clean = trip.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
            val safeName = if (clean.isEmpty()) "Viaje" else clean
            val fileName = sanitizeTripFileName("Travel - $safeName", "json")
            val targetFile = File(context.cacheDir, fileName)
            val parts = uiState.allParticipants.filter { it.tripId == trip.id }
            val exps = uiState.allExpenses.filter { it.tripId == trip.id }
            val incs = uiState.allIncomes.filter { it.tripId == trip.id }
            val jsonStr = ExportImportManager.exportFullBackupJson(
                trips = listOf(trip),
                participants = parts,
                expenses = exps,
                incomes = incs
            )
            targetFile.writeText(jsonStr, Charsets.UTF_8)
            val title = when (language) {
                AppLanguage.ES -> "Compartir Viaje JSON - ${trip.title}"
                AppLanguage.EN -> "Share Trip JSON - ${trip.title}"
                AppLanguage.FR -> "Partager le voyage JSON - ${trip.title}"
                AppLanguage.IT -> "Condividi viaggio JSON - ${trip.title}"
                AppLanguage.ZH -> "分享行程 JSON - ${trip.title}"
                AppLanguage.NL -> "Reis JSON delen - ${trip.title}"
                AppLanguage.DE -> "Reise-JSON teilen - ${trip.title}"
                AppLanguage.PL -> "Udostępnij podróż JSON - ${trip.title}"
                AppLanguage.PT -> "Partilhar Viagem JSON - ${trip.title}"
            }
            shareGeneratedFile(
                file = targetFile,
                mimeType = "application/json",
                dialogTitle = title
            )
            viewModel.markBackupCompleted()
        } catch (e: Exception) {
            val errorMsg = when (language) {
                AppLanguage.ES -> "Error al exportar JSON"
                AppLanguage.EN -> "Error exporting JSON"
                AppLanguage.FR -> "Erreur lors de l'exportation JSON"
                AppLanguage.IT -> "Errore durante l'esportazione JSON"
                AppLanguage.ZH -> "导出 JSON 时出错"
                AppLanguage.NL -> "Fout bij exporteren van JSON"
                AppLanguage.DE -> "Fehler beim Exportieren von JSON"
                AppLanguage.PL -> "Błąd podczas eksportowania JSON"
                AppLanguage.PT -> "Erro ao exportar JSON"
            }
            viewModel.showToast(errorMsg, isError = true)
        }
    }

    fun exportAndShareZip(targetTrip: TripEntity?) {
        try {
            val fileName = if (targetTrip != null) {
                val clean = targetTrip.title.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
                val safeName = if (clean.isEmpty()) "Viaje" else clean
                sanitizeTripFileName("Travel - $safeName", "zip")
            } else {
                "travel_cash_todos_los_viajes.zip"
            }
            val targetFile = File(context.cacheDir, fileName)
            val tripsToExport = if (targetTrip != null) {
                uiState.trips.filter { it.id == targetTrip.id }
            } else {
                uiState.trips
            }
            val parts = if (targetTrip != null) {
                uiState.allParticipants.filter { it.tripId == targetTrip.id }
            } else {
                uiState.allParticipants
            }
            val exps = if (targetTrip != null) {
                uiState.allExpenses.filter { it.tripId == targetTrip.id }
            } else {
                uiState.allExpenses
            }
            val incs = if (targetTrip != null) {
                uiState.allIncomes.filter { it.tripId == targetTrip.id }
            } else {
                uiState.allIncomes
            }
            FileOutputStream(targetFile).use { out ->
                ExportImportManager.writeTripsToZip(out, tripsToExport, parts, exps, incs, context)
            }
            val title = if (targetTrip != null) {
                when (language) {
                    AppLanguage.ES -> "Compartir Viaje ZIP - ${targetTrip.title}"
                    AppLanguage.EN -> "Share Trip ZIP - ${targetTrip.title}"
                    AppLanguage.FR -> "Partager le voyage ZIP - ${targetTrip.title}"
                    AppLanguage.IT -> "Condividi viaggio ZIP - ${targetTrip.title}"
                    AppLanguage.ZH -> "分享行程 ZIP - ${targetTrip.title}"
                    AppLanguage.NL -> "Reis ZIP delen - ${targetTrip.title}"
                    AppLanguage.DE -> "Reise-ZIP teilen - ${targetTrip.title}"
                    AppLanguage.PL -> "Udostępnij podróż ZIP - ${targetTrip.title}"
                    AppLanguage.PT -> "Partilhar Viagem ZIP - ${targetTrip.title}"
                }
            } else {
                when (language) {
                    AppLanguage.ES -> "Compartir Copia de Seguridad ZIP"
                    AppLanguage.EN -> "Share Travel Cash Backup ZIP"
                    AppLanguage.FR -> "Partager la sauvegarde ZIP Travel Cash"
                    AppLanguage.IT -> "Condividi backup ZIP Travel Cash"
                    AppLanguage.ZH -> "分享 Travel Cash 备份 ZIP"
                    AppLanguage.NL -> "Travel Cash back-up ZIP delen"
                    AppLanguage.DE -> "Travel Cash Backup-ZIP teilen"
                    AppLanguage.PL -> "Udostępnij kopię zapasową ZIP Travel Cash"
                    AppLanguage.PT -> "Partilhar Cópia de Segurança ZIP"
                }
            }
            shareGeneratedFile(
                file = targetFile,
                mimeType = "application/zip",
                dialogTitle = title
            )
            viewModel.markBackupCompleted()
        } catch (e: Exception) {
            val errorMsg = when (language) {
                AppLanguage.ES -> "Error al exportar ZIP"
                AppLanguage.EN -> "Error exporting ZIP"
                AppLanguage.FR -> "Erreur lors de l'exportation ZIP"
                AppLanguage.IT -> "Errore durante l'esportazione ZIP"
                AppLanguage.ZH -> "导出 ZIP 时出错"
                AppLanguage.NL -> "Fout bij exporteren van ZIP"
                AppLanguage.DE -> "Fehler beim Exportieren von ZIP"
                AppLanguage.PL -> "Błąd podczas eksportowania ZIP"
                AppLanguage.PT -> "Erro ao exportar ZIP"
            }
            viewModel.showToast(errorMsg, isError = true)
        }
    }

    // BackHandler en pestañas secundarias para volver a la pestaña principal Gastos
    if (selectedTab != MainTab.EXPENSES) {
        BackHandler {
            viewModel.selectTab(MainTab.EXPENSES)
        }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TravelCashTopBar(
                trips = uiState.trips,
                activeTrip = uiState.activeTrip,
                onSelectTrip = { viewModel.selectActiveTrip(it) },
                onCreateNewTripClick = {
                    editingTrip = null
                    showCreateTripModal = true
                },
                onImportNewTripCsvClick = {
                    csvImportCreatesNewTrip = true
                    importCsvLauncher.launch(arrayOf("text/*", "application/csv", "*/*"))
                },
                onSuggestionsClick = { showSuggestionsModal = true }
            )
        },
        floatingActionButton = {
            if (selectedTab == MainTab.EXPENSES && uiState.activeTrip != null) {
                val addExpenseLabel = when (language) {
                    AppLanguage.ES -> "Añadir Gasto"
                    AppLanguage.EN -> "Add Expense"
                    AppLanguage.FR -> "Ajouter une dépense"
                    AppLanguage.IT -> "Aggiungi spesa"
                    AppLanguage.ZH -> "添加支出"
                    AppLanguage.NL -> "Uitgave toevoegen"
                    AppLanguage.DE -> "Ausgabe hinzufügen"
                    AppLanguage.PL -> "Dodaj wydatek"
                    AppLanguage.PT -> "Adicionar Despesa"
                }
                ExtendedFloatingActionButton(
                    onClick = {
                        editingExpense = null
                        showAddOrEditExpenseModal = true
                    },
                    containerColor = TravelBlue,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.testTag("fab_add_expense")
                ) {
                    Icon(Icons.Default.Add, contentDescription = addExpenseLabel)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = addExpenseLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold)
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 8.dp
            ) {
                // Barra de navegación: Gastos, Cuentas, Estadística, Mapa, Viajes, Ajustes
                val navItems = listOf(
                    MainTab.EXPENSES to Icons.AutoMirrored.Filled.ReceiptLong,
                    MainTab.SPLITS to Icons.Default.Group,
                    MainTab.STATS to Icons.Default.BarChart,
                    MainTab.MAP to Icons.Default.Map,
                    MainTab.TRIPS to Icons.Default.FlightTakeoff,
                    MainTab.SETTINGS to Icons.Default.Settings
                )

                navItems.forEach { (tab, icon) ->
                    val selected = selectedTab == tab
                    val label = tab.getTitle(language)
                    val iconSize = if (tab == MainTab.SETTINGS) 20.dp else 25.dp
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            viewModel.selectTab(tab)
                        },
                        icon = {
                            if (tab == MainTab.MAP) {
                                TravelLocationPinIcon(
                                    tint = if (selected) TravelBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                                    accentColor = if (selected) Color(0xFFF59E0B) else Color(0xFF94A3B8),
                                    size = iconSize,
                                    modifier = Modifier.size(iconSize)
                                )
                            } else {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        },
                        label = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
                                    fontSize = 9.5.sp,
                                    letterSpacing = (-0.2).sp
                                ),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        alwaysShowLabel = true,
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = TravelBlue,
                            selectedTextColor = TravelBlue,
                            indicatorColor = TravelBlueLight,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ),
                        modifier = Modifier.testTag("bottom_tab_${tab.name.lowercase()}")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val activeTrip = uiState.activeTrip
            val activeTripHeaderContent: @Composable () -> Unit = {
                if (activeTrip != null) {
                    ActiveTripHeaderAndBudgetCard(
                        trip = activeTrip,
                        totalSpent = uiState.totalSpent,
                        totalIncome = uiState.totalIncome,
                        extraBalance = uiState.extraBalance,
                        availableBote = uiState.availableBote,
                        personalAdjustment = uiState.personalAdjustment,
                        onTripIconClick = {
                            tripForIconPhotoDialog = activeTrip
                        },
                        onExportCsvClick = {
                            exportAndShareTripCsv(activeTrip)
                        },
                        onExportPdfClick = {
                            exportAndShareTripPdf(activeTrip)
                        },
                        onImportCsvToTripClick = {
                            csvImportCreatesNewTrip = false
                            importCsvLauncher.launch(arrayOf("text/*", "application/csv", "*/*"))
                        },
                        onAddBoteIncomeClick = {
                            editingIncome = null
                            showIncomeModal = true
                        },
                        isSimplified = true
                    )
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                val currentTab = selectedTab
                if (currentTab == MainTab.SETTINGS) {
                    SettingsTabScreen(
                        themeMode = themeMode,
                        language = language,
                        reminderNotificationsEnabled = reminderNotificationsEnabled,
                        reminderHour = reminderHour,
                        reminderMinute = reminderMinute,
                        trips = uiState.trips,
                        onThemeModeChange = viewModel::setThemeMode,
                        onLanguageChange = viewModel::setLanguage,
                        onReminderNotificationsChange = viewModel::setReminderNotificationsEnabled,
                        onReminderTimeChange = viewModel::setReminderTime,
                        onExportZipClick = { trip ->
                            if (trip == null && uiState.trips.isEmpty()) {
                                viewModel.showToast(texts.toastNoTripsToExport, isError = true)
                            } else {
                                exportAndShareZip(trip)
                            }
                        },
                        onImportZipClick = {
                            importZipLauncher.launch(arrayOf("*/*"))
                        },
                        onExportCloudBackupClick = {
                            startCloudBackupFlow(CloudBackupAction.EXPORT)
                        },
                        onImportCloudBackupClick = {
                            startCloudBackupFlow(CloudBackupAction.IMPORT)
                        },
                        isCloudSyncInProgress = isCloudSyncInProgress,
                        driveAccountEmail = driveAccountEmail,
                        onSignInCloudClick = {
                            startCloudBackupFlow(CloudBackupAction.SIGN_IN_ONLY, bypassEmailCheck = true)
                        },
                        onSignOutCloudClick = {
                            viewModel.setDriveAccountEmail(null)
                            val signedOutMsg = when (language) {
                                AppLanguage.ES -> "Sesión de Google Drive cerrada"
                                AppLanguage.EN -> "Signed out of Google Drive"
                                AppLanguage.FR -> "Déconnecté de Google Drive"
                                AppLanguage.IT -> "Disconnesso da Google Drive"
                                AppLanguage.ZH -> "已退出 Google Drive 登录"
                                AppLanguage.NL -> "Uitgelogd bij Google Drive"
                                AppLanguage.DE -> "Von Google Drive abgemeldet"
                                AppLanguage.PL -> "Wylogowano z Dysku Google"
                                AppLanguage.PT -> "Sessão do Google Drive terminada"
                            }
                            viewModel.showToast(signedOutMsg)
                        }
                    )
                } else if (activeTrip != null) {
                    when (currentTab) {
                        MainTab.EXPENSES -> {
                            ExpensesTabScreen(
                                trip = activeTrip,
                                participants = uiState.activeParticipants,
                                expenses = uiState.activeExpenses,
                                incomes = uiState.activeIncomes,
                                searchQuery = searchQuery,
                                selectedDateFilter = selectedDateFilter,
                                selectedCategoryFilter = selectedCategoryFilter,
                                onSearchQueryChange = viewModel::updateSearchQuery,
                                onDateFilterChange = viewModel::updateDateFilter,
                                onCategoryFilterChange = viewModel::updateCategoryFilter,
                                onClearAllFilters = viewModel::clearExpenseFilters,
                                onAddExpenseClick = {
                                    editingExpense = null
                                    showAddOrEditExpenseModal = true
                                },
                                onExpenseClick = { exp ->
                                    editingExpense = exp
                                    showAddOrEditExpenseModal = true
                                },
                                onIncomeClick = { inc ->
                                    editingIncome = inc
                                    showIncomeModal = true
                                },
                                onExportDayPdfClick = { dateIso, dayExpenses ->
                                    exportAndShareDayPdf(activeTrip, dateIso, dayExpenses)
                                },
                                topHeader = activeTripHeaderContent
                            )
                        }

                        MainTab.SPLITS -> {
                            SplitsTabScreen(
                                trip = activeTrip,
                                participants = uiState.activeParticipants,
                                expenses = uiState.activeExpenses,
                                incomes = uiState.activeIncomes,
                                debtResult = uiState.debtResult,
                                onAddParticipant = viewModel::addParticipant,
                                onUpdateParticipantName = viewModel::updateParticipantName,
                                onParticipantAvatarClick = { participant ->
                                    participantForPhotoDialog = participant
                                },
                                onDeleteParticipant = viewModel::deleteParticipant,
                                onReassignAndDeleteParticipant = viewModel::reassignAndDeleteParticipant,
                                onAddIncomeClick = {
                                    editingIncome = null
                                    showIncomeModal = true
                                },
                                onEditIncomeClick = { inc ->
                                    editingIncome = inc
                                    showIncomeModal = true
                                },
                                onDeleteIncomeClick = viewModel::deleteIncome,
                                onExpenseClick = { exp ->
                                    editingExpense = exp
                                    showAddOrEditExpenseModal = true
                                },
                                onSettleDebt = { tx, settledAmount, paymentMethod, settlementDate ->
                                    val expenseId = "settle-${java.util.UUID.randomUUID().toString().take(8)}"
                                    val fromName = if (tx.isFromBote) texts.commonPotName else tx.fromName
                                    val place = if (tx.isFromBote) {
                                        when (language) {
                                            AppLanguage.ES -> "Liquidación desde Bote Común a ${tx.toName}"
                                            AppLanguage.EN -> "Settlement from Common Pot to ${tx.toName}"
                                            AppLanguage.FR -> "Règlement depuis la cagnotte vers ${tx.toName}"
                                            AppLanguage.IT -> "Saldo da Cassa Comune a ${tx.toName}"
                                            AppLanguage.ZH -> "公账向 ${tx.toName} 结算"
                                            AppLanguage.NL -> "Vereffening vanuit de pot naar ${tx.toName}"
                                            AppLanguage.DE -> "Ausgleich aus Gemeinschaftskasse an ${tx.toName}"
                                            AppLanguage.PL -> "Rozliczenie ze wspólnej kasy dla ${tx.toName}"
                                            AppLanguage.PT -> "Liquidação do Fundo Comum para ${tx.toName}"
                                        }
                                    } else {
                                        when (language) {
                                            AppLanguage.ES -> "Liquidación de deuda: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.EN -> "Debt settlement: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.FR -> "Règlement de dette : ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.IT -> "Saldo debito: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.ZH -> "债务结算: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.NL -> "Schuldaflossing: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.DE -> "Schuldenausgleich: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.PL -> "Rozliczenie długu: ${tx.fromName} → ${tx.toName}"
                                            AppLanguage.PT -> "Liquidação de dívida: ${tx.fromName} → ${tx.toName}"
                                        }
                                    }
                                    val payerId = if (tx.isFromBote) DebtCalculator.BOTE_COMUN_ID else tx.fromParticipantId
                                    val method = if (tx.isFromBote) "Bote Común" else paymentMethod
                                    val notes = when (language) {
                                        AppLanguage.ES -> "Saldado de cuenta ($fromName paga a ${tx.toName})"
                                        AppLanguage.EN -> "Settlement: $fromName pays ${tx.toName}"
                                        AppLanguage.FR -> "Règlement : $fromName paie à ${tx.toName}"
                                        AppLanguage.IT -> "Saldo: $fromName paga a ${tx.toName}"
                                        AppLanguage.ZH -> "结算: $fromName 支付给 ${tx.toName}"
                                        AppLanguage.NL -> "Vereffening: $fromName betaalt aan ${tx.toName}"
                                        AppLanguage.DE -> "Ausgleich: $fromName zahlt an ${tx.toName}"
                                        AppLanguage.PL -> "Rozliczenie: $fromName płaci dla ${tx.toName}"
                                        AppLanguage.PT -> "Liquidação: $fromName paga a ${tx.toName}"
                                    }
                                    val expense = ExpenseEntity(
                                        id = expenseId,
                                        tripId = activeTrip.id,
                                        amount = settledAmount,
                                        currency = activeTrip.baseCurrency,
                                        amountInBaseCurrency = settledAmount,
                                        exchangeRate = 1.0,
                                        category = CategoryCatalog.DEBT_SETTLEMENT_CATEGORY,
                                        date = FormatUtils.parseFlexibleDateToIso(settlementDate),
                                        paymentMethod = method,
                                        notes = notes,
                                        latitude = null,
                                        longitude = null,
                                        placeName = place,
                                        country = "",
                                        originName = "",
                                        originLatitude = null,
                                        originLongitude = null,
                                        paidById = payerId,
                                        splits = listOf(
                                            ExpenseSplit(
                                                id = "split-${java.util.UUID.randomUUID().toString().take(8)}",
                                                expenseId = expenseId,
                                                participantId = tx.toParticipantId,
                                                amount = settledAmount,
                                                percentage = 100.0
                                            )
                                        ),
                                        createdAt = System.currentTimeMillis()
                                    )
                                    viewModel.saveExpense(expense, isEdit = false)
                                    val debtSettledToast = when (language) {
                                        AppLanguage.ES -> "Deuda saldada: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.EN -> "Debt settled: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.FR -> "Dette réglée : ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.IT -> "Debito saldato: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.ZH -> "债务已结清: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.NL -> "Schuld voldaan: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.DE -> "Schuld beglichen: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.PL -> "Dług uregulowany: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                        AppLanguage.PT -> "Dívida liquidada: ${FormatUtils.formatCurrency(settledAmount, activeTrip.baseCurrency)}"
                                    }
                                    viewModel.showToast(debtSettledToast)
                                },
                                topHeader = activeTripHeaderContent
                            )
                        }

                        MainTab.STATS -> {
                            StatsTabScreen(
                                trip = activeTrip,
                                participants = uiState.activeParticipants,
                                expenses = uiState.activeExpenses,
                                incomes = uiState.activeIncomes,
                                onParticipantAvatarClick = { participant ->
                                    participantForPhotoDialog = participant
                                },
                                onExpenseClick = { exp ->
                                    editingExpense = exp
                                    showAddOrEditExpenseModal = true
                                },
                                topHeader = activeTripHeaderContent
                            )
                        }

                        MainTab.MAP -> {
                            MapTabScreen(
                                trip = activeTrip,
                                participants = uiState.activeParticipants,
                                expenses = uiState.activeExpenses,
                                userLocation = userLocation,
                                onRequestLocationRefresh = viewModel::refreshDeviceLocation,
                                onEditExpenseClick = { exp ->
                                    editingExpense = exp
                                    showAddOrEditExpenseModal = true
                                }
                            )
                        }

                        MainTab.TRIPS -> {
                            TripsTabScreen(
                                trips = uiState.trips,
                                activeTripId = uiState.activeTripId,
                                allParticipants = uiState.allParticipants,
                                allExpenses = uiState.allExpenses,
                                allIncomes = uiState.allIncomes,
                                onSelectTrip = viewModel::selectActiveTrip,
                                onTripIconClick = { trip ->
                                    tripForIconPhotoDialog = trip
                                },
                                onCreateNewTripClick = {
                                    editingTrip = null
                                    showCreateTripModal = true
                                },
                                onAddSampleTripClick = viewModel::createSampleTrip,
                                onImportZipClick = {
                                    importZipLauncher.launch(arrayOf("*/*"))
                                },
                                onEditTripClick = { trip ->
                                    editingTrip = trip
                                    showCreateTripModal = true
                                },
                                onExportSingleTripJsonClick = { trip ->
                                    exportAndShareTripJson(trip)
                                },
                                onExportSingleTripPdfClick = { trip ->
                                    exportAndShareTripPdf(trip)
                                },
                                onDeleteTripConfirmed = viewModel::deleteTrip,
                                topHeader = activeTripHeaderContent
                            )
                        }

                        MainTab.SETTINGS -> {}
                    }
                } else {
                    TripsTabScreen(
                        trips = uiState.trips,
                        activeTripId = null,
                        allParticipants = uiState.allParticipants,
                        allExpenses = uiState.allExpenses,
                        allIncomes = uiState.allIncomes,
                        onSelectTrip = viewModel::selectActiveTrip,
                        onTripIconClick = { trip ->
                            tripForIconPhotoDialog = trip
                        },
                        onCreateNewTripClick = {
                            editingTrip = null
                            showCreateTripModal = true
                        },
                        onAddSampleTripClick = viewModel::createSampleTrip,
                        onImportZipClick = {
                            importZipLauncher.launch(arrayOf("*/*"))
                        },
                        onEditTripClick = { trip ->
                            editingTrip = trip
                            showCreateTripModal = true
                        },
                        onExportSingleTripJsonClick = { trip ->
                            exportAndShareTripJson(trip)
                        },
                        onExportSingleTripPdfClick = { trip ->
                            exportAndShareTripPdf(trip)
                        },
                        onDeleteTripConfirmed = viewModel::deleteTrip
                    )
                }
            }

            // Notificación superior flotante (Feedback visual)
            Box(modifier = Modifier.align(Alignment.TopCenter)) {
                TopFeedbackToast(
                    message = toastMessage?.text,
                    isError = toastMessage?.isError == true,
                    onDismiss = viewModel::dismissToast
                )
            }
        }
    }

    // Diálogo para elegir foto personalizada al pinchar el icono de una ruta (o dejar el de carretera por defecto)
    if (tripForIconPhotoDialog != null) {
        val targetTrip = tripForIconPhotoDialog!!
        val routeIconTitle = when (language) {
            AppLanguage.ES -> "Icono de la ruta \"${targetTrip.title}\""
            AppLanguage.EN -> "Route icon for \"${targetTrip.title}\""
            AppLanguage.FR -> "Icône de l'itinéraire pour « ${targetTrip.title} »"
            AppLanguage.IT -> "Icona dell'itinerario per \"${targetTrip.title}\""
            AppLanguage.ZH -> "路线图标: \"${targetTrip.title}\""
            AppLanguage.NL -> "Routepictogram voor \"${targetTrip.title}\""
            AppLanguage.DE -> "Routen-Icon für „${targetTrip.title}“"
            AppLanguage.PL -> "Ikona trasy dla „${targetTrip.title}”"
            AppLanguage.PT -> "Ícone da rota \"${targetTrip.title}\""
        }
        val routeIconSubtitle = when (language) {
            AppLanguage.ES -> "Puedes poner una foto personalizada para esta ruta o dejar el icono de la carretera por defecto:"
            AppLanguage.EN -> "You can set a custom photo for this route or keep the default road icon:"
            AppLanguage.FR -> "Vous pouvez définir une photo personnalisée ou conserver l'icône par défaut :"
            AppLanguage.IT -> "Puoi impostare una foto personalizzata o mantenere l'icona predefinita:"
            AppLanguage.ZH -> "您可以为此路线设置自定义照片或保留默认公路图标:"
            AppLanguage.NL -> "Je kunt een eigen foto instellen of het standaard wegpictogram behouden:"
            AppLanguage.DE -> "Sie können ein eigenes Foto festlegen oder das Standard-Straßen-Icon behalten:"
            AppLanguage.PL -> "Możesz ustawić własne zdjęcie dla tej trasy lub zachować domyślną ikonę drogi:"
            AppLanguage.PT -> "Pode definir uma foto personalizada para esta rota ou manter o ícone predefinido:"
        }
        val defaultRoadIcon = when (language) {
            AppLanguage.ES -> "Dejar icono de carretera por defecto"
            AppLanguage.EN -> "Keep default road icon"
            AppLanguage.FR -> "Garder l'icône de route par défaut"
            AppLanguage.IT -> "Mantieni icona strada predefinita"
            AppLanguage.ZH -> "保留默认公路图标"
            AppLanguage.NL -> "Standaard wegpictogram behouden"
            AppLanguage.DE -> "Standard-Straßen-Icon behalten"
            AppLanguage.PL -> "Zachowaj domyślną ikonę drogi"
            AppLanguage.PT -> "Manter ícone de estrada predefinido"
        }
        AlertDialog(
            onDismissRequest = { tripForIconPhotoDialog = null },
            title = {
                Text(
                    text = routeIconTitle,
                    fontWeight = FontWeight.ExtraBold
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    EditableTripRouteIcon(
                        photoUri = targetTrip.headerPhotoUri,
                        onClick = {},
                        size = 72.dp
                    )
                    Text(
                        text = routeIconSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF475569)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                tripPhotoGalleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = TravelBlue),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(texts.galleryOption)
                        }
                        OutlinedButton(
                            onClick = {
                                tripPhotoCameraLauncher.launch(null)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AddAPhoto, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(texts.cameraOption)
                        }
                    }
                    if (!targetTrip.headerPhotoUri.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                viewModel.updateTrip(targetTrip.copy(headerPhotoUri = null))
                                tripForIconPhotoDialog = null
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralRed),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(defaultRoadIcon)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { tripForIconPhotoDialog = null }) {
                    Text(texts.closeBtn, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // Diálogo para añadir foto al icono de un participante (o dejar inicial + color aleatorio por defecto)
    if (participantForPhotoDialog != null) {
        val targetPart = participantForPhotoDialog!!
        val partIconTitle = when (language) {
            AppLanguage.ES -> "Icono de ${targetPart.name}"
            AppLanguage.EN -> "Icon for ${targetPart.name}"
            AppLanguage.FR -> "Icône de ${targetPart.name}"
            AppLanguage.IT -> "Icona di ${targetPart.name}"
            AppLanguage.ZH -> "${targetPart.name} 的图标"
            AppLanguage.NL -> "Pictogram voor ${targetPart.name}"
            AppLanguage.DE -> "Icon für ${targetPart.name}"
            AppLanguage.PL -> "Ikona użytkownika ${targetPart.name}"
            AppLanguage.PT -> "Ícone de ${targetPart.name}"
        }
        val partIconSubtitle = when (language) {
            AppLanguage.ES -> "Elige una foto para ${targetPart.name}. Si no pones ninguna, se mostrará por defecto su inicial con su color:"
            AppLanguage.EN -> "Choose a photo for ${targetPart.name}. If none is set, their initial and color are shown by default:"
            AppLanguage.FR -> "Choisissez une photo pour ${targetPart.name}. Par défaut, son initiale et sa couleur sont affichées :"
            AppLanguage.IT -> "Scegli una foto per ${targetPart.name}. Per impostazione predefinita vengono mostrati iniziale e colore:"
            AppLanguage.ZH -> "为 ${targetPart.name} 选择一张照片。若未设置，则默认显示首字母与颜色:"
            AppLanguage.NL -> "Kies een foto voor ${targetPart.name}. Zonder foto worden initialen en kleur standaard getoond:"
            AppLanguage.DE -> "Wählen Sie ein Foto für ${targetPart.name}. Ohne Foto werden standardmäßig Initiale und Farbe angezeigt:"
            AppLanguage.PL -> "Wybierz zdjęcie dla ${targetPart.name}. Jeśli brak, domyślnie wyświetlany jest inicjał i kolor:"
            AppLanguage.PT -> "Escolha uma foto para ${targetPart.name}. Se não definir nenhuma, são mostradas a inicial e a cor predefinidas:"
        }
        val defaultPartIcon = when (language) {
            AppLanguage.ES -> "Dejar por defecto (Inicial + Color)"
            AppLanguage.EN -> "Keep default (Initial + Color)"
            AppLanguage.FR -> "Garder par défaut (Initiale + Couleur)"
            AppLanguage.IT -> "Mantieni predefinito (Iniziale + Colore)"
            AppLanguage.ZH -> "保留默认 (首字母 + 颜色)"
            AppLanguage.NL -> "Standaard behouden (Initiaal + Kleur)"
            AppLanguage.DE -> "Standard beibehalten (Initiale + Farbe)"
            AppLanguage.PL -> "Zachowaj domyślne (Inicjał + Kolor)"
            AppLanguage.PT -> "Manter predefinido (Inicial + Cor)"
        }
        AlertDialog(
            onDismissRequest = { participantForPhotoDialog = null },
            title = {
                Text(
                    text = partIconTitle,
                    fontWeight = FontWeight.ExtraBold
                )
            },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    EditableParticipantAvatar(
                        name = targetPart.name,
                        avatarColorHex = targetPart.avatarColor,
                        photoUri = targetPart.photoUri,
                        onClick = {},
                        size = 72.dp
                    )
                    Text(
                        text = partIconSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFF475569)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                participantPhotoGalleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = TravelBlue),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(texts.galleryOption)
                        }
                        OutlinedButton(
                            onClick = {
                                participantPhotoCameraLauncher.launch(null)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AddAPhoto, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(texts.cameraOption)
                        }
                    }
                    if (!targetPart.photoUri.isNullOrBlank()) {
                        OutlinedButton(
                            onClick = {
                                viewModel.updateParticipantPhoto(targetPart, null)
                                participantForPhotoDialog = null
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CoralRed),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(defaultPartIcon)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { participantForPhotoDialog = null }) {
                    Text(texts.closeBtn, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    // =========================================================================
    // MODALES EMERGENTES
    // =========================================================================
    val activeTrip = uiState.activeTrip
    val systemNavBarsBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    if (showAddOrEditExpenseModal && activeTrip != null) {
        AddExpenseModal(
            trip = activeTrip,
            participants = uiState.activeParticipants,
            existingExpense = editingExpense,
            userLocation = userLocation,
            placeSuggestions = placeSuggestions,
            isSearchingPlaces = isSearchingPlaces,
            onRequestLocationRefresh = viewModel::refreshDeviceLocation,
            onPlaceQueryChanged = viewModel::onPlaceQueryChanged,
            onClearPlaceSuggestions = viewModel::clearPlaceSuggestions,
            onSaveExpense = viewModel::saveExpense,
            onDeleteExpense = viewModel::deleteExpense,
            availableBote = uiState.availableBote,
            systemNavBarBottomPadding = systemNavBarsBottomPadding,
            onDismiss = {
                showAddOrEditExpenseModal = false
                editingExpense = null
            }
        )
    }

    if (showIncomeModal && activeTrip != null) {
        IncomeModal(
            trip = activeTrip,
            participants = uiState.activeParticipants,
            expenses = uiState.activeExpenses,
            incomes = uiState.activeIncomes,
            existingIncome = editingIncome,
            systemNavBarBottomPadding = systemNavBarsBottomPadding,
            onSaveIncome = viewModel::saveIncome,
            onDeleteIncome = viewModel::deleteIncome,
            onDismiss = {
                showIncomeModal = false
                editingIncome = null
            }
        )
    }

    if (showCreateTripModal) {
        val targetTripToEdit = editingTrip
        val targetParticipants = if (targetTripToEdit != null) {
            uiState.allParticipants.filter { it.tripId == targetTripToEdit.id }
        } else {
            emptyList()
        }
        val targetTripExps = if (targetTripToEdit != null) {
            uiState.allExpenses.filter { it.tripId == targetTripToEdit.id && !CategoryCatalog.isDebtSettlementExpense(it) }
        } else {
            emptyList()
        }
        val targetTripIncs = if (targetTripToEdit != null) {
            uiState.allIncomes.filter { it.tripId == targetTripToEdit.id }
        } else {
            emptyList()
        }
        CreateTripModal(
            existingTrip = targetTripToEdit,
            existingParticipants = targetParticipants,
            isFirstTrip = uiState.trips.isEmpty() && targetTripToEdit == null,
            existingTotalSpent = targetTripExps.sumOf { it.amountInBaseCurrency },
            existingTotalIncome = targetTripIncs.sumOf { it.amount },
            existingExpenseCount = targetTripExps.size,
            onCreateTrip = { title, startDate, endDate, budget, baseCurrency, participantNames ->
                if (targetTripToEdit != null) {
                    viewModel.updateTripDetails(
                        trip = targetTripToEdit,
                        title = title,
                        startDate = startDate,
                        endDate = endDate,
                        budget = budget,
                        baseCurrency = baseCurrency,
                        participantNames = participantNames
                    )
                } else {
                    viewModel.createTrip(
                        title = title,
                        startDate = startDate,
                        endDate = endDate,
                        budget = budget,
                        baseCurrency = baseCurrency,
                        participantNames = participantNames
                    )
                }
            },
            onDismiss = {
                showCreateTripModal = false
                editingTrip = null
            }
        )
    }

    if (pendingCsvManualImport != null) {
        val pending = pendingCsvManualImport!!
        CsvColumnMappingModal(
            sheet = pending.parsedSheet,
            createNewTrip = pending.createNewTrip,
            initialTripTitle = pending.suggestedTripTitle,
            onConfirmMapping = viewModel::confirmManualCsvMapping,
            onDismiss = viewModel::dismissManualCsvMapping
        )
    }

    val pendingCsvRejectedRows by viewModel.pendingCsvRejectedRows.collectAsStateWithLifecycle()
    if (pendingCsvRejectedRows != null) {
        val rejected = pendingCsvRejectedRows!!
        val rejectedTitle = when (language) {
            AppLanguage.ES -> "Filas rechazadas del CSV (${rejected.size})"
            AppLanguage.EN -> "Rejected CSV rows (${rejected.size})"
            AppLanguage.FR -> "Lignes CSV rejetées (${rejected.size})"
            AppLanguage.IT -> "Righe CSV rifiutate (${rejected.size})"
            AppLanguage.ZH -> "被拒绝的 CSV 行 (${rejected.size})"
            AppLanguage.NL -> "Geweigerde CSV-rijen (${rejected.size})"
            AppLanguage.DE -> "Abgelehnte CSV-Zeilen (${rejected.size})"
            AppLanguage.PL -> "Odrzucone wiersze CSV (${rejected.size})"
            AppLanguage.PT -> "Linhas CSV rejeitadas (${rejected.size})"
        }
        val detailsText = buildString {
            rejected.take(30).forEach { r ->
                appendLine("• Fila ${r.rowNumber}: ${r.reason}")
                if (r.rawPreview.isNotBlank()) {
                    appendLine("  (${r.rawPreview})")
                }
            }
            if (rejected.size > 30) {
                appendLine("... (+${rejected.size - 30} más)")
            }
        }
        AlertDialog(
            onDismissRequest = { viewModel.clearPendingCsvRejectedRows() },
            title = { Text(rejectedTitle, fontWeight = FontWeight.Bold) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(detailsText)
                }
            },
            confirmButton = {
                Button(onClick = { viewModel.clearPendingCsvRejectedRows() }) {
                    Text("OK")
                }
            }
        )
    }

    val pendingImportPreview by viewModel.pendingImportPreview.collectAsStateWithLifecycle()
    if (pendingImportPreview != null) {
        val preview = pendingImportPreview!!
        val totalCount = preview.size
        val existingCount = preview.count { pkg ->
            uiState.trips.any {
                it.id == pkg.trip.id ||
                    (it.title.equals(pkg.trip.title, ignoreCase = true) && it.startDate == pkg.trip.startDate)
            }
        }
        val newCount = totalCount - existingCount
        val importTitle = when (language) {
            AppLanguage.ES -> "Confirmar importación"
            AppLanguage.EN -> "Confirm import"
            AppLanguage.FR -> "Confirmer l'importation"
            AppLanguage.IT -> "Conferma importazione"
            AppLanguage.ZH -> "确认导入"
            AppLanguage.NL -> "Importeren bevestigen"
            AppLanguage.DE -> "Import bestätigen"
            AppLanguage.PL -> "Potwierdź import"
            AppLanguage.PT -> "Confirmar importação"
        }
        val importMsg = when (language) {
            AppLanguage.ES -> "Se van a importar $totalCount viaje(s) ($newCount nuevo(s), $existingCount ya existente(s) que te preguntarán cómo fusionarlos). ¿Quieres continuar?"
            AppLanguage.EN -> "$totalCount trip(s) will be imported ($newCount new, $existingCount existing that will ask how to merge). Do you want to continue?"
            AppLanguage.FR -> "$totalCount voyage(s) seront importés ($newCount nouveau(x), $existingCount existant(s) avec choix de fusion). Voulez-vous continuer ?"
            AppLanguage.IT -> "Verranno importati $totalCount viaggi ($newCount nuovi, $existingCount già esistenti per cui potrai scegliere come unirli). Vuoi continuare?"
            AppLanguage.ZH -> "将导入 $totalCount 个行程（$newCount 个新行程，$existingCount 个已存在行程将询问合并方式）。是否继续？"
            AppLanguage.NL -> "Er worden $totalCount reis/reizen geïmporteerd ($newCount nieuw, $existingCount bestaand met samenvoegkeuze). Wil je doorgaan?"
            AppLanguage.DE -> "Es werden $totalCount Reise(n) importiert ($newCount neu, $existingCount bereits vorhanden mit Zusammenführungsabfrage). Möchten Sie fortfahren?"
            AppLanguage.PL -> "Zostanie zaimportowanych $totalCount podróży ($newCount nowych, $existingCount istniejących z pytaniem o scalenie). Czy chcesz kontynuować?"
            AppLanguage.PT -> "Serão importadas $totalCount viagem(ns) ($newCount nova(s), $existingCount existente(s) que perguntarão como unir). Deseja continuar?"
        }
        val confirmImportLabel = when (language) {
            AppLanguage.ES -> "Importar"
            AppLanguage.EN -> "Import"
            AppLanguage.FR -> "Importer"
            AppLanguage.IT -> "Importa"
            AppLanguage.ZH -> "导入"
            AppLanguage.NL -> "Importeren"
            AppLanguage.DE -> "Importieren"
            AppLanguage.PL -> "Importuj"
            AppLanguage.PT -> "Importar"
        }
        AlertDialog(
            onDismissRequest = { viewModel.cancelPendingImport() },
            title = {
                Text(
                    text = importTitle,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(text = importMsg)
            },
            confirmButton = {
                Button(onClick = { viewModel.confirmPendingImport() }) {
                    Text(confirmImportLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.cancelPendingImport() }) {
                    Text(texts.cancel)
                }
            }
        )
    }

    val pendingDuplicateCandidate by viewModel.pendingDuplicate.collectAsStateWithLifecycle()
    if (pendingDuplicateCandidate != null) {
        val candidate = pendingDuplicateCandidate!!
        val dupMsg = when (language) {
            AppLanguage.ES -> "El viaje \"${candidate.existing.title}\" ya existe. ¿Quieres actualizarlo solo con los datos que falten (sin perder nada nuevo) o sustituirlo por completo?"
            AppLanguage.EN -> "The trip \"${candidate.existing.title}\" already exists. Do you want to update it with missing data only (without losing new items) or overwrite it completely?"
            AppLanguage.FR -> "Le voyage « ${candidate.existing.title} » existe déjà. Voulez-vous le mettre à jour avec les données manquantes (sans rien perdre) ou le remplacer ?"
            AppLanguage.IT -> "Il viaggio \"${candidate.existing.title}\" esiste già. Vuoi aggiornarlo solo con i dati mancanti (senza perdere novità) o sostituirlo?"
            AppLanguage.ZH -> "行程 \"${candidate.existing.title}\" 已存在。您想仅补充缺失数据（不丢失新内容），还是完全替换？"
            AppLanguage.NL -> "De reis \"${candidate.existing.title}\" bestaat al. Wil je deze bijwerken met ontbrekende gegevens (zonder nieuwe items te verliezen) of volledig vervangen?"
            AppLanguage.DE -> "Die Reise „${candidate.existing.title}“ existiert bereits. Möchten Sie sie nur mit fehlenden Daten aktualisieren (ohne Neues zu verlieren) oder vollständig ersetzen?"
            AppLanguage.PL -> "Podróż „${candidate.existing.title}” już istnieje. Czy chcesz zaktualizować ją o brakujące dane (bez utraty nowych), czy zastąpić w całości?"
            AppLanguage.PT -> "A viagem \"${candidate.existing.title}\" já existe. Deseja atualizá-la apenas com os dados em falta (sem perder novidades) ou substituí-la?"
        }
        val mergeMissingLabel = when (language) {
            AppLanguage.ES -> "Actualizar (datos que falten)"
            AppLanguage.EN -> "Update (missing data)"
            AppLanguage.FR -> "Mettre à jour (manquants)"
            AppLanguage.IT -> "Aggiorna (dati mancanti)"
            AppLanguage.ZH -> "仅补充缺失数据"
            AppLanguage.NL -> "Bijwerken (ontbrekend)"
            AppLanguage.DE -> "Aktualisieren (Fehlendes)"
            AppLanguage.PL -> "Aktualizuj (brakujące)"
            AppLanguage.PT -> "Atualizar (em falta)"
        }
        val replaceAllLabel = when (language) {
            AppLanguage.ES -> "Sustituir completo"
            AppLanguage.EN -> "Replace completely"
            AppLanguage.FR -> "Remplacer tout"
            AppLanguage.IT -> "Sostituisci tutto"
            AppLanguage.ZH -> "完全替换"
            AppLanguage.NL -> "Volledig vervangen"
            AppLanguage.DE -> "Vollständig ersetzen"
            AppLanguage.PL -> "Zastąp całkowicie"
            AppLanguage.PT -> "Substituir tudo"
        }
        AlertDialog(
            onDismissRequest = {
                viewModel.resolveDuplicateTrip(candidate, DuplicateResolutionAction.SKIP)
            },
            title = {
                Text(
                    text = texts.duplicateTripTitle,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(text = dupMsg)
                    Button(
                        onClick = {
                            viewModel.resolveDuplicateTrip(candidate, DuplicateResolutionAction.MERGE_MISSING)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = TravelBlue),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(mergeMissingLabel, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.resolveDuplicateTrip(candidate, DuplicateResolutionAction.OVERWRITE)
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(replaceAllLabel, color = CoralRed, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.resolveDuplicateTrip(candidate, DuplicateResolutionAction.SKIP)
                    }
                ) {
                    Text(texts.skipBtn)
                }
            }
        )
    }

    if (pendingSignInPromptAction != null) {
        val actionToContinue = pendingSignInPromptAction!!
        val needAccountTitle = when (language) {
            AppLanguage.ES -> "Cuenta de Google Drive requerida"
            AppLanguage.EN -> "Google Drive account required"
            AppLanguage.FR -> "Compte Google Drive requis"
            AppLanguage.IT -> "Account Google Drive richiesto"
            AppLanguage.ZH -> "需要 Google Drive 账号"
            AppLanguage.NL -> "Google Drive-account vereist"
            AppLanguage.DE -> "Google Drive-Konto erforderlich"
            AppLanguage.PL -> "Wymagane konto Dysku Google"
            AppLanguage.PT -> "Conta Google Drive necessária"
        }
        val needAccountMsg = when (language) {
            AppLanguage.ES -> "No hay ningún correo vinculado para Google Drive. Inicia sesión con tu cuenta de Google para continuar."
            AppLanguage.EN -> "No email is linked for Google Drive. Sign in with your Google account to continue."
            AppLanguage.FR -> "Aucun e-mail n'est lié à Google Drive. Connectez-vous avec votre compte Google pour continuer."
            AppLanguage.IT -> "Nessun indirizzo e-mail collegato a Google Drive. Accedi con il tuo account Google per continuare."
            AppLanguage.ZH -> "尚未关联 Google Drive 邮箱。请登录您的 Google 账号以继续。"
            AppLanguage.NL -> "Er is geen e-mailadres gekoppeld voor Google Drive. Log in met je Google-account om door te gaan."
            AppLanguage.DE -> "Keine E-Mail-Adresse für Google Drive verknüpft. Melden Sie sich mit Ihrem Google-Konto an, um fortzufahren."
            AppLanguage.PL -> "Brak powiązanego adresu e-mail dla Dysku Google. Zaloguj się na konto Google, aby kontynuować."
            AppLanguage.PT -> "Nenhum e-mail associado ao Google Drive. Inicie sessão com a sua conta Google para continuar."
        }
        val signInAndContinueBtn = when (language) {
            AppLanguage.ES -> "Registrar cuenta Google Drive"
            AppLanguage.EN -> "Sign in to Google Drive"
            AppLanguage.FR -> "Se connecter à Google Drive"
            AppLanguage.IT -> "Accedi a Google Drive"
            AppLanguage.ZH -> "登录 Google Drive"
            AppLanguage.NL -> "Inloggen bij Google Drive"
            AppLanguage.DE -> "Bei Google Drive anmelden"
            AppLanguage.PL -> "Zaloguj na Dysk Google"
            AppLanguage.PT -> "Iniciar sessão no Google Drive"
        }
        AlertDialog(
            onDismissRequest = { pendingSignInPromptAction = null },
            title = { Text(text = needAccountTitle, fontWeight = FontWeight.Bold) },
            text = { Text(text = needAccountMsg) },
            confirmButton = {
                Button(
                    onClick = {
                        pendingSignInPromptAction = null
                        startCloudBackupFlow(actionToContinue, bypassEmailCheck = true)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = TravelBlue)
                ) {
                    Text(signInAndContinueBtn, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSignInPromptAction = null }) {
                    Text(texts.cancel)
                }
            }
        )
    }

    if (showBackupOverdueReminder && pendingDuplicateCandidate == null) {
        val overdueTitle = when (language) {
            AppLanguage.ES -> "Copia de seguridad pendiente"
            AppLanguage.EN -> "Backup reminder"
            AppLanguage.FR -> "Sauvegarde en attente"
            AppLanguage.IT -> "Backup in sospeso"
            AppLanguage.ZH -> "备份提醒"
            AppLanguage.NL -> "Back-up herinnering"
            AppLanguage.DE -> "Sicherungserinnerung"
            AppLanguage.PL -> "Przypomnienie o kopii"
            AppLanguage.PT -> "Lembrete de cópia de segurança"
        }
        val overdueMsg = when (language) {
            AppLanguage.ES -> "Llevas $daysSinceLastBackup días sin hacer una copia de seguridad de tus viajes. ¿Quieres hacerla ahora en la nube o en tu dispositivo?"
            AppLanguage.EN -> "It has been $daysSinceLastBackup days since your last trip backup. Would you like to back up now to the cloud or locally?"
            AppLanguage.FR -> "Cela fait $daysSinceLastBackup jours que vous n'avez pas sauvegardé vos voyages. Voulez-vous le faire sur le cloud ou en local ?"
            AppLanguage.IT -> "Sono passati $daysSinceLastBackup giorni dall'ultimo backup dei tuoi viaggi. Vuoi farlo ora sul cloud o in locale?"
            AppLanguage.ZH -> "距离上次行程备份已过去 $daysSinceLastBackup 天。您想立即备份到云端还是本地？"
            AppLanguage.NL -> "Het is $daysSinceLastBackup dagen geleden sinds je laatste reisback-up. Wil je nu een back-up maken in de cloud of lokaal?"
            AppLanguage.DE -> "Seit Ihrer letzten Reisesicherung sind $daysSinceLastBackup Tage vergangen. Möchten Sie jetzt in der Cloud oder lokal sichern?"
            AppLanguage.PL -> "Minęło $daysSinceLastBackup dni od ostatniej kopii zapasowej podróży. Czy chcesz wykonać kopię w chmurze czy lokalnie?"
            AppLanguage.PT -> "Já passaram $daysSinceLastBackup dias desde a última cópia de segurança das suas viagens. Deseja fazer agora na nuvem ou localmente?"
        }
        val cloudBackupBtn = when (language) {
            AppLanguage.ES -> "En la nube (Google Drive)"
            AppLanguage.EN -> "In the cloud (Google Drive)"
            AppLanguage.FR -> "Dans le cloud (Google Drive)"
            AppLanguage.IT -> "Nel cloud (Google Drive)"
            AppLanguage.ZH -> "云端备份（Google Drive）"
            AppLanguage.NL -> "In de cloud (Google Drive)"
            AppLanguage.DE -> "In der Cloud (Google Drive)"
            AppLanguage.PL -> "W chmurze (Dysk Google)"
            AppLanguage.PT -> "Na nuvem (Google Drive)"
        }
        val localBackupBtn = when (language) {
            AppLanguage.ES -> "Copia local (ZIP)"
            AppLanguage.EN -> "Local backup (ZIP)"
            AppLanguage.FR -> "Sauvegarde locale (ZIP)"
            AppLanguage.IT -> "Backup locale (ZIP)"
            AppLanguage.ZH -> "本地备份（ZIP）"
            AppLanguage.NL -> "Lokale back-up (ZIP)"
            AppLanguage.DE -> "Lokale Sicherung (ZIP)"
            AppLanguage.PL -> "Kopia lokalna (ZIP)"
            AppLanguage.PT -> "Cópia local (ZIP)"
        }
        val laterBtn = when (language) {
            AppLanguage.ES -> "Más tarde"
            AppLanguage.EN -> "Later"
            AppLanguage.FR -> "Plus tard"
            AppLanguage.IT -> "Più tardi"
            AppLanguage.ZH -> "稍后"
            AppLanguage.NL -> "Later"
            AppLanguage.DE -> "Später"
            AppLanguage.PL -> "Później"
            AppLanguage.PT -> "Mais tarde"
        }
        AlertDialog(
            onDismissRequest = { viewModel.dismissBackupOverdueReminder() },
            title = {
                Text(text = overdueTitle, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(text = overdueMsg)
                    Button(
                        onClick = {
                            viewModel.dismissBackupOverdueReminder()
                            startCloudBackupFlow(CloudBackupAction.EXPORT)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = TravelBlue),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(cloudBackupBtn, fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.dismissBackupOverdueReminder()
                            if (uiState.trips.isEmpty()) {
                                viewModel.showToast(texts.toastNoTripsToExport, isError = true)
                            } else {
                                exportAndShareZip(null)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(localBackupBtn, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { viewModel.dismissBackupOverdueReminder() }) {
                    Text(laterBtn)
                }
            }
        )
    }

    if (showSuggestionsModal) {
        SuggestionsModal(
            onDismiss = { showSuggestionsModal = false },
            onOpenHelpFaq = {
                showSuggestionsModal = false
                showHelpFaqModal = true
            }
        )
    }

    if (showHelpFaqModal) {
        HelpFaqModal(
            onDismiss = {
                showHelpFaqModal = false
                showSuggestionsModal = true
            }
        )
    }
}
