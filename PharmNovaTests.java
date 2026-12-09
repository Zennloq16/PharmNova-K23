import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;

/** Console tests (no JUnit needed). Run: java PharmNovaTests */
public class PharmNovaTests {
    static int pass = 0, fail = 0;
    static final LocalDate TODAY = LocalDate.of(2026, 12, 9);

    static void check(String name, boolean ok) {
        System.out.println((ok ? "PASS  " : "FAIL  ") + name);
        if (ok) pass++; else fail++;
    }

    static boolean throwsEx(Runnable r) {
        try { r.run(); return false; } catch (RuntimeException e) { return true; }
    }

    static InventoryManager fresh() throws Exception {
        return new InventoryManager(Files.createTempDirectory("pharmnova"), () -> TODAY);
    }

    public static void main(String[] a) throws Exception {
        // --- CRUD, duplicates, synchronization
        InventoryManager m = fresh();
        m.addMedicine("med001", "Paracetamol", "Analgesic", "S", 2.5, 20);
        check("add valid medicine", m.findById("MED001") != null);
        check("duplicate ID rejected (case-insensitive)", throwsEx(() -> m.addMedicine("MED001", "X", "Y", "", 1, 1)));
        check("negative minimum rejected", throwsEx(() -> m.addMedicine("M2", "X", "Y", "", 1, -1)));
        check("unknown ID lookup returns null", m.findById("NOPE") == null);
        m.updateMedicine("MED001", "Paracetamol 500", "Analgesic", "S", 3.0, 25);
        check("update changes only that record", m.findById("MED001").name.equals("Paracetamol 500") && m.all().size() == 1);
        check("ArrayList/HashMap consistent after add+update", m.isConsistent());

        // --- boundary rules (low stock / expiry)
        m.addMedicine("B1", "Bound", "T", "", 1, 10);
        m.receiveStock("B1", "x", TODAY.minusDays(5), TODAY.plusDays(40), 11);
        check("qty above threshold -> not low", !m.status(m.findById("B1")).low);
        m.issueStock("B1", 1);
        check("qty equal threshold -> low", m.status(m.findById("B1")).low);
        m.issueStock("B1", 1);
        check("qty below threshold -> low", m.status(m.findById("B1")).low);
        int[] days = {0, 30, 31};
        boolean[] nearExp = {true, true, false};
        for (int i = 0; i < days.length; i++) {
            String id = "E" + days[i];
            m.addMedicine(id, "Exp", "T", "", 1, 0);
            m.receiveStock(id, "b", TODAY.minusDays(1), TODAY.plusDays(days[i]), 5);
            InventoryManager.Status s = m.status(m.findById(id));
            check("expiry +" + days[i] + " days: near=" + nearExp[i] + ", not expired", s.near == nearExp[i] && !s.expired);
        }
        check("past-dated receipt rejected", throwsEx(() -> m.receiveStock("E0", "old", TODAY.minusDays(30), TODAY.minusDays(1), 5)));
        check("zero/negative received qty rejected", throwsEx(() -> m.receiveStock("E0", "z", TODAY, TODAY.plusDays(9), 0)));

        // --- priority alert combinations
        m.addMedicine("P1", "Both", "T", "", 1, 20);  m.receiveStock("P1", "a", TODAY.minusDays(9), TODAY.plusDays(10), 5);
        m.addMedicine("P2", "LowOnly", "T", "", 1, 20); m.receiveStock("P2", "a", TODAY.minusDays(9), TODAY.plusDays(200), 5);
        m.addMedicine("P3", "NearOnly", "T", "", 1, 2); m.receiveStock("P3", "a", TODAY.minusDays(9), TODAY.plusDays(10), 50);
        m.addMedicine("P4", "Neither", "T", "", 1, 2);  m.receiveStock("P4", "a", TODAY.minusDays(9), TODAY.plusDays(200), 50);
        check("priority: low+near", m.status(m.findById("P1")).priority());
        check("low only is not priority", !m.status(m.findById("P2")).priority() && m.status(m.findById("P2")).low);
        check("near only is not priority", !m.status(m.findById("P3")).priority() && m.status(m.findById("P3")).near);
        check("neither -> In Stock", m.status(m.findById("P4")).label().equals("In Stock"));
        check("low+near label keeps both flags", m.status(m.findById("P1")).label().contains("Low Stock")
                && m.status(m.findById("P1")).label().contains("Near Expiry"));
        check("filter Priority returns only P1", m.filter(m.all(), "Priority").size() == 1);

        // --- FIFO
        InventoryManager f = fresh();
        f.addMedicine("F1", "Fifo", "T", "", 1, 0);
        f.receiveStock("F1", "N2", TODAY.minusDays(5), TODAY.plusDays(300), 50);   // newer, entered first
        f.receiveStock("F1", "N1", TODAY.minusDays(20), TODAY.plusDays(100), 100);  // older, entered later
        check("enqueue keeps physical receipt order", f.queueOf("F1").get(0).batchNo.equals("N1"));
        check("peek returns oldest without removing", f.peekOldestEligible("F1").batchNo.equals("N1") && f.queueOf("F1").size() == 2);
        f.issueStock("F1", 20);
        check("partial consumption leaves 80 on oldest", f.queueOf("F1").get(0).remainingQty == 80);
        List<String> out = f.issueStock("F1", 100);
        check("issue spans batches (80 + 20)", f.queueOf("F1").size() == 1 && f.queueOf("F1").get(0).remainingQty == 30);
        check("dequeue removes depleted batch, keeps order", f.queueOf("F1").get(0).batchNo.equals("N2"));
        check("issue more than usable rejected", throwsEx(() -> f.issueStock("F1", 31)));
        check("no batch below zero", f.isConsistent());
        f.addMedicine("F2", "Empty", "T", "", 1, 0);
        check("empty queue issue rejected", throwsEx(() -> f.issueStock("F2", 1)));
        InventoryManager c = fresh();
        c.addMedicine("C1", "Conflict", "T", "", 1, 0);
        c.receiveStock("C1", "OLD", TODAY.minusDays(20), TODAY.plusDays(300), 10);
        c.receiveStock("C1", "NEW", TODAY.minusDays(2), TODAY.plusDays(60), 10);
        check("FIFO vs expiry conflict warning", c.issueStock("C1", 1).get(0).startsWith("WARNING"));

        // --- expired stock excluded (date moves forward)
        final LocalDate[] now = {TODAY};
        InventoryManager d = new InventoryManager(Files.createTempDirectory("pn"), () -> now[0]);
        d.addMedicine("D1", "Date", "T", "", 1, 0);
        d.receiveStock("D1", "a", TODAY, TODAY.plusDays(5), 10);
        now[0] = TODAY.plusDays(6);
        check("status recalculated when date changes (expired)", d.status(d.findById("D1")).expired);
        check("expired units are not usable", d.status(d.findById("D1")).usable == 0 && d.status(d.findById("D1")).physical == 10);
        check("expired stock cannot be issued", throwsEx(() -> d.issueStock("D1", 1)));

        // --- search, sort, filter
        InventoryManager s = fresh();
        s.addMedicine("S1", "zinc", "Mineral", "Acme", 1, 0); s.receiveStock("S1", "a", TODAY, TODAY.plusDays(90), 5);
        s.addMedicine("S2", "Aspirin", "Analgesic", "Beta", 1, 0); s.receiveStock("S2", "a", TODAY, TODAY.plusDays(40), 50);
        s.addMedicine("S3", "aspirin C", "Analgesic", "Beta", 1, 0); s.receiveStock("S3", "a", TODAY, TODAY.plusDays(60), 5);
        check("search partial/case-insensitive", s.linearSearch("ASPI").size() == 2);
        check("search no match returns empty", s.linearSearch("qqq").isEmpty());
        check("sort by name ignores case", s.sortedCopy(s.all(), "Name").get(0).id.equals("S2"));
        check("sort by quantity numeric, ties by ID", s.sortedCopy(s.all(), "Quantity").get(0).id.equals("S1")
                && s.sortedCopy(s.all(), "Quantity").get(1).id.equals("S3"));
        check("sort by expiry uses dates", s.sortedCopy(s.all(), "Expiry").get(0).id.equals("S2"));
        check("sorting does not reorder stored list", s.all().get(0).id.equals("S1"));

        // --- transaction history + delete + restart
        Path dir = Files.createTempDirectory("restart");
        InventoryManager r = new InventoryManager(dir, () -> TODAY);
        r.seedSampleData();
        int before = r.history().size();
        r.deleteMedicine("MED002");
        check("delete removes record from both structures", r.findById("MED002") == null && r.isConsistent());
        check("delete keeps history and adds entry", r.history().size() == before + 1);
        InventoryManager r2 = new InventoryManager(dir, () -> TODAY);
        check("restart: records persist", r2.all().size() == 1 && r2.findById("MED001") != null);
        check("restart: batches persist in FIFO order", r2.queueOf("MED001").size() == 2
                && r2.queueOf("MED001").get(0).batchNo.equals("B-1001"));
        check("restart: history persists", r2.history().size() == r.history().size());
        check("restart: new receipt IDs do not collide", r2.receiveStock("MED001", "B-9", TODAY, TODAY.plusDays(90), 1)
                .receiptId.equals("RCV-0004"));
        check("login: valid / invalid / blank", PharmNova.authenticate("admin", "admin123".toCharArray())
                && !PharmNova.authenticate("admin", "x".toCharArray()) && !PharmNova.authenticate("", new char[0]));

        // --- performance (increasing n, repeated, averaged)
        System.out.println("\nPerformance (Java " + System.getProperty("java.version") + ", "
                + Runtime.getRuntime().availableProcessors() + " cores), avg of 5 runs, ms");
        for (int n : new int[]{1_000, 10_000, 50_000}) {
            InventoryManager p = fresh();
            p.setAutoSave(false);
            for (int i = 0; i < n; i++) {
                p.addMedicine("ID" + i, "Med" + (n - i), "Cat", "Sup", 1, 5);
                p.receiveStock("ID" + i, "b", TODAY, TODAY.plusDays(10 + i % 100), 1 + i % 50);
            }
            long[] t = new long[3];
            for (int rep = 0; rep < 5; rep++) {
                long a0 = System.nanoTime(); p.linearSearch("Med" + (n / 2)); long a1 = System.nanoTime();
                p.sortedCopy(p.all(), "Name"); long a2 = System.nanoTime();
                p.dashboard(); long a3 = System.nanoTime();
                t[0] += a1 - a0; t[1] += a2 - a1; t[2] += a3 - a2;
            }
            System.out.printf("n=%-6d search=%.2f  sort=%.2f  dashboard/monitoring=%.2f%n",
                    n, t[0] / 5e6, t[1] / 5e6, t[2] / 5e6);
        }
        System.out.println("\n" + pass + " passed, " + fail + " failed");
        if (fail > 0) System.exit(1);
    }
}
