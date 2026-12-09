/**
 * A medicine PRODUCT (catalog entry). One Medicine ID = one product.
 * Physical stock lives in StockBatch objects (one per stock receipt), so a
 * product can have many batches with different expiry dates.
 * Quantity unit: the smallest dispensing unit (e.g. tablet/capsule/bottle) as
 * defined by the pharmacy; price = unit SELLING price in PHP; minimumStock is
 * a per-product threshold applied to USABLE (non-expired) units.
 */
public class Medicine {
    final String id;          // unique, stored upper-case, immutable
    String name, category, supplier;   // supplier is descriptive (default/preferred supplier)
    double price;
    int minimumStock;

    Medicine(String id, String name, String category, String supplier,
             double price, int minimumStock) {
        this.id = id;
        this.name = name;
        this.category = category;
        this.supplier = supplier;
        this.price = price;
        this.minimumStock = minimumStock;
    }
}
