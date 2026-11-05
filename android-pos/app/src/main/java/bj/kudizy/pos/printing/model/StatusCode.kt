package bj.kudizy.pos.printing.model

/**
 * Printer / connection states reported to the till, aligned with the
 * "Grille de confirmation" document.
 *
 * [message] is shown as is to the shopkeeper, hence written in French.
 */
enum class StatusCode(val message: String) {
    READY("Imprimante prête."),
    OFFLINE("Imprimante injoignable. Vérifiez qu'elle est allumée et à portée."),
    NOT_FOUND("Imprimante introuvable : elle n'est plus appairée avec cet appareil. Choisissez-la à nouveau."),
    PAPER_OUT("Plus de papier. Remettez un rouleau puis réessayez."),
    COVER_OPEN("Le capot de l'imprimante est ouvert. Fermez-le puis réessayez."),
    BT_OFF("Le Bluetooth est désactivé. Activez-le pour imprimer."),
    PERMISSION_DENIED("Autorisation Bluetooth refusée. Autorisez Kudizy POS à utiliser le Bluetooth."),
    NO_PRINTER("Aucune imprimante choisie."),
    PRINT_FAILED("L'impression a échoué. Vérifiez l'imprimante puis réessayez."),
    INVALID_TICKET("Ticket invalide : l'impression a été refusée."),
    INVALID_REQUEST("Requête invalide."),
}

/** Thrown by the printing layer when an action cannot complete; carries the state to report. */
class PrinterException(val code: StatusCode, cause: Throwable? = null) : Exception(code.name, cause)
