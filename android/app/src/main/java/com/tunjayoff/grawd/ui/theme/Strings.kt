package com.tunjayoff.grawd.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import com.tunjayoff.grawd.data.ApiException
import com.tunjayoff.grawd.data.AppLanguage
import com.tunjayoff.grawd.data.DisconnectCause
import com.tunjayoff.grawd.data.SlashCommandInfo
import com.tunjayoff.grawd.data.ThemeMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.util.Locale

private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404

@Immutable
data class AppStrings(
    val isTurkish: Boolean,
    // Common
    val back: String,
    val close: String,
    val cancel: String,
    val refresh: String,
    val edit: String,
    val delete: String,
    val copy: String,
    val copied: String,
    val done: String,
    val active: String,
    val running: String,
    val stopped: String,
    val on: String,
    val off: String,
    val workstation: String,
    val session: String,
    val untitledSession: String,
    val loading: String,
    val errorLabel: String,
    // Connection
    val connected: String,
    val connecting: String,
    val connectingToWorkstation: String,
    val offline: String,
    val notPaired: String,
    val pairYourPc: String,
    val addDevice: String,
    val tapToRetry: String,
    val reconnect: String,
    val reconnectNow: String,
    val reconnecting: String,
    // Home / SessionsScreen
    val codeTitle: String,
    val settings: String,
    val searchSessions: String,
    val viewOptions: String,
    val usageAndLimits: String,
    val activeFilter: String,
    val archivedFilter: String,
    val allSessionsFilter: String,
    val allShort: String,
    val groupBy: String,
    val groupDate: String,
    val groupStatus: String,
    val groupFolder: String,
    val groupNone: String,
    val searchPlaceholder: String,
    val clear: String,
    val devices: String,
    val activeSessions: String,
    val archive: String,
    val collapseArchive: String,
    val expandArchive: String,
    val noMatchingConversations: String,
    val noArchivedSessions: String,
    val noActiveSessions: String,
    val startCodingSession: String,
    val voiceInput: String,
    val newSession: String,
    val startSession: String,
    val moreOptions: String,
    val workspaceAndOptions: String,
    val noFolder: String,
    val defaultModel: String,
    val executionMode: String,
    val deleteSessionTitle: String,
    val approvalRequired: String,
    val review: String,
    val needsApproval: String,
    val terminalLive: String,
    val reopenTab: String,
    val idle: String,
    val today: String,
    val yesterday: String,
    val thisWeek: String,
    val older: String,
    // Folder browser / Session setup
    val chooseFolder: String,
    val newFolder: String,
    val filterFolders: String,
    val folderNamePlaceholder: String,
    val create: String,
    val createAndUse: String,
    val filterSubfoldersPlaceholder: String,
    val noMatchingFolders: String,
    val noSubfoldersHint: String,
    val browsePc: String,
    val workspace: String,
    val model: String,
    val mode: String,
    val homeFolder: String,
    val modelAndMode: String,
    val openSession: String,
    // ChatScreen
    val plan: String,
    val tasks: String,
    val agents: String,
    val files: String,
    val gitDiff: String,
    val refreshTranscript: String,
    val closeTabAndArchive: String,
    val archiveSession: String,
    val closeTabTitle: String,
    val closeAndArchiveBtn: String,
    val sessionArchivedBanner: String,
    val unarchive: String,
    val scrollToBottom: String,
    val composerHint: String,
    val noFilesFound: String,
    val folder: String,
    val messageActions: String,
    val reuseMessage: String,
    val reuseTextOnly: String,
    val attachImage: String,
    val removeImage: String,
    val stop: String,
    val queueMessage: String,
    val send: String,
    val imageAttachment: String,
    val queued: String,
    val sendNow: String,
    val skipped: String,
    val copyMessage: String,
    val dismiss: String,
    val inspectActivity: String,
    val sessionOverview: String,
    val repository: String,
    val allFiles: String,
    val untrackedOrBinaryOnly: String,
    val workingTreeClean: String,
    val thinking: String,
    val working: String,
    val waitingForAnswer: String,
    val updatingPlan: String,
    val searchingWeb: String,
    val conversationCompacted: String,
    // QuestionCard
    val question: String,
    val waitingForYourAnswer: String,
    val answerBtn: String,
    val selectAllThatApply: String,
    val recommended: String,
    val otherOption: String,
    val typeYourAnswer: String,
    val skip: String,
    val next: String,
    val submit: String,
    val collapseQuestionPanel: String,
    val selected: String,
    // PermissionCard
    val allow: String,
    val deny: String,
    val allowOnPcOnly: String,
    val collapseApproval: String,
    val rememberAnswer: String,
    // ActivitySheet
    val thoughtProcess: String,
    val openFile: String,
    // SessionOverviewSheet
    val noBackgroundTasks: String,
    val noArtifacts: String,
    val command: String,
    val output: String,
    val refreshLog: String,
    val noStdoutWhileRunning: String,
    val noCapturedOutput: String,
    val noActiveSubagents: String,
    // FilePreviewSheet
    val bufferingAudio: String,
    val couldNotStartAudio: String,
    val couldNotDecodeImage: String,
    val previewImage: String,
    val back10s: String,
    val forward10s: String,
    val pause: String,
    val play: String,
    // UsageBottomSheet
    val usageTitle: String,
    val contextLabel: String,
    val contextWindow: String,
    val planLimits: String,
    val noQuotaLoaded: String,
    // SettingsScreen
    val usage: String,
    val capabilities: String,
    val appearance: String,
    val language: String,
    val grawdMascot: String,
    val notifications: String,
    val unpairWorkstation: String,
    val unpairDialogTitle: String,
    val unpairDialogBody: String,
    val unpairBtn: String,
    val keepLinkAliveTitle: String,
    val keepLinkAliveSub: String,
    val backgroundLinkTitle: String,
    val backgroundLinkSub: String,
    val sleepHint: String,
    val autostartHint: String,
    val noMcpConfigured: String,
    val disabled: String,
    val skills: String,
    val mcpServers: String,
    val pastePairLinkLabel: String,
    val applyPairLink: String,
    val machineNameLabel: String,
    val endpointsLabel: String,
    val bearerTokenLabel: String,
    val saveAndReconnect: String,
    // PairingScreen
    val connectToGrawd: String,
    val pairingInstructions: String,
    val pairingLink: String,
    val invalidPairingUri: String,
    val connectWithLink: String,
    val manualConnection: String,
    val endpointsCommaSeparated: String,
    val enterEndpointAndToken: String,
    val saveAndConnect: String,
    // Notifications
    val approvalNeededNotif: String,
    val openToReview: String,
    val sendingNotif: String,
    val notSentNotif: String,
    val replyAction: String,
    val taskCompletedNotif: String,
    val turnFailedNotif: String,
    val earlierMessagesOnPc: String,
    val earlierMessagesFailed: String,
    val connectionLostNotif: String,
    val alertsChannelName: String,
    val alertsChannelDescription: String,
    val linkChannelName: String,
    val linkChannelDescription: String,
    val linkNotifTitle: String,
    val linkNotifBody: String,
    // Connection and credentials
    val unreachableReason: String,
    val signedOutReason: String,
    val untrustedReason: String,
    val fingerprintLabel: String,
    val confirmPairingBody: String,
    val pairBtn: String,
    val keepTokenHint: String,
    val renewToken: String,
    val renewTokenHint: String,
    val tokenRenewed: String,
    val chooseFolderFirst: String,
    val couldNotPlayVideo: String,
    val noSpeechApp: String,
) {
    /** Failures of the connection are explained here; what the workstation refused, it explains itself, in English. */
    fun errorText(e: Throwable): String = when {
        e is ApiException -> errorText(e.code, e.message.orEmpty(), e.statusCode, e.details)
        e is IOException -> if (isTurkish) "Bilgisayara ulaşılamadı. Bağlantıyı kontrol et." else "Could not reach the PC. Check the connection."
        else -> e.message ?: e.toString()
    }

    fun errorText(code: String?, message: String, statusCode: Int = 0, details: JsonObject? = null): String {
        if (!isTurkish) return message
        fun detail(name: String) = when (val value = details?.get(name)) {
            is JsonPrimitive -> value.content
            is JsonArray -> value.joinToString(" | ") { (it as? JsonPrimitive)?.content.orEmpty() }
            else -> ""
        }
        return when (code) {
            "terminal_question_open" -> "Terminal bir soruya yanıt bekliyor. Önce soruyu yanıtla veya geç."
            "terminal_approval_open" -> "Terminalde bir onay penceresi açık; şimdi yazmak onu yanıtlardı. Önce PC'de yanıtla."
            "terminal_panel_open" -> "Terminalde bir panel veya başka bir program açık; yazılanlar ona giderdi. Önce PC'de kapat."
            "terminal_only_command" -> "/${detail("command")} yalnızca PC'deki terminalde çalışır. Hiçbir şey gönderilmedi."
            "terminal_state_unknown" -> "Bu oturumun bir terminalde açık olup olmadığı doğrulanamadı. Birazdan tekrar dene."
            "terminal_not_bridged" -> "Bu oturum canlı senkronu olmayan bir terminalde açık. O sekmeyi kapatıp agy -c ile yeniden aç."
            "terminal_not_synced" -> "Bu oturumun canlı terminali bulunamadı."
            "terminal_bridge_outdated" -> "Bu terminal sekmesi eski köprü sürümünü kullanıyor ve uzun mesajları kesiyor. Sekmeyi kapatıp yeniden aç."
            "terminal_no_response" -> "Terminal yanıt vermedi; PC'den kontrol et."
            "config_in_terminal" -> "Bu oturum PC terminalinde açık; mod ve modeli oradan değiştir."
            "terminal_tab_outdated" -> "Bu terminal sekmesi Grawd'ın eski sürümüyle açılmış. Sekmeyi kapatıp oturumu agy -c ile yeniden aç."
            "terminal_attachments" -> "Terminalin yazı kutusunda ekli bir dosya var; geri sarmak onu silerdi. Önce PC'de gönder veya kaldır."
            "stage_unconfirmed" -> "Terminal görsellerin eklendiğini doğrulamadı. Yeniden eklemeden önce PC'den kontrol et."
            "stage_not_supported" -> "Bir alt ajana görsel eklenemez."
            "bypass_in_terminal" -> "İzinleri atlama, agy açılırken belirlenir. Oturumu PC'de --dangerously-skip-permissions ile (veya onsuz) yeniden aç."
            "terminal_draft" -> "Terminalin yazı kutusunda gönderilmemiş bir metin var. Önce onu gönder veya sil."
            "mode_not_offered" -> "Bu oturumda bu mod yok."
            "terminal_busy" -> "Terminal şu anda kullanılıyor. Birazdan tekrar dene."
            "config_unconfirmed" -> "Terminal değişikliği onaylamadı; PC'den kontrol et."
            "delete_in_terminal" -> "Bu oturum PC terminalinde açık. Önce sekmeyi kapat, sonra sil."
            "request_too_large" -> "Bir seferde göndermek için çok büyük (en fazla 16 MB). Daha az veya daha küçük görsel ekle."
            "prompt_too_long" -> "Mesaj terminale gönderilemeyecek kadar uzun (en fazla 8 MB)."
            "prompt_delivery_unconfirmed" -> "Mesajın terminale ulaştığı doğrulanamadı. Tekrar göndermeden önce terminali kontrol et."
            "queued_message_gone" -> "Bu mesaj artık kuyrukta değil; terminale dokunulmadı."
            "queue_not_restorable" -> "Kuyruktaki diğer mesajlar eksiksiz geri yazılamazdı. Bu mesajı terminalden sil."
            "queue_remove_unconfirmed" -> "Mesajın kuyruktan silindiği doğrulanamadı. Terminali kontrol et."
            "queue_restore_incomplete" -> "Kuyruk eksiksiz geri yazılamadı, terminali kontrol et. Kuyruktan çıkan mesajlar: ${detail("texts")}"
            "queue_empty" -> "Kuyrukta gönderilebilecek mesaj yok."
            "answer_in_progress" -> "Önceki yanıt hâlâ gönderiliyor."
            "question_not_pending" -> "Bu soru artık beklemiyor; terminale hiçbir şey yazılmadı."
            "question_unanswered" -> "Önce tüm soruları yanıtla."
            "answer_unconfirmed" -> "Yanıt terminalde henüz onaylanmadı; oradan kontrol et veya tekrar dene."
            "permission_not_pending" -> "Bu izin isteği artık beklemiyor."
            "bypass_change_while_running" -> "İzin atlama yalnızca turlar arasında değiştirilebilir. Önce bu turu durdur."
            "folder_not_selected" -> "Çalışma klasörü seçilmedi."
            "session_folder_missing" -> "Bu oturumun çalışma klasörü yok."
            "folder_not_found" -> "Klasör bulunamadı: ${detail("path")}"
            "agent_exited" -> "agy beklenmedik şekilde kapandı. Mesajı tekrar göndermeyi dene."
            "agent_signed_out" -> "agy'de oturum kapalı. Bilgisayarda agy'yi çalıştırıp giriş yap."
            "agent_not_started" -> "agy başlatılamadı. Bilgisayarda kurulu ve erişilebilir olduğunu kontrol et."
            "outside_accessible_folders" -> "Burası ev dizininin ve oturumlarının klasörlerinin dışında."
            "file_is_secret" -> "Bu dosyada giriş bilgileri var; önizlenemez."
            "database_busy" -> "Antigravity veritabanı şu an meşgul, tekrar dene."
            "title_empty" -> "Oturumun bir adı olmalı."
            "session_missing" -> "Bu oturum artık yok."
            "session_running" -> "Ajan bu oturumda hâlâ çalışıyor. İşi bitince tekrar dene."
            "terminal_screen_changed" -> "Terminalde artık başka bir şey görünüyor. Yeniden bak."
            "key_not_allowed" -> "Bu tuşa burada telefondan basılamaz."
            "task_not_running" -> "Bu zaten sona ermiş."
            "stop_not_supported" -> "Bu telefondan durdurulamıyor. PC'de durdur."
            "stop_ambiguous" -> "Terminalde bunun hangisi olduğu kesin değil. Hiçbir şey durdurulmadı; PC'de durdur."
            "stop_unconfirmed" -> "agy bunun durduğunu doğrulamadı. PC'den kontrol et."
            "fork_not_supported" -> "Kurulu agy bir mesajdan dal açamıyor. PC'de agy'yi güncelle."
            "fork_target_gone" -> "Bu mesaj artık oturumda yok."
            "fork_mismatch" -> "agy bu mesajdan dal açmadı. Oluşan yeni oturum silindi."
            "rewind_not_offered" -> "agy burada bu mesaja geri sarmayı sunmuyor. Hiçbir şey değişmedi."
            "rewind_target_gone" -> "Bu mesaj artık konuşmada yok."
            "rewind_unconfirmed" -> "agy geri sarmayı doğrulamadı. PC'deki terminalden kontrol et."
            "queued_message_not_sent" -> "Sıradaki mesaj gönderilemedi, kuyrukta tutuluyor."
            else -> when (statusCode) {
                HTTP_FORBIDDEN -> "Bu dosya veya klasöre erişime izin yok."
                HTTP_NOT_FOUND -> "Bulunamadı; taşınmış veya silinmiş olabilir."
                else -> message
            }
        }
    }

    fun disconnectReason(cause: DisconnectCause): String = when (cause) {
        DisconnectCause.UNREACHABLE -> unreachableReason
        DisconnectCause.SIGNED_OUT -> signedOutReason
        DisconnectCause.UNTRUSTED -> untrustedReason
    }

    fun forkedFrom(title: String): String = when {
        title.isBlank() -> if (isTurkish) "Başka bir oturumdan dallandı" else "Forked from another session"
        else -> if (isTurkish) "‘$title’ oturumundan dallandı" else "Forked from ‘$title’"
    }

    fun attachedImage(number: Int): String =
        if (isTurkish) "Eklenen görsel $number" else "Attached image $number"

    fun terminalPanelOpen(title: String): String = when {
        title.isBlank() -> if (isTurkish) "PC'de bir panel açık" else "A panel is open on PC"
        else -> if (isTurkish) "PC'de bir panel açık: $title" else "A panel is open on PC: $title"
    }

    fun attachedOnPc(count: Int): String = when {
        isTurkish -> "PC'de $count ek hazır"
        count == 1 -> "1 attachment ready on PC"
        else -> "$count attachments ready on PC"
    }

    /** Of a subagent that another one has started. */
    fun startedBy(parent: String): String = if (isTurkish) "Başlatan: $parent" else "Started by $parent"

    fun stopTitle(subject: String): String = if (isTurkish) "\"$subject\" durdurulsun mu?" else "Stop \"$subject\"?"

    fun stopSubject(subject: String): String = if (isTurkish) "Durdur: $subject" else "Stop $subject"

    fun rewindRemoves(count: Int): String = when {
        count <= 0 -> if (isTurkish) "Sonrasında kaldırılacak mesaj yok" else "No messages after this"
        isTurkish -> "Sonrasındaki $count mesaj kaldırılır"
        count == 1 -> "Removes 1 message after this"
        else -> "Removes $count messages after this"
    }

    fun moreFiles(count: Int): String = if (isTurkish) "ve $count dosya daha" else "and $count more"

    // Not parameters like the texts above: the JVM allows a constructor only 255, and there is little room left
    val sendToPc: String get() = if (isTurkish) "PC'ye ekle" else "Send to PC"
    val sendingToPc: String get() = if (isTurkish) "PC'ye ekleniyor..." else "Sending to PC..."
    val rename: String get() = if (isTurkish) "Yeniden adlandır" else "Rename"
    val renameSession: String get() = if (isTurkish) "Oturumu yeniden adlandır" else "Rename session"
    val sessionName: String get() = if (isTurkish) "Oturum adı" else "Session name"
    val renamedOnlyInGrawd: String get() = if (isTurkish) "Bu ad yalnızca Grawd’da görünür" else "Only visible in Grawd"
    val renameCommandHint: String get() = if (isTurkish) "Bu oturumu yeniden adlandır" else "Rename this session"
    val sessionActions: String get() = if (isTurkish) "Oturum eylemleri" else "Session actions"
    val forkFromHere: String get() = if (isTurkish) "Buradan yeni dal" else "Fork from here"
    val forking: String get() = if (isTurkish) "Yeni dal açılıyor..." else "Forking..."
    val forkSharesFolder: String get() = if (isTurkish) "Her iki oturum da aynı klasörde çalışır" else "Both sessions share the same folder"
    val rewindHere: String get() = if (isTurkish) "Buraya geri sar" else "Rewind here"
    val rewindTitle: String get() = if (isTurkish) "Sohbeti geri sar" else "Rewind conversation"
    val rewindConfirm: String get() = if (isTurkish) "Geri sar" else "Rewind"
    val rewindStartsNewSession: String
        get() = if (isTurkish) {
            "Bu ilk mesaj: sonraki mesajın yeni bir oturum başlatır. Bu sohbet tüm mesajlarıyla listende kalır."
        } else {
            "This is the first message, so your next one starts a fresh session. This chat stays in your list with all its messages."
        }
    val rewoundToStart: String
        get() = if (isTurkish) {
            "Sonraki mesajın yeni bir oturum başlatır. Bu sohbet olduğu gibi kalır."
        } else {
            "Your next message starts a fresh session. This chat stays as it is."
        }
    val rewoundToStartBoxNotClear: String
        get() = if (isTurkish) {
            "Sonraki mesajın yeni bir oturum başlatır. Göndermeden önce PC'deki yazı kutusunu temizle."
        } else {
            "Your next message starts a fresh session. Clear the input box on the PC before you send."
        }
    val rewindChatOnly: String get() = if (isTurkish) "Yalnız sohbet" else "Chat only"
    val rewindChatOnlyHint: String get() = if (isTurkish) "Dosyaların olduğu gibi kalır" else "Your files stay as they are"
    val rewindChatAndFiles: String get() = if (isTurkish) "Sohbet ve dosyalar" else "Chat and files"
    val rewindFilesCaveat: String
        get() = if (isTurkish) {
            "Ajanın bu mesajdan sonra düzenlediği dosyalar. Komutların yaptığı değişiklikler listede olmayabilir."
        } else {
            "Files edited by the agent after this message. Changes made by commands may not be listed."
        }
    val rewindLosesOwnEdits: String
        get() = if (isTurkish) {
            "Bu dosyalarda sonradan kendi yaptığın değişiklikler de kaybolur. Geri alınamaz."
        } else {
            "Your own later edits to these files are lost as well. This cannot be undone."
        }
    val rewindNoFiles: String
        get() = if (isTurkish) {
            "Ajan bu mesajdan sonra dosya düzenlemedi. Komutların yaptığı değişiklikler geri alınmaz."
        } else {
            "The agent has edited no files after this message. Changes made by commands are not undone."
        }
    val rewindFilesInherited: String
        get() = if (isTurkish) "agy, daldan önceki dosyaları geri getiremiyor" else "agy cannot restore files from before the fork"
    val rewinding: String get() = if (isTurkish) "Geri sarılıyor..." else "Rewinding..."
    val rewindBoxNotClear: String
        get() = if (isTurkish) {
            "Mesaj, terminalin yazı kutusunda da duruyor. Göndermeden önce onu PC'de sil."
        } else {
            "The message is still in the terminal's input box as well. Clear it on the PC before you send."
        }
    val terminalMoved: String get() = if (isTurkish) "Terminal başka bir oturuma geçti" else "Terminal switched to another session"
    val openMoved: String get() = if (isTurkish) "Aç" else "Open"
    val searchInChat: String get() = if (isTurkish) "Sohbette ara" else "Search in chat"
    val olderMatch: String get() = if (isTurkish) "Önceki eşleşme" else "Older match"
    val newerMatch: String get() = if (isTurkish) "Sonraki eşleşme" else "Newer match"
    val closeSearch: String get() = if (isTurkish) "Aramayı kapat" else "Close search"
    val noMatches: String get() = if (isTurkish) "Eşleşme yok" else "No matches"
    val terminalScreen: String get() = "Terminal"
    val terminalProgramOpen: String
        get() = if (isTurkish) "Terminalde başka bir program açık. PC'de kapat." else "Another program is open in the terminal. Close it on the PC."
    val showTerminal: String get() = if (isTurkish) "Göster" else "Show"
    val closePanel: String get() = if (isTurkish) "Paneli kapat (Esc)" else "Close panel (Esc)"
    val emptyFolder: String get() = if (isTurkish) "Boş klasör" else "Empty folder"
    val terminalIsEmpty: String get() = if (isTurkish) "Terminal şu anda boş." else "The terminal is empty right now."
    val stopAll: String get() = if (isTurkish) "Tümünü durdur" else "Stop all"
    val stopAllTitle: String get() = if (isTurkish) "Tümü durdurulsun mu?" else "Stop everything?"
    val stopAllBody: String
        get() = if (isTurkish) {
            "Bu oturumun çalışan turu, arka plan görevleri ve alt ajanları durur."
        } else {
            "Stops the current turn, background tasks, and subagents of this session."
        }
    val olderSessionsNotListed: String
        get() = if (isTurkish) "Daha eski oturumlar burada listelenmiyor. Arayarak bulabilirsin." else "Older sessions are not listed here. Search to find them."

    /** For agy's setting `toolPermission: always-proceed`. */
    val alwaysProceedNotice: String
        get() = if (isTurkish) {
            "PC'deki agy ayarın \"always-proceed\": hangi modu seçersen seç, komutlar ve dosya değişiklikleri sana sorulmadan yapılır."
        } else {
            "agy on your PC is set to \"always-proceed\": whichever mode you choose, commands and file edits run without asking you."
        }
    val searchUnsupported: String get() = if (isTurkish) "Sohbetlerde aramak için PC'deki Grawd'ı güncelle." else "Update Grawd on the PC to search in chats."

    /** For dates and names of days. */
    val locale: Locale get() = if (isTurkish) Locale.forLanguageTag("tr-TR") else Locale.ENGLISH

    val updateAvailable: String get() = if (isTurkish) "Güncelleme var" else "Update available"
    val update: String get() = if (isTurkish) "Güncelleme" else "Update"
    val settingsWithUpdate: String get() = if (isTurkish) "Ayarlar, güncelleme var" else "Settings, update available"
    val appVersion: String get() = if (isTurkish) "Uygulama sürümü" else "App version"
    val upToDate: String get() = if (isTurkish) "Güncel" else "Up to date"
    val checkingForUpdates: String get() = if (isTurkish) "Güncellemeler kontrol ediliyor" else "Checking for updates"
    val updateCheckFailed: String get() = if (isTurkish) "Kontrol edilemedi" else "Couldn't check"
    val openOnGitHub: String get() = if (isTurkish) "GitHub'da aç" else "Open on GitHub"
    val skipThisVersion: String get() = if (isTurkish) "Bu sürümü pas geç" else "Skip this version"
    val versionIsSkipped: String get() = if (isTurkish) "Bu sürümü pas geçtin" else "You skipped this version"
    val noReleaseNotes: String get() = if (isTurkish) "Bu sürüm için not yazılmamış." else "This release has no notes."
    val noBrowserApp: String get() = if (isTurkish) "Bağlantıyı açacak bir tarayıcı yok." else "There is no browser to open the link."
    val updatesChannelName: String get() = if (isTurkish) "Uygulama güncellemeleri" else "App updates"
    val updatesChannelDescription: String
        get() = if (isTurkish) "Grawd'ın yeni bir sürümü çıktığında bir kez bildirir" else "Notifies once when a new version of Grawd is out"
    val updateNotifBody: String get() = if (isTurkish) "Sürüm notlarını görmek için dokun" else "Tap to view release notes"

    fun updateNotifTitle(tag: String): String = if (isTurkish) "Grawd $tag çıktı" else "Grawd $tag is available"

    fun skippedRelease(tag: String): String = if (isTurkish) "$tag · Pas geçildi" else "$tag · Skipped"

    /** Suggested until the workstation has sent its own list. */
    val fallbackCommands: List<SlashCommandInfo>
        get() = if (isTurkish) {
            listOf(
                SlashCommandInfo("compact", "Bağlamda yer açmak için sohbet geçmişini sıkıştır"),
                SlashCommandInfo("plan", "Düzenlemeye başlamadan önce adım adım plan yap"),
                SlashCommandInfo("goal", "Hedefe ulaşana kadar titizlikle çalış"),
                SlashCommandInfo("grill-me", "Tasarım kararlarını sorularla netleştir"),
                SlashCommandInfo("boost", "Derinlemesine düşün ve titizlikle doğrula"),
            )
        } else {
            listOf(
                SlashCommandInfo("compact", "Compact conversation history to free context"),
                SlashCommandInfo("plan", "Create a step-by-step plan before editing"),
                SlashCommandInfo("goal", "Work thoroughly until the goal is achieved"),
                SlashCommandInfo("grill-me", "Clarify design decisions through questions"),
                SlashCommandInfo("boost", "Deep reasoning and rigorous verification"),
            )
        }

    fun confirmPairingTitle(machine: String): String =
        if (isTurkish) "$machine ile eşleştirilsin mi?" else "Pair with $machine?"

    fun replacesPairing(machine: String): String =
        if (isTurkish) "$machine ile olan mevcut eşleşmenin yerini alacak." else "This replaces the current pairing with $machine."

    fun themeModeLabel(mode: ThemeMode): String = when (mode) {
        ThemeMode.SYSTEM -> if (isTurkish) "Sistem" else "System"
        ThemeMode.DARK -> if (isTurkish) "Koyu" else "Dark"
        ThemeMode.LIGHT -> if (isTurkish) "Açık" else "Light"
    }

    fun languageLabel(lang: AppLanguage): String = when (lang) {
        AppLanguage.SYSTEM -> if (isTurkish) "Sistem" else "System"
        AppLanguage.TURKISH -> "Türkçe"
        AppLanguage.ENGLISH -> "English"
    }

    fun modeName(id: String, fallback: String): String = when (id) {
        "default" -> if (isTurkish) "Varsayılan" else "Default"
        "accept-edits" -> if (isTurkish) "Düzenlemeleri onayla" else "Accept edits"
        "auto" -> if (isTurkish) "Otomatik" else "Auto"
        "bypass" -> if (isTurkish) "İzinleri atla" else "Bypass permissions"
        "plan" -> "Plan"
        else -> fallback
    }

    fun modeDescription(id: String, fallback: String): String = when (id) {
        "default" -> if (isTurkish) "Dosya düzenleme ve komutlardan önce sorar" else "Ask before edits and shell commands"
        "accept-edits" -> if (isTurkish) "Dosya düzenlemelerini otomatik onaylar, komutlarda sorar" else "Auto-approve file edits, ask for shell commands"
        "auto" -> if (isTurkish) "Çalışma alanında araçları otomatik onaylar" else "Auto-approve workspace tools"
        "bypass" -> if (isTurkish) "Araç ve komutları onay sormadan çalıştırır" else "Run tools and commands without asking"
        "plan" -> if (isTurkish) "Salt okunur planlama, değişiklik yapmadan" else "Read-only planning without making changes"
        else -> fallback
    }

    fun effortLabel(effort: String): String = when (effort.lowercase()) {
        "low" -> if (isTurkish) "Düşük" else "Low"
        "medium" -> if (isTurkish) "Orta" else "Medium"
        "high" -> if (isTurkish) "Yüksek" else "High"
        "xhigh" -> if (isTurkish) "Çok Yüksek" else "XHigh"
        else -> effort
    }

    fun connectedVia(transport: String): String =
        if (isTurkish) "Bağlı · $transport" else "Connected · $transport"

    fun connectedToMachine(machine: String, transport: String): String =
        if (isTurkish) "$machine bağlantısı aktif ($transport)" else "Connected to $machine ($transport)"

    /** The questions of agy's approvals, in the language of the app. */
    fun approvalTitle(title: String): String = if (!isTurkish) title else when (title) {
        "Run this command?" -> "Bu komut çalıştırılsın mı?"
        "Accept this file edit?" -> "Bu dosya değişikliği kabul edilsin mi?"
        "Allow creation of this file?" -> "Bu dosya oluşturulsun mu?"
        "Allow access to this file?" -> "Bu dosyaya erişilsin mi?"
        "Allow access to this URL?" -> "Bu adrese erişilsin mi?"
        "Allow calling this tool?" -> "Bu araç çağrılsın mı?"
        else -> title
    }

    /** What a lasting answer covers. agy says it in long sentences with the subject in quotes; others stay as they are. */
    fun lastingAnswer(name: String): String {
        val subject = QUOTED.find(name)?.groupValues?.get(1)?.replace(WHITE_SPACE, " ") ?: return name
        val short = if (subject.length > MAX_SUBJECT_CHARS) subject.take(MAX_SUBJECT_CHARS).trimEnd() + "…" else subject
        val isDenial = name.startsWith("No")
        return when {
            "in this conversation" in name && isDenial -> if (isTurkish) "Bu oturumda hep reddet: $short" else "Always deny in this session: $short"
            "in this conversation" in name -> if (isTurkish) "Bu oturumda hep izin ver: $short" else "Always allow in this session: $short"
            "settings.json" in name && isDenial -> if (isTurkish) "Her zaman reddet: $short" else "Always deny: $short"
            "settings.json" in name -> if (isTurkish) "Her zaman izin ver: $short" else "Always allow: $short"
            else -> name
        }
    }

    fun approvalsWaiting(count: Int): String =
        if (isTurkish) "$count onay bekliyor" else if (count == 1) "1 approval waiting" else "$count approvals waiting"

    fun showAllRows(count: Int): String =
        if (isTurkish) "Tümünü göster ($count satır)" else "Show all ($count rows)"

    fun resultsCount(count: String): String =
        if (isTurkish) "Sonuçlar ($count)" else "Results ($count)"

    fun archivedCount(count: String): String =
        if (isTurkish) "Arşivlenenler ($count)" else "Archived sessions ($count)"

    fun allSessionsCount(count: String): String =
        if (isTurkish) "Tüm oturumlar ($count)" else "All sessions ($count)"

    fun groupedByBadge(label: String): String = when {
        !isTurkish -> "By ${label.lowercase()}"
        label == groupDate -> "Tarihe göre"
        label == groupStatus -> "Duruma göre"
        else -> "Klasöre göre"
    }

    fun deleteSessionBody(title: String): String =
        if (isTurkish) "\"$title\" oturumu bilgisayarından kalıcı olarak silinsin mi?"
        else "Remove \"$title\" permanently from your workstation?"

    fun closeTabBody(title: String): String =
        if (isTurkish) "PC’deki açık Antigravity terminal oturumu kapatılacak ve \"$title\" Arşiv’e taşınacak."
        else "This will close the open Antigravity terminal session on your PC and move \"$title\" to Archive."

    fun newFolderIn(parent: String): String =
        if (isTurkish) "$parent içinde yeni klasör" else "New folder in $parent"

    fun useFolder(name: String): String =
        if (isTurkish) "\"$name\" klasörünü kullan" else "Use \"$name\""

    fun tasksCount(runningCount: Int, totalCount: Int): String = when {
        runningCount > 0 -> if (isTurkish) "Görevler ($runningCount çalışıyor)" else "Tasks ($runningCount running)"
        else -> if (isTurkish) "Görevler ($totalCount)" else "Tasks ($totalCount)"
    }

    fun agentsCount(runningCount: Int, totalCount: Int): String = when {
        runningCount > 0 -> if (isTurkish) "Ajanlar ($runningCount çalışıyor)" else "Agents ($runningCount running)"
        else -> if (isTurkish) "Ajanlar ($totalCount)" else "Agents ($totalCount)"
    }

    fun filesCount(count: Int): String =
        if (isTurkish) "Dosyalar ($count)" else "Files ($count)"

    fun statusPillTasks(count: Int): String =
        if (isTurkish) "$count görev" else if (count == 1) "1 task" else "$count tasks"

    fun statusPillAgents(count: Int): String =
        if (isTurkish) "$count ajan" else if (count == 1) "1 agent" else "$count agents"

    fun statusPillFiles(count: Int): String =
        if (isTurkish) "$count dosya" else if (count == 1) "1 file" else "$count files"

    /** With [isCut], there is more than [count]. */
    fun itemCount(count: Int, isCut: Boolean): String {
        val shown = if (isCut) "$count+" else "$count"
        return if (isTurkish) "$shown öğe" else if (count == 1 && !isCut) "1 item" else "$shown items"
    }

    fun folderIsCut(count: Int): String =
        if (isTurkish) "Yalnızca ilk $count öğe gösteriliyor" else "Only the first $count items are shown"

    fun imagesAttachedCount(count: Int): String =
        if (isTurkish) "$count görsel eklendi" else if (count == 1) "1 image attached" else "$count images attached"

    fun imagesShortCount(count: Int): String =
        if (isTurkish) "$count görsel" else if (count == 1) "1 image" else "$count images"

    fun questionOf(index: Int, total: Int): String =
        if (isTurkish) "Soru $index / $total" else "Question $index of $total"

    fun questionsWaiting(count: Int): String =
        if (isTurkish) "$count soru yanıt bekliyor" else "$count questions waiting"

    fun questionsNotifBody(count: Int, firstQuestion: String): String = when {
        count > 1 -> if (isTurkish) "$count soru · $firstQuestion" else "$count questions · $firstQuestion"
        firstQuestion.isNotBlank() -> firstQuestion
        else -> waitingForYourAnswer
    }

    fun percentUsed(pct: Int): String =
        if (isTurkish) "%$pct kullanıldı" else "$pct% used"

    fun tokensOf(used: String, total: String): String =
        if (isTurkish) "$used / $total token" else "$used of $total tokens"

    fun resetsAt(formatted: String): String =
        if (isTurkish) "Sıfırlanma: $formatted" else "Resets $formatted"

    fun changedCount(count: Int): String =
        if (isTurkish) "$count değişiklik" else "$count changed"

    fun completedCount(count: Int): String =
        if (isTurkish) "Tamamlananlar ($count)" else "Completed ($count)"

    fun pastSubagentsCount(count: Int): String =
        if (isTurkish) "Geçmiş alt ajanlar ($count)" else "Past subagents ($count)"

    fun exitCodeLabel(code: Int): String =
        if (isTurkish) "Çıkış $code" else "Exit $code"

    fun stepsCount(count: Int): String =
        if (isTurkish) "$count adım" else if (count == 1) "1 step" else "$count steps"

    fun thoughtSteps(count: Int): String =
        if (isTurkish) "Düşünme ($count adım)" else "Thought ($count steps)"

    fun thoughtProcessCount(count: Int): String =
        if (isTurkish) {
            if (count == 1) "Düşünme süreci" else "Düşünme süreci ($count)"
        } else {
            if (count == 1) "Thought process" else "Thought process ($count)"
        }

    fun previewUnsupported(ext: String, sizeLabel: String): String =
        if (isTurkish) "$ext dosya türü için önizleme desteklenmiyor ($sizeLabel)."
        else "Preview is not supported for $ext ($sizeLabel)."

    fun audioPlaybackError(what: Int, extra: Int): String =
        if (isTurkish) "Ses oynatma hatası ($what / $extra)" else "Audio playback error ($what / $extra)"

    fun relativeTime(mins: Long): String = if (isTurkish) {
        when {
            mins < 1 -> "şimdi"
            mins < 60 -> "${mins}dk"
            mins < 1440 -> "${mins / 60}sa"
            else -> "${mins / 1440}g"
        }
    } else {
        when {
            mins < 1 -> "now"
            mins < 60 -> "${mins}m"
            mins < 1440 -> "${mins / 60}h"
            else -> "${mins / 1440}d"
        }
    }

    fun summarizeActivity(runs: Int, reads: Int, edits: Int, other: Int, failed: Int = 0): String {
        val parts = if (isTurkish) {
            buildList {
                if (runs > 0) add("$runs komut çalıştırıldı")
                if (reads > 0) add("$reads dosya okundu")
                if (edits > 0) add("$edits dosya düzenlendi")
                if (other > 0) add("$other araç")
            }
        } else {
            buildList {
                if (runs > 0) add(if (runs == 1) "Ran 1 command" else "Ran $runs commands")
                if (reads > 0) add(if (reads == 1) "Read 1 file" else "Read $reads files")
                if (edits > 0) add(if (edits == 1) "Edited 1 file" else "Edited $edits files")
                if (other > 0) add(if (other == 1) "1 tool" else "$other tools")
            }
        }
        val base = parts.joinToString(" · ")
        return if (failed > 0) {
            if (isTurkish) "$base ($failed hatalı)" else "$base ($failed failed)"
        } else base
    }

    fun localizeLiveActivity(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return thinking
        if (!isTurkish) return clean
        return when {
            clean == "Thinking..." -> "Düşünüyor..."
            clean == "Working..." -> "Çalışıyor..."
            clean == "Waiting for your answer..." -> "Yanıtın bekleniyor..."
            clean == "Updating plan..." -> "Plan güncelleniyor..."
            clean == "Running command..." -> "Komut çalıştırılıyor..."
            clean.startsWith("Running command · ") -> "Komut çalıştırılıyor · ${clean.removePrefix("Running command · ")}"
            clean == "Reading file..." -> "Dosya okunuyor..."
            clean.startsWith("Reading ") -> "${clean.removePrefix("Reading ").removeSuffix("...")} okunuyor..."
            clean == "Editing file..." -> "Dosya düzenleniyor..."
            clean.startsWith("Editing ") -> "${clean.removePrefix("Editing ").removeSuffix("...")} düzenleniyor..."
            clean == "Searching web..." || clean == "Searching..." -> "Aranıyor..."
            clean.startsWith("Searching · ") -> "Aranıyor · ${clean.removePrefix("Searching · ")}"
            clean == "Running subagent..." -> "Alt ajan çalışıyor..."
            clean.startsWith("Running subagent · ") -> "Alt ajan çalışıyor · ${clean.removePrefix("Running subagent · ")}"
            else -> clean
        }
    }

    fun localizeSystemNote(raw: String): String =
        if (isTurkish && raw == "Conversation compacted") "Sohbet sıkıştırıldı" else raw

    fun localizeWindowName(raw: String): String {
        val stripped = raw.replace("Limit Remaining", "").trim()
        if (!isTurkish) return stripped.replace("Five Hour", "5-hour")
        return stripped
            .replace("Five Hour", "5 saatlik", ignoreCase = true)
            .replace("Weekly", "Haftalık", ignoreCase = true)
            .replace("Daily", "Günlük", ignoreCase = true)
    }

    companion object {
        fun resolve(language: AppLanguage): AppStrings = when (language) {
            AppLanguage.TURKISH -> TurkishStrings
            AppLanguage.ENGLISH -> EnglishStrings
            AppLanguage.SYSTEM -> if (Locale.getDefault().language.equals("tr", ignoreCase = true)) TurkishStrings else EnglishStrings
        }
    }
}

