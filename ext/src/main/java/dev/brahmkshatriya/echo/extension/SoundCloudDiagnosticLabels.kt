package dev.brahmkshatriya.echo.extension

import java.util.Locale

internal class SoundCloudDiagnosticLabels(locale: Locale) {
    private val italian = locale.language == "it"
    fun text(en: String, it: String) = if (italian) it else en
    val developer get() = text("Developer", "Sviluppatore")
    val mode get() = text("Diagnostic Mode (DEV)", "Modalità diagnostica (DEV)")
    val help get() = text("Records API requests, timings, attempts and errors", "Registra richieste API, tempi, tentativi ed errori")
    val report get() = text("Diagnostic report", "Report diagnostico")
    val reportHelp get() = text("Open to inspect the latest sanitized snapshot", "Apri per consultare l'ultimo report senza dati sensibili")
    val copy get() = text("Copy diagnostic report", "Copia report diagnostico")
    val copyHelp get() = text("Copy a fresh report to the clipboard", "Copia negli appunti un report aggiornato")
    val export get() = text("Export diagnostic report", "Esporta report diagnostico")
    val exportHelp get() = text("Save a fresh TXT report in Downloads", "Salva un report TXT aggiornato in Download")
    val reset get() = text("Reset diagnostics", "Azzera diagnostica")
    val resetHelp get() = text("Start a new diagnostic session", "Avvia una nuova sessione diagnostica")
    val copied get() = text("Report copied", "Report copiato")
    val copyFailed get() = text("Clipboard unavailable; open the report field to copy", "Appunti non disponibili: apri il campo del report per copiarlo")
    val exported get() = text("Report saved:", "Report salvato:")
    val exportFailed get() = text("Export unavailable; use Copy diagnostic report", "Esportazione non disponibile: usa Copia report diagnostico")
    val resetDone get() = text("Diagnostics reset", "Diagnostica azzerata")
}
