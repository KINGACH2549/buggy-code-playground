import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Warehouse inventory management: products, stock movements, purchase orders,
 * low-stock alerts, and reporting.
 *
 * === KNOWN BUGS (for AI debugging practice) ===
 * BUG #1 [Inventory.sell | ~line 203]:
 *   Stock quantity is decremented BEFORE the availability check. The guard
 *   `if (p.getQuantity() < quantity)` runs on the already-reduced value, so
 *   it compares against zero instead of the original stock — stock can go
 *   negative and no IllegalStateException is thrown.
 *   INTER-CONNECTED → BankingSystem.java BUG #1: same "mutate-then-validate"
 *   anti-pattern; both files need the check moved before the mutation.
 *
 * BUG #2 [PurchaseOrder.totalCost | ~line 139]:
 *   Lambda uses getUnitPrice() (retail price) instead of getCostPrice() (cost).
 *   Purchase order cost is over-reported, breaking receiving/valuation logic.
 */
public class InventoryManager {

    // -----------------------------------------------------------------------
    // Category
    // -----------------------------------------------------------------------

    public enum Category { ELECTRONICS, CLOTHING, FOOD, FURNITURE, SPORTS, TOOLS }

    // -----------------------------------------------------------------------
    // Product
    // -----------------------------------------------------------------------

    public static class Product {
        private static int nextId = 1;

        private final int id;
        private final String sku;
        private String name;
        private Category category;
        private double unitPrice;
        private double costPrice;
        private int quantity;
        private int reorderPoint;
        private int reorderQuantity;
        private final LocalDate addedDate;

        public Product(String sku, String name, Category category,
                       double unitPrice, double costPrice,
                       int initialQuantity, int reorderPoint, int reorderQuantity) {
            this.id = nextId++;
            this.sku = sku;
            this.name = name;
            this.category = category;
            this.unitPrice = unitPrice;
            this.costPrice = costPrice;
            this.quantity = initialQuantity;
            this.reorderPoint = reorderPoint;
            this.reorderQuantity = reorderQuantity;
            this.addedDate = LocalDate.now();
        }

        public boolean needsReorder() { return quantity <= reorderPoint; }
        public double totalValue() { return quantity * costPrice; }
        public double potentialRevenue() { return quantity * unitPrice; }
        public double margin() { return ((unitPrice - costPrice) / unitPrice) * 100; }

        public int getId() { return id; }
        public String getSku() { return sku; }
        public String getName() { return name; }
        public Category getCategory() { return category; }
        public int getQuantity() { return quantity; }
        public double getUnitPrice() { return unitPrice; }
        public double getCostPrice() { return costPrice; }
        public int getReorderPoint() { return reorderPoint; }
        public int getReorderQuantity() { return reorderQuantity; }
        public void setQuantity(int quantity) { this.quantity = quantity; }
        public void setUnitPrice(double price) { this.unitPrice = price; }

        @Override
        public String toString() {
            return String.format("[%d] %-10s %-30s %-12s qty:%-6d price:$%-8.2f margin:%.1f%%",
                    id, sku, name, category, quantity, unitPrice, margin());
        }
    }

    // -----------------------------------------------------------------------
    // Stock movement
    // -----------------------------------------------------------------------

    public enum MovementType { RECEIPT, SALE, ADJUSTMENT, RETURN, TRANSFER }

    public static class StockMovement {
        private static int nextId = 1;

        private final int id;
        private final int productId;
        private final MovementType type;
        private final int quantity;
        private final int quantityBefore;
        private final int quantityAfter;
        private final String note;
        private final LocalDate date;

        public StockMovement(int productId, MovementType type, int quantity,
                             int quantityBefore, String note) {
            this.id = nextId++;
            this.productId = productId;
            this.type = type;
            this.quantity = quantity;
            this.quantityBefore = quantityBefore;
            this.quantityAfter = quantityBefore + quantity;
            this.note = note;
            this.date = LocalDate.now();
        }