val EnglishStrings = AppStrings(
    isTurkish = false,
    back = "Back",
    close = "Close",
    cancel = "Cancel",
    refresh = "Refresh",
    edit = "Edit",
    delete = "Delete",
    copy = "Copy",
    copied = "Copied",
    done = "Done",
    active = "Active",
    running = "Running",
    stopped = "Stopped",
    on = "On",
    off = "Off",
    workstation = "Workstation",
    session = "Session",
    untitledSession = "Untitled session",
    loading = "Loading...",
    errorLabel = "Error",
    connected = "Connected",
    connecting = "Connecting",
    connectingToWorkstation = "Connecting to workstation...",
    offline = "Offline",
    notPaired = "Not paired",
    pairYourPc = "Pair your PC",
    addDevice = "Add device",
    tapToRetry = "Tap to retry",
    reconnect = "Reconnect",
    reconnectNow = "Reconnect now",
    reconnecting = "Reconnecting...",
    codeTitle = "Code",
    settings = "Settings",
    searchSessions = "Search sessions",
    viewOptions = "View options",
    usageAndLimits = "Usage & limits",
    activeFilter = "Active",
    archivedFilter = "Archived",
    allSessionsFilter = "All sessions",
    allShort = "All",
    groupBy = "Group by",
    groupDate = "Date",
    groupStatus = "Status",
    groupFolder = "Folder",
    groupNone = "None",
    searchPlaceholder = "Search conversations or workspaces...",
    clear = "Clear",
    devices = "Devices",
    activeSessions = "Active sessions",
    archive = "Archive",
    collapseArchive = "Collapse archive",
    expandArchive = "Expand archive",
    noMatchingConversations = "No matching conversations",
    noArchivedSessions = "No archived sessions",
    noActiveSessions = "No active sessions right now",
    startCodingSession = "Start a coding session",
    voiceInput = "Voice input",
    newSession = "New session",
    startSession = "Start session",
    moreOptions = "More options",
    workspaceAndOptions = "Workspace & options",
    noFolder = "No folder",
    defaultModel = "Default model",
    executionMode = "Execution mode",
    deleteSessionTitle = "Delete session?",
    approvalRequired = "Approval required",
    review = "Review",
    needsApproval = "Needs approval",
    terminalLive = "Terminal live",
    reopenTab = "Reopen tab",
    idle = "Idle",
    today = "Today",
    yesterday = "Yesterday",
    thisWeek = "This week",
    older = "Older",
    chooseFolder = "Choose folder",
    newFolder = "New folder",
    filterFolders = "Filter folders",
    folderNamePlaceholder = "Folder name (e.g. my-app)",
    create = "Create",
    createAndUse = "Create & use",
    filterSubfoldersPlaceholder = "Filter subfolders...",
    noMatchingFolders = "No matching folders",
    noSubfoldersHint = "No subfolders — ready to use or create one above",
    browsePc = "Browse PC",
    workspace = "Workspace",
    model = "Model",
    mode = "Mode",
    homeFolder = "Home folder",
    modelAndMode = "Model & mode",
    openSession = "Open session",
    plan = "Plan",
    tasks = "Tasks",
    agents = "Agents",
    files = "Files",
    gitDiff = "Git diff",
    refreshTranscript = "Refresh transcript",
    closeTabAndArchive = "Close tab & archive",
    archiveSession = "Archive session",
    closeTabTitle = "Close tab & archive?",
    closeAndArchiveBtn = "Close & archive",
    sessionArchivedBanner = "This session has been archived.",
    unarchive = "Unarchive",
    scrollToBottom = "Scroll to bottom",
    composerHint = "Type / for commands, @ for files",
    noFilesFound = "No files found",
    folder = "Folder",
    messageActions = "Message actions",
    reuseMessage = "Reuse",
    reuseTextOnly = "Text only, without attachments",
    attachImage = "Attach image",
    removeImage = "Remove image",
    stop = "Stop",
    queueMessage = "Queue message",
    send = "Send",
    imageAttachment = "Image attachment",
    queued = "Queued",
    sendNow = "Send now",
    skipped = "Skipped",
    copyMessage = "Copy message",
    dismiss = "Dismiss",
    inspectActivity = "Inspect activity",
    sessionOverview = "Session overview",
    repository = "Repository",
    allFiles = "All files",
    untrackedOrBinaryOnly = "Untracked or binary changes only.",
    workingTreeClean = "Working tree clean.",
    thinking = "Thinking...",
    working = "Working...",
    waitingForAnswer = "Waiting for your answer...",
    updatingPlan = "Updating plan...",
    searchingWeb = "Searching...",
    conversationCompacted = "Conversation compacted",
    question = "Question",
    waitingForYourAnswer = "Waiting for your answer",
    answerBtn = "Answer",
    selectAllThatApply = "Select all that apply",
    recommended = "Recommended",
    otherOption = "Other",
    typeYourAnswer = "Type your answer...",
    skip = "Skip",
    next = "Next",
    submit = "Submit",
    collapseQuestionPanel = "Collapse question panel",
    selected = "Selected",
    allow = "Allow",
    deny = "Deny",
    allowOnPcOnly = "Grawd could not verify this request. To allow it, answer on the PC.",
    collapseApproval = "Fold the approval away",
    rememberAnswer = "Always do this…",
    thoughtProcess = "Thought process",
    openFile = "Open file",
    noBackgroundTasks = "No background tasks running",
    noArtifacts = "No files yet",
    command = "Command",
    output = "Output",
    refreshLog = "Refresh log",
    noStdoutWhileRunning = "No stdout output yet — task is still running (output may be buffered or written to its own log).",
    noCapturedOutput = "No captured output.",
    noActiveSubagents = "No active subagents",
    bufferingAudio = "Buffering audio...",
    couldNotStartAudio = "Could not start audio playback",
    couldNotDecodeImage = "Could not decode image.",
    previewImage = "Preview image",
    back10s = "Back 10s",
    forward10s = "Forward 10s",
    pause = "Pause",
    play = "Play",
    usageTitle = "Usage",
    contextLabel = "Context",
    contextWindow = "Context window",
    planLimits = "Plan limits",
    noQuotaLoaded = "No quota data loaded yet. Tap refresh.",
    usage = "Usage",
    capabilities = "Capabilities",
    appearance = "Appearance",
    language = "Language",
    grawdMascot = "Grawd mascot",
    notifications = "Notifications",
    unpairWorkstation = "Unpair workstation",
    unpairDialogTitle = "Unpair workstation?",
    unpairDialogBody = "You will need to pair again via link or ADB to reconnect.",
    unpairBtn = "Unpair",
    keepLinkAliveTitle = "Agent notifications",
    keepLinkAliveSub = "Notify on finished turns, questions, approvals, or connection errors",
    backgroundLinkTitle = "Stay connected in the background",
    backgroundLinkSub = "Alerts keep arriving when Android would stop the app. Shows a permanent notification",
    sleepHint = "While the phone sleeps, Android holds these alerts back. Tap to allow Grawd to stay awake",
    autostartHint = "Xiaomi phones also need Autostart for Grawd, or alerts stop after a restart until you open the app. Tap to open that setting",
    noMcpConfigured = "No MCP servers configured",
    disabled = "Disabled",
    skills = "Skills",
    mcpServers = "MCP servers",
    pastePairLinkLabel = "Paste grawd://pair link",
    applyPairLink = "Apply pairing link",
    machineNameLabel = "Machine name",
    endpointsLabel = "Endpoints",
    bearerTokenLabel = "Bearer token",
    saveAndReconnect = "Save & reconnect",
    connectToGrawd = "Connect to Grawd",
    pairingInstructions = "Run `npm run pair` in the Grawd daemon directory on your PC and paste the pairing link below, or enter the endpoints, fingerprint and token shown there.",
    pairingLink = "Pairing link",
    invalidPairingUri = "Invalid or outdated pairing link. Create a new one with `npm run pair`.",
    connectWithLink = "Connect with link",
    manualConnection = "Manual connection",
    endpointsCommaSeparated = "Endpoints (comma-separated)",
    enterEndpointAndToken = "Enter at least one endpoint, the fingerprint and a token.",
    saveAndConnect = "Save & connect",
    approvalNeededNotif = "Approval needed",
    openToReview = "Open to see all of it",
    sendingNotif = "Sending…",
    notSentNotif = "Not sent",
    replyAction = "Reply",
    taskCompletedNotif = "Task completed",
    turnFailedNotif = "Turn failed",
    earlierMessagesOnPc = "Earlier messages are only shown on the PC",
    earlierMessagesFailed = "Couldn't load earlier messages",
    connectionLostNotif = "Connection lost",
    alertsChannelName = "Agent updates & approvals",
    alertsChannelDescription = "Notifies when an Antigravity agent finishes a turn or needs an approval or answer",
    linkChannelName = "Workstation link",
    linkChannelDescription = "Shown while the app stays connected in the background",
    linkNotifTitle = "Workstation link active",
    linkNotifBody = "Approvals and questions reach you in the background",
    unreachableReason = "Workstation unreachable",
    signedOutReason = "Signed out by the workstation. Pair again.",
    untrustedReason = "A different computer answers at this address",
    fingerprintLabel = "Fingerprint",
    confirmPairingBody = "Only continue if you requested this link yourself and the fingerprint matches the one shown by `npm run pair` on your PC.",
    pairBtn = "Pair",
    keepTokenHint = "Leave empty to keep the current one",
    renewToken = "Renew access token",
    renewTokenHint = "Signs out every other paired device.",
    tokenRenewed = "Access token renewed",
    chooseFolderFirst = "Choose a folder first.",
    couldNotPlayVideo = "Could not play this video",
    noSpeechApp = "No app for voice input is installed on this phone.",
)

