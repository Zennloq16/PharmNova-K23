# PharmNova – Changes vs. Professor's Feedback (Sir Max)

Build: `javac *.java` then `java PharmNova` (GUI, login admin/admin123) or `java PharmNovaTests` (console tests). JDK 17+.
Data is saved to `data/medicines.csv`, `batches.csv`, `transactions.csv`.

| Feedback # | Change | File / method |
|---|---|---|
| 20-25, 28-29, 121, 160 | Product (Medicine) separated from stock batch/receipt (StockBatch). Defined: unit, price = selling price, per-product min stock, supplier descriptive. Usable vs physical vs expired quantity. | Medicine, StockBatch, InventoryManager.Status |
| 26-27, 197-198 | Expired = expiry < today; expiring today still valid; near = 0..30 days inclusive; low = usable <= min | InventoryManager.status() |
| 38, 74, 193-196, 202 | Flags evaluated independently; label shows all (e.g. "Low Stock, Near Expiry, PRIORITY"); priority = low AND near (expired-only excluded) | Status.label(), priority() |
| 49, 159-172 | FIFO queue per product (ArrayDeque); enqueue, peek, dequeue, partial consumption, multi-batch issue, no negatives, empty-queue error, expired batches skipped | receiveStock, peekOldestEligible, issueStock |
| 41-42, 172-173 | FIFO != FEFO; conflict warning when a newer batch expires sooner | issueStock |
| 162-163 | FIFO key = (received date, entry sequence); late entries don't jump order | receiveStock |
| 37, 50, 120 | Append-only InventoryTransaction history (add/update/delete/receive/issue); delete keeps history | InventoryTransaction, log() |
| 45, 76, 239 | CSV persistence of products, batches, history; reloads on restart; receipt IDs continue | save(), load() |
| 72, 151-154 | ArrayList = authoritative store, HashMap = ID index, same objects; ID immutable on edit; isConsistent() | InventoryManager |
| 31-33, 177-190 | Explicit linear search (case-insens., partial); sort = List.sort()+Comparator on a COPY with ID tie-break; filter separate | linearSearch, sortedCopy, filter |
| 43-44, 86 | Login: 3 attempts, blank rejected, cancel exits; documented as hard-coded (not secure) | PharmNova.authenticate/login |
| 103 | Swing GUI separated from logic (no business rules in PharmNova) | PharmNova vs InventoryManager |
| 205-207 | Dashboard separates record counts from unit counts; notes overlap | dashboard(), showReport() |
| 71, 108-110, 127, 133 | Validation + error dialogs: duplicate ID, blanks, negatives, bad dates, insufficient stock | InventoryManager, PharmNova forms |
| 220-242 | PharmNovaTests: boundaries, priority combos, FIFO, sync, restart, performance at n=1k/10k/50k | PharmNovaTests |

Not done (stay "Proposed" in the manuscript): Binary Search, custom Merge Sort, custom queue, role-based accounts.
Built-in ArrayList, HashMap, ArrayDeque and List.sort() are used (not manual implementations) – state this in Chapter IV.
