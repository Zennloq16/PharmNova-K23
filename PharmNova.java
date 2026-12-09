import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.*;
import java.util.List;

/**
 * PharmNova - Medicine Inventory System (presentation layer only).
 * All inventory rules live in InventoryManager; this class only collects input and shows results.
 */
public class PharmNova extends JFrame {
    private final InventoryManager inv;
    private final DefaultTableModel model;
    private final JTable table;
    private final JLabel dashboard = new JLabel();
    private final JTextField search = new JTextField(12);
    private final JComboBox<String> filterBox =
            new JComboBox<>(new String[]{"All", "Low Stock", "Near Expiry", "Expired", "Priority"});
    private final JComboBox<String> sortBox =
            new JComboBox<>(new String[]{"None", "Name", "Quantity", "Expiry"});

    // Login limitation: credentials are HARD-CODED for this academic prototype (single admin account).
    // This is not secure authentication and does not protect the CSV data files.
    static boolean authenticate(String user, char[] pass) {
        return "admin".equals(user) && "admin123".equals(new String(pass));
    }

    public PharmNova(InventoryManager inv) {
        this.inv = inv;
        setTitle("PharmNova: A Java-Based Medicine Inventory and Expiration Monitoring System");
        setSize(1150, 620);
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setLocationRelativeTo(null);

        model = new DefaultTableModel(new String[]{"ID", "Name", "Category", "Usable Qty", "Physical Qty",
                "Min Stock", "Price", "Supplier", "Earliest Expiry", "Status"}, 0) {
            @Override public boolean isCellEditable(int r, int c) { return false; }
        };
        table = new JTable(model);

        JPanel tools = new JPanel(new FlowLayout(FlowLayout.LEFT));
        tools.add(new JLabel("Search:")); tools.add(search);
        tools.add(new JLabel("Filter:")); tools.add(filterBox);
        tools.add(new JLabel("Sort:")); tools.add(sortBox);
        tools.add(button("Search", e -> refresh()));
        tools.add(button("Add", e -> medicineForm(null)));
        tools.add(button("Edit", e -> editSelected()));
        tools.add(button("Delete", e -> deleteSelected()));
        tools.add(button("Receive Stock", e -> receiveForm()));
        tools.add(button("Issue Stock", e -> issueForm()));
        tools.add(button("FIFO Queue", e -> showFifo()));
        tools.add(button("Priority Alerts", e -> showAlerts()));
        tools.add(button("History", e -> showHistory()));
        tools.add(button("Reports", e -> showReport()));

        JPanel top = new JPanel(new BorderLayout());
        top.add(dashboard, BorderLayout.NORTH);
        top.add(tools, BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);

        search.addActionListener(e -> refresh());
        filterBox.addActionListener(e -> refresh());
        sortBox.addActionListener(e -> refresh());
        refresh();
    }

    private JButton button(String text, java.awt.event.ActionListener l) {
        JButton b = new JButton(text);
        b.addActionListener(l);
        return b;
    }

    private void error(String msg) { JOptionPane.showMessageDialog(this, msg, "Error", JOptionPane.ERROR_MESSAGE); }

    private void refresh() {
        model.setRowCount(0);
        List<Medicine> list = inv.linearSearch(search.getText());
        list = inv.filter(list, (String) filterBox.getSelectedItem());
        list = inv.sortedCopy(list, (String) sortBox.getSelectedItem());
        for (Medicine m : list) {
            InventoryManager.Status s = inv.status(m);
            model.addRow(new Object[]{m.id, m.name, m.category, s.usable, s.physical, m.minimumStock,
                    m.price, m.supplier, s.earliestUsableExpiry == null ? "-" : s.earliestUsableExpiry, s.label()});
        }
        StringBuilder sb = new StringBuilder("  ");
        inv.dashboard().forEach((k, v) -> sb.append(k).append(": ").append(v).append("  |  "));
        dashboard.setText(sb.toString());
    }

    private String selectedId() {
        int row = table.getSelectedRow();
        return row < 0 ? null : model.getValueAt(row, 0).toString();
    }