        @Override
        public String toString() {
            return String.format("[%d] %s  product:%-4d  %-12s  %+5d  (%d -> %d)  %s",
                    id, date, productId, type, quantity, quantityBefore, quantityAfter, note);
        }
    }

    // -----------------------------------------------------------------------
    // Purchase order
    // -----------------------------------------------------------------------

    public enum OrderStatus { DRAFT, SUBMITTED, APPROVED, RECEIVED, CANCELLED }

    public static class PurchaseOrder {
        private static int nextId = 1;

        private final int id;
        private final String supplier;
        private final Map<Product, Integer> items = new LinkedHashMap<>();
        private OrderStatus status = OrderStatus.DRAFT;
        private final LocalDate createdDate;
        private LocalDate expectedDelivery;

        public PurchaseOrder(String supplier) {
            this.id = nextId++;
            this.supplier = supplier;
            this.createdDate = LocalDate.now();
        }

        public void addItem(Product product, int quantity) {
            items.merge(product, quantity, Integer::sum);
        }

        public double totalCost() {
            return items.entrySet().stream()
                    .mapToDouble(e -> e.getKey().getUnitPrice() * e.getValue()) // BUG #2: should be getCostPrice(); uses retail price, inflating PO cost
                    .sum();
        }

        public void submit() {
            if (items.isEmpty()) throw new IllegalStateException("Cannot submit empty order");
            status = OrderStatus.SUBMITTED;
        }

        public void approve(LocalDate expectedDelivery) {
            if (status != OrderStatus.SUBMITTED) throw new IllegalStateException("Order must be submitted first");
            this.status = OrderStatus.APPROVED;
            this.expectedDelivery = expectedDelivery;
        }

        public void receive(Inventory inventory) {
            if (status != OrderStatus.APPROVED) throw new IllegalStateException("Order must be approved before receiving");
            items.forEach((product, qty) -> inventory.receive(product.getSku(), qty, "PO#" + id));
            status = OrderStatus.RECEIVED;
        }

        public void cancel() { status = OrderStatus.CANCELLED; }

        public OrderStatus getStatus() { return status; }
        public int getId() { return id; }

        @Override
        public String toString() {
            return String.format("PO#%d | %-20s | %-10s | items:%d | total:$%.2f",
                    id, supplier, status, items.size(), totalCost());
        }
    }

    // -----------------------------------------------------------------------
    // Inventory
    // -----------------------------------------------------------------------

    public static class Inventory {
        private final Map<String, Product> products = new LinkedHashMap<>();
        private final List<StockMovement> movements = new ArrayList<>();
        private final List<PurchaseOrder> purchaseOrders = new ArrayList<>();

        public Product addProduct(Product product) {
            if (products.containsKey(product.getSku())) {
                throw new IllegalArgumentException("SKU already exists: " + product.getSku());
            }
            products.put(product.getSku(), product);
            return product;
        }

        public Product getProduct(String sku) {
            Product p = products.get(sku);
            if (p == null) throw new NoSuchElementException("Product not found: " + sku);
            return p;
        }

        public void receive(String sku, int quantity, String note) {
            Product p = getProduct(sku);
            int before = p.getQuantity();
            p.setQuantity(before + quantity);
            movements.add(new StockMovement(p.getId(), MovementType.RECEIPT, quantity, before, note));
        }

        public void sell(String sku, int quantity) {
            Product p = getProduct(sku);
            int before = p.getQuantity();
            p.setQuantity(before - quantity); // BUG #1: quantity decremented BEFORE the availability check; stock goes negative, exception never thrown
            if (p.getQuantity() < quantity) {
                throw new IllegalStateException(String.format(
                        "Insufficient stock for %s: have %d, need %d", sku, p.getQuantity(), quantity));
            }
            movements.add(new StockMovement(p.getId(), MovementType.SALE, -quantity, before, "Sale"));
        }

        public void adjust(String sku, int delta, String reason) {
            Product p = getProduct(sku);
            int before = p.getQuantity();
            p.setQuantity(before + delta);
            movements.add(new StockMovement(p.getId(), MovementType.ADJUSTMENT, delta, before, reason));
        }

