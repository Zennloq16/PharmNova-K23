import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Supplier;

/**
 * Application-logic + data-management layer (no Swing code here).
 *
 * DATA STRUCTURES (all built-in Java collections, not custom implementations):
 *  - ArrayList<Medicine>                  AUTHORITATIVE product store (insertion order, display).
 *  - HashMap<String,Medicine>             index by Medicine ID (average O(1) lookup). Holds references to
 *                                         the SAME objects as the ArrayList; every add/delete updates both.
 *  - HashMap<String,ArrayDeque<StockBatch>> one FIFO queue of receipts PER medicine product.
 *  - ArrayList<InventoryTransaction>      append-only history.
 *
 * POLICIES
 *  - Expired:      expiry date is BEFORE today (a medicine expiring today is valid through today).
 *  - Near expiry:  0 <= days until expiry <= 30 (exactly 30 days remaining counts as near).
 *  - Low stock:    USABLE units <= minimumStock (equal to threshold counts as low). Expired units are not usable.
 *  - Priority alert: low stock AND near expiry, evaluated independently of the primary label.
 *  - FIFO issue:   oldest receipt first, skipping expired batches. FIFO is NOT FEFO; a conflict warning
 *                  is produced when a newer batch expires sooner than the batch being issued.
 */
public class InventoryManager {
    public static final int NEAR_EXPIRY_DAYS = 30;

    private final List<Medicine> medicines = new ArrayList<>();
    private final Map<String, Medicine> index = new HashMap<>();
    private final Map<String, ArrayDeque<StockBatch>> queues = new HashMap<>();
    private final List<InventoryTransaction> history = new ArrayList<>();
    private final Path dir;
    private final Supplier<LocalDate> clock;
    private boolean autoSave = true;
    private int nextReceipt = 1, nextTxn = 1;

    public InventoryManager(Path dir, Supplier<LocalDate> clock) {
        this.dir = dir;
        this.clock = clock;
        if (hasSavedData()) load();
    }

    public LocalDate today() { return clock.get(); }
    public void setAutoSave(boolean on) { autoSave = on; }
    public boolean hasSavedData() { return Files.exists(dir.resolve("medicines.csv")); }
    public List<Medicine> all() { return Collections.unmodifiableList(medicines); }
    public List<InventoryTransaction> history() { return Collections.unmodifiableList(history); }

    // ------------------------------------------------------------ status
    /** Independently evaluated flags and quantities for one product. */
    public static class Status {
        boolean expired, low, near;
        int physical, usable, expiredQty;
        LocalDate earliestUsableExpiry;
        boolean priority() { return low && near; }
        String label() {
            List<String> p = new ArrayList<>();
            if (expired) p.add("Expired");
            if (low) p.add("Low Stock");
            if (near) p.add("Near Expiry");
            if (priority()) p.add("PRIORITY");
            return p.isEmpty() ? "In Stock" : String.join(", ", p);
        }
    }

    public boolean isExpired(StockBatch b) { return b.expiry.isBefore(today()); }

    public Status status(Medicine m) {
        Status s = new Status();
        for (StockBatch b : queue(m.id)) {
            if (b.remainingQty <= 0) continue;
            s.physical += b.remainingQty;
            if (isExpired(b)) {
                s.expired = true;
                s.expiredQty += b.remainingQty;
            } else {
                s.usable += b.remainingQty;
                if (ChronoUnit.DAYS.between(today(), b.expiry) <= NEAR_EXPIRY_DAYS) s.near = true;
                if (s.earliestUsableExpiry == null || b.expiry.isBefore(s.earliestUsableExpiry))
                    s.earliestUsableExpiry = b.expiry;
            }
        }
        s.low = s.usable <= m.minimumStock;
        return s;
    }

    private ArrayDeque<StockBatch> queue(String id) {
        return queues.computeIfAbsent(id, k -> new ArrayDeque<>());
    }

    // ------------------------------------------------------------ medicine CRUD
    public Medicine findById(String id) {                       // HashMap lookup
        return id == null ? null : index.get(id.trim().toUpperCase());
    }

    public void addMedicine(String id, String name, String category, String supplier,
                            double price, int minimumStock) {
        String key = id == null ? "" : id.trim().toUpperCase();
        if (key.isEmpty() || isBlank(name) || isBlank(category))
            throw new IllegalArgumentException("ID, name and category are required.");
        if (price < 0 || minimumStock < 0)
            throw new IllegalArgumentException("Price and minimum stock cannot be negative.");
        if (index.containsKey(key))
            throw new IllegalArgumentException("Duplicate medicine ID: " + key);
        Medicine m = new Medicine(key, name.trim(), category.trim(),
                supplier == null ? "" : supplier.trim(), price, minimumStock);
        medicines.add(m);          // keep both structures synchronized
        index.put(key, m);
        queues.put(key, new ArrayDeque<>());
        log("ADD_MEDICINE", key, "-", 0, "Product added: " + m.name);
        persist();
    }

