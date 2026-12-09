import java.time.LocalDateTime;

/** Append-only history entry. Entries are never edited or deleted by the application. */
public class InventoryTransaction {
    final int id;
    final LocalDateTime timestamp;
    final String type;        // ADD_MEDICINE, UPDATE_MEDICINE, DELETE_MEDICINE, RECEIVE_STOCK, ISSUE_STOCK
    final String medicineId;
    final String receiptId;   // "-" when not batch related
    final int quantityChange;
    final String note;

    InventoryTransaction(int id, LocalDateTime timestamp, String type, String medicineId,
                         String receiptId, int quantityChange, String note) {
        this.id = id;
        this.timestamp = timestamp;
        this.type = type;
        this.medicineId = medicineId;
        this.receiptId = receiptId;
        this.quantityChange = quantityChange;
        this.note = note;
    }
}