val TurkishStrings = AppStrings(
    isTurkish = true,
    back = "Geri",
    close = "Kapat",
    cancel = "İptal",
    refresh = "Yenile",
    edit = "Düzenle",
    delete = "Sil",
    copy = "Kopyala",
    copied = "Kopyalandı",
    done = "Tamamlandı",
    active = "Aktif",
    running = "Çalışıyor",
    stopped = "Durduruldu",
    on = "Açık",
    off = "Kapalı",
    workstation = "Bilgisayar",
    session = "Oturum",
    untitledSession = "Adsız oturum",
    loading = "Yükleniyor...",
    errorLabel = "Hata",
    connected = "Bağlı",
    connecting = "Bağlanıyor",
    connectingToWorkstation = "Bilgisayara bağlanılıyor...",
    offline = "Çevrimdışı",
    notPaired = "Eşleşmedi",
    pairYourPc = "Bilgisayarını eşleştir",
    addDevice = "Cihaz ekle",
    tapToRetry = "Tekrar dene",
    reconnect = "Yeniden bağlan",
    reconnectNow = "Şimdi yeniden bağlan",
    reconnecting = "Yeniden bağlanılıyor...",
    codeTitle = "Kod",
    settings = "Ayarlar",
    searchSessions = "Oturumlarda ara",
    viewOptions = "Görünüm seçenekleri",
    usageAndLimits = "Kullanım ve limitler",
    activeFilter = "Aktif",
    archivedFilter = "Arşiv",
    allSessionsFilter = "Tüm oturumlar",
    allShort = "Tümü",
    groupBy = "Grupla",
    groupDate = "Tarih",
    groupStatus = "Durum",
    groupFolder = "Klasör",
    groupNone = "Yok",
    searchPlaceholder = "Sohbet veya çalışma alanı ara...",
    clear = "Temizle",
    devices = "Cihazlar",
    activeSessions = "Aktif oturumlar",
    archive = "Arşiv",
    collapseArchive = "Arşivi daralt",
    expandArchive = "Arşivi genişlet",
    noMatchingConversations = "Eşleşen sohbet bulunamadı",
    noArchivedSessions = "Arşivlenmiş oturum yok",
    noActiveSessions = "Şu an aktif oturum yok",
    startCodingSession = "Kodlama oturumu başlat",
    voiceInput = "Sesli giriş",
    newSession = "Yeni oturum",
    startSession = "Oturumu başlat",
    moreOptions = "Diğer seçenekler",
    workspaceAndOptions = "Klasör ve seçenekler",
    noFolder = "Klasör yok",
    defaultModel = "Varsayılan model",
    executionMode = "Çalışma modu",
    deleteSessionTitle = "Oturum silinsin mi?",
    approvalRequired = "Onay gerekiyor",
    review = "İncele",
    needsApproval = "Onay bekliyor",
    terminalLive = "Terminal canlı",
    reopenTab = "Sekmeyi yeniden aç",
    idle = "Boşta",
    today = "Bugün",
    yesterday = "Dün",
    thisWeek = "Bu hafta",
    older = "Daha eski",
    chooseFolder = "Klasör seç",
    newFolder = "Yeni klasör",
    filterFolders = "Klasörleri filtrele",
    folderNamePlaceholder = "Klasör adı (ör. benim-projem)",
    create = "Oluştur",
    createAndUse = "Oluştur ve kullan",
    filterSubfoldersPlaceholder = "Alt klasörlerde ara...",
    noMatchingFolders = "Eşleşen klasör yok",
    noSubfoldersHint = "Alt klasör yok — bu klasörü seçebilir veya yukarıdan yeni oluşturabilirsin",
    browsePc = "PC’ye göz at",
    workspace = "Çalışma alanı",
    model = "Model",
    mode = "Mod",
    homeFolder = "Ev klasörü",
    modelAndMode = "Model ve mod",
    openSession = "Oturumu aç",
    plan = "Plan",
    tasks = "Görevler",
    agents = "Ajanlar",
    files = "Dosyalar",
    gitDiff = "Git farkları",
    refreshTranscript = "Sohbeti yenile",
    closeTabAndArchive = "Sekmeyi kapat ve arşivle",
    archiveSession = "Oturumu arşivle",
    closeTabTitle = "Sekme kapatılıp arşivlensin mi?",
    closeAndArchiveBtn = "Kapat ve arşivle",
    sessionArchivedBanner = "Bu oturum arşivlendi.",
    unarchive = "Arşivden çıkar",
    scrollToBottom = "En alta kaydır",
    composerHint = "Komutlar için /, dosyalar için @",
    noFilesFound = "Dosya bulunamadı",
    folder = "Klasör",
    messageActions = "Mesaj eylemleri",
    reuseMessage = "Yeniden kullan",
    reuseTextOnly = "Yalnızca metin, ekler olmadan",
    attachImage = "Görsel ekle",
    removeImage = "Görseli kaldır",
    stop = "Durdur",
    queueMessage = "Kuyruğa ekle",
    send = "Gönder",
    imageAttachment = "Görsel eki",
    queued = "Sırada",
    sendNow = "Hemen gönder",
    skipped = "Atlandı",
    copyMessage = "Mesajı kopyala",
    dismiss = "Kapat",
    inspectActivity = "Etkinliği incele",
    sessionOverview = "Oturum özeti",
    repository = "Depo",
    allFiles = "Tüm dosyalar",
    untrackedOrBinaryOnly = "Yalnızca izlenmeyen veya ikili değişiklikler var.",
    workingTreeClean = "Çalışma ağacı temiz.",
    thinking = "Düşünüyor...",
    working = "Çalışıyor...",
    waitingForAnswer = "Yanıtın bekleniyor...",
    updatingPlan = "Plan güncelleniyor...",
    searchingWeb = "Aranıyor...",
    conversationCompacted = "Sohbet sıkıştırıldı",
    question = "Soru",
    waitingForYourAnswer = "Yanıtın bekleniyor",
    answerBtn = "Yanıtla",
    selectAllThatApply = "Uyanların hepsini seç",
    recommended = "Önerilen",
    otherOption = "Diğer",
    typeYourAnswer = "Yanıtını yaz...",
    skip = "Atla",
    next = "İleri",
    submit = "Gönder",
    collapseQuestionPanel = "Soru panelini daralt",
    selected = "Seçili",
    allow = "İzin ver",
    deny = "Reddet",
    allowOnPcOnly = "Grawd bu isteği doğrulayamadı. İzin vermek için PC'de yanıtla.",
    collapseApproval = "Onayı küçült",
    rememberAnswer = "Hep böyle yap…",
    thoughtProcess = "Düşünme süreci",
    openFile = "Dosyayı aç",
    noBackgroundTasks = "Çalışan arka plan görevi yok",
    noArtifacts = "Henüz dosya yok",
    command = "Komut",
    output = "Çıktı",
    refreshLog = "Günlüğü yenile",
    noStdoutWhileRunning = "Henüz çıktı yok — görev hâlâ çalışıyor (çıktı tamponlanıyor olabilir).",
    noCapturedOutput = "Yakalanan çıktı yok.",
    noActiveSubagents = "Aktif alt ajan yok",
    bufferingAudio = "Ses yükleniyor...",
    couldNotStartAudio = "Ses oynatma başlatılamadı",
    couldNotDecodeImage = "Görsel çözümlenemedi.",
    previewImage = "Görsel önizleme",
    back10s = "10 sn geri",
    forward10s = "10 sn ileri",
    pause = "Duraklat",
    play = "Oynat",
    usageTitle = "Kullanım",
    contextLabel = "Bağlam",
    contextWindow = "Bağlam penceresi",
    planLimits = "Plan limitleri",
    noQuotaLoaded = "Henüz kota verisi yüklenmedi. Yenile’ye dokun.",
    usage = "Kullanım",
    capabilities = "Yetenekler",
    appearance = "Görünüm",
    language = "Dil",
    grawdMascot = "Grawd maskotu",
    notifications = "Bildirimler",
    unpairWorkstation = "Bilgisayar eşleşmesini kaldır",
    unpairDialogTitle = "Eşleşme kaldırılsın mı?",
    unpairDialogBody = "Yeniden bağlanmak için bağlantı veya ADB ile tekrar eşleştirmen gerekecek.",
    unpairBtn = "Kaldır",
    keepLinkAliveTitle = "Ajan bildirimleri",
    keepLinkAliveSub = "Tur bittiğinde, soru/onay geldiğinde veya bağlantı sorunu olduğunda bildir",
    backgroundLinkTitle = "Arka planda bağlı kal",
    backgroundLinkSub = "Android uygulamayı durduracakken de bildirimler gelir. Kalıcı bir bildirim gösterir",
    sleepHint = "Telefon uykudayken Android bu bildirimleri bekletir. Grawd'a izin vermek için dokun",
    autostartHint = "Xiaomi telefonlarda Grawd için Otomatik başlatma da açık olmalı. Yoksa yeniden başlatmadan sonra uygulamayı açana kadar bildirim gelmez. Ayarı açmak için dokun",
    noMcpConfigured = "Yapılandırılmış MCP sunucusu yok",
    disabled = "Devre dışı",
    skills = "Yetenekler",
    mcpServers = "MCP sunucuları",
    pastePairLinkLabel = "grawd://pair bağlantısını yapıştır",
    applyPairLink = "Eşleştirme bağlantısını uygula",
    machineNameLabel = "Bilgisayar adı",
    endpointsLabel = "Uç noktalar",
    bearerTokenLabel = "Bearer anahtarı",
    saveAndReconnect = "Kaydet ve bağlan",
    connectToGrawd = "Grawd’a bağlan",
    pairingInstructions = "Bilgisayarında Grawd daemon klasöründe `npm run pair` çalıştırıp eşleştirme bağlantısını aşağıya yapıştır ya da orada görünen uç nokta, parmak izi ve anahtarı gir.",
    pairingLink = "Eşleştirme bağlantısı",
    invalidPairingUri = "Geçersiz veya eski eşleştirme bağlantısı. `npm run pair` ile yenisini oluştur.",
    connectWithLink = "Bağlantı ile bağlan",
    manualConnection = "Manuel bağlantı",
    endpointsCommaSeparated = "Uç noktalar (virgülle ayrılmış)",
    enterEndpointAndToken = "En az bir uç nokta, parmak izi ve anahtar gir.",
    saveAndConnect = "Kaydet ve bağlan",
    approvalNeededNotif = "Onay gerekiyor",
    openToReview = "Tamamını görmek için aç",
    sendingNotif = "Gönderiliyor…",
    notSentNotif = "Gönderilemedi",
    replyAction = "Yanıtla",
    taskCompletedNotif = "Görev tamamlandı",
    turnFailedNotif = "Tur başarısız oldu",
    earlierMessagesOnPc = "Daha eski mesajlar yalnızca PC'de görünür",
    earlierMessagesFailed = "Eski mesajlar yüklenemedi",
    connectionLostNotif = "Bağlantı kesildi",
    alertsChannelName = "Ajan güncellemeleri ve onaylar",
    alertsChannelDescription = "Bir Antigravity ajanı turu bitirdiğinde ya da onay veya yanıt beklediğinde bildirir",
    linkChannelName = "Bilgisayar bağlantısı",
    linkChannelDescription = "Uygulama arka planda bağlı kalırken gösterilir",
    linkNotifTitle = "Bilgisayar bağlantısı açık",
    linkNotifBody = "Onaylar ve sorular arka planda da sana ulaşır",
    unreachableReason = "Bilgisayara ulaşılamıyor",
    signedOutReason = "Bilgisayar bu telefonun oturumunu kapattı. Yeniden eşleştir.",
    untrustedReason = "Bu adreste farklı bir bilgisayar yanıt veriyor",
    fingerprintLabel = "Parmak izi",
    confirmPairingBody = "Yalnızca bu bağlantıyı kendin istediysen ve parmak izi bilgisayarındaki `npm run pair` çıktısıyla aynıysa devam et.",
    pairBtn = "Eşleştir",
    keepTokenHint = "Mevcut anahtarı korumak için boş bırak",
    renewToken = "Erişim anahtarını yenile",
    renewTokenHint = "Eşleşmiş diğer tüm cihazların oturumunu kapatır.",
    tokenRenewed = "Erişim anahtarı yenilendi",
    chooseFolderFirst = "Önce bir klasör seç.",
    couldNotPlayVideo = "Bu video oynatılamadı",
    noSpeechApp = "Bu telefonda sesli giriş için bir uygulama yüklü değil.",
)

val LocalStrings = staticCompositionLocalOf { EnglishStrings }

private val QUOTED = Regex("""'(.+)'""", RegexOption.DOT_MATCHES_ALL)
private val WHITE_SPACE = Regex("""\s+""")
private const val MAX_SUBJECT_CHARS = 48