    /** The ID is immutable, so the HashMap key never changes on update. */
    public void updateMedicine(String id, String name, String category, String supplier,
                               double price, int minimumStock) {
        Medicine m = require(id);
        if (isBlank(name) || isBlank(category))
            throw new IllegalArgumentException("Name and category are required.");
        if (price < 0 || minimumStock < 0)
            throw new IllegalArgumentException("Price and minimum stock cannot be negative.");
        m.name = name.trim();
        m.category = category.trim();
        m.supplier = supplier == null ? "" : supplier.trim();
        m.price = price;
        m.minimumStock = minimumStock;
        log("UPDATE_MEDICINE", m.id, "-", 0, "Product details updated");
        persist();
    }

    /** Removes the product and its batches; the transaction history is KEPT as evidence. */
    public void deleteMedicine(String id) {
        Medicine m = require(id);
        int units = status(m).physical;
        medicines.remove(m);
        index.remove(m.id);
        queues.remove(m.id);
        log("DELETE_MEDICINE", m.id, "-", -units, "Product deleted with " + units + " physical units");
        persist();
    }

    // ------------------------------------------------------------ FIFO receipts
    public StockBatch receiveStock(String medicineId, String batchNo, LocalDate received,
                                   LocalDate expiry, int qty) {
        Medicine m = require(medicineId);
        if (isBlank(batchNo)) throw new IllegalArgumentException("Batch number is required.");
        if (qty <= 0) throw new IllegalArgumentException("Received quantity must be greater than zero.");
        if (received.isAfter(today())) throw new IllegalArgumentException("Received date cannot be in the future.");
        if (expiry.isBefore(received)) throw new IllegalArgumentException("Expiry date cannot be before the received date.");
        if (expiry.isBefore(today()))
            throw new IllegalArgumentException("Expired stock cannot be received as usable stock.");
        for (StockBatch b : queue(m.id))
            if (b.batchNo.equalsIgnoreCase(batchNo.trim()))
                throw new IllegalArgumentException("Batch " + batchNo.trim() + " already exists for " + m.id);

        int seq = nextReceipt++;
        StockBatch b = new StockBatch(String.format("RCV-%04d", seq), seq, m.id,
                batchNo.trim(), received, expiry, qty, qty);
        ArrayDeque<StockBatch> q = queue(m.id);
        q.addLast(b);                                            // enqueue
        // A late-entered receipt with an earlier received date must not jump the real physical order.
        List<StockBatch> sorted = new ArrayList<>(q);
        sorted.sort(Comparator.comparing((StockBatch x) -> x.receivedDate)
                .thenComparingInt(x -> x.receiptSeq));
        q.clear();
        q.addAll(sorted);
        log("RECEIVE_STOCK", m.id, b.receiptId, qty, "Batch " + b.batchNo + ", expiry " + expiry);
        persist();
        return b;
    }

    /** Oldest receipt that is not expired and still has stock; NOT removed (peek). */
    public StockBatch peekOldestEligible(String medicineId) {
        Medicine m = require(medicineId);
        for (StockBatch b : queue(m.id))
            if (b.remainingQty > 0 && !isExpired(b)) return b;
        return null;
    }

    /** Issues qty units FIFO, spanning batches. Returns human-readable lines describing what happened. */
    public List<String> issueStock(String medicineId, int qty) {
        Medicine m = require(medicineId);
        if (qty <= 0) throw new IllegalArgumentException("Issue quantity must be greater than zero.");
        ArrayDeque<StockBatch> q = queue(m.id);
        if (q.isEmpty()) throw new IllegalStateException("No stock receipts exist for " + m.id + ".");
        Status s = status(m);
        if (s.usable < qty)
            throw new IllegalStateException("Insufficient usable stock for " + m.id + ": requested " + qty
                    + ", usable " + s.usable + " (expired units " + s.expiredQty + " are excluded).");

        List<String> out = new ArrayList<>();
        StockBatch first = peekOldestEligible(m.id);
        for (StockBatch b : q)
            if (b != first && b.remainingQty > 0 && !isExpired(b) && b.receivedDate.compareTo(first.receivedDate) >= 0
                    && b.expiry.isBefore(first.expiry)) {
                out.add("WARNING (FIFO vs expiry): batch " + b.batchNo + " (expires " + b.expiry
                        + ") expires before the oldest batch " + first.batchNo + " (expires " + first.expiry
                        + "). FIFO ignores expiry order; review manually.");
                break;
            }

        int need = qty;
        Iterator<StockBatch> it = q.iterator();
        while (it.hasNext() && need > 0) {
            StockBatch b = it.next();
            if (b.remainingQty <= 0 || isExpired(b)) continue;   // never issue expired stock
            int take = Math.min(need, b.remainingQty);
            b.remainingQty -= take;
            need -= take;
            out.add("Issued " + take + " from " + b.receiptId + " (batch " + b.batchNo + "), remaining "
                    + b.remainingQty);
            log("ISSUE_STOCK", m.id, b.receiptId, -take, "Batch " + b.batchNo + " remaining " + b.remainingQty);
            if (b.remainingQty == 0) it.remove();                // fully consumed receipt leaves the queue
        }
        persist();
        return out;
    }

