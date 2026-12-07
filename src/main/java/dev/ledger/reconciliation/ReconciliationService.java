package dev.ledger.reconciliation;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

public final class ReconciliationService {
    public static final String RULES_VERSION = "1";
    public static final BigDecimal ZERO = new BigDecimal("0.00");

    public enum Status {
        DUPLICATE("Дубликат"), STORE_ONLY("Только магазин"), PROVIDER_ONLY("Только провайдер"),
        ORDER_CONFLICT("Конфликт заказов"), AMOUNT_MISMATCH("Расхождение сумм"), MATCHED("Совпадает");

        public final String label;
        Status(String label) { this.label = label; }
        public String getLabel() { return label; }
    }

    public record Item(String paymentId, Status status, BigDecimal store, BigDecimal provider, BigDecimal difference) {}
    public record Result(List<Item> items, BigDecimal store, BigDecimal provider, BigDecimal difference, int problems) {}

    private static final class Side {
        BigDecimal sum = ZERO;
        int count;
        String orderId;

        void add(Payment payment) {
            sum = sum.add(payment.amount());
            count++;
            orderId = payment.orderId();
        }
    }

    private static final class Group {
        final Side store = new Side();
        final Side provider = new Side();

        Status status() {
            if (store.count > 1 || provider.count > 1) return Status.DUPLICATE;
            if (store.count == 0) return Status.PROVIDER_ONLY;
            if (provider.count == 0) return Status.STORE_ONLY;
            if (!store.orderId.equals(provider.orderId)) return Status.ORDER_CONFLICT;
            return store.sum.compareTo(provider.sum) == 0 ? Status.MATCHED : Status.AMOUNT_MISMATCH;
        }
    }

    public Result reconcile(List<Payment> store, List<Payment> provider) {
        var groups = new LinkedHashMap<String, Group>();
        for (Payment p : store) groups.computeIfAbsent(p.paymentId(), id -> new Group()).store.add(p);
        for (Payment p : provider) groups.computeIfAbsent(p.paymentId(), id -> new Group()).provider.add(p);

        var items = new ArrayList<Item>(groups.size());
        BigDecimal storeTotal = ZERO;
        BigDecimal providerTotal = ZERO;
        int problems = 0;
        for (var entry : groups.entrySet()) {
            Group g = entry.getValue();
            Status status = g.status();
            items.add(new Item(entry.getKey(), status, g.store.sum, g.provider.sum, g.store.sum.subtract(g.provider.sum)));
            storeTotal = storeTotal.add(g.store.sum);
            providerTotal = providerTotal.add(g.provider.sum);
            if (status != Status.MATCHED) problems++;
        }
        return new Result(List.copyOf(items), storeTotal, providerTotal, storeTotal.subtract(providerTotal), problems);
    }
}