    private void medicineForm(Medicine old) {
        JTextField id = new JTextField(old == null ? "" : old.id);
        id.setEnabled(old == null);   // ID is immutable so ArrayList and HashMap stay synchronized
        JTextField name = new JTextField(old == null ? "" : old.name);
        JTextField category = new JTextField(old == null ? "" : old.category);
        JTextField supplier = new JTextField(old == null ? "" : old.supplier);
        JTextField price = new JTextField(old == null ? "0" : "" + old.price);
        JTextField min = new JTextField(old == null ? "10" : "" + old.minimumStock);
        JPanel form = new JPanel(new GridLayout(0, 2, 5, 5));
        String[] labels = {"ID", "Name", "Category", "Supplier", "Selling price (per unit)", "Minimum usable stock"};
        JTextField[] fields = {id, name, category, supplier, price, min};
        for (int i = 0; i < fields.length; i++) { form.add(new JLabel(labels[i])); form.add(fields[i]); }
        if (JOptionPane.showConfirmDialog(this, form, "Medicine Details", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) return;
        try {
            double p = Double.parseDouble(price.getText().trim());
            int mn = Integer.parseInt(min.getText().trim());
            if (old == null) inv.addMedicine(id.getText(), name.getText(), category.getText(),
                    supplier.getText(), p, mn);
            else inv.updateMedicine(old.id, name.getText(), category.getText(), supplier.getText(), p, mn);
            refresh();
        } catch (NumberFormatException ex) {
            error("Price must be a number and minimum stock a whole number.");
        } catch (RuntimeException ex) {
            error(ex.getMessage());
        }
    }

    private void editSelected() {
        String id = selectedId();
        if (id == null) { error("Select a medicine first."); return; }
        medicineForm(inv.findById(id));
    }

    private void deleteSelected() {
        String id = selectedId();
        if (id == null) { error("Select a medicine first."); return; }
        if (JOptionPane.showConfirmDialog(this, "Delete " + id + " and all its batches?\n"
                + "Its transaction history will be kept.") == JOptionPane.YES_OPTION) {
            try { inv.deleteMedicine(id); refresh(); } catch (RuntimeException ex) { error(ex.getMessage()); }
        }
    }

    private void receiveForm() {
        String sel = selectedId();
        JTextField id = new JTextField(sel == null ? "" : sel);
        JTextField batch = new JTextField();
        JTextField received = new JTextField(inv.today().toString());
        JTextField expiry = new JTextField(inv.today().plusMonths(12).toString());
        JTextField qty = new JTextField("0");
        JPanel form = new JPanel(new GridLayout(0, 2, 5, 5));
        String[] labels = {"Medicine ID", "Batch number", "Received date (YYYY-MM-DD)",
                "Expiry date (YYYY-MM-DD)", "Received quantity"};
        JTextField[] fields = {id, batch, received, expiry, qty};
        for (int i = 0; i < fields.length; i++) { form.add(new JLabel(labels[i])); form.add(fields[i]); }
        if (JOptionPane.showConfirmDialog(this, form, "Receive Stock (enqueue)", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) return;
        try {
            StockBatch b = inv.receiveStock(id.getText(), batch.getText(),
                    LocalDate.parse(received.getText().trim()), LocalDate.parse(expiry.getText().trim()),
                    Integer.parseInt(qty.getText().trim()));
            refresh();
            JOptionPane.showMessageDialog(this, "Recorded " + b.receiptId + " (batch " + b.batchNo + ").");
        } catch (java.time.format.DateTimeParseException ex) {
            error("Dates must use the format YYYY-MM-DD.");
        } catch (NumberFormatException ex) {
            error("Quantity must be a whole number.");
        } catch (RuntimeException ex) {
            error(ex.getMessage());
        }
    }

    private void issueForm() {
        String sel = selectedId();
        JTextField id = new JTextField(sel == null ? "" : sel);
        JTextField qty = new JTextField("1");
        JPanel form = new JPanel(new GridLayout(0, 2, 5, 5));
        form.add(new JLabel("Medicine ID")); form.add(id);
        form.add(new JLabel("Quantity to issue")); form.add(qty);
        if (JOptionPane.showConfirmDialog(this, form, "Issue Stock (FIFO dequeue)", JOptionPane.OK_CANCEL_OPTION)
                != JOptionPane.OK_OPTION) return;
        try {
            List<String> lines = inv.issueStock(id.getText(), Integer.parseInt(qty.getText().trim()));
            refresh();
            JOptionPane.showMessageDialog(this, String.join("\n", lines));
        } catch (NumberFormatException ex) {
            error("Quantity must be a whole number.");
        } catch (RuntimeException ex) {
            error(ex.getMessage());
        }
    }

    private void showFifo() {
        String id = selectedId();
        if (id == null) { error("Select a medicine first."); return; }
        StringBuilder sb = new StringBuilder("FIFO queue for " + id + " (oldest received first)\n\n");
        int pos = 1;
        for (StockBatch b : inv.queueOf(id))
            sb.append(pos++).append(". ").append(b.receiptId).append(" | batch ").append(b.batchNo)
                    .append(" | received ").append(b.receivedDate).append(" | expiry ").append(b.expiry)
                    .append(inv.isExpired(b) ? " (EXPIRED - skipped)" : "")
                    .append(" | remaining ").append(b.remainingQty).append("/").append(b.receivedQty).append("\n");
        if (pos == 1) sb.append("(queue is empty)");
        StockBatch head = inv.peekOldestEligible(id);
        sb.append("\nNext to issue (peek): ").append(head == null ? "none" : head.receiptId);
        sb.append("\n\nNote: FIFO follows receipt order, not expiry order.");
        JOptionPane.showMessageDialog(this, sb.toString());
    }

    private void showAlerts() {
        List<Medicine> list = new ArrayList<>(inv.all());
        list.sort(Comparator.comparing((Medicine m) -> !inv.status(m).priority()).thenComparing(m -> m.id));
        StringBuilder sb = new StringBuilder("PRIORITY ALERTS\n\n");
        boolean any = false;
        for (Medicine m : list) {
            InventoryManager.Status s = inv.status(m);
            if (!s.expired && !s.low && !s.near) continue;
            any = true;
            sb.append(m.id).append(" ").append(m.name).append(" - ").append(s.label())
                    .append(" | usable ").append(s.usable).append(" (min ").append(m.minimumStock)
                    .append(") | expired units ").append(s.expiredQty).append("\n");
        }
        if (!any) sb.append("No alerts.");
        JOptionPane.showMessageDialog(this, sb.toString());
    }

    private void showHistory() {
        DefaultTableModel hm = new DefaultTableModel(new String[]{"#", "Time", "Type", "Medicine", "Receipt",
                "Qty change", "Note"}, 0);
        for (InventoryTransaction t : inv.history())
            hm.addRow(new Object[]{t.id, t.timestamp.withNano(0), t.type, t.medicineId, t.receiptId,
                    t.quantityChange, t.note});
        JScrollPane sp = new JScrollPane(new JTable(hm));
        sp.setPreferredSize(new Dimension(850, 350));
        JOptionPane.showMessageDialog(this, sp, "Transaction History (read-only)", JOptionPane.PLAIN_MESSAGE);
    }

    private void showReport() {
        StringBuilder sb = new StringBuilder("PHARMNOVA INVENTORY REPORT (" + inv.today() + ")\n\n");
        inv.dashboard().forEach((k, v) -> sb.append(k).append(": ").append(v).append("\n"));
        sb.append("\nProduct counts are NOT mutually exclusive: one product can be low stock and near expiry.");
        sb.append("\nProduct counts are records; unit counts are stock units. Expired units are not usable.");
        JOptionPane.showMessageDialog(this, sb.toString());
    }

    private static boolean login() {
        for (int attempt = 1; attempt <= 3; attempt++) {
            JTextField user = new JTextField();
            JPasswordField pass = new JPasswordField();
            JPanel p = new JPanel(new GridLayout(0, 2, 5, 5));
            p.add(new JLabel("Username")); p.add(user);
            p.add(new JLabel("Password")); p.add(pass);
            if (JOptionPane.showConfirmDialog(null, p, "PharmNova Login (" + attempt + "/3)",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION)
                return false;
            if (user.getText().trim().isEmpty() || pass.getPassword().length == 0) {
                JOptionPane.showMessageDialog(null, "Username and password are required.");
                continue;
            }
            if (authenticate(user.getText().trim(), pass.getPassword())) return true;
            JOptionPane.showMessageDialog(null, "Login failed.");
        }
        return false;
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            if (!login()) System.exit(0);
            InventoryManager inv = new InventoryManager(Paths.get("data"), LocalDate::now);
            if (!inv.hasSavedData()) inv.seedSampleData();
            new PharmNova(inv).setVisible(true);
        });
    }
}