    /** Batches of one medicine in FIFO order (display copy). */
    public List<StockBatch> queueOf(String medicineId) {
        return new ArrayList<>(queue(require(medicineId).id));
    }

    // ------------------------------------------------------------ search / sort / filter
    /** Explicit Linear Search: O(n). Case-insensitive, partial match on ID, name, category, supplier. */
    public List<Medicine> linearSearch(String query) {
        String k = query == null ? "" : query.trim().toLowerCase();
        List<Medicine> result = new ArrayList<>();
        for (Medicine m : medicines) {
            if (k.isEmpty() || m.id.toLowerCase().contains(k) || m.name.toLowerCase().contains(k)
                    || m.category.toLowerCase().contains(k) || m.supplier.toLowerCase().contains(k))
                result.add(m);
        }
        return result;
    }

    /** Sorts a COPY with List.sort() + Comparator (Java library sort, O(n log n)); stored list is untouched. */
    public List<Medicine> sortedCopy(List<Medicine> src, String key) {
        List<Medicine> copy = new ArrayList<>(src);
        Comparator<Medicine> byId = Comparator.comparing((Medicine m) -> m.id);
        Comparator<Medicine> c;
        switch (key) {
            case "Name":
                c = Comparator.comparing((Medicine m) -> m.name, String.CASE_INSENSITIVE_ORDER).thenComparing(byId);
                break;
            case "Quantity":
                c = Comparator.comparingInt((Medicine m) -> status(m).usable).thenComparing(byId);
                break;
            case "Expiry":
                c = Comparator.comparing((Medicine m) -> {
                    LocalDate d = status(m).earliestUsableExpiry;
                    return d == null ? LocalDate.MAX : d;
                }).thenComparing(byId);
                break;
            default:
                return copy;       // "None": original insertion order
        }
        copy.sort(c);
        return copy;
    }

