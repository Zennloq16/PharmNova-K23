import java.time.LocalDate;

/**
 * One stock RECEIPT / BATCH of a medicine product. This is what the FIFO queue holds.
 * FIFO ordering key = (receivedDate, receiptSeq): actual physical receipt date first,
 * then order of data entry as the tie-breaker.
 */
public class StockBatch {
    final String receiptId;   // e.g. RCV-0001
    final int receiptSeq;
    final String medicineId;
    final String batchNo;     // unique within one medicine
    final LocalDate receivedDate, expiry;
    final int receivedQty;
    int remainingQty;

    StockBatch(String receiptId, int receiptSeq, String medicineId, String batchNo,
               LocalDate receivedDate, LocalDate expiry, int receivedQty, int remainingQty) {
        this.receiptId = receiptId;
        this.receiptSeq = receiptSeq;
        this.medicineId = medicineId;
        this.batchNo = batchNo;
        this.receivedDate = receivedDate;
        this.expiry = expiry;
        this.receivedQty = receivedQty;
        this.remainingQty = remainingQty;
    }
}