        public PurchaseOrder createOrder(String supplier) {
            PurchaseOrder po = new PurchaseOrder(supplier);
            purchaseOrders.add(po);
            return po;
        }

        public List<Product> getLowStockItems() {
            return products.values().stream()
                    .filter(Product::needsReorder)
                    .collect(Collectors.toList());
        }

        public Map<Category, DoubleSummaryStatistics> valueByCategory() {
            return products.values().stream()
                    .collect(Collectors.groupingBy(Product::getCategory,
                            Collectors.summarizingDouble(Product::totalValue)));
        }

        public void printInventoryReport() {
            System.out.println("\n" + "=".repeat(90));
            System.out.println("INVENTORY REPORT");
            System.out.println("=".repeat(90));
            System.out.printf("%-6s %-10s %-30s %-12s %6s %10s %10s%n",
                    "ID", "SKU", "Name", "Category", "Qty", "Unit $", "Total $");
            System.out.println("-".repeat(90));
            products.values().forEach(p ->
                    System.out.printf("%-6d %-10s %-30s %-12s %6d %10.2f %10.2f%n",
                            p.getId(), p.getSku(), p.getName(), p.getCategory(),
                            p.getQuantity(), p.getUnitPrice(), p.totalValue()));
            double grandTotal = products.values().stream().mapToDouble(Product::totalValue).sum();
            System.out.println("-".repeat(90));
            System.out.printf("%-60s %16s %10.2f%n", "TOTAL", "", grandTotal);
        }

        public void printLowStockAlerts() {
            List<Product> low = getLowStockItems();
            if (low.isEmpty()) {
                System.out.println("\nNo low-stock items.");
                return;
            }
            System.out.println("\n⚠ LOW STOCK ALERTS (" + low.size() + " items):");
            low.forEach(p -> System.out.printf(
                    "  %-10s %-30s qty:%d  reorder@%d  suggest:%d units%n",
                    p.getSku(), p.getName(), p.getQuantity(), p.getReorderPoint(), p.getReorderQuantity()));
        }

        public void printMovementLog(int lastN) {
            System.out.println("\nLAST " + lastN + " STOCK MOVEMENTS:");
            int start = Math.max(0, movements.size() - lastN);
            movements.subList(start, movements.size()).forEach(System.out::println);
        }
    }

    // -----------------------------------------------------------------------
    // Main
    // -----------------------------------------------------------------------

    public static void main(String[] args) {
        Inventory inv = new Inventory();

        inv.addProduct(new Product("ELEC-001", "Laptop Pro 15", Category.ELECTRONICS, 1299.99, 850.0, 50, 10, 30));
        inv.addProduct(new Product("ELEC-002", "Wireless Headphones", Category.ELECTRONICS, 199.99, 90.0, 120, 20, 50));
        inv.addProduct(new Product("CLTH-001", "Running Jacket", Category.CLOTHING, 89.99, 35.0, 200, 30, 100));
        inv.addProduct(new Product("FOOD-001", "Organic Coffee 1kg", Category.FOOD, 24.99, 12.0, 500, 100, 200));
        inv.addProduct(new Product("FURN-001", "Ergonomic Chair", Category.FURNITURE, 449.99, 220.0, 30, 5, 15));
        inv.addProduct(new Product("TOOL-001", "Cordless Drill Set", Category.TOOLS, 159.99, 80.0, 8, 10, 20));

        inv.sell("ELEC-001", 5);
        inv.sell("ELEC-002", 30);
        inv.sell("TOOL-001", 3);
        inv.adjust("FOOD-001", -20, "Damaged during transit");

        PurchaseOrder po = inv.createOrder("TechDistributors Inc.");
        po.addItem(inv.getProduct("TOOL-001"), 25);
        po.addItem(inv.getProduct("ELEC-001"), 20);
        po.submit();
        po.approve(LocalDate.now().plusDays(7));
        po.receive(inv);

        inv.printInventoryReport();
        inv.printLowStockAlerts();
        inv.printMovementLog(10);
        System.out.println("\n" + po);
    }
}