    /** Filter: O(n) scan; returns only records satisfying the rule. */
    public List<Medicine> filter(List<Medicine> src, String rule) {
        List<Medicine> out = new ArrayList<>();
        for (Medicine m : src) {
            Status s = status(m);
            boolean keep;
            switch (rule) {
                case "Low Stock": keep = s.low; break;
                case "Near Expiry": keep = s.near; break;
                case "Expired": keep = s.expired; break;
                case "Priority": keep = s.priority(); break;
                default: keep = true;
            }
            if (keep) out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------ dashboard / report
    /** Counts are RECORD counts (products) unless labelled units. Categories overlap. */
    public Map<String, Integer> dashboard() {
        Map<String, Integer> d = new LinkedHashMap<>();
        int low = 0, near = 0, exp = 0, pri = 0, phys = 0, usable = 0, expUnits = 0;
        for (Medicine m : medicines) {
            Status s = status(m);
            if (s.low) low++;
            if (s.near) near++;
            if (s.expired) exp++;
            if (s.priority()) pri++;
            phys += s.physical;
            usable += s.usable;
            expUnits += s.expiredQty;
        }
        d.put("Total Products", medicines.size());
        d.put("Low Stock Products", low);
        d.put("Near Expiry Products", near);
        d.put("Expired Products", exp);
        d.put("Priority Alerts", pri);
        d.put("Physical Units", phys);
        d.put("Usable Units", usable);
        d.put("Expired Units", expUnits);
        return d;
    }

    // ------------------------------------------------------------ integrity
    /** Invariant check used by tests: both structures hold the same objects and IDs are unique. */
    public boolean isConsistent() {
        if (medicines.size() != index.size()) return false;
        for (Medicine m : medicines) if (index.get(m.id) != m) return false;
        for (String id : queues.keySet()) if (!index.containsKey(id)) return false;
        for (Medicine m : medicines)
            for (StockBatch b : queue(m.id)) if (b.remainingQty < 0 || b.remainingQty > b.receivedQty) return false;
        return true;
    }

    // ------------------------------------------------------------ helpers
    private Medicine require(String id) {
        Medicine m = findById(id);
        if (m == null) throw new IllegalArgumentException("Medicine ID not found: " + id);
        return m;
    }

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }

    private void log(String type, String medId, String receiptId, int change, String note) {
        history.add(new InventoryTransaction(nextTxn++, LocalDateTime.now(), type, medId, receiptId, change, note));
    }

    private void persist() { if (autoSave) save(); }

    // ------------------------------------------------------------ persistence (CSV, URL-encoded fields)
    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
    private static String dec(String s) { return URLDecoder.decode(s, StandardCharsets.UTF_8); }

    public void save() {
        try {
            Files.createDirectories(dir);
            List<String> med = new ArrayList<>(), bat = new ArrayList<>(), txn = new ArrayList<>();
            for (Medicine m : medicines) {
                med.add(String.join(",", enc(m.id), enc(m.name), enc(m.category), enc(m.supplier),
                        String.valueOf(m.price), String.valueOf(m.minimumStock)));
                for (StockBatch b : queue(m.id))
                    bat.add(String.join(",", b.receiptId, String.valueOf(b.receiptSeq), enc(b.medicineId),
                            enc(b.batchNo), b.receivedDate.toString(), b.expiry.toString(),
                            String.valueOf(b.receivedQty), String.valueOf(b.remainingQty)));
            }
            for (InventoryTransaction t : history)
                txn.add(String.join(",", String.valueOf(t.id), t.timestamp.toString(), t.type, enc(t.medicineId),
                        t.receiptId, String.valueOf(t.quantityChange), enc(t.note)));
            Files.write(dir.resolve("medicines.csv"), med);
            Files.write(dir.resolve("batches.csv"), bat);
            Files.write(dir.resolve("transactions.csv"), txn);
        } catch (IOException e) {
            throw new IllegalStateException("Could not save data: " + e.getMessage(), e);
        }
    }

    private void load() {
        try {
            for (String line : Files.readAllLines(dir.resolve("medicines.csv"))) {
                if (line.isBlank()) continue;
                String[] p = line.split(",", -1);
                Medicine m = new Medicine(dec(p[0]), dec(p[1]), dec(p[2]), dec(p[3]),
                        Double.parseDouble(p[4]), Integer.parseInt(p[5]));
                medicines.add(m);
                index.put(m.id, m);
                queues.put(m.id, new ArrayDeque<>());
            }
            Path bp = dir.resolve("batches.csv");
            if (Files.exists(bp))
                for (String line : Files.readAllLines(bp)) {
                    if (line.isBlank()) continue;
                    String[] p = line.split(",", -1);
                    int seq = Integer.parseInt(p[1]);
                    StockBatch b = new StockBatch(p[0], seq, dec(p[2]), dec(p[3]), LocalDate.parse(p[4]),
                            LocalDate.parse(p[5]), Integer.parseInt(p[6]), Integer.parseInt(p[7]));
                    if (index.containsKey(b.medicineId)) queue(b.medicineId).addLast(b);
                    nextReceipt = Math.max(nextReceipt, seq + 1);
                }
            Path tp = dir.resolve("transactions.csv");
            if (Files.exists(tp))
                for (String line : Files.readAllLines(tp)) {
                    if (line.isBlank()) continue;
                    String[] p = line.split(",", -1);
                    InventoryTransaction t = new InventoryTransaction(Integer.parseInt(p[0]),
                            LocalDateTime.parse(p[1]), p[2], dec(p[3]), p[4], Integer.parseInt(p[5]), dec(p[6]));
                    history.add(t);
                    nextTxn = Math.max(nextTxn, t.id + 1);
                    if (p[4].startsWith("RCV-"))
                        nextReceipt = Math.max(nextReceipt, Integer.parseInt(p[4].substring(4)) + 1);
                }
        } catch (Exception e) {
            throw new IllegalStateException("Error loading saved data: " + e.getMessage(), e);
        }
    }

    /** Demo data only: two receipts of the same medicine and a low+near-expiry medicine. */
    public void seedSampleData() {
        LocalDate t = today();
        addMedicine("MED001", "Paracetamol", "Analgesic", "MedSupply", 2.50, 20);
        receiveStock("MED001", "B-1001", t.minusDays(60), t.plusMonths(8), 100);
        receiveStock("MED001", "B-1002", t.minusDays(10), t.plusMonths(12), 120);
        addMedicine("MED002", "Amoxicillin", "Antibiotic", "HealthPlus", 8.75, 15);
        receiveStock("MED002", "B-2001", t.minusDays(40), t.plusDays(20), 12);
    }
}
